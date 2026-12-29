package org.paperkit.feature.passport

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import org.paperkit.core.common.LengthUnit
import org.paperkit.core.common.UnitConverter
import org.paperkit.core.imaging.SegmentationEngine
import org.paperkit.core.imaging.SheetLayoutCalculator
import java.io.File

enum class PassportStep(val label: String, val stepNumber: Int) {
    SETUP("Setup", 1),
    CROP_BG("Crop & BG", 2),
    PRINT_SHEET("Print Sheet", 3),
}

enum class PassportExportFormat(
    val label: String,
    val extension: String,
    val mimeType: String,
) {
    PDF("Print PDF", "pdf", "application/pdf"),
    PNG("PNG", "png", "image/png"),
    JPEG("JPG", "jpg", "image/jpeg"),
}

data class PassportPhotoPreset(
    val id: String,
    val name: String,
    val regionLabel: String,
    val widthMm: Double,
    val heightMm: Double,
    val displayDimension: String,
    val isCustom: Boolean = false,
) {
    val aspectRatio: Float get() = (widthMm / heightMm).toFloat().coerceIn(0.25f, 4f)

    fun toPhotoSizeMm(): SheetLayoutCalculator.PhotoSizeMm =
        SheetLayoutCalculator.PhotoSizeMm(
            name = name,
            widthMm = widthMm.coerceAtLeast(5.0),
            heightMm = heightMm.coerceAtLeast(5.0),
        )

    companion object {
        val INDIA_PASSPORT = PassportPhotoPreset(
            id = "india_passport",
            name = "India Passport",
            regionLabel = "IN",
            widthMm = 35.0,
            heightMm = 45.0,
            displayDimension = "35×45 mm",
        )
        val INDIA_PAN = PassportPhotoPreset(
            id = "india_pan",
            name = "India PAN Card",
            regionLabel = "IN",
            widthMm = 25.0,
            heightMm = 35.0,
            displayDimension = "25×35 mm",
        )
        val INDIA_OCI_VISA = PassportPhotoPreset(
            id = "india_oci",
            name = "India OCI / Visa",
            regionLabel = "IN",
            widthMm = 51.0,
            heightMm = 51.0,
            displayDimension = "51×51 mm",
        )
        val US_PASSPORT = PassportPhotoPreset(
            id = "us_passport",
            name = "US Passport / Visa",
            regionLabel = "US",
            widthMm = 50.8,
            heightMm = 50.8,
            displayDimension = "2×2 in",
        )
        val UK_EU_SCHENGEN = PassportPhotoPreset(
            id = "uk_eu",
            name = "UK / EU / Schengen",
            regionLabel = "EU",
            widthMm = 35.0,
            heightMm = 45.0,
            displayDimension = "35×45 mm",
        )
        val CANADA_PASSPORT = PassportPhotoPreset(
            id = "canada",
            name = "Canada Passport",
            regionLabel = "CA",
            widthMm = 50.0,
            heightMm = 70.0,
            displayDimension = "50×70 mm",
        )
        val CUSTOM = PassportPhotoPreset(
            id = "custom",
            name = "Custom Size",
            regionLabel = "++",
            widthMm = 35.0,
            heightMm = 45.0,
            displayDimension = "mm / in",
            isCustom = true,
        )

        val ALL = listOf(
            INDIA_PASSPORT,
            INDIA_PAN,
            INDIA_OCI_VISA,
            US_PASSPORT,
            UK_EU_SCHENGEN,
            CANADA_PASSPORT,
            CUSTOM,
        )
    }
}

data class BgColorSwatch(
    val id: String,
    val label: String,
    val colorArgb: Int,
) {
    companion object {
        val WHITE = BgColorSwatch("white", "White", Color.WHITE)
        val OFF_WHITE = BgColorSwatch("off_white", "Off-White", Color.rgb(245, 247, 250))
        val LIGHT_BLUE = BgColorSwatch("light_blue", "Light Blue", Color.parseColor("#D8E9FA"))
        val OFFICIAL_BLUE = BgColorSwatch("official_blue", "Official Blue", Color.parseColor("#1E5AA8"))
        val LIGHT_GRAY = BgColorSwatch("light_gray", "Light Gray", Color.rgb(226, 232, 240))
        val RED = BgColorSwatch("red", "Red", Color.parseColor("#C81E1E"))

        val PRESETS = listOf(WHITE, OFF_WHITE, LIGHT_BLUE, OFFICIAL_BLUE, LIGHT_GRAY, RED)
    }
}

/**
 * Interactive normalized pan/zoom state inside the aspect-locked passport crop frame.
 * [zoom] >= 1f zooms into the image; [panX]/[panY] shift normalized to `[-1f..1f]` of the excess area.
 */
data class PassportCropTransform(
    val zoom: Float = 1.0f,
    val panX: Float = 0f,
    val panY: Float = 0f,
    val rotationDegrees: Float = 0f,
)

data class PassportAdjustments(
    val bgRemovalEnabled: Boolean = false,
    val selectedSwatchId: String = BgColorSwatch.WHITE.id,
    val customBgColorArgb: Int = Color.WHITE,
    val featherRadiusPx: Float = 2.5f,
    val haloErodePx: Int = 1,
    val exposure: Float = 0f,   // -1f .. +1f
    val contrast: Float = 1f,   // 0.6f .. 1.6f
    val warmth: Float = 0f,     // -1f .. +1f
    val cutBorderEnabled: Boolean = true,
    val cutBorderWidthPx: Float = 2f,
    val showHeadGuide: Boolean = true,
) {
    val activeBgColorArgb: Int
        get() = if (selectedSwatchId == "custom") {
            customBgColorArgb
        } else {
            BgColorSwatch.PRESETS.firstOrNull { it.id == selectedSwatchId }?.colorArgb ?: Color.WHITE
        }
}

data class PrintSheetConfig(
    val pagePreset: SheetLayoutCalculator.PagePreset = SheetLayoutCalculator.PagePreset.FOUR_BY_SIX_IN,
    val orientation: SheetLayoutCalculator.PageOrientation = SheetLayoutCalculator.PageOrientation.LANDSCAPE,
    val customWidthMmInput: String = "210",
    val customHeightMmInput: String = "297",
    val marginMm: Float = 4f,
    val spacingMm: Float = 3f,
    val dpi: Int = 300,
    val requestedCopies: Int? = null, // null = max fill
    val showCutGuides: Boolean = true,
    val exportFormat: PassportExportFormat = PassportExportFormat.PDF,
    val singleTargetKbEnabled: Boolean = false,
    val singleTargetKbInput: String = "50",
) {
    val isSinglePhoto: Boolean get() = pagePreset == SheetLayoutCalculator.PagePreset.SINGLE
}

data class PassportExportResult(
    val outputFile: File,
    val shareUri: Uri,
    val mimeType: String,
    val fileSizeBytes: Long,
    val copyCount: Int,
    val dpi: Int,
    val widthPx: Int,
    val heightPx: Int,
    val savedToMediaStore: Boolean,
    val targetKbRequested: Int? = null,
    val targetKbMet: Boolean = true,
    val mediaStoreWarning: String? = null,
    val downscaledForMemory: Boolean = false,
)

data class PassportUiState(
    val step: PassportStep = PassportStep.SETUP,
    val selectedPreset: PassportPhotoPreset = PassportPhotoPreset.INDIA_PASSPORT,
    val customWidthInput: String = "35",
    val customHeightInput: String = "45",
    val customUnit: LengthUnit = LengthUnit.MM,
    val sourceUri: Uri? = null,
    val sourceBitmap: Bitmap? = null,
    val croppedPreviewBitmap: Bitmap? = null,
    val cutoutBitmap: Bitmap? = null,
    val cutoutCacheKey: String? = null,
    val composedPhotoBitmap: Bitmap? = null,
    val isMediaPipeModelAvailable: Boolean = false,
    val segmentationEngine: SegmentationEngine? = null,
    val foregroundCoverage: Float? = null,
    val cropTransform: PassportCropTransform = PassportCropTransform(),
    val adjustments: PassportAdjustments = PassportAdjustments(),
    val sheetConfig: PrintSheetConfig = PrintSheetConfig(),
    val layoutResult: SheetLayoutCalculator.SheetLayoutResult? = null,
    val isLoadingImage: Boolean = false,
    val isRemovingBackground: Boolean = false,
    val isExporting: Boolean = false,
    val exportResult: PassportExportResult? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
) {
    val customAspectWarning: String?
        get() {
            if (!selectedPreset.isCustom) return null
            val rawW = customWidthInput.toDoubleOrNull()
            val rawH = customHeightInput.toDoubleOrNull()
            if (rawW == null || rawW <= 0.0 || rawH == null || rawH <= 0.0) {
                return "Enter valid positive width and height."
            }
            val wMm = UnitConverter.convert(rawW, customUnit, LengthUnit.MM)
            val hMm = UnitConverter.convert(rawH, customUnit, LengthUnit.MM)
            if (wMm < 10.0 || wMm > 200.0 || hMm < 10.0 || hMm > 250.0) {
                return "Dimensions will be clamped to 10–200 mm wide × 10–250 mm tall."
            }
            val ratio = wMm / hMm
            if (ratio < 0.25 || ratio > 4.0) {
                return "Aspect ratio is clamped to 1:4–4:1 to prevent distortion."
            }
            return null
        }

    val effectivePhotoPreset: PassportPhotoPreset
        get() {
            if (!selectedPreset.isCustom) return selectedPreset
            val rawW = customWidthInput.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 35.0
            val rawH = customHeightInput.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 45.0
            val wMm = UnitConverter.convert(rawW, customUnit, LengthUnit.MM).coerceIn(10.0, 200.0)
            val hMm = UnitConverter.convert(rawH, customUnit, LengthUnit.MM).coerceIn(10.0, 250.0)
            return selectedPreset.copy(
                widthMm = wMm,
                heightMm = hMm,
                displayDimension = "${String.format(java.util.Locale.US, "%.1f", wMm)}×${String.format(java.util.Locale.US, "%.1f", hMm)} mm",
            )
        }
}

internal fun sanitizeDecimalInput(raw: String): String {
    val sb = StringBuilder(raw.length)
    var seenDot = false
    for (c in raw) {
        if (c.isDigit()) {
            sb.append(c)
        } else if (c == '.' && !seenDot) {
            seenDot = true
            sb.append(c)
        }
    }
    return sb.toString()
}
