package org.paperkit.feature.phototools

import android.graphics.Bitmap
import android.net.Uri
import org.paperkit.core.imaging.ImageFormat
import java.io.File

enum class PhotoToolsTab(val label: String) {
    TRANSFORM("Crop & Transform"),
    COMPRESS("Compress & Resize"),
}

enum class AspectPreset(val label: String, val ratio: Float?) {
    FREE("Free", null),
    SQUARE("1:1", 1f),
    RATIO_4_3("4:3", 4f / 3f),
    RATIO_3_2("3:2", 3f / 2f),
    RATIO_16_9("16:9", 16f / 9f),
    A4("A4", 210f / 297f),
}

enum class OutputFormatOption(val label: String, val imageFormat: ImageFormat) {
    JPEG("JPEG", ImageFormat.JPEG),
    WEBP("WebP", ImageFormat.WEBP_LOSSY),
    PNG("PNG", ImageFormat.PNG),
}

enum class CompressMode(val label: String) {
    QUALITY("Quality Slider"),
    TARGET_SIZE("Target File Size"),
}

enum class ResizeMode(val label: String) {
    ORIGINAL("Original"),
    PERCENTAGE("Percentage"),
    EXACT("Exact W×H px"),
}

enum class SizeUnit(val label: String, val multiplierBytes: Long) {
    KB("KB", 1024L),
    MB("MB", 1024L * 1024L),
}

enum class QuickPreset(
    val label: String,
    val targetKb: Int? = null,
    val aspectPreset: AspectPreset? = null,
    val exactWidth: Int? = null,
    val exactHeight: Int? = null,
    val format: OutputFormatOption? = null,
) {
    UNDER_20_KB("Under 20 KB", targetKb = 20, format = OutputFormatOption.JPEG),
    UNDER_50_KB("Under 50 KB", targetKb = 50, format = OutputFormatOption.JPEG),
    UNDER_100_KB("Under 100 KB", targetKb = 100, format = OutputFormatOption.JPEG),
    UNDER_200_KB("Under 200 KB", targetKb = 200, format = OutputFormatOption.JPEG),
    SQUARE_1_1("1:1 Square", aspectPreset = AspectPreset.SQUARE),
    SIGNATURE_140_60("Signature 140×60", targetKb = 20, exactWidth = 140, exactHeight = 60, format = OutputFormatOption.JPEG),
}

data class NormalizedCropRect(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
) {
    val width: Float get() = (right - left).coerceAtLeast(0.01f)
    val height: Float get() = (bottom - top).coerceAtLeast(0.01f)
    val isFullFrame: Boolean get() = left <= 0.001f && top <= 0.001f && right >= 0.999f && bottom >= 0.999f

    fun clamped(minSize: Float = 0.08f): NormalizedCropRect {
        val l = left.coerceIn(0f, 1f - minSize)
        val t = top.coerceIn(0f, 1f - minSize)
        val r = right.coerceIn(l + minSize, 1f)
        val b = bottom.coerceIn(t + minSize, 1f)
        return NormalizedCropRect(l, t, r, b)
    }

    companion object {
        val FULL = NormalizedCropRect(0f, 0f, 1f, 1f)
    }
}

data class PhotoItem(
    val id: String,
    val uri: Uri,
    val displayName: String,
    val originalSizeBytes: Long,
    val widthPx: Int,
    val heightPx: Int,
)

data class PhotoTransformState(
    val aspectPreset: AspectPreset = AspectPreset.FREE,
    val cropRect: NormalizedCropRect = NormalizedCropRect.FULL,
    val rotationDegrees: Float = 0f,
    val straightenDegrees: Float = 0f,
    val flipHorizontal: Boolean = false,
    val flipVertical: Boolean = false,
) {
    val hasChanges: Boolean
        get() = !cropRect.isFullFrame ||
            (rotationDegrees % 360f) != 0f ||
            kotlin.math.abs(straightenDegrees) > 0.05f ||
            flipHorizontal ||
            flipVertical
}

data class PhotoTargetSizeValidation(
    val bytes: Long?,
    val errorMessage: String? = null,
    val warningMessage: String? = null,
)

fun validatePhotoTargetSize(rawInput: String, unit: SizeUnit): PhotoTargetSizeValidation {
    val trimmed = rawInput.trim()
    if (trimmed.isEmpty()) {
        return PhotoTargetSizeValidation(bytes = null, errorMessage = "Enter a target size greater than 0.")
    }
    if (trimmed.contains('-')) {
        return PhotoTargetSizeValidation(bytes = null, errorMessage = "Target size cannot be negative.")
    }
    if (trimmed.contains(',')) {
        return PhotoTargetSizeValidation(bytes = null, errorMessage = "Use a period (.) for decimals, not commas.")
    }
    if (trimmed.count { it == '.' } > 1) {
        return PhotoTargetSizeValidation(bytes = null, errorMessage = "Enter a valid number with a single decimal point.")
    }
    if (!trimmed.all { it.isDigit() || it == '.' } || trimmed == ".") {
        return PhotoTargetSizeValidation(bytes = null, errorMessage = "Enter digits only (e.g., 100 or 1.5).")
    }
    val parsed = trimmed.toDoubleOrNull()
    if (parsed == null || !parsed.isFinite() || parsed <= 0.0) {
        return PhotoTargetSizeValidation(bytes = null, errorMessage = "Enter a target size greater than 0.")
    }
    val rawBytesDouble = parsed * unit.multiplierBytes.toDouble()
    if (!rawBytesDouble.isFinite() || rawBytesDouble > (Long.MAX_VALUE / 2).toDouble()) {
        return PhotoTargetSizeValidation(bytes = null, errorMessage = "Target size is too large.")
    }
    val rawBytes = rawBytesDouble.toLong()
    return if (rawBytes < 1024L) {
        PhotoTargetSizeValidation(
            bytes = 1024L,
            warningMessage = "Minimum target is 1 KB (adjusted from ${rawBytes.coerceAtLeast(1L)} B).",
        )
    } else {
        PhotoTargetSizeValidation(bytes = rawBytes)
    }
}

data class PhotoCompressState(
    val format: OutputFormatOption = OutputFormatOption.JPEG,
    val mode: CompressMode = CompressMode.QUALITY,
    val quality: Int = 82,
    val targetSizeInput: String = "100",
    val targetSizeUnit: SizeUnit = SizeUnit.KB,
    val allowDownscaleForTarget: Boolean = true,
    val resizeMode: ResizeMode = ResizeMode.ORIGINAL,
    val resizePercentage: Float = 100f,
    val exactWidthInput: String = "",
    val exactHeightInput: String = "",
    val lockAspectRatio: Boolean = true,
    val stripExif: Boolean = true,
) {
    fun targetSizeValidation(): PhotoTargetSizeValidation =
        validatePhotoTargetSize(targetSizeInput, targetSizeUnit)

    fun targetBytesOrNull(): Long? =
        targetSizeValidation().bytes
}

data class ProcessedItemResult(
    val itemId: String,
    val displayName: String,
    val originalSizeBytes: Long,
    val outputSizeBytes: Long,
    val outputWidth: Int,
    val outputHeight: Int,
    val format: ImageFormat,
    val qualityUsed: Int,
    val targetMet: Boolean,
    val outputFile: File,
    val shareUri: Uri,
    val savedToMediaStore: Boolean = false,
)

data class PhotoToolsUiState(
    val items: List<PhotoItem> = emptyList(),
    val selectedItemIndex: Int = 0,
    val activeTab: PhotoToolsTab = PhotoToolsTab.COMPRESS,
    val activePreset: QuickPreset? = null,
    val transform: PhotoTransformState = PhotoTransformState(),
    val compress: PhotoCompressState = PhotoCompressState(),
    val isLoadingImage: Boolean = false,
    val previewFailed: Boolean = false,
    val isPreviewUpdating: Boolean = false,
    val previewBaseBitmap: Bitmap? = null,
    val previewBeforeBitmap: Bitmap? = null,
    val previewAfterBitmap: Bitmap? = null,
    val estimatedOutputBytes: Long? = null,
    val estimatedOutputWidth: Int = 0,
    val estimatedOutputHeight: Int = 0,
    val estimatedQualityUsed: Int? = null,
    val estimatedTargetMet: Boolean = true,
    val isBatchProcessing: Boolean = false,
    val batchProgress: Float = 0f,
    val batchStatusText: String = "",
    val results: List<ProcessedItemResult> = emptyList(),
    val failedBatchNames: List<String> = emptyList(),
    val showResultsSheet: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
) {
    val selectedItem: PhotoItem? get() = items.getOrNull(selectedItemIndex)
}
