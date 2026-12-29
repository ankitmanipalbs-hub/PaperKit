package org.paperkit.core.imaging

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import kotlin.math.sqrt
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.photo.Photo

/**
 * Result of sampling the border pixels around a text region.
 */
data class BackgroundEstimate(
    val colorArgb: Int,
    val variance: Double,
    val isUniform: Boolean,
)

/**
 * Offline text-removal & background reconstruction helper for scanned PDF text replacement.
 * Estimates the border median background color, checks variance, masks foreground ink strokes,
 * and inpaints cleanly with OpenCV `INPAINT_TELEA` (falling back to solid median fill when
 * OpenCV is unavailable or the background is flat/uniform).
 */
object ImageInpainter {

    /**
     * Estimates the dominant background color by taking the per-channel median of an
     * **outer** border ring [borderPx] pixels thick surrounding [region] (clamped to bitmap bounds).
     * When [region] is null or fills the entire bitmap, falls back to sampling the bitmap's
     * own inner border ring.
     */
    fun estimateBorderBackground(
        bitmap: Bitmap,
        region: Rect? = null,
        borderPx: Int = 3,
        uniformVarianceThreshold: Double = 225.0,
    ): BackgroundEstimate {
        require(!bitmap.isRecycled) { "Bitmap is recycled" }
        if (bitmap.width <= 0 || bitmap.height <= 0) {
            return BackgroundEstimate(Color.WHITE, 0.0, true)
        }
        val safeBmp = ensureSoftwareArgb8888(bitmap)
        try {
            val left = (region?.left ?: 0).coerceIn(0, safeBmp.width - 1)
            val top = (region?.top ?: 0).coerceIn(0, safeBmp.height - 1)
            val right = (region?.right ?: safeBmp.width).coerceIn(left + 1, safeBmp.width)
            val bottom = (region?.bottom ?: safeBmp.height).coerceIn(top + 1, safeBmp.height)
            val ring = borderPx.coerceIn(1, 16)

            val rs = ArrayList<Int>()
            val gs = ArrayList<Int>()
            val bs = ArrayList<Int>()

            if (region != null) {
                // Sample OUTER ring expanded around region, clamped to bitmap bounds.
                val outerL = (left - ring).coerceAtLeast(0)
                val outerT = (top - ring).coerceAtLeast(0)
                val outerR = (right + ring).coerceAtMost(safeBmp.width)
                val outerB = (bottom + ring).coerceAtMost(safeBmp.height)
                val outerW = outerR - outerL
                val outerH = outerB - outerT
                if (outerW > 0 && outerH > 0) {
                    val rowBuf = IntArray(outerW)
                    for (y in outerT until outerB) {
                        val outsideY = y < top || y >= bottom
                        safeBmp.getPixels(rowBuf, 0, outerW, outerL, y, outerW, 1)
                        for (i in 0 until outerW) {
                            val x = outerL + i
                            if (outsideY || x < left || x >= right) {
                                val p = rowBuf[i]
                                rs.add(Color.red(p))
                                gs.add(Color.green(p))
                                bs.add(Color.blue(p))
                            }
                        }
                    }
                }
            }

            // Fallback: region is null or spans full bitmap, so sample inner border of [left..right, top..bottom).
            if (rs.isEmpty()) {
                val innerW = right - left
                val rowBuf = IntArray(innerW)
                for (y in top until bottom) {
                    val isTopOrBottom = (y - top) < ring || (bottom - 1 - y) < ring
                    safeBmp.getPixels(rowBuf, 0, innerW, left, y, innerW, 1)
                    if (isTopOrBottom) {
                        for (i in 0 until innerW) {
                            val p = rowBuf[i]
                            rs.add(Color.red(p))
                            gs.add(Color.green(p))
                            bs.add(Color.blue(p))
                        }
                    } else {
                        for (i in 0 until minOf(ring, innerW)) {
                            val p = rowBuf[i]
                            rs.add(Color.red(p))
                            gs.add(Color.green(p))
                            bs.add(Color.blue(p))
                        }
                        val startRight = maxOf(ring, innerW - ring)
                        for (i in startRight until innerW) {
                            val p = rowBuf[i]
                            rs.add(Color.red(p))
                            gs.add(Color.green(p))
                            bs.add(Color.blue(p))
                        }
                    }
                }
            }

            if (rs.isEmpty()) {
                return BackgroundEstimate(Color.WHITE, 0.0, true)
            }

            val medR = median(rs)
            val medG = median(gs)
            val medB = median(bs)

            var sumSq = 0.0
            for (i in rs.indices) {
                val dr = rs[i] - medR
                val dg = gs[i] - medG
                val db = bs[i] - medB
                sumSq += (dr * dr + dg * dg + db * db) / 3.0
            }
            val variance = sumSq / rs.size

            return BackgroundEstimate(
                colorArgb = Color.rgb(medR, medG, medB),
                variance = variance,
                isUniform = variance <= uniformVarianceThreshold,
            )
        } finally {
            if (safeBmp !== bitmap && !safeBmp.isRecycled) safeBmp.recycle()
        }
    }

    /**
     * Removes foreground ink strokes inside [region] (or the full bitmap if null) so new text
     * can be rendered cleanly over the original paper texture.
     *
     * For uniform backgrounds, fills directly with the median color for crisp, artifact-free
     * patches. For textured/shaded backgrounds, builds a foreground stroke mask and runs
     * OpenCV `INPAINT_TELEA`.
     */
    fun removeForegroundText(
        source: Bitmap,
        region: Rect? = null,
        borderPx: Int = 4,
        colorDistanceThreshold: Double = 36.0,
        inpaintRadius: Double = 3.5,
        forceTelea: Boolean = false,
    ): Bitmap {
        require(!source.isRecycled && source.width > 0 && source.height > 0) {
            "Source bitmap must be non-recycled with positive dimensions"
        }
        val safeSrc = ensureSoftwareArgb8888(source)
        val output = try {
            checkNotNull(safeSrc.copy(Bitmap.Config.ARGB_8888, true)) {
                "Failed to create mutable ARGB_8888 copy"
            }
        } finally {
            if (safeSrc !== source && !safeSrc.isRecycled) safeSrc.recycle()
        }
        val hasAlpha = output.hasAlpha()

        val targetRect = if (region != null) {
            val l = region.left.coerceIn(0, output.width - 1)
            val t = region.top.coerceIn(0, output.height - 1)
            val r = region.right.coerceIn(l + 1, output.width)
            val b = region.bottom.coerceIn(t + 1, output.height)
            Rect(l, t, r, b)
        } else {
            Rect(0, 0, output.width, output.height)
        }

        val bg = estimateBorderBackground(output, targetRect, borderPx)
        if (!forceTelea && bg.isUniform) {
            val canvas = Canvas(output)
            val paint = Paint().apply {
                color = bg.colorArgb
                style = Paint.Style.FILL
            }
            canvas.drawRect(targetRect, paint)
            return output
        }

        if (!OpenCvInitializer.ensureInitialized()) {
            val canvas = Canvas(output)
            val paint = Paint().apply {
                color = bg.colorArgb
                style = Paint.Style.FILL
            }
            canvas.drawRect(targetRect, paint)
            return output
        }

        // Expand slightly to give Telea clean border context.
        val pad = borderPx.coerceIn(2, 12)
        val patchL = (targetRect.left - pad).coerceAtLeast(0)
        val patchT = (targetRect.top - pad).coerceAtLeast(0)
        val patchR = (targetRect.right + pad).coerceAtMost(output.width)
        val patchB = (targetRect.bottom + pad).coerceAtMost(output.height)
        val patchW = patchR - patchL
        val patchH = patchB - patchT

        if (patchW < 3 || patchH < 3) return output

        var patch: Bitmap? = null
        var rgba: Mat? = null
        var alphaChannel: Mat? = null
        var rgb: Mat? = null
        var mask: Mat? = null
        var dilatedMask: Mat? = null
        var inpaintedRgb: Mat? = null
        var inpaintedRgba: Mat? = null
        var kernel: Mat? = null

        try {
            patch = Bitmap.createBitmap(output, patchL, patchT, patchW, patchH)
            val maskBytes = ByteArray(patchW * patchH)
            val bgR = Color.red(bg.colorArgb)
            val bgG = Color.green(bg.colorArgb)
            val bgB = Color.blue(bg.colorArgb)

            val pixels = IntArray(patchW * patchH)
            patch.getPixels(pixels, 0, patchW, 0, 0, patchW, patchH)

            // Mask pixels inside targetRect whose color diverges from background.
            val innerL = targetRect.left - patchL
            val innerT = targetRect.top - patchT
            val innerR = targetRect.right - patchL
            val innerB = targetRect.bottom - patchT

            for (y in innerT until innerB) {
                val rowOffset = y * patchW
                for (x in innerL until innerR) {
                    val p = pixels[rowOffset + x]
                    val dr = (Color.red(p) - bgR).toDouble()
                    val dg = (Color.green(p) - bgG).toDouble()
                    val db = (Color.blue(p) - bgB).toDouble()
                    val dist = sqrt(dr * dr + dg * dg + db * db)
                    if (dist > colorDistanceThreshold) {
                        maskBytes[rowOffset + x] = 255.toByte()
                    }
                }
            }

            rgba = Mat()
            rgb = Mat()
            mask = Mat(patchH, patchW, CvType.CV_8UC1)
            dilatedMask = Mat()
            inpaintedRgb = Mat()
            inpaintedRgba = Mat()
            kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(3.0, 3.0))

            Utils.bitmapToMat(patch, rgba)
            if (hasAlpha && rgba.channels() >= 4) {
                alphaChannel = Mat()
                Core.extractChannel(rgba, alphaChannel, 3)
            }
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            mask.put(0, 0, maskBytes)

            // Dilate slightly to swallow anti-aliased ink fringes.
            Imgproc.dilate(mask, dilatedMask, kernel)
            val safeRadius = if (inpaintRadius.isFinite()) inpaintRadius.coerceIn(0.5, 25.0) else 3.5
            Photo.inpaint(rgb, dilatedMask, inpaintedRgb, safeRadius, Photo.INPAINT_TELEA)
            Imgproc.cvtColor(inpaintedRgb, inpaintedRgba, Imgproc.COLOR_RGB2RGBA)
            if (alphaChannel != null && inpaintedRgba.channels() >= 4) {
                Core.insertChannel(alphaChannel, inpaintedRgba, 3)
            }
            Utils.matToBitmap(inpaintedRgba, patch)
            patch.setHasAlpha(hasAlpha)

            val canvas = Canvas(output)
            canvas.drawBitmap(patch, patchL.toFloat(), patchT.toFloat(), null)
        } catch (_: Throwable) {
            val canvas = Canvas(output)
            val paint = Paint().apply {
                color = bg.colorArgb
                style = Paint.Style.FILL
            }
            canvas.drawRect(targetRect, paint)
        } finally {
            kernel?.release()
            inpaintedRgba?.release()
            inpaintedRgb?.release()
            dilatedMask?.release()
            mask?.release()
            rgb?.release()
            alphaChannel?.release()
            rgba?.release()
            if (patch != null && !patch.isRecycled) patch.recycle()
        }

        return output
    }

    private fun median(values: MutableList<Int>): Int {
        values.sort()
        val mid = values.size / 2
        return if (values.size % 2 == 0) {
            (values[mid - 1] + values[mid]) / 2
        } else {
            values[mid]
        }
    }
}
