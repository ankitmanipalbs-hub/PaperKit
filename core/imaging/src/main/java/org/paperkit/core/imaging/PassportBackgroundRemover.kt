package org.paperkit.core.imaging

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenter
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenterResult
import java.io.Closeable
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.opencv.android.Utils
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Rect as CvRect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

enum class SegmentationEngine(val displayName: String) {
    MEDIAPIPE_SELFIE("MediaPipe Selfie Segmenter (On-Device)"),
    OPENCV_GRABCUT("OpenCV GrabCut (Fallback)"),
    NONE("No Segmentation Available"),
}

/**
 * Result of passport photo background removal.
 *
 * @property cutoutBitmap ARGB_8888 bitmap with transparent background (alpha feathered).
 * @property engine Which offline engine produced the mask.
 * @property foregroundCoverage Fraction of pixels classified as person/foreground (`0f..1f`).
 */
data class BackgroundRemovalResult(
    val cutoutBitmap: Bitmap,
    val engine: SegmentationEngine,
    val foregroundCoverage: Float,
)

/**
 * 100% offline, open-source passport photo background remover (Apache 2.0).
 *
 * Primary path: **MediaPipe Tasks Vision `ImageSegmenter`** with `selfie_segmenter.tflite`
 * when the model asset is present in `assets/`.
 *
 * Fallback path: **OpenCV `GrabCut`** seeded with a portrait-friendly foreground rectangle,
 * followed by halo erosion & soft alpha feathering so it works cleanly with zero external
 * model downloads and zero proprietary SDKs.
 */
class PassportBackgroundRemover(
    private val context: Context,
    private val modelAssetPath: String = DEFAULT_MODEL_ASSET,
) : Closeable {

    private val segmenterLock = Any()
    private var segmenter: ImageSegmenter? = null
    private var triedMediaPipeInit: Boolean = false
    private var closed: Boolean = false

    /**
     * Checks whether the optional `selfie_segmenter.tflite` asset is bundled in the APK.
     */
    fun isMediaPipeModelPresent(): Boolean {
        return try {
            context.assets.open(modelAssetPath).use { true }
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Removes the background from [source], returning a feathered ARGB_8888 cutout bitmap.
     */
    fun removeBackground(
        source: Bitmap,
        featherRadiusPx: Float = 2.5f,
        haloErodePx: Int = 1,
    ): BackgroundRemovalResult {
        require(!source.isRecycled && source.width > 0 && source.height > 0) {
            "Source bitmap must be non-recycled with positive dimensions"
        }
        val safeSrc = ensureSoftwareArgb8888(source)

        try {
            // 1. Try MediaPipe Tasks Vision selfie segmenter if model exists.
            val mpResult = trySegmentWithMediaPipe(safeSrc, featherRadiusPx, haloErodePx)
            if (mpResult != null) return mpResult

            // 2. Fallback to OpenCV GrabCut + soft feathering.
            val gcResult = trySegmentWithGrabCut(safeSrc, featherRadiusPx, haloErodePx)
            if (gcResult != null) return gcResult

            // 3. Safe last-resort copy (never crash the UI).
            val fallbackCopy = checkNotNull(safeSrc.copy(Bitmap.Config.ARGB_8888, false)) {
                "Failed to copy source bitmap"
            }
            return BackgroundRemovalResult(
                cutoutBitmap = fallbackCopy,
                engine = SegmentationEngine.NONE,
                foregroundCoverage = 1f,
            )
        } finally {
            if (safeSrc !== source && !safeSrc.isRecycled) safeSrc.recycle()
        }
    }

    /**
     * Removes the background and immediately composites the subject onto a solid
     * passport background color (e.g., white `#FFFFFF`, light blue `#E0F2FE`, `#D0E4F7`)
     * with an optional subtle outer cut border.
     */
    fun replaceBackground(
        source: Bitmap,
        backgroundColorArgb: Int,
        borderColorArgb: Int? = null,
        borderWidthPx: Float = 0f,
    ): Pair<Bitmap, SegmentationEngine> {
        val removal = removeBackground(source)
        val composed = try {
            compositeOntoColor(
                cutout = removal.cutoutBitmap,
                backgroundColorArgb = backgroundColorArgb,
                borderColorArgb = borderColorArgb,
                borderWidthPx = borderWidthPx,
            )
        } finally {
            if (!removal.cutoutBitmap.isRecycled) {
                removal.cutoutBitmap.recycle()
            }
        }
        return composed to removal.engine
    }

    private fun trySegmentWithMediaPipe(
        source: Bitmap,
        featherRadiusPx: Float,
        haloErodePx: Int,
    ): BackgroundRemovalResult? {
        var maskW = 0
        var maskH = 0
        var rawScores: FloatArray? = null

        synchronized(segmenterLock) {
            if (closed) return null
            val seg = getOrCreateSegmenterLocked() ?: return null
            var mpImage: MPImage? = null
            var result: ImageSegmenterResult? = null
            var masks: List<MPImage>? = null
            try {
                mpImage = BitmapImageBuilder(source).build()
                result = seg.segment(mpImage)
                val masksOpt = result.confidenceMasks()
                if (!masksOpt.isPresent) return null
                masks = masksOpt.get()
                if (masks.isEmpty()) return null

                // selfie_segmenter can emit either [foreground] or [background, person].
                val fgMaskImage = if (masks.size >= 2) masks[1] else masks[0]
                maskW = fgMaskImage.width
                maskH = fgMaskImage.height
                if (maskW <= 0 || maskH <= 0) return null
                val expected = maskW.toLong() * maskH.toLong()
                if (expected > Int.MAX_VALUE) return null

                val rawBuffer = ByteBufferExtractor.extract(fgMaskImage).duplicate()
                rawBuffer.order(java.nio.ByteOrder.nativeOrder())
                rawBuffer.rewind()
                val floatBuffer = rawBuffer.asFloatBuffer()
                if (floatBuffer.remaining() < expected.toInt()) return null
                val scores = FloatArray(expected.toInt())
                floatBuffer.get(scores)
                rawScores = scores
            } catch (_: Throwable) {
                return null
            } finally {
                masks?.forEach { mask ->
                    try {
                        mask.close()
                    } catch (_: Throwable) {
                        // Safe close
                    }
                }
                if (result is AutoCloseable) {
                    try {
                        result.close()
                    } catch (_: Throwable) {
                        // Safe close
                    }
                }
                try {
                    mpImage?.close()
                } catch (_: Throwable) {
                    // Safe close
                }
            }
        }

        val scores = rawScores ?: return null
        return try {
            val alphaBytes = ByteArray(scores.size) { i ->
                val raw = scores[i]
                val v = if (raw.isFinite()) raw.coerceIn(0f, 1f) else 0f
                // Slight smoothstep contrast to clean background fringe.
                val shaped = ((v - 0.15f) / 0.70f).coerceIn(0f, 1f)
                (shaped * 255f).roundToInt().toByte()
            }

            val refinedAlpha = refineAlphaMask(
                alpha = alphaBytes,
                maskW = maskW,
                maskH = maskH,
                targetW = source.width,
                targetH = source.height,
                featherRadiusPx = featherRadiusPx,
                haloErodePx = haloErodePx,
            )

            val (cutout, coverage) = applyAlphaMask(source, refinedAlpha)
            if (coverage < MIN_FOREGROUND_COVERAGE) {
                if (!cutout.isRecycled) cutout.recycle()
                return null
            }
            BackgroundRemovalResult(
                cutoutBitmap = cutout,
                engine = SegmentationEngine.MEDIAPIPE_SELFIE,
                foregroundCoverage = coverage,
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun getOrCreateSegmenterLocked(): ImageSegmenter? {
        if (closed) return null
        if (segmenter != null) return segmenter
        if (triedMediaPipeInit) return null
        triedMediaPipeInit = true

        if (!isMediaPipeModelPresent()) return null

        return try {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath(modelAssetPath)
                .build()
            val options = ImageSegmenter.ImageSegmenterOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.IMAGE)
                .setOutputConfidenceMasks(true)
                .setOutputCategoryMask(false)
                .build()
            ImageSegmenter.createFromOptions(context, options).also { segmenter = it }
        } catch (_: Throwable) {
            null
        }
    }

    private fun trySegmentWithGrabCut(
        source: Bitmap,
        featherRadiusPx: Float,
        haloErodePx: Int,
    ): BackgroundRemovalResult? {
        if (!OpenCvInitializer.ensureInitialized()) return null

        val maxDim = 280
        val longest = max(source.width, source.height)
        val scale = if (longest > maxDim) maxDim.toFloat() / longest.toFloat() else 1f
        val workW = max(16, (source.width * scale).roundToInt())
        val workH = max(16, (source.height * scale).roundToInt())

        var scaledBmp: Bitmap? = null
        var rgba: Mat? = null
        var rgb: Mat? = null
        var gcMask: Mat? = null
        var bgModel: Mat? = null
        var fgModel: Mat? = null
        try {
            scaledBmp = if (workW != source.width || workH != source.height) {
                Bitmap.createScaledBitmap(source, workW, workH, true)
            } else {
                source
            }
            rgba = Mat()
            rgb = Mat()
            gcMask = Mat()
            bgModel = Mat()
            fgModel = Mat()

            Utils.bitmapToMat(scaledBmp, rgba)
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)

            // Seed a passport-friendly rectangle excluding the outer edges.
            val marginX = max(2, (workW * 0.08f).roundToInt())
            val marginTop = max(2, (workH * 0.05f).roundToInt())
            val marginBottom = max(1, (workH * 0.02f).roundToInt())
            val rectW = (workW - 2 * marginX).coerceAtLeast(8).coerceAtMost(workW - marginX)
            val rectH = (workH - marginTop - marginBottom).coerceAtLeast(8).coerceAtMost(workH - marginTop)
            val rect = CvRect(marginX, marginTop, rectW, rectH)

            Imgproc.grabCut(
                rgb,
                gcMask,
                rect,
                bgModel,
                fgModel,
                4,
                Imgproc.GC_INIT_WITH_RECT,
            )

            // GC_FGD (1) and GC_PR_FGD (3) are foreground.
            val rawMask = ByteArray(workW * workH)
            gcMask.get(0, 0, rawMask)
            val alphaBytes = ByteArray(rawMask.size) { i ->
                val v = rawMask[i].toInt() and 0xFF
                if (v == Imgproc.GC_FGD || v == Imgproc.GC_PR_FGD) 255.toByte() else 0
            }

            val refinedAlpha = refineAlphaMask(
                alpha = alphaBytes,
                maskW = workW,
                maskH = workH,
                targetW = source.width,
                targetH = source.height,
                featherRadiusPx = featherRadiusPx,
                haloErodePx = haloErodePx,
            )

            val (cutout, coverage) = applyAlphaMask(source, refinedAlpha)
            // Guard against GrabCut collapsing uniform/close-up portraits to a blank cutout.
            if (coverage < MIN_GRABCUT_COVERAGE) {
                if (!cutout.isRecycled) cutout.recycle()
                return null
            }
            return BackgroundRemovalResult(
                cutoutBitmap = cutout,
                engine = SegmentationEngine.OPENCV_GRABCUT,
                foregroundCoverage = coverage,
            )
        } catch (_: Throwable) {
            return null
        } finally {
            fgModel?.release()
            bgModel?.release()
            gcMask?.release()
            rgb?.release()
            rgba?.release()
            if (scaledBmp != null && scaledBmp !== source && !scaledBmp.isRecycled) scaledBmp.recycle()
        }
    }

    /**
     * Upscales the single-channel alpha mask, optionally erodes to cut edge halos,
     * and applies Gaussian blur feathering for natural hair/shoulder transitions.
     */
    private fun refineAlphaMask(
        alpha: ByteArray,
        maskW: Int,
        maskH: Int,
        targetW: Int,
        targetH: Int,
        featherRadiusPx: Float,
        haloErodePx: Int,
    ): ByteArray {
        val safeErode = haloErodePx.coerceIn(0, 12)
        val safeRadius = if (featherRadiusPx.isFinite()) featherRadiusPx.coerceIn(0f, 12f) else 0f

        if (!OpenCvInitializer.ensureInitialized()) {
            // Simple nearest-neighbor upscale fallback (Long math prevents Int overflow).
            val out = ByteArray(targetW * targetH)
            for (y in 0 until targetH) {
                val sy = ((y.toLong() * maskH) / targetH).toInt().coerceIn(0, maskH - 1)
                val rowOff = y * targetW
                val srcOff = sy * maskW
                for (x in 0 until targetW) {
                    val sx = ((x.toLong() * maskW) / targetW).toInt().coerceIn(0, maskW - 1)
                    out[rowOff + x] = alpha[srcOff + sx]
                }
            }
            return out
        }

        var small: Mat? = null
        var upscaled: Mat? = null
        var eroded: Mat? = null
        var feathered: Mat? = null
        try {
            small = Mat(maskH, maskW, CvType.CV_8UC1)
            upscaled = Mat()
            eroded = Mat()
            feathered = Mat()

            small.put(0, 0, alpha)
            if (maskW != targetW || maskH != targetH) {
                Imgproc.resize(small, upscaled, Size(targetW.toDouble(), targetH.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR)
            } else {
                small.copyTo(upscaled)
            }

            if (safeErode > 0) {
                val k = (safeErode * 2 + 1).toDouble()
                val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(k, k))
                try {
                    Imgproc.erode(upscaled, eroded, kernel)
                } finally {
                    kernel.release()
                }
            } else {
                upscaled.copyTo(eroded)
            }

            if (safeRadius >= 0.5f) {
                // Keep sigma and kernel matched (~3 sigma) so blur does not truncate to a box filter.
                val sigma = safeRadius.coerceIn(0.5f, 6f)
                val k = ((sigma * 3f).roundToInt().coerceIn(3, 31)) or 1
                Imgproc.GaussianBlur(eroded, feathered, Size(k.toDouble(), k.toDouble()), sigma.toDouble())
            } else {
                eroded.copyTo(feathered)
            }

            val out = ByteArray(targetW * targetH)
            feathered.get(0, 0, out)
            return out
        } finally {
            feathered?.release()
            eroded?.release()
            upscaled?.release()
            small?.release()
        }
    }

    private fun applyAlphaMask(source: Bitmap, alphaMask: ByteArray): Pair<Bitmap, Float> {
        val w = source.width
        val h = source.height
        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)

        var fgCount = 0
        for (i in pixels.indices) {
            val a = alphaMask[i].toInt() and 0xFF
            if (a > 127) fgCount++
            pixels[i] = (a shl 24) or (pixels[i] and 0x00FFFFFF)
        }

        val output = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        output.setHasAlpha(true)
        output.setPixels(pixels, 0, w, 0, 0, w, h)
        val coverage = if (pixels.isEmpty()) 0f else fgCount.toFloat() / pixels.size.toFloat()
        return output to coverage
    }

    override fun close() {
        synchronized(segmenterLock) {
            closed = true
            try {
                segmenter?.close()
            } catch (_: Throwable) {
                // Safe close
            } finally {
                segmenter = null
            }
        }
    }

    companion object {
        const val DEFAULT_MODEL_ASSET = "selfie_segmenter.tflite"
        private const val MIN_GRABCUT_COVERAGE = 0.02f
        private const val MIN_FOREGROUND_COVERAGE = 0.01f

        /**
         * Composites a transparent cutout onto a solid [backgroundColorArgb] with an
         * optional subtle cut border around the rectangular passport photo frame.
         */
        fun compositeOntoColor(
            cutout: Bitmap,
            backgroundColorArgb: Int,
            borderColorArgb: Int? = null,
            borderWidthPx: Float = 0f,
        ): Bitmap {
            val safeCutout = ensureSoftwareArgb8888(cutout)
            try {
                val output = Bitmap.createBitmap(safeCutout.width, safeCutout.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(output)
                canvas.drawColor(backgroundColorArgb)
                canvas.drawBitmap(safeCutout, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))

                if (borderColorArgb != null && borderWidthPx.isFinite() && borderWidthPx > 0f) {
                    val half = borderWidthPx / 2f
                    val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = borderColorArgb
                        style = Paint.Style.STROKE
                        strokeWidth = borderWidthPx
                    }
                    canvas.drawRect(half, half, output.width - half, output.height - half, stroke)
                }
                return output
            } finally {
                if (safeCutout !== cutout && !safeCutout.isRecycled) safeCutout.recycle()
            }
        }

        /** Standard passport background color presets. */
        val PRESET_WHITE = Color.WHITE
        val PRESET_OFF_WHITE = Color.rgb(245, 247, 250)
        val PRESET_LIGHT_BLUE = Color.rgb(219, 234, 254)
        val PRESET_PASSPORT_BLUE = Color.rgb(59, 130, 246)
        val PRESET_LIGHT_GRAY = Color.rgb(226, 232, 240)
    }
}
