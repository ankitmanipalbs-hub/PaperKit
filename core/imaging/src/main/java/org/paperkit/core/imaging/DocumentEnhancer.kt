package org.paperkit.core.imaging

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.CLAHE
import org.opencv.imgproc.Imgproc

/**
 * Document scan enhancement filters inspired by classic offline scanners.
 */
enum class EnhancementFilter(val displayName: String) {
    ORIGINAL("Original"),
    AUTO_ENHANCE("Auto"),
    MAGIC_COLOR("Magic Color"),
    GRAYSCALE_CLEAN("Grayscale"),
    BLACK_AND_WHITE("B&W"),
}

/**
 * Filter + fine-tuning parameters for [DocumentEnhancer].
 *
 * @property brightness Offset in `[-100, 100]` (`0` = neutral).
 * @property contrast Multiplier adjustment in `[-100, 100]` (`0` = 1.0x neutral).
 * @property sharpness Unsharp mask strength in `[0, 100]` (`0` = off).
 */
data class EnhancementParams(
    val filter: EnhancementFilter = EnhancementFilter.ORIGINAL,
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val sharpness: Float = 0f,
) {
    val isIdentity: Boolean
        get() = filter == EnhancementFilter.ORIGINAL &&
            abs(brightness) < 0.5f &&
            abs(contrast) < 0.5f &&
            sharpness < 0.5f
}

/**
 * CamScanner-style offline document enhancer with OpenCV illumination division normalization,
 * adaptive Gaussian shadow removal, CLAHE auto-enhancement, and pure-Bitmap fallbacks.
 */
object DocumentEnhancer {

    private val claheLock = Any()
    private var cachedClahe: CLAHE? = null

    fun enhance(source: Bitmap, params: EnhancementParams): Bitmap {
        require(!source.isRecycled && source.width > 0 && source.height > 0) {
            "Source bitmap must be non-recycled with positive dimensions"
        }

        if (params.isIdentity) {
            val safe = ensureSoftwareArgb8888(source)
            return if (safe !== source) {
                safe
            } else {
                checkNotNull(safe.copy(Bitmap.Config.ARGB_8888, false)) {
                    "Failed to copy source bitmap"
                }
            }
        }

        if (!OpenCvInitializer.ensureInitialized()) {
            return enhanceWithBitmapFallback(source, params)
        }

        var safeSrc: Bitmap? = null
        var rgba: Mat? = null
        var working: Mat? = null
        var alphaChannel: Mat? = null
        try {
            safeSrc = ensureSoftwareArgb8888(source)
            val hasAlpha = safeSrc.hasAlpha()
            rgba = Mat()
            working = Mat()

            Utils.bitmapToMat(safeSrc, rgba)
            if (safeSrc !== source) {
                safeSrc.recycle()
                safeSrc = null
            }

            if (hasAlpha && rgba.channels() >= 4) {
                alphaChannel = Mat()
                Core.extractChannel(rgba, alphaChannel, 3)
            }

            when (params.filter) {
                EnhancementFilter.ORIGINAL -> rgba.copyTo(working)
                EnhancementFilter.AUTO_ENHANCE -> applyAutoEnhance(rgba, working)
                EnhancementFilter.MAGIC_COLOR -> applyMagicColor(rgba, working)
                EnhancementFilter.GRAYSCALE_CLEAN -> applyGrayscaleClean(rgba, working)
                EnhancementFilter.BLACK_AND_WHITE -> applyBlackAndWhite(rgba, working)
            }

            if (abs(params.brightness) >= 0.5f || abs(params.contrast) >= 0.5f) {
                applyBrightnessContrast(working, params.brightness, params.contrast)
            }

            if (params.sharpness >= 0.5f) {
                applyUnsharpMask(working, params.sharpness)
            }

            if (alphaChannel != null && working.channels() >= 4) {
                Core.insertChannel(alphaChannel, working, 3)
            }

            val output = Bitmap.createBitmap(working.cols(), working.rows(), Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(working, output)
            output.setHasAlpha(hasAlpha)
            return output
        } catch (_: Throwable) {
            return enhanceWithBitmapFallback(source, params)
        } finally {
            alphaChannel?.release()
            working?.release()
            rgba?.release()
            if (safeSrc != null && safeSrc !== source && !safeSrc.isRecycled) {
                safeSrc.recycle()
            }
        }
    }

    /**
     * Convenience overload to apply a single [EnhancementFilter] with default sliders.
     */
    fun enhance(source: Bitmap, filter: EnhancementFilter): Bitmap =
        enhance(source, EnhancementParams(filter = filter))

    /**
     * Auto-enhance: mild LAB-space CLAHE contrast boost + gentle brightness lift
     * preserving color fidelity.
     */
    private fun applyAutoEnhance(srcRgba: Mat, dstRgba: Mat) {
        val rgb = Mat()
        val lab = Mat()
        val channels = ArrayList<Mat>(3)
        try {
            Imgproc.cvtColor(srcRgba, rgb, Imgproc.COLOR_RGBA2RGB)
            Imgproc.cvtColor(rgb, lab, Imgproc.COLOR_RGB2Lab)
            Core.split(lab, channels)

            val lEnhanced = Mat()
            try {
                synchronized(claheLock) {
                    val clahe = cachedClahe ?: Imgproc.createCLAHE(2.0, Size(8.0, 8.0)).also {
                        cachedClahe = it
                    }
                    clahe.apply(channels[0], lEnhanced)
                }
                // Blend softly with original L channel to keep paper natural.
                Core.addWeighted(lEnhanced, 0.72, channels[0], 0.28, 4.0, channels[0])
            } finally {
                lEnhanced.release()
            }

            Core.merge(channels, lab)
            Imgproc.cvtColor(lab, rgb, Imgproc.COLOR_Lab2RGB)
            rgb.convertTo(rgb, -1, 1.08, 4.0)
            Imgproc.cvtColor(rgb, dstRgba, Imgproc.COLOR_RGB2RGBA)
        } finally {
            channels.forEach { it.release() }
            lab.release()
            rgb.release()
        }
    }

    /**
     * Magic Color: illumination division normalization removes uneven lighting & shadows
     * while keeping ink, stamps, and highlights crisp and vibrant.
     */
    private fun applyMagicColor(srcRgba: Mat, dstRgba: Mat) {
        val rgb = Mat()
        val split = ArrayList<Mat>(3)
        val normalized = ArrayList<Mat>(3)
        val kernelSize = computeIlluminationKernelSize(srcRgba.cols(), srcRgba.rows())
        var morphKernel: Mat? = null

        try {
            morphKernel = Imgproc.getStructuringElement(
                Imgproc.MORPH_ELLIPSE,
                Size(kernelSize.toDouble(), kernelSize.toDouble()),
            )
            Imgproc.cvtColor(srcRgba, rgb, Imgproc.COLOR_RGBA2RGB)
            Core.split(rgb, split)

            for (ch in split) {
                val bg = Mat()
                val chFloat = Mat()
                val bgFloat = Mat()
                val div = Mat()
                val norm = Mat()
                var out: Mat? = null
                try {
                    // Close/dilate estimates smooth paper background illumination without text strokes.
                    Imgproc.dilate(ch, bg, morphKernel)
                    Imgproc.medianBlur(bg, bg, minOf(21, kernelSize or 1))
                    ch.convertTo(chFloat, CvType.CV_32F)
                    bg.convertTo(bgFloat, CvType.CV_32F)
                    Core.max(bgFloat, Scalar(1.0), bgFloat)
                    Core.divide(chFloat, bgFloat, div, 255.0)

                    // Avoid NORM_MINMAX turning uniform/blank pages solid black when min == max.
                    val mm = Core.minMaxLoc(div)
                    if (mm.maxVal - mm.minVal < 1e-6) {
                        div.copyTo(norm)
                    } else {
                        Core.normalize(div, norm, 0.0, 255.0, Core.NORM_MINMAX)
                    }
                    out = Mat()
                    norm.convertTo(out, CvType.CV_8U, 1.12, -12.0)
                    normalized.add(out)
                    out = null
                } finally {
                    out?.release()
                    bg.release()
                    chFloat.release()
                    bgFloat.release()
                    div.release()
                    norm.release()
                }
            }

            Core.merge(normalized, rgb)
            // Mild saturation bump so stamps/signatures pop like Magic Color.
            val hsv = Mat()
            val hsvCh = ArrayList<Mat>(3)
            try {
                Imgproc.cvtColor(rgb, hsv, Imgproc.COLOR_RGB2HSV)
                Core.split(hsv, hsvCh)
                hsvCh[1].convertTo(hsvCh[1], -1, 1.18, 0.0)
                Core.merge(hsvCh, hsv)
                Imgproc.cvtColor(hsv, rgb, Imgproc.COLOR_HSV2RGB)
            } finally {
                hsvCh.forEach { it.release() }
                hsv.release()
            }

            Imgproc.cvtColor(rgb, dstRgba, Imgproc.COLOR_RGB2RGBA)
        } finally {
            normalized.forEach { it.release() }
            split.forEach { it.release() }
            morphKernel?.release()
            rgb.release()
        }
    }

    /**
     * Grayscale Clean: illumination-normalized grayscale for clean printed text & low file size.
     */
    private fun applyGrayscaleClean(srcRgba: Mat, dstRgba: Mat) {
        val gray = Mat()
        val bg = Mat()
        val gFloat = Mat()
        val bgFloat = Mat()
        val div = Mat()
        val out = Mat()
        try {
            Imgproc.cvtColor(srcRgba, gray, Imgproc.COLOR_RGBA2GRAY)
            val blurSize = computeIlluminationKernelSize(gray.cols(), gray.rows()) or 1
            Imgproc.GaussianBlur(gray, bg, Size(blurSize.toDouble(), blurSize.toDouble()), 0.0)
            gray.convertTo(gFloat, CvType.CV_32F)
            bg.convertTo(bgFloat, CvType.CV_32F)
            Core.max(bgFloat, Scalar(1.0), bgFloat)
            Core.divide(gFloat, bgFloat, div, 255.0)
            div.convertTo(out, CvType.CV_8U, 1.15, -18.0)
            Imgproc.cvtColor(out, dstRgba, Imgproc.COLOR_GRAY2RGBA)
        } finally {
            gray.release()
            bg.release()
            gFloat.release()
            bgFloat.release()
            div.release()
            out.release()
        }
    }

    /**
     * Black & White: shadow-free adaptive Gaussian thresholding ideal for forms & receipts.
     */
    private fun applyBlackAndWhite(srcRgba: Mat, dstRgba: Mat) {
        val gray = Mat()
        val denoised = Mat()
        val bw = Mat()
        try {
            Imgproc.cvtColor(srcRgba, gray, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.GaussianBlur(gray, denoised, Size(3.0, 3.0), 0.0)
            val blockSize = ((minOf(gray.cols(), gray.rows()) / 28).coerceIn(15, 51)) or 1
            Imgproc.adaptiveThreshold(
                denoised,
                bw,
                255.0,
                Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                Imgproc.THRESH_BINARY,
                blockSize,
                11.0,
            )
            Imgproc.cvtColor(bw, dstRgba, Imgproc.COLOR_GRAY2RGBA)
        } finally {
            gray.release()
            denoised.release()
            bw.release()
        }
    }

    private fun applyBrightnessContrast(rgba: Mat, brightness: Float, contrast: Float) {
        // brightness in [-100..100] -> beta in [-90..90]
        // contrast in [-100..100] -> smooth monotonic alpha in [0.4..2.0] with 0 -> 1.0
        val alpha = mapContrastAlpha(contrast)
        val beta = brightness.coerceIn(-100f, 100f) * 0.9
        val rgb = Mat()
        try {
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            rgb.convertTo(rgb, -1, alpha, beta)
            Imgproc.cvtColor(rgb, rgba, Imgproc.COLOR_RGB2RGBA)
        } finally {
            rgb.release()
        }
    }

    private fun applyUnsharpMask(rgba: Mat, sharpness: Float) {
        val strength = (sharpness.coerceIn(0f, 100f) / 100.0) * 1.4
        val blurred = Mat()
        val rgb = Mat()
        val sharpened = Mat()
        try {
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            Imgproc.GaussianBlur(rgb, blurred, Size(0.0, 0.0), 1.5)
            Core.addWeighted(rgb, 1.0 + strength, blurred, -strength, 0.0, sharpened)
            Imgproc.cvtColor(sharpened, rgba, Imgproc.COLOR_RGB2RGBA)
        } finally {
            blurred.release()
            rgb.release()
            sharpened.release()
        }
    }

    private fun computeIlluminationKernelSize(width: Int, height: Int): Int {
        val longest = max(width, height)
        val size = (longest / 24).coerceIn(11, 51)
        return if (size % 2 == 0) size + 1 else size
    }

    /**
     * Maps contrast slider `[-100, 100]` smoothly to `[0.4, 2.0]` without a dead zone.
     */
    internal fun mapContrastAlpha(contrast: Float): Double {
        val c = if (contrast.isFinite()) contrast.coerceIn(-100f, 100f).toDouble() else 0.0
        return if (c < 0.0) {
            1.0 + (c / 100.0) * 0.6
        } else {
            1.0 + (c / 100.0)
        }
    }

    /**
     * Pure Android [Bitmap] / [ColorMatrix] fallback so filters still work gracefully
     * if OpenCV native library fails to load.
     */
    private fun enhanceWithBitmapFallback(source: Bitmap, params: EnhancementParams): Bitmap {
        val safeSrc = ensureSoftwareArgb8888(source)
        try {
            val hasAlpha = safeSrc.hasAlpha()
            val output = Bitmap.createBitmap(safeSrc.width, safeSrc.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(output)
            val matrix = ColorMatrix()

            when (params.filter) {
                EnhancementFilter.ORIGINAL -> Unit
                EnhancementFilter.AUTO_ENHANCE -> {
                    matrix.setConcat(buildContrastBrightnessMatrix(1.12f, 8f), matrix)
                }
                EnhancementFilter.MAGIC_COLOR -> {
                    val sat = ColorMatrix().apply { setSaturation(1.2f) }
                    matrix.setConcat(sat, matrix)
                    matrix.setConcat(buildContrastBrightnessMatrix(1.28f, 14f), matrix)
                }
                EnhancementFilter.GRAYSCALE_CLEAN -> {
                    val gray = ColorMatrix().apply { setSaturation(0f) }
                    matrix.setConcat(gray, matrix)
                    matrix.setConcat(buildContrastBrightnessMatrix(1.25f, 16f), matrix)
                }
                EnhancementFilter.BLACK_AND_WHITE -> {
                    // Keep grayscale natural before adaptive-mean thresholding so shaded paper stays white.
                    val gray = ColorMatrix().apply { setSaturation(0f) }
                    matrix.setConcat(gray, matrix)
                }
            }

            if (abs(params.brightness) >= 0.5f || abs(params.contrast) >= 0.5f) {
                val scale = mapContrastAlpha(params.contrast).toFloat()
                val offset = (if (params.brightness.isFinite()) params.brightness.coerceIn(-100f, 100f) else 0f) * 0.9f
                matrix.setConcat(buildContrastBrightnessMatrix(scale, offset), matrix)
            }

            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(matrix)
            }
            canvas.drawBitmap(safeSrc, 0f, 0f, paint)

            if (params.sharpness >= 0.5f && params.filter != EnhancementFilter.BLACK_AND_WHITE) {
                applyUnsharpMaskFallback(output, params.sharpness)
            }

            // Apply mean-aware B&W threshold pass preserving alpha when OpenCV is absent.
            if (params.filter == EnhancementFilter.BLACK_AND_WHITE) {
                val w = output.width
                val h = output.height
                val pixels = IntArray(w * h)
                output.getPixels(pixels, 0, w, 0, 0, w, h)
                var lumSum = 0L
                for (c in pixels) {
                    lumSum += (c shr 16) and 0xFF
                }
                val meanLum = if (pixels.isNotEmpty()) lumSum.toFloat() / pixels.size.toFloat() else 180f
                val threshold = (meanLum * 0.78f).roundToInt().coerceIn(80, 165)
                for (i in pixels.indices) {
                    val c = pixels[i]
                    val a = c and 0xFF000000.toInt()
                    val lum = (c shr 16) and 0xFF
                    pixels[i] = if (lum >= threshold) (a or 0x00FFFFFF) else a
                }
                output.setPixels(pixels, 0, w, 0, 0, w, h)
            }

            output.setHasAlpha(hasAlpha)
            return output
        } finally {
            if (safeSrc !== source && !safeSrc.isRecycled) safeSrc.recycle()
        }
    }

    private fun applyUnsharpMaskFallback(bitmap: Bitmap, sharpness: Float) {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 3 || h < 3) return
        val strength = (if (sharpness.isFinite()) sharpness.coerceIn(0f, 100f) else 0f) / 100f * 1.4f
        if (strength <= 0.01f) return

        val src = IntArray(w * h)
        val dst = IntArray(w * h)
        bitmap.getPixels(src, 0, w, 0, 0, w, h)
        System.arraycopy(src, 0, dst, 0, src.size)

        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                var sumR = 0
                var sumG = 0
                var sumB = 0
                for (ky in -1..1) {
                    val kRow = (y + ky) * w
                    for (kx in -1..1) {
                        val p = src[kRow + x + kx]
                        sumR += (p shr 16) and 0xFF
                        sumG += (p shr 8) and 0xFF
                        sumB += p and 0xFF
                    }
                }
                val c = src[row + x]
                val a = c and 0xFF000000.toInt()
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val outR = (r + strength * (r - sumR / 9f)).roundToInt().coerceIn(0, 255)
                val outG = (g + strength * (g - sumG / 9f)).roundToInt().coerceIn(0, 255)
                val outB = (b + strength * (b - sumB / 9f)).roundToInt().coerceIn(0, 255)
                dst[row + x] = a or (outR shl 16) or (outG shl 8) or outB
            }
        }
        bitmap.setPixels(dst, 0, w, 0, 0, w, h)
    }

    private fun buildContrastBrightnessMatrix(contrast: Float, brightness: Float): ColorMatrix {
        val translate = brightness + 128f * (1f - contrast)
        return ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, translate,
                0f, contrast, 0f, 0f, translate,
                0f, 0f, contrast, 0f, translate,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
    }

    /**
     * Helper to convert a `[0..1]` slider value into `[-100..100]`.
     */
    fun normalizeSignedSlider(value01: Float): Float = ((value01.coerceIn(0f, 1f) - 0.5f) * 200f)

    /**
     * Fast thumbnail preview helper downscaling before running expensive filters.
     */
    fun enhancePreview(source: Bitmap, params: EnhancementParams, maxPreviewDim: Int = 900): Bitmap {
        require(!source.isRecycled && source.width > 0 && source.height > 0) {
            "Source bitmap must be non-recycled with positive dimensions"
        }
        val safeMax = maxPreviewDim.coerceAtLeast(1)
        val longest = max(source.width, source.height)
        if (longest <= safeMax) return enhance(source, params)
        val scale = safeMax.toFloat() / longest.toFloat()
        val w = (source.width * scale).roundToInt().coerceAtLeast(1)
        val h = (source.height * scale).roundToInt().coerceAtLeast(1)
        val safeSrc = ensureSoftwareArgb8888(source)
        var scaled: Bitmap? = null
        return try {
            scaled = Bitmap.createScaledBitmap(safeSrc, w, h, true)
            enhance(scaled, params)
        } finally {
            if (scaled != null && scaled !== safeSrc && !scaled.isRecycled) scaled.recycle()
            if (safeSrc !== source && !safeSrc.isRecycled) safeSrc.recycle()
        }
    }
}
