package org.paperkit.core.pdf

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Preset compression profiles for [PdfCompressor].
 */
enum class CompressionPreset(
    val displayName: String,
    val description: String,
    val targetDpi: Int,
    val jpegQuality: Int,
    val grayscale: Boolean,
    val stripMetadata: Boolean,
    val allowRasterFlatten: Boolean,
) {
    LOW(
        displayName = "Low (High Quality)",
        description = "Minimal loss, sharp images (~200 DPI, Q82). Keeps text vector & selectable.",
        targetDpi = 200,
        jpegQuality = 82,
        grayscale = false,
        stripMetadata = false,
        allowRasterFlatten = false,
    ),
    RECOMMENDED(
        displayName = "Recommended",
        description = "Balanced size and clarity (~150 DPI, Q68). Keeps text vector & selectable.",
        targetDpi = 150,
        jpegQuality = 68,
        grayscale = false,
        stripMetadata = true,
        allowRasterFlatten = false,
    ),
    EXTREME(
        displayName = "Extreme (Smallest)",
        description = "Aggressive image compression (~100 DPI, Q45). Keeps text vector & selectable.",
        targetDpi = 100,
        jpegQuality = 45,
        grayscale = false,
        stripMetadata = true,
        allowRasterFlatten = false,
    ),
}

/**
 * Immutable configuration passed to [PdfCompressor].
 */
data class PdfCompressionConfig(
    val targetDpi: Int = CompressionPreset.RECOMMENDED.targetDpi,
    val jpegQuality: Int = CompressionPreset.RECOMMENDED.jpegQuality,
    val grayscale: Boolean = false,
    val stripMetadata: Boolean = true,
    val allowRasterFlatten: Boolean = false,
    val minImageDimensionPx: Int = 64,
    val targetSizeBytes: Long? = null,
    val maxSearchIterations: Int = 6,
) {
    init {
        require(targetDpi in 36..600) { "targetDpi must be in 36..600, got $targetDpi" }
        require(jpegQuality in 10..98) { "jpegQuality must be in 10..98, got $jpegQuality" }
        require(minImageDimensionPx >= 0) { "minImageDimensionPx must be >= 0" }
        require(targetSizeBytes == null || targetSizeBytes > 0L) {
            "targetSizeBytes must be > 0 when specified"
        }
        require(maxSearchIterations in 1..12) { "maxSearchIterations must be in 1..12" }
    }

    companion object {
        fun fromPreset(preset: CompressionPreset): PdfCompressionConfig = PdfCompressionConfig(
            targetDpi = preset.targetDpi,
            jpegQuality = preset.jpegQuality,
            grayscale = preset.grayscale,
            stripMetadata = preset.stripMetadata,
            allowRasterFlatten = preset.allowRasterFlatten,
        )
    }
}

/**
 * Summary report returned after compressing a PDF.
 */
data class PdfCompressionResult(
    val outputPath: String,
    val originalSizeBytes: Long,
    val compressedSizeBytes: Long,
    val imagesProcessed: Int,
    val imagesSkipped: Int,
    val duplicatesReused: Int,
    val usedRasterFlatten: Boolean,
    val reachedTargetSize: Boolean,
    val finalDpi: Int,
    val finalQuality: Int,
    val metadataStripped: Boolean,
    val elapsedMs: Long,
    val wasShrunk: Boolean = compressedSizeBytes < originalSizeBytes,
    val usedGrayscaleFallback: Boolean = false,
    val warningMessage: String? = null,
) {
    val savedBytes: Long get() = (originalSizeBytes - compressedSizeBytes).coerceAtLeast(0L)
    val reductionPercent: Float
        get() = if (originalSizeBytes <= 0L) 0f else (savedBytes * 100f / originalSizeBytes)
}

/**
 * Pure-JVM helpers for image downsampling math and iterative target-size search.
 */
object PdfCompressionPlanner {

    data class SearchStep(
        val dpi: Int,
        val jpegQuality: Int,
        val grayscale: Boolean,
    )

    /**
     * Generates a progressive sequence of compression steps from high quality down to
     * compact settings for target-size convergence, honoring a lower requested DPI.
     */
    fun buildTargetSizeLadder(
        initialConfig: PdfCompressionConfig,
    ): List<SearchStep> {
        val requestedDpi = initialConfig.targetDpi
        val startDpi = if (requestedDpi < 180) requestedDpi else max(requestedDpi, 180)
        val firstQuality = if (requestedDpi < 180) {
            initialConfig.jpegQuality.coerceAtMost(80)
        } else {
            80
        }
        val base = listOf(
            SearchStep(dpi = startDpi, jpegQuality = firstQuality, grayscale = initialConfig.grayscale),
            SearchStep(dpi = 150, jpegQuality = 68, grayscale = initialConfig.grayscale),
            SearchStep(dpi = 120, jpegQuality = 56, grayscale = initialConfig.grayscale),
            SearchStep(dpi = 96, jpegQuality = 44, grayscale = initialConfig.grayscale),
            SearchStep(dpi = 80, jpegQuality = 34, grayscale = initialConfig.grayscale),
            SearchStep(dpi = 72, jpegQuality = 24, grayscale = initialConfig.grayscale),
            SearchStep(dpi = 60, jpegQuality = 18, grayscale = true),
        ).filter { it.dpi <= startDpi }
        return base.distinct().take(initialConfig.maxSearchIterations.coerceAtLeast(1))
    }

    /**
     * Calculates downsampled pixel dimensions for an embedded image given its
     * rendered size on the PDF page (in PDF points, 1 pt = 1/72 in) and [targetDpi].
     *
     * Never upscales an image beyond its original dimensions.
     */
    fun computeTargetDimensions(
        imageWidthPx: Int,
        imageHeightPx: Int,
        renderedWidthPt: Float,
        renderedHeightPt: Float,
        targetDpi: Int,
    ): Pair<Int, Int> {
        if (imageWidthPx <= 0 || imageHeightPx <= 0) return imageWidthPx to imageHeightPx
        if (renderedWidthPt <= 0f || renderedHeightPt <= 0f) return imageWidthPx to imageHeightPx

        val desiredW = ((renderedWidthPt / 72f) * targetDpi).roundToInt().coerceAtLeast(1)
        val desiredH = ((renderedHeightPt / 72f) * targetDpi).roundToInt().coerceAtLeast(1)

        if (desiredW >= imageWidthPx && desiredH >= imageHeightPx) {
            return imageWidthPx to imageHeightPx
        }
        val scale = minOf(desiredW.toFloat() / imageWidthPx, desiredH.toFloat() / imageHeightPx)
            .coerceIn(0.05f, 1f)
        val outW = (imageWidthPx * scale).roundToInt().coerceAtLeast(1)
        val outH = (imageHeightPx * scale).roundToInt().coerceAtLeast(1)
        return outW to outH
    }

    /**
     * Performs binary search on JPEG quality for a fixed DPI step given an evaluator
     * that returns produced byte size for a quality value.
     */
    fun binarySearchQuality(
        targetBytes: Long,
        minQuality: Int = 12,
        maxQuality: Int = 92,
        evaluateSizeBytes: (quality: Int) -> Long,
    ): Pair<Int, Long> {
        var lo = minQuality
        var hi = maxQuality
        var bestQuality = lo
        var bestSize = evaluateSizeBytes(lo)
        if (bestSize > targetBytes) {
            return lo to bestSize
        }
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val size = evaluateSizeBytes(mid)
            if (size <= targetBytes) {
                bestQuality = mid
                bestSize = size
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return bestQuality to bestSize
    }
}
