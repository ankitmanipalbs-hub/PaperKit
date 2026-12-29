package org.paperkit.core.imaging

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.min
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/**
 * Result of automatic document boundary detection.
 *
 * @property quad Ordered `[TL, TR, BR, BL]` corners in **source bitmap pixel coordinates**.
 * @property detected `true` when a real 4-corner document contour was found; `false` when
 *           the safe full-frame inset fallback was returned.
 * @property confidence Heuristic score in `[0f, 1f]` based on area ratio and edge clarity.
 */
data class EdgeDetectionResult(
    val quad: DocumentQuad,
    val detected: Boolean,
    val confidence: Float,
)

/**
 * OpenCV document edge detector implementing the classic robust pipeline:
 * Downscale → Grayscale → GaussianBlur → Adaptive Canny → Dilate → findContours →
 * approxPolyDP 4-corner convex hull (>15% frame area).
 *
 * Falls back safely to an inset full-frame quad when no clear document edge is found
 * or when OpenCV is unavailable.
 */
class DocumentEdgeDetector(
    private val maxDetectionDimension: Int = 640,
    private val minAreaFraction: Double = 0.15,
    private val fallbackInsetFraction: Float = 0.04f,
) {

    /**
     * Detects the dominant document quadrilateral in [bitmap].
     * Coordinates are always returned in [bitmap]'s original pixel space.
     */
    fun detect(bitmap: Bitmap): EdgeDetectionResult {
        require(!bitmap.isRecycled) { "Bitmap is recycled" }
        val fallback = EdgeDetectionResult(
            quad = DocumentQuad.fullFrameInset(
                width = bitmap.width.coerceAtLeast(1).toFloat(),
                height = bitmap.height.coerceAtLeast(1).toFloat(),
                insetFraction = fallbackInsetFraction,
            ),
            detected = false,
            confidence = 0f,
        )

        if (bitmap.width < 32 || bitmap.height < 32) return fallback
        if (!OpenCvInitializer.ensureInitialized()) return fallback

        val safeMaxDim = maxDetectionDimension.coerceAtLeast(32)

        var safeBitmap: Bitmap? = null
        var rgba: Mat? = null
        var resized: Mat? = null
        var gray: Mat? = null
        var blurred: Mat? = null
        var edges: Mat? = null
        var dilated: Mat? = null
        var kernel: Mat? = null
        var hierarchy: Mat? = null
        val contours = ArrayList<MatOfPoint>()

        try {
            safeBitmap = ensureSoftwareArgb8888(bitmap)
            rgba = Mat()
            resized = Mat()
            gray = Mat()
            blurred = Mat()
            edges = Mat()
            dilated = Mat()
            kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(5.0, 5.0))
            hierarchy = Mat()

            Utils.bitmapToMat(safeBitmap, rgba)

            val longest = max(rgba.cols(), rgba.rows())
            val scale = if (longest > safeMaxDim) {
                safeMaxDim.toDouble() / longest.toDouble()
            } else {
                1.0
            }

            if (scale < 1.0) {
                val targetW = max(1, (rgba.cols() * scale).toInt())
                val targetH = max(1, (rgba.rows() * scale).toInt())
                Imgproc.resize(rgba, resized, Size(targetW.toDouble(), targetH.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            } else {
                rgba.copyTo(resized)
            }

            Imgproc.cvtColor(resized, gray, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.GaussianBlur(gray, blurred, Size(5.0, 5.0), 0.0)

            val (lowThreshold, highThreshold) = computeAdaptiveCannyThresholds(blurred)
            Imgproc.Canny(blurred, edges, lowThreshold, highThreshold)
            Imgproc.dilate(edges, dilated, kernel)

            Imgproc.findContours(
                dilated,
                contours,
                hierarchy,
                Imgproc.RETR_LIST,
                Imgproc.CHAIN_APPROX_SIMPLE,
            )

            val frameArea = resized.cols().toDouble() * resized.rows().toDouble()
            val minArea = frameArea * minAreaFraction
            val maxArea = frameArea * 0.98

            // Evaluate the largest contours first for fast early quality selection.
            val sortedContours = contours
                .map { it to Imgproc.contourArea(it) }
                .filter { (_, area) -> area in minArea..maxArea }
                .sortedByDescending { (_, area) -> area }
                .take(12)

            var bestQuad: DocumentQuad? = null
            var bestScore = 0.0

            val contour2f = MatOfPoint2f()
            val approx = MatOfPoint2f()
            val approxInt = MatOfPoint()
            try {
                for ((contour, area) in sortedContours) {
                    contour.convertTo(contour2f, CvType.CV_32FC2)
                    val perimeter = Imgproc.arcLength(contour2f, true)
                    if (perimeter <= 0.0) continue

                    // Try a couple of epsilon factors to handle slightly rounded corners.
                    val epsilons = doubleArrayOf(0.02, 0.03, 0.04)
                    for (eps in epsilons) {
                        Imgproc.approxPolyDP(contour2f, approx, eps * perimeter, true)
                        if (approx.rows() != 4) continue

                        approx.convertTo(approxInt, CvType.CV_32S)
                        if (!Imgproc.isContourConvex(approxInt)) continue

                        val pts = approx.toArray().map { Point2D(it.x.toFloat(), it.y.toFloat()) }
                        if (!pts.all { it.isFinite() }) continue
                        val ordered = DocumentCornerSorter.orderCorners(pts)
                        if (!DocumentCornerSorter.isValidDocumentQuad(
                                quad = ordered,
                                frameWidth = resized.cols().toFloat(),
                                frameHeight = resized.rows().toFloat(),
                                minAreaRatio = minAreaFraction.toFloat(),
                            )
                        ) {
                            continue
                        }

                        // Favor larger, cleaner quads (avoid full-frame border artifact).
                        val areaRatio = area / frameArea
                        val score = areaRatio * (if (areaRatio < 0.94) 1.0 else 0.7)
                        if (score > bestScore) {
                            bestScore = score
                            bestQuad = ordered
                        }
                        break
                    }
                }
            } finally {
                contour2f.release()
                approx.release()
                approxInt.release()
            }

            if (bestQuad == null) return fallback

            val invScaleX = bitmap.width.toFloat() / resized.cols().toFloat()
            val invScaleY = bitmap.height.toFloat() / resized.rows().toFloat()
            val fullResQuad = bestQuad
                .scaled(invScaleX, invScaleY)
                .clamped(bitmap.width.toFloat(), bitmap.height.toFloat())
            if (!fullResQuad.isConvex()) return fallback

            return EdgeDetectionResult(
                quad = fullResQuad,
                detected = true,
                confidence = bestScore.toFloat().coerceIn(0.2f, 1.0f),
            )
        } catch (_: Throwable) {
            return fallback
        } finally {
            contours.forEach { it.release() }
            hierarchy?.release()
            kernel?.release()
            dilated?.release()
            edges?.release()
            blurred?.release()
            gray?.release()
            resized?.release()
            rgba?.release()
            if (safeBitmap != null && safeBitmap !== bitmap && !safeBitmap.isRecycled) {
                safeBitmap.recycle()
            }
        }
    }

    /**
     * Computes adaptive Canny thresholds derived from image median intensity (with standard
     * deviation fallback for flat/low-contrast images).
     */
    private fun computeAdaptiveCannyThresholds(gray: Mat): Pair<Double, Double> {
        val mean = MatOfDouble()
        val stdDev = MatOfDouble()
        try {
            val median = estimateMedianLuminance(gray)
            val sigma = 0.33
            var lower = max(15.0, (1.0 - sigma) * median)
            var upper = min(240.0, (1.0 + sigma) * median)

            // Ensure a sensible spread even on very dark or bright sheets.
            Core.meanStdDev(gray, mean, stdDev)
            val sd = stdDev.toArray().firstOrNull() ?: 40.0
            if (upper - lower < 30.0 || sd < 20.0) {
                lower = max(15.0, min(60.0, sd * 0.8))
                upper = max(lower + 45.0, min(180.0, sd * 2.2))
            }
            return lower to upper
        } finally {
            mean.release()
            stdDev.release()
        }
    }

    /**
     * Estimates the median grayscale value via a 256-bin histogram to avoid sorting every pixel.
     */
    private fun estimateMedianLuminance(gray: Mat): Double {
        val total = gray.rows() * gray.cols()
        if (total <= 0) return 128.0
        val hist = IntArray(256)
        val buffer = ByteArray(total)
        gray.get(0, 0, buffer)
        for (b in buffer) {
            hist[b.toInt() and 0xFF]++
        }
        val half = total / 2
        var cumulative = 0
        for (i in 0..255) {
            cumulative += hist[i]
            if (cumulative >= half) return i.toDouble()
        }
        return 128.0
    }
}
