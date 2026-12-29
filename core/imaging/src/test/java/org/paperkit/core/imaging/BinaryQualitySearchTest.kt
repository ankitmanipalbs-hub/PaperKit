package org.paperkit.core.imaging

import kotlin.math.roundToLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BinaryQualitySearchTest {

    @Test
    fun findsHighestQualityWithinTargetBytes() {
        // Synthetic monotonic encoder: ~2000 bytes * quality
        val measure: (Int) -> Long = { q -> 2_000L * q }
        val result = BinaryQualitySearch.searchQuality(
            targetBytes = 105_000L,
            minQuality = 10,
            maxQuality = 98,
            measureBytes = measure,
        )

        assertTrue(result.targetMet)
        assertEquals(52, result.quality)
        assertEquals(104_000L, result.sizeBytes)
        // Binary search on 10..98 should converge quickly (<= 9 probes).
        assertTrue("Too many attempts: ${result.attempts}", result.attempts <= 9)
    }

    @Test
    fun returnsMaxQualityWhenAlreadyUnderTarget() {
        val result = BinaryQualitySearch.searchQuality(
            targetBytes = 500_000L,
            minQuality = 10,
            maxQuality = 98,
            measureBytes = { q -> 1_000L * q },
        )

        assertTrue(result.targetMet)
        assertEquals(98, result.quality)
        assertEquals(1, result.attempts)
    }

    @Test
    fun reportsFailureWhenEvenMinQualityExceedsTargetWithoutDownscale() {
        val result = BinaryQualitySearch.searchQualityWithDownscale(
            initialWidth = 2000,
            initialHeight = 1500,
            targetBytes = 15_000L,
            minQuality = 10,
            maxQuality = 98,
            allowDownscale = false,
            measureBytes = { w, h, q ->
                ((w.toLong() * h.toLong()) * (q / 100.0)).roundToLong()
            },
        )

        assertFalse(result.targetMet)
        assertEquals(10, result.quality)
        assertEquals(1.0f, result.scale, 0.001f)
    }

    @Test
    fun progressiveDownscaleMeetsStrictTargetBytes() {
        val result = BinaryQualitySearch.searchQualityWithDownscale(
            initialWidth = 2000,
            initialHeight = 1500,
            targetBytes = 100_000L,
            minQuality = 10,
            maxQuality = 98,
            allowDownscale = true,
            scaleStep = 0.9f,
            measureBytes = { w, h, q ->
                // Synthetic size proportional to area * (0.1 + quality/100)
                ((w.toDouble() * h.toDouble()) * 0.25 * (0.1 + q / 100.0)).roundToLong()
            },
        )

        assertTrue("Expected targetMet=true, got $result", result.targetMet)
        assertTrue("Size ${result.sizeBytes} exceeded target 100000", result.sizeBytes <= 100_000L)
        assertTrue("Expected downscaling (< 1.0), got ${result.scale}", result.scale < 1.0f)
    }

    @Test
    fun minQualityEqualsMaxQualityProbesOnlyOnceWhenOverTarget() {
        var probes = 0
        val result = BinaryQualitySearch.searchQuality(
            targetBytes = 100L,
            minQuality = 80,
            maxQuality = 80,
            measureBytes = {
                probes++
                500L
            },
        )
        assertFalse(result.targetMet)
        assertEquals(80, result.quality)
        assertEquals(1, probes)
        assertEquals(1, result.attempts)
    }

    @Test(expected = IllegalArgumentException::class)
    fun negativeMaxScaleStepsThrows() {
        BinaryQualitySearch.searchQualityWithDownscale(
            initialWidth = 1000,
            initialHeight = 1000,
            targetBytes = 10_000L,
            maxScaleSteps = -1,
            measureBytes = { _, _, _ -> 20_000L },
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun nonPositiveTargetBytesThrowsInDownscaleSearch() {
        BinaryQualitySearch.searchQualityWithDownscale(
            initialWidth = 1000,
            initialHeight = 1000,
            targetBytes = 0L,
            measureBytes = { _, _, _ -> 100L },
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun nonFiniteScaleThrows() {
        BinaryQualitySearch.searchQuality(
            targetBytes = 1000L,
            scale = Float.NaN,
            measureBytes = { 500L },
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun nonFiniteScaleStepThrows() {
        BinaryQualitySearch.searchQualityWithDownscale(
            initialWidth = 500,
            initialHeight = 500,
            targetBytes = 1000L,
            scaleStep = Float.NaN,
            measureBytes = { _, _, _ -> 500L },
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun zeroMinDimensionPxThrows() {
        BinaryQualitySearch.searchQualityWithDownscale(
            initialWidth = 500,
            initialHeight = 500,
            targetBytes = 1000L,
            minDimensionPx = 0,
            measureBytes = { _, _, _ -> 500L },
        )
    }
}
