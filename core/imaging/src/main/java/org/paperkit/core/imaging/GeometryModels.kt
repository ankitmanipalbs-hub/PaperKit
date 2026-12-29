package org.paperkit.core.imaging

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin 2D floating-point coordinate, independent of Android framework types
 * so geometry and layout algorithms remain testable on the plain JVM.
 */
data class Point2D(
    val x: Float,
    val y: Float,
) {
    operator fun plus(other: Point2D): Point2D = Point2D(x + other.x, y + other.y)
    operator fun minus(other: Point2D): Point2D = Point2D(x - other.x, y - other.y)
    operator fun times(scalar: Float): Point2D = Point2D(x * scalar, y * scalar)

    fun isFinite(): Boolean = x.isFinite() && y.isFinite()

    fun distanceTo(other: Point2D): Float = hypot(x - other.x, y - other.y)
}

/**
 * Ordered quadrilateral representing a detected or user-adjusted document boundary.
 * Corners are canonically ordered `[topLeft, topRight, bottomRight, bottomLeft]`.
 */
data class DocumentQuad(
    val topLeft: Point2D,
    val topRight: Point2D,
    val bottomRight: Point2D,
    val bottomLeft: Point2D,
) {
    fun asList(): List<Point2D> = listOf(topLeft, topRight, bottomRight, bottomLeft)

    fun isFinite(): Boolean = asList().all { it.isFinite() }

    fun topWidth(): Float = topLeft.distanceTo(topRight)
    fun bottomWidth(): Float = bottomLeft.distanceTo(bottomRight)
    fun leftHeight(): Float = topLeft.distanceTo(bottomLeft)
    fun rightHeight(): Float = topRight.distanceTo(bottomRight)

    fun maxWidth(): Float = max(topWidth(), bottomWidth())
    fun maxHeight(): Float = max(leftHeight(), rightHeight())

    /**
     * Polygon area computed via the shoelace formula (always non-negative).
     */
    fun area(): Float {
        if (!isFinite()) return 0f
        val pts = asList()
        var sum = 0.0
        for (i in pts.indices) {
            val a = pts[i]
            val b = pts[(i + 1) % pts.size]
            sum += (a.x.toDouble() * b.y.toDouble()) - (b.x.toDouble() * a.y.toDouble())
        }
        return (abs(sum) * 0.5).toFloat()
    }

    /**
     * Estimated aspect ratio (`width / height`), or `1f` if degenerate.
     */
    fun aspectRatio(): Float {
        if (!isFinite()) return 1f
        val h = maxHeight()
        return if (h.isFinite() && h > 1e-4f) {
            val w = maxWidth()
            if (w.isFinite()) w / h else 1f
        } else {
            1f
        }
    }

    /**
     * Returns a copy scaled by [scaleX], [scaleY] (useful when mapping between
     * downscaled detection images and full-resolution bitmaps or UI previews).
     */
    fun scaled(scaleX: Float, scaleY: Float = scaleX): DocumentQuad = DocumentQuad(
        topLeft = Point2D(topLeft.x * scaleX, topLeft.y * scaleY),
        topRight = Point2D(topRight.x * scaleX, topRight.y * scaleY),
        bottomRight = Point2D(bottomRight.x * scaleX, bottomRight.y * scaleY),
        bottomLeft = Point2D(bottomLeft.x * scaleX, bottomLeft.y * scaleY),
    )

    /**
     * Clamps every corner into `[0f, maxX] × [0f, maxY]`.
     */
    fun clamped(maxX: Float, maxY: Float): DocumentQuad {
        val safeMaxX = if (maxX.isFinite() && maxX >= 0f) maxX else 0f
        val safeMaxY = if (maxY.isFinite() && maxY >= 0f) maxY else 0f
        return DocumentQuad(
            topLeft = Point2D(
                (if (topLeft.x.isFinite()) topLeft.x else 0f).coerceIn(0f, safeMaxX),
                (if (topLeft.y.isFinite()) topLeft.y else 0f).coerceIn(0f, safeMaxY),
            ),
            topRight = Point2D(
                (if (topRight.x.isFinite()) topRight.x else 0f).coerceIn(0f, safeMaxX),
                (if (topRight.y.isFinite()) topRight.y else 0f).coerceIn(0f, safeMaxY),
            ),
            bottomRight = Point2D(
                (if (bottomRight.x.isFinite()) bottomRight.x else 0f).coerceIn(0f, safeMaxX),
                (if (bottomRight.y.isFinite()) bottomRight.y else 0f).coerceIn(0f, safeMaxY),
            ),
            bottomLeft = Point2D(
                (if (bottomLeft.x.isFinite()) bottomLeft.x else 0f).coerceIn(0f, safeMaxX),
                (if (bottomLeft.y.isFinite()) bottomLeft.y else 0f).coerceIn(0f, safeMaxY),
            ),
        )
    }

    /**
     * Returns normalized coordinates in `[0f, 1f]` relative to an image of size `[width] × [height]`.
     */
    fun normalized(width: Float, height: Float): DocumentQuad {
        val invW = if (width > 0f && width.isFinite()) 1f / width else 1f
        val invH = if (height > 0f && height.isFinite()) 1f / height else 1f
        return scaled(invW, invH)
    }

    /**
     * Validates that the quad is strictly convex (all non-zero cross products share the same sign)
     * and has positive area.
     */
    fun isConvex(): Boolean {
        if (!isFinite()) return false
        val pts = asList()
        var sign = 0
        for (i in pts.indices) {
            val a = pts[i]
            val b = pts[(i + 1) % pts.size]
            val c = pts[(i + 2) % pts.size]
            val cross = (b.x - a.x).toDouble() * (c.y - b.y).toDouble() -
                (b.y - a.y).toDouble() * (c.x - b.x).toDouble()
            if (!cross.isFinite() || abs(cross) < 1e-6) return false
            val currentSign = if (cross > 0) 1 else -1
            if (sign == 0) {
                sign = currentSign
            } else if (sign != currentSign) {
                return false
            }
        }
        return area() > 1e-4f
    }

    /**
     * Returns the axis-aligned bounding box of the quad as `(minX, minY, maxX, maxY)`.
     */
    fun bounds(): FloatArray {
        val pts = asList()
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (p in pts) {
            minX = min(minX, p.x)
            minY = min(minY, p.y)
            maxX = max(maxX, p.x)
            maxY = max(maxY, p.y)
        }
        return floatArrayOf(minX, minY, maxX, maxY)
    }

    companion object {
        fun fromList(points: List<Point2D>): DocumentQuad {
            require(points.size == 4) { "DocumentQuad requires exactly 4 points, got ${points.size}" }
            return DocumentQuad(points[0], points[1], points[2], points[3])
        }

        /**
         * Returns a safe full-frame inset quad for when no document edge is confidently detected.
         */
        fun fullFrameInset(width: Float, height: Float, insetFraction: Float = 0.04f): DocumentQuad {
            val f = insetFraction.coerceIn(0f, 0.25f)
            val dx = width * f
            val dy = height * f
            return DocumentQuad(
                topLeft = Point2D(dx, dy),
                topRight = Point2D(width - dx, dy),
                bottomRight = Point2D(width - dx, height - dy),
                bottomLeft = Point2D(dx, height - dy),
            )
        }
    }
}

/**
 * Axis-aligned rectangle in millimeters.
 */
data class RectMm(
    val left: Double,
    val top: Double,
    val width: Double,
    val height: Double,
) {
    val right: Double get() = left + width
    val bottom: Double get() = top + height
}

/**
 * Axis-aligned rectangle in integer pixels.
 */
data class RectPx(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
) {
    val right: Int get() = left + width
    val bottom: Int get() = top + height
}

/**
 * Straight cut-guide line on a printed sheet layout, expressed in both millimeters and pixels.
 */
data class CutGuideLine(
    val startXMm: Double,
    val startYMm: Double,
    val endXMm: Double,
    val endYMm: Double,
    val startXPx: Int,
    val startYPx: Int,
    val endXPx: Int,
    val endYPx: Int,
    val isHorizontal: Boolean,
)
