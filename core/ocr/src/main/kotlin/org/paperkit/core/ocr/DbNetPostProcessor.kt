package org.paperkit.core.ocr

import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Detected text region produced by DBNet post-processing.
 *
 * [quad] is ordered deterministically as `[TL, TR, BR, BL]` in original image coordinates.
 */
data class DetectedTextBox(
    val quad: List<OcrPoint>,
    val score: Float,
) {
    val boundingBox: OcrRect get() = OcrRect.fromPolygon(quad)
}

/**
 * Post-processor for PaddleOCR DBNet probability maps (`PP-OCRv5_mobile_det.onnx`).
 *
 * Pipeline:
 * 1. Thresholds the `[H, W]` probability map at [binThreshold].
 * 2. Extracts external contours with OpenCV `findContours` (`RETR_EXTERNAL`).
 * 3. Filters tiny contours before capping candidates at [maxCandidates].
 * 4. Scores each candidate box by mean probability inside its polygon mask.
 * 5. Applies outward edge-normal box unclipping (`distance = area * unclipRatio / perimeter`).
 * 6. Filters low scores and small boxes in original image space.
 */
object DbNetPostProcessor {

    private const val MAX_UNCLIP_RATIO = 5.0f

    data class Config(
        val binThreshold: Float = 0.30f,
        val boxThreshold: Float = 0.55f,
        val unclipRatio: Float = 1.6f,
        val minBoxSidePx: Float = 5f,
        val maxCandidates: Int = 512,
    )

    fun extractBoxes(
        probMap: FloatArray,
        mapWidth: Int,
        mapHeight: Int,
        originalWidth: Int,
        originalHeight: Int,
        config: Config = Config(),
    ): List<DetectedTextBox> {
        if (mapWidth <= 0 || mapHeight <= 0 || originalWidth <= 0 || originalHeight <= 0) {
            return emptyList()
        }
        val mapPixelsLong = mapWidth.toLong() * mapHeight.toLong()
        if (mapPixelsLong <= 0L || mapPixelsLong > Int.MAX_VALUE.toLong()) {
            return emptyList()
        }
        val mapPixels = mapPixelsLong.toInt()
        if (probMap.size < mapPixels) {
            return emptyList()
        }

        val safeBinThreshold = if (config.binThreshold.isFinite()) config.binThreshold.coerceIn(0f, 1f) else 0.30f
        val safeBoxThreshold = if (config.boxThreshold.isFinite()) config.boxThreshold.coerceIn(0f, 1f) else 0.55f
        val safeUnclipRatio = if (config.unclipRatio.isFinite()) config.unclipRatio.coerceIn(0f, MAX_UNCLIP_RATIO) else 1.6f
        val safeMinBoxSidePx = if (config.minBoxSidePx.isFinite()) config.minBoxSidePx.coerceAtLeast(0f) else 5f
        val safeMaxCandidates = config.maxCandidates.coerceAtLeast(0)
        if (safeMaxCandidates == 0) return emptyList()

        val scaleX = originalWidth.toFloat() / mapWidth.toFloat()
        val scaleY = originalHeight.toFloat() / mapHeight.toFloat()

        var binaryMat: Mat? = null
        var probMat: Mat? = null
        var hierarchy: Mat? = null
        val contours = ArrayList<MatOfPoint>()

        return try {
            val bMat = Mat(mapHeight, mapWidth, CvType.CV_8UC1).also { binaryMat = it }
            val pMat = Mat(mapHeight, mapWidth, CvType.CV_32FC1).also { probMat = it }
            val hMat = Mat().also { hierarchy = it }

            val maskBytes = ByteArray(mapPixels)
            for (i in 0 until mapPixels) {
                val p = probMap[i]
                maskBytes[i] = if (p.isFinite() && p >= safeBinThreshold) 255.toByte() else 0.toByte()
            }
            bMat.put(0, 0, maskBytes)
            val exactProb = if (probMap.size == mapPixels) probMap else probMap.copyOf(mapPixels)
            pMat.put(0, 0, exactProb)

            Imgproc.findContours(
                bMat,
                contours,
                hMat,
                Imgproc.RETR_EXTERNAL,
                Imgproc.CHAIN_APPROX_SIMPLE,
            )

            // Filter tiny noise contours before applying maxCandidates cap so large text lines aren't dropped
            val filteredContours = contours.mapNotNull { contour ->
                val area = Imgproc.contourArea(contour)
                if (!area.isFinite() || area < 4.0) null else contour to area
            }
            val orderedContours = if (filteredContours.size > safeMaxCandidates) {
                filteredContours.sortedByDescending { it.second }.take(safeMaxCandidates)
            } else {
                filteredContours
            }

            val results = mutableListOf<DetectedTextBox>()
            for ((contour, _) in orderedContours) {
                val contour2f = MatOfPoint2f(*contour.toArray())
                try {
                    val rotatedRect = Imgproc.minAreaRect(contour2f)
                    val boxPoints = Array(4) { Point() }
                    rotatedRect.points(boxPoints)
                    val rawQuad = orderQuad(boxPoints.map { OcrPoint(it.x.toFloat(), it.y.toFloat()) })
                    if (rawQuad.size != 4 || rawQuad.any { !it.x.isFinite() || !it.y.isFinite() }) continue

                    val score = computeBoxMeanScore(pMat, rawQuad, mapWidth, mapHeight)
                    if (!score.isFinite() || score < safeBoxThreshold) continue

                    val unclipped = unclipQuad(rawQuad, safeUnclipRatio)
                    if (unclipped.size != 4 || unclipped.any { !it.x.isFinite() || !it.y.isFinite() }) continue

                    val scaledQuad = unclipped.map { pt ->
                        OcrPoint(
                            x = (pt.x * scaleX).coerceIn(0f, originalWidth.toFloat()),
                            y = (pt.y * scaleY).coerceIn(0f, originalHeight.toFloat()),
                        )
                    }

                    // Enforce minBoxSidePx in original image space
                    val mappedWidth = hypot(
                        scaledQuad[1].x - scaledQuad[0].x,
                        scaledQuad[1].y - scaledQuad[0].y,
                    )
                    val mappedHeight = hypot(
                        scaledQuad[3].x - scaledQuad[0].x,
                        scaledQuad[3].y - scaledQuad[0].y,
                    )
                    val mappedShortSide = min(mappedWidth, mappedHeight)
                    if (!mappedShortSide.isFinite() || mappedShortSide < safeMinBoxSidePx) continue

                    results.add(DetectedTextBox(quad = scaledQuad, score = score))
                } finally {
                    contour2f.release()
                }
            }
            results
        } finally {
            contours.forEach { it.release() }
            hierarchy?.release()
            probMat?.release()
            binaryMat?.release()
        }
    }

    /**
     * Orders 4 quadrilateral corners deterministically clockwise around their centroid
     * starting at `[TL, TR, BR, BL]` in screen coordinates (+Y downward).
     *
     * Unlike independent `x+y`/`y-x` sorting, polar-angle sorting guarantees all 4 distinct
     * corners are preserved even for axis-rotated 45-degree diamond quads.
     */
    fun orderQuad(points: List<OcrPoint>): List<OcrPoint> {
        if (points.size != 4) return points
        if (points.any { !it.x.isFinite() || !it.y.isFinite() }) return points

        val cx = points.sumOf { it.x.toDouble() } / 4.0
        val cy = points.sumOf { it.y.toDouble() } / 4.0
        if (!cx.isFinite() || !cy.isFinite()) return points

        val cyclic = points.sortedBy { pt ->
            atan2(pt.y.toDouble() - cy, pt.x.toDouble() - cx)
        }

        // Rotate clockwise cycle so TL (smallest x+y, tie-broken by smallest y then x) is index 0
        var startIdx = 0
        for (i in 1 until 4) {
            val best = cyclic[startIdx]
            val cur = cyclic[i]
            val curSum = cur.x + cur.y
            val bestSum = best.x + best.y
            if (curSum < bestSum ||
                (curSum == bestSum && (cur.y < best.y || (cur.y == best.y && cur.x < best.x)))
            ) {
                startIdx = i
            }
        }
        return List(4) { i -> cyclic[(startIdx + i) % 4] }
    }

    /**
     * Expands an ordered 4-point quad outward along edge normals by DBNet's
     * standard offset `distance = area * unclipRatio / perimeter`.
     */
    fun unclipQuad(quad: List<OcrPoint>, unclipRatio: Float): List<OcrPoint> {
        if (quad.size != 4 || !unclipRatio.isFinite() || unclipRatio <= 1.0f) return quad
        if (quad.any { !it.x.isFinite() || !it.y.isFinite() }) return quad

        val clampedRatio = unclipRatio.coerceAtMost(MAX_UNCLIP_RATIO)
        val signedArea = signedPolygonArea(quad)
        val area = abs(signedArea)
        val perimeter = polygonPerimeter(quad)
        if (!area.isFinite() || area <= 0f || !perimeter.isFinite() || perimeter <= 0f) return quad

        val distance = (area * clampedRatio) / perimeter
        if (!distance.isFinite() || distance <= 0f) return quad

        // In screen coords (+Y down), clockwise winding yields positive signed area.
        val windingSign = if (signedArea >= 0f) 1f else -1f

        val edgeDirs = Array(4) { i ->
            val a = quad[i]
            val b = quad[(i + 1) % 4]
            val dx = b.x - a.x
            val dy = b.y - a.y
            val len = hypot(dx, dy)
            if (!len.isFinite() || len < 1e-4f) return quad
            (dx / len) to (dy / len)
        }

        // Outward unit normal for edge i
        val normals = Array(4) { i ->
            val (ux, uy) = edgeDirs[i]
            (uy * windingSign) to (-ux * windingSign)
        }

        val maxMiter = distance * 3f
        return List(4) { i ->
            val prev = (i + 3) % 4
            val p = quad[i]
            val (d1x, d1y) = edgeDirs[prev]
            val (d2x, d2y) = edgeDirs[i]
            val (n1x, n1y) = normals[prev]
            val (n2x, n2y) = normals[i]

            // Intersect shifted edge prev: (p + n1*d) + t*d1 and shifted edge i: (p + n2*d) + s*d2
            val cross = d1x * d2y - d1y * d2x
            val ox: Float
            val oy: Float
            if (abs(cross) > 1e-3f) {
                val rhsX = (n2x - n1x) * distance
                val rhsY = (n2y - n1y) * distance
                val t = (rhsX * d2y - rhsY * d2x) / cross
                val rawOx = n1x * distance + t * d1x
                val rawOy = n1y * distance + t * d1y
                val offsetLen = hypot(rawOx, rawOy)
                if (offsetLen.isFinite() && offsetLen <= maxMiter) {
                    ox = rawOx
                    oy = rawOy
                } else {
                    val bx = n1x + n2x
                    val by = n1y + n2y
                    val blen = hypot(bx, by).coerceAtLeast(1e-4f)
                    ox = (bx / blen) * distance
                    oy = (by / blen) * distance
                }
            } else {
                val bx = n1x + n2x
                val by = n1y + n2y
                val blen = hypot(bx, by).coerceAtLeast(1e-4f)
                ox = (bx / blen) * distance
                oy = (by / blen) * distance
            }

            OcrPoint(x = p.x + ox, y = p.y + oy)
        }
    }

    private fun computeBoxMeanScore(
        probMat: Mat,
        quad: List<OcrPoint>,
        mapWidth: Int,
        mapHeight: Int,
    ): Float {
        if (quad.isEmpty() || mapWidth <= 0 || mapHeight <= 0) return 0f
        if (quad.any { !it.x.isFinite() || !it.y.isFinite() }) return 0f

        val minX = quad.minOf { it.x }.toInt().coerceIn(0, mapWidth - 1)
        val maxX = quad.maxOf { it.x }.roundToInt().coerceIn(minX, mapWidth - 1)
        val minY = quad.minOf { it.y }.toInt().coerceIn(0, mapHeight - 1)
        val maxY = quad.maxOf { it.y }.roundToInt().coerceIn(minY, mapHeight - 1)
        val w = (maxX - minX + 1).coerceAtLeast(1)
        val h = (maxY - minY + 1).coerceAtLeast(1)

        var mask: Mat? = null
        var shiftedPoints: MatOfPoint? = null
        var subProb: Mat? = null
        return try {
            val m = Mat.zeros(h, w, CvType.CV_8UC1).also { mask = it }
            val pts = MatOfPoint(
                *quad.map { Point((it.x - minX).toDouble(), (it.y - minY).toDouble()) }.toTypedArray(),
            ).also { shiftedPoints = it }
            val sp = probMat.submat(minY, minY + h, minX, minX + w).also { subProb = it }

            Imgproc.fillPoly(m, listOf(pts), Scalar(255.0))
            val mean = org.opencv.core.Core.mean(sp, m)
            val score = mean.`val`[0].toFloat()
            if (score.isFinite()) score.coerceIn(0f, 1f) else 0f
        } finally {
            subProb?.release()
            shiftedPoints?.release()
            mask?.release()
        }
    }

    private fun signedPolygonArea(points: List<OcrPoint>): Float {
        var sum = 0.0
        for (i in points.indices) {
            val a = points[i]
            val b = points[(i + 1) % points.size]
            sum += a.x.toDouble() * b.y.toDouble() - b.x.toDouble() * a.y.toDouble()
        }
        return (sum * 0.5).toFloat()
    }

    private fun polygonPerimeter(points: List<OcrPoint>): Float {
        var sum = 0.0
        for (i in points.indices) {
            val a = points[i]
            val b = points[(i + 1) % points.size]
            sum += hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble())
        }
        return sum.toFloat()
    }
}
