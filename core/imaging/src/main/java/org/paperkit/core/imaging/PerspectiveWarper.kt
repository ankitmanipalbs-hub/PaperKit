package org.paperkit.core.imaging

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import kotlin.math.roundToInt
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/**
 * Perspective rectification engine that computes output dimensions from the maximum
 * lengths of opposite edges and applies OpenCV `getPerspectiveTransform` + `warpPerspective`
 * with bicubic interpolation (`INTER_CUBIC`).
 *
 * Includes a safe Android [Matrix.setPolyToPoly] fallback if OpenCV is unavailable.
 */
object PerspectiveWarper {

    /**
     * Warps [source] so the region inside [quad] fills a rectified rectangular bitmap.
     *
     * @param source Input bitmap.
     * @param quad Four corner points in [source]'s pixel coordinates (any order; automatically
     *             normalized to `[TL, TR, BR, BL]`).
     * @param maxOutputDimension Upper bound on the output's longest side to avoid OOM.
     * @param outputSizeOverride Optional explicit `(width, height)` target override.
     */
    fun warp(
        source: Bitmap,
        quad: DocumentQuad,
        maxOutputDimension: Int = 3200,
        outputSizeOverride: Pair<Int, Int>? = null,
    ): Bitmap {
        require(!source.isRecycled && source.width > 0 && source.height > 0) {
            "Source bitmap must be non-recycled with positive dimensions"
        }

        val ordered = if (quad.isFinite()) {
            val clamped = DocumentCornerSorter.orderCorners(quad.asList())
                .clamped(source.width.toFloat(), source.height.toFloat())
            if (clamped.isConvex() && clamped.area() > 1e-2f) {
                clamped
            } else {
                DocumentQuad.fullFrameInset(source.width.toFloat(), source.height.toFloat(), 0f)
            }
        } else {
            DocumentQuad.fullFrameInset(source.width.toFloat(), source.height.toFloat(), 0f)
        }

        val (rawW, rawH) = outputSizeOverride ?: DocumentCornerSorter.computeWarpTargetSize(
            quad = ordered,
            maxDimension = maxOutputDimension.coerceAtLeast(1),
            minDimension = 32,
        )
        val targetW = rawW.coerceAtLeast(1)
        val targetH = rawH.coerceAtLeast(1)

        if (!OpenCvInitializer.ensureInitialized()) {
            return warpWithAndroidMatrix(source, ordered, targetW, targetH)
        }

        var safeSrc: Bitmap? = null
        var srcMat: Mat? = null
        var dstMat: Mat? = null
        var srcPoints: MatOfPoint2f? = null
        var dstPoints: MatOfPoint2f? = null
        var transform: Mat? = null

        try {
            safeSrc = ensureSoftwareArgb8888(source)
            srcMat = Mat()
            dstMat = Mat()
            srcPoints = MatOfPoint2f(
                Point(ordered.topLeft.x.toDouble(), ordered.topLeft.y.toDouble()),
                Point(ordered.topRight.x.toDouble(), ordered.topRight.y.toDouble()),
                Point(ordered.bottomRight.x.toDouble(), ordered.bottomRight.y.toDouble()),
                Point(ordered.bottomLeft.x.toDouble(), ordered.bottomLeft.y.toDouble()),
            )
            dstPoints = MatOfPoint2f(
                Point(0.0, 0.0),
                Point((targetW - 1).coerceAtLeast(0).toDouble(), 0.0),
                Point((targetW - 1).coerceAtLeast(0).toDouble(), (targetH - 1).coerceAtLeast(0).toDouble()),
                Point(0.0, (targetH - 1).coerceAtLeast(0).toDouble()),
            )

            Utils.bitmapToMat(safeSrc, srcMat)
            if (safeSrc !== source) {
                safeSrc.recycle()
                safeSrc = null
            }

            transform = Imgproc.getPerspectiveTransform(srcPoints, dstPoints)
            Imgproc.warpPerspective(
                srcMat,
                dstMat,
                transform,
                Size(targetW.toDouble(), targetH.toDouble()),
                Imgproc.INTER_CUBIC,
            )

            val output = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(dstMat, output)
            return output
        } catch (_: Throwable) {
            return warpWithAndroidMatrix(source, ordered, targetW, targetH)
        } finally {
            transform?.release()
            dstPoints?.release()
            srcPoints?.release()
            dstMat?.release()
            srcMat?.release()
            if (safeSrc != null && safeSrc !== source && !safeSrc.isRecycled) {
                safeSrc.recycle()
            }
        }
    }

    /**
     * Fallback homography warp using Android's [Matrix.setPolyToPoly] when OpenCV is unavailable.
     */
    private fun warpWithAndroidMatrix(
        source: Bitmap,
        ordered: DocumentQuad,
        targetW: Int,
        targetH: Int,
    ): Bitmap {
        val safeW = targetW.coerceAtLeast(1)
        val safeH = targetH.coerceAtLeast(1)
        val safeSrc = ensureSoftwareArgb8888(source)
        try {
            val output = Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(output)
            val dstMaxX = if (safeW > 1) (safeW - 1).toFloat() else 1f
            val dstMaxY = if (safeH > 1) (safeH - 1).toFloat() else 1f
            val src = floatArrayOf(
                ordered.topLeft.x, ordered.topLeft.y,
                ordered.topRight.x, ordered.topRight.y,
                ordered.bottomRight.x, ordered.bottomRight.y,
                ordered.bottomLeft.x, ordered.bottomLeft.y,
            )
            val dst = floatArrayOf(
                0f, 0f,
                dstMaxX, 0f,
                dstMaxX, dstMaxY,
                0f, dstMaxY,
            )
            val matrix = Matrix()
            val ok = ordered.isConvex() && matrix.setPolyToPoly(src, 0, dst, 0, 4)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            if (ok) {
                canvas.drawBitmap(safeSrc, matrix, paint)
            } else {
                val bounds = ordered.bounds()
                val left = if (bounds[0].isFinite()) bounds[0].roundToInt().coerceIn(0, safeSrc.width - 1) else 0
                val top = if (bounds[1].isFinite()) bounds[1].roundToInt().coerceIn(0, safeSrc.height - 1) else 0
                val right = if (bounds[2].isFinite()) bounds[2].roundToInt().coerceIn(left + 1, safeSrc.width) else safeSrc.width
                val bottom = if (bounds[3].isFinite()) bounds[3].roundToInt().coerceIn(top + 1, safeSrc.height) else safeSrc.height
                val cropped = Bitmap.createBitmap(safeSrc, left, top, right - left, bottom - top)
                var scaled: Bitmap? = null
                try {
                    scaled = Bitmap.createScaledBitmap(cropped, safeW, safeH, true)
                    canvas.drawBitmap(scaled, 0f, 0f, paint)
                } finally {
                    if (scaled != null && scaled !== cropped && !scaled.isRecycled) scaled.recycle()
                    if (cropped !== safeSrc && !cropped.isRecycled) cropped.recycle()
                }
            }
            return output
        } finally {
            if (safeSrc !== source && !safeSrc.isRecycled) safeSrc.recycle()
        }
    }
}
