package org.paperkit.core.imaging

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-JVM binary search and progressive downscale helper for hitting a target
 * encoded file size in bytes. Separated from `android.graphics.Bitmap` so unit
 * tests can verify convergence without Robolectric.
 */
object BinaryQualitySearch {

    data class QualityAttempt(
        val quality: Int,
        val sizeBytes: Long,
        val scale: Float = 1f,
    )

    data class SearchResult(
        val quality: Int,
        val sizeBytes: Long,
        val scale: Float,
        val targetMet: Boolean,
        val attempts: Int,
    )

    /**
     * Finds the highest integer quality in `[minQuality..maxQuality]` such that
     * `measureBytes(quality) <= targetBytes`.
     *
     * If even [minQuality] exceeds [targetBytes], returns `targetMet = false` with
     * `quality = minQuality` and its measured size.
     *
     * Assumes `measureBytes` is generally monotonically non-decreasing with quality,
     * though minor codec non-monotonicity is handled safely by keeping the best valid candidate.
     */
    fun searchQuality(
        targetBytes: Long,
        minQuality: Int = 10,
        maxQuality: Int = 98,
        scale: Float = 1f,
        measureBytes: (quality: Int) -> Long,
    ): SearchResult {
        require(targetBytes > 0L) { "targetBytes must be > 0, got $targetBytes" }
        require(minQuality in 1..100) { "minQuality must be in 1..100" }
        require(maxQuality in minQuality..100) { "maxQuality must be >= minQuality and <= 100" }
        require(scale.isFinite() && scale > 0f) { "scale must be finite and > 0, got $scale" }

        var attempts = 0

        // Fast path: check upper bound first.
        val maxSize = measureBytes(maxQuality)
        attempts++
        if (maxSize <= targetBytes) {
            return SearchResult(
                quality = maxQuality,
                sizeBytes = maxSize,
                scale = scale,
                targetMet = true,
                attempts = attempts,
            )
        }

        if (minQuality == maxQuality) {
            return SearchResult(
                quality = minQuality,
                sizeBytes = maxSize,
                scale = scale,
                targetMet = false,
                attempts = attempts,
            )
        }

        // Fast path: check lower bound so we fail fast when downscaling is needed.
        val minSize = measureBytes(minQuality)
        attempts++
        if (minSize > targetBytes) {
            return SearchResult(
                quality = minQuality,
                sizeBytes = minSize,
                scale = scale,
                targetMet = false,
                attempts = attempts,
            )
        }

        var low = minQuality + 1
        var high = maxQuality - 1
        var bestQuality = minQuality
        var bestSize = minSize

        while (low <= high) {
            val mid = (low + high) ushr 1
            val midSize = measureBytes(mid)
            attempts++
            if (midSize <= targetBytes) {
                bestQuality = mid
                bestSize = midSize
                low = mid + 1
            } else {
                high = mid - 1
            }
        }

        return SearchResult(
            quality = bestQuality,
            sizeBytes = bestSize,
            scale = scale,
            targetMet = true,
            attempts = attempts,
        )
    }

    /**
     * Combines binary quality search with progressive spatial downscaling by [scaleStep]
     * (default `0.9f`) until [targetBytes] is satisfied, [minDimensionPx] is reached,
     * or [maxScaleSteps] is exhausted.
     */
    fun searchQualityWithDownscale(
        initialWidth: Int,
        initialHeight: Int,
        targetBytes: Long,
        minQuality: Int = 10,
        maxQuality: Int = 98,
        allowDownscale: Boolean = true,
        scaleStep: Float = 0.9f,
        minDimensionPx: Int = 128,
        maxScaleSteps: Int = 16,
        measureBytes: (width: Int, height: Int, quality: Int) -> Long,
    ): SearchResult {
        require(initialWidth > 0 && initialHeight > 0) { "Dimensions must be positive" }
        require(targetBytes > 0L) { "targetBytes must be > 0, got $targetBytes" }
        require(scaleStep.isFinite() && scaleStep in 0.1f..0.99f) { "scaleStep must be in [0.1, 0.99]" }
        require(minDimensionPx >= 1) { "minDimensionPx must be >= 1, got $minDimensionPx" }
        require(maxScaleSteps >= 0) { "maxScaleSteps must be >= 0, got $maxScaleSteps" }

        var totalAttempts = 0
        var scale = 1.0f
        var best = SearchResult(
            quality = minQuality,
            sizeBytes = Long.MAX_VALUE,
            scale = 1.0f,
            targetMet = false,
            attempts = 0,
        )

        val steps = if (allowDownscale) maxScaleSteps else 0
        for (step in 0..steps) {
            val w = max(1, ceil(initialWidth * scale).toInt())
            val h = max(1, ceil(initialHeight * scale).toInt())

            val result = searchQuality(
                targetBytes = targetBytes,
                minQuality = minQuality,
                maxQuality = maxQuality,
                scale = scale,
            ) { quality ->
                measureBytes(w, h, quality)
            }
            totalAttempts += result.attempts

            if (result.targetMet) {
                return result.copy(attempts = totalAttempts)
            }

            if (result.sizeBytes < best.sizeBytes) {
                best = result.copy(attempts = totalAttempts)
            }

            if (!allowDownscale) break
            if (min(w, h) <= minDimensionPx) break
            scale *= scaleStep
        }

        return best.copy(attempts = totalAttempts)
    }
}
