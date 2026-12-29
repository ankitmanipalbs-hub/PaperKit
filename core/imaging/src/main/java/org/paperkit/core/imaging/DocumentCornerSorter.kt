package org.paperkit.core.imaging

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Deterministic `[TL, TR, BR, BL]` corner ordering, validation, and temporal smoothing
 * for live camera document scanning. Pure Kotlin / JVM-testable.
 */
object DocumentCornerSorter {

    /**
     * Orders 4 arbitrary corner points deterministically into `[TL, TR, BR, BL]`
     * in image coordinates (`+x` right, `+y` down).
     *
     * Strategy:
     * 1. Sort points by polar angle around their centroid (clockwise in screen coordinates).
     * 2. Rotate the cyclic order so the top-left corner (smallest `x + y`, tie-broken by
     *    smallest `y`, then smallest `x`) is at index 0.
     *
     * This handles arbitrary rotation (including exact 45-degree diamonds where naive
     * `sum`/`diff` heuristics can collide two corners) while remaining exact for rectangles
     * and trapezoids.
     */
    fun orderCorners(points: List<Point2D>): DocumentQuad {
        require(points.size == 4) { "Expected exactly 4 corners, got ${points.size}" }
        require(points.all { it.isFinite() }) { "Corner coordinates must be finite" }

        // Fast path for sum/diff uniqueness when corners form a well-separated box.
        val tlSum = points.minBy { it.x.toDouble() + it.y.toDouble() }
        val brSum = points.maxBy { it.x.toDouble() + it.y.toDouble() }
        val trDiff = points.minBy { it.y.toDouble() - it.x.toDouble() }
        val blDiff = points.maxBy { it.y.toDouble() - it.x.toDouble() }
        val distinct = setOf(tlSum, trDiff, brSum, blDiff)
        if (distinct.size == 4) {
            val candidate = DocumentQuad(tlSum, trDiff, brSum, blDiff)
            if (candidate.isConvex()) {
                return ensureClockwise(candidate)
            }
        }

        // General path: sort clockwise around centroid, then rotate TL to index 0.
        val cx = points.sumOf { it.x.toDouble() } / 4.0
        val cy = points.sumOf { it.y.toDouble() } / 4.0
        val sortedCw = points.sortedBy { p ->
            atan2(p.y.toDouble() - cy, p.x.toDouble() - cx)
        }

        val tlIndex = sortedCw.indices.minWith(
            compareBy<Int>(
                { sortedCw[it].x.toDouble() + sortedCw[it].y.toDouble() },
                { sortedCw[it].y.toDouble() },
                { sortedCw[it].x.toDouble() },
            ),
        )

        val rotated = List(4) { i -> sortedCw[(tlIndex + i) % 4] }
        return ensureClockwise(DocumentQuad.fromList(rotated))
    }

    /**
     * Ensures `[TL, TR, BR, BL]` winds clockwise in screen coordinates (`+x` right, `+y` down)
     * using the full signed shoelace area. If wound counter-clockwise, swaps `topRight` and `bottomLeft`.
     */
    private fun ensureClockwise(quad: DocumentQuad): DocumentQuad {
        val pts = quad.asList()
        var signedTwiceArea = 0.0
        for (i in pts.indices) {
            val a = pts[i]
            val b = pts[(i + 1) % pts.size]
            signedTwiceArea += (a.x.toDouble() * b.y.toDouble()) - (b.x.toDouble() * a.y.toDouble())
        }
        return if (signedTwiceArea >= 0.0) {
            quad
        } else {
            DocumentQuad(
                topLeft = quad.topLeft,
                topRight = quad.bottomLeft,
                bottomRight = quad.bottomRight,
                bottomLeft = quad.topRight,
            )
        }
    }

    /**
     * Checks whether [quad] is a plausible document boundary inside a `[frameWidth] × [frameHeight]`
     * image: strictly convex, occupies at least [minAreaRatio] of the frame, and has a reasonable
     * aspect ratio (neither a razor-thin sliver nor degenerate).
     */
    fun isValidDocumentQuad(
        quad: DocumentQuad,
        frameWidth: Float,
        frameHeight: Float,
        minAreaRatio: Float = 0.15f,
        maxAreaRatio: Float = 0.99f,
        maxAspectRatio: Float = 6.0f,
    ): Boolean {
        if (!frameWidth.isFinite() || !frameHeight.isFinite() || frameWidth <= 0f || frameHeight <= 0f) {
            return false
        }
        if (!quad.isFinite()) return false
        val frameArea = frameWidth.toDouble() * frameHeight.toDouble()
        if (!frameArea.isFinite() || frameArea <= 0.0) return false
        if (!quad.isConvex()) return false

        val areaRatio = quad.area().toDouble() / frameArea
        if (!areaRatio.isFinite() || areaRatio < minAreaRatio || areaRatio > maxAreaRatio) return false

        val ratio = quad.aspectRatio()
        if (!ratio.isFinite() || ratio <= 1e-4f) return false
        val normalizedRatio = max(ratio, 1f / ratio)
        return normalizedRatio.isFinite() && normalizedRatio <= maxAspectRatio
    }

    /**
     * Computes target output dimensions `(widthPx, heightPx)` from the maximum lengths
     * of opposite edges, clamped so the longer side does not exceed [maxDimension].
     */
    fun computeWarpTargetSize(
        quad: DocumentQuad,
        maxDimension: Int = 4096,
        minDimension: Int = 32,
    ): Pair<Int, Int> {
        val safeMin = minDimension.coerceAtLeast(1)
        val effectiveMin = if (maxDimension > 0) min(safeMin, maxDimension) else safeMin
        if (!quad.isFinite()) return effectiveMin to effectiveMin

        var w = quad.maxWidth().toDouble()
        var h = quad.maxHeight().toDouble()
        if (!w.isFinite() || !h.isFinite() || w < 1.0 || h < 1.0) {
            return effectiveMin to effectiveMin
        }

        val longest = max(w, h)
        if (!longest.isFinite()) return effectiveMin to effectiveMin
        if (maxDimension > 0 && longest > maxDimension) {
            val scale = maxDimension.toDouble() / longest
            w *= scale
            h *= scale
        }
        if (!w.isFinite() || !h.isFinite()) return effectiveMin to effectiveMin
        val outW = w.roundToInt().coerceAtLeast(effectiveMin)
        val outH = h.roundToInt().coerceAtLeast(effectiveMin)
        return if (maxDimension > 0) {
            outW.coerceAtMost(maxDimension) to outH.coerceAtMost(maxDimension)
        } else {
            outW to outH
        }
    }

    /**
     * Returns the maximum corner displacement between two ordered quads.
     */
    fun maxCornerDelta(a: DocumentQuad, b: DocumentQuad): Float {
        return max(
            max(a.topLeft.distanceTo(b.topLeft), a.topRight.distanceTo(b.topRight)),
            max(a.bottomRight.distanceTo(b.bottomRight), a.bottomLeft.distanceTo(b.bottomLeft)),
        )
    }

    /**
     * Exponential Moving Average (EMA) smoother for live camera quad tracking.
     * Reduces jitter while snapping quickly when the camera moves significantly.
     */
    class QuadEmaSmoother(
        private val alpha: Float = 0.35f,
        private val snapDistanceFraction: Float = 0.25f,
        private val deadZoneFraction: Float = 0.004f,
    ) {
        private var current: DocumentQuad? = null

        init {
            require(alpha.isFinite() && alpha in 0.01f..1.0f) { "alpha must be in [0.01, 1.0]" }
            require(snapDistanceFraction.isFinite() && snapDistanceFraction >= 0f) {
                "snapDistanceFraction must be finite and >= 0"
            }
            require(deadZoneFraction.isFinite() && deadZoneFraction >= 0f) {
                "deadZoneFraction must be finite and >= 0"
            }
        }

        /**
         * Feeds a newly detected [candidate] quad (in frame coordinates of size
         * `[frameWidth] × [frameHeight]`) and returns the smoothed quad.
         */
        fun update(
            candidate: DocumentQuad,
            frameWidth: Float,
            frameHeight: Float,
        ): DocumentQuad {
            if (!candidate.isFinite()) {
                return current ?: DocumentQuad.fullFrameInset(
                    width = if (frameWidth.isFinite() && frameWidth > 0f) frameWidth else 1f,
                    height = if (frameHeight.isFinite() && frameHeight > 0f) frameHeight else 1f,
                )
            }

            val prev = current
            if (prev == null) {
                current = candidate
                return candidate
            }

            val safeW = if (frameWidth.isFinite() && frameWidth > 0f) frameWidth else 1f
            val safeH = if (frameHeight.isFinite() && frameHeight > 0f) frameHeight else 1f
            val diag = max(1f, Point2D(0f, 0f).distanceTo(Point2D(safeW, safeH)))
            val delta = maxCornerDelta(prev, candidate)
            if (!delta.isFinite()) {
                return prev
            }

            // Ignore tiny sub-pixel noise
            if (delta < diag * deadZoneFraction) {
                return prev
            }

            // Snap immediately on large scene shifts (e.g., new page presented)
            if (delta > diag * snapDistanceFraction) {
                current = candidate
                return candidate
            }

            val inv = 1f - alpha
            val smoothed = DocumentQuad(
                topLeft = lerp(prev.topLeft, candidate.topLeft, alpha, inv),
                topRight = lerp(prev.topRight, candidate.topRight, alpha, inv),
                bottomRight = lerp(prev.bottomRight, candidate.bottomRight, alpha, inv),
                bottomLeft = lerp(prev.bottomLeft, candidate.bottomLeft, alpha, inv),
            )
            current = if (smoothed.isConvex()) smoothed else candidate
            return current!!
        }

        /**
         * Resets smoothing state (e.g., when camera session pauses or loses tracking).
         */
        fun reset() {
            current = null
        }

        fun lastQuad(): DocumentQuad? = current

        private fun lerp(a: Point2D, b: Point2D, alpha: Float, invAlpha: Float): Point2D =
            Point2D(a.x * invAlpha + b.x * alpha, a.y * invAlpha + b.y * alpha)
    }

    /**
     * Checks whether two quads represent nearly the same region within [tolerancePx].
     */
    fun isApproximatelyEqual(a: DocumentQuad, b: DocumentQuad, tolerancePx: Float = 1e-2f): Boolean {
        return abs(a.topLeft.x - b.topLeft.x) <= tolerancePx &&
            abs(a.topLeft.y - b.topLeft.y) <= tolerancePx &&
            abs(a.topRight.x - b.topRight.x) <= tolerancePx &&
            abs(a.topRight.y - b.topRight.y) <= tolerancePx &&
            abs(a.bottomRight.x - b.bottomRight.x) <= tolerancePx &&
            abs(a.bottomRight.y - b.bottomRight.y) <= tolerancePx &&
            abs(a.bottomLeft.x - b.bottomLeft.x) <= tolerancePx &&
            abs(a.bottomLeft.y - b.bottomLeft.y) <= tolerancePx
    }
}
