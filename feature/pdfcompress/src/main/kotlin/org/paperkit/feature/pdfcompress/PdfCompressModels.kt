package org.paperkit.feature.pdfcompress

import android.net.Uri
import org.paperkit.core.pdf.CompressionPreset
import org.paperkit.core.pdf.PdfCompressionResult
import java.util.UUID

enum class CompressModeTab(val label: String) {
    PRESETS("Presets"),
    TARGET_SIZE("Target Size"),
    CUSTOM("Custom"),
}

enum class TargetSizeUnit(val label: String, val multiplierBytes: Long) {
    KB("KB", 1024L),
    MB("MB", 1024L * 1024L),
}

data class QuickTargetChip(
    val label: String,
    val bytes: Long,
    val displayAmount: String,
    val unit: TargetSizeUnit,
)

val DefaultQuickTargetChips: List<QuickTargetChip> = listOf(
    QuickTargetChip("100 KB", 100L * 1024L, "100", TargetSizeUnit.KB),
    QuickTargetChip("200 KB", 200L * 1024L, "200", TargetSizeUnit.KB),
    QuickTargetChip("500 KB", 500L * 1024L, "500", TargetSizeUnit.KB),
    QuickTargetChip("1 MB", 1024L * 1024L, "1", TargetSizeUnit.MB),
    QuickTargetChip("2 MB", 2L * 1024L * 1024L, "2", TargetSizeUnit.MB),
)

enum class QueueItemStatus {
    PENDING,
    COMPRESSING,
    COMPLETED,
    FAILED,
}

data class PdfQueueItem(
    val id: String = UUID.randomUUID().toString(),
    val sourceUri: Uri,
    val localInputPath: String,
    val displayName: String,
    val originalSizeBytes: Long,
    val pageCount: Int,
    val status: QueueItemStatus = QueueItemStatus.PENDING,
    val progress: Float = 0f,
    val statusMessage: String? = null,
    val result: PdfCompressionResult? = null,
    val savedMediaStoreUri: Uri? = null,
    val savedToDownloads: Boolean = false,
    val errorMessage: String? = null,
    val isNotShrunkWarning: Boolean = false,
)

data class TargetSizeValidation(
    val bytes: Long?,
    val errorMessage: String? = null,
    val warningMessage: String? = null,
)

fun validateTargetSizeInput(rawInput: String, unit: TargetSizeUnit): TargetSizeValidation {
    val trimmed = rawInput.trim()
    if (trimmed.isEmpty()) {
        return TargetSizeValidation(bytes = null, errorMessage = "Enter a target size greater than 0.")
    }
    if (trimmed.contains('-')) {
        return TargetSizeValidation(bytes = null, errorMessage = "Target size cannot be negative.")
    }
    if (trimmed.contains(',')) {
        return TargetSizeValidation(bytes = null, errorMessage = "Use a period (.) for decimals, not commas.")
    }
    val dotCount = trimmed.count { it == '.' }
    if (dotCount > 1) {
        return TargetSizeValidation(bytes = null, errorMessage = "Enter a valid number with a single decimal point.")
    }
    if (!trimmed.all { it.isDigit() || it == '.' } || trimmed == ".") {
        return TargetSizeValidation(bytes = null, errorMessage = "Enter digits only (e.g., 500 or 1.5).")
    }
    val numeric = trimmed.toDoubleOrNull()
    if (numeric == null || !numeric.isFinite() || numeric <= 0.0) {
        return TargetSizeValidation(bytes = null, errorMessage = "Enter a target size greater than 0.")
    }
    val rawBytesDouble = numeric * unit.multiplierBytes.toDouble()
    if (!rawBytesDouble.isFinite() || rawBytesDouble > (Long.MAX_VALUE / 2).toDouble()) {
        return TargetSizeValidation(bytes = null, errorMessage = "Target size is too large.")
    }
    val rawBytes = rawBytesDouble.toLong()
    return if (rawBytes < 1024L) {
        TargetSizeValidation(
            bytes = 1024L,
            warningMessage = "Minimum target is 1 KB (adjusted from ${rawBytes.coerceAtLeast(1L)} B).",
        )
    } else {
        TargetSizeValidation(bytes = rawBytes)
    }
}

data class PdfCompressUiState(
    val queue: List<PdfQueueItem> = emptyList(),
    val modeTab: CompressModeTab = CompressModeTab.PRESETS,
    val selectedPreset: CompressionPreset = CompressionPreset.RECOMMENDED,
    val targetAmountInput: String = "500",
    val targetUnit: TargetSizeUnit = TargetSizeUnit.KB,
    val targetAllowRasterFlatten: Boolean = false,
    val customDpi: Int = 150,
    val customJpegQuality: Int = 68,
    val grayscale: Boolean = false,
    val stripMetadata: Boolean = true,
    val allowRasterFlatten: Boolean = false,
    val isImporting: Boolean = false,
    val isCompressing: Boolean = false,
    val isSavingAll: Boolean = false,
    val savingItemIds: Set<String> = emptySet(),
    val batchProgress: Float = 0f,
    val batchStatusText: String? = null,
    val previewItemId: String? = null,
    val previewPageIndex: Int = 0,
    val previewTotalPages: Int = 0,
    val isPreviewLoading: Boolean = false,
    val snackbarMessage: String? = null,
) {
    val targetValidation: TargetSizeValidation
        get() = validateTargetSizeInput(targetAmountInput, targetUnit)

    val targetSizeBytes: Long?
        get() = targetValidation.bytes

    val targetSizeError: String?
        get() = targetValidation.errorMessage

    val targetSizeWarning: String?
        get() = targetValidation.warningMessage

    val totalOriginalBytes: Long
        get() = queue.sumOf { it.originalSizeBytes }

    val totalCompletedOriginalBytes: Long
        get() = queue.filter { it.result != null }.sumOf { it.originalSizeBytes }

    val totalCompressedBytes: Long
        get() = queue.filter { it.result != null }.sumOf { it.result?.compressedSizeBytes ?: 0L }

    val completedCount: Int
        get() = queue.count { it.status == QueueItemStatus.COMPLETED }

    val unsavedCompletedCount: Int
        get() = queue.count { it.status == QueueItemStatus.COMPLETED && !it.savedToDownloads && it.result != null }

    val previewItem: PdfQueueItem?
        get() = queue.firstOrNull { it.id == previewItemId }
}
