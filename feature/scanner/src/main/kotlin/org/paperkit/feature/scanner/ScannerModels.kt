package org.paperkit.feature.scanner

import android.graphics.Bitmap
import android.net.Uri
import androidx.camera.core.ImageCapture
import org.paperkit.core.imaging.DocumentQuad
import org.paperkit.core.imaging.EnhancementFilter
import org.paperkit.core.imaging.EnhancementParams
import org.paperkit.core.imaging.Point2D
import org.paperkit.core.ocr.OcrScript
import java.util.UUID

enum class ScannerStep {
    CAMERA,
    CORNER_ADJUST,
    ENHANCE_FILTER,
    REVIEW,
}

enum class ScannerFlashMode(
    val label: String,
    val cameraXMode: Int,
) {
    OFF("Off", ImageCapture.FLASH_MODE_OFF),
    AUTO("Auto", ImageCapture.FLASH_MODE_AUTO),
    ON("On", ImageCapture.FLASH_MODE_ON);

    fun next(): ScannerFlashMode = when (this) {
        OFF -> AUTO
        AUTO -> ON
        ON -> OFF
    }
}

enum class ScanExportFormat(
    val label: String,
    val extension: String,
    val mimeType: String,
) {
    PDF("PDF", "pdf", "application/pdf"),
    JPG("JPG", "jpg", "image/jpeg"),
    PNG("PNG", "png", "image/png"),
}

enum class OcrScriptOption(
    val label: String,
    val scripts: Set<OcrScript>,
) {
    ENGLISH("English", setOf(OcrScript.LATIN)),
    HINDI("Hindi / Devanagari", setOf(OcrScript.DEVANAGARI)),
    ENGLISH_HINDI("English + Hindi", setOf(OcrScript.LATIN, OcrScript.DEVANAGARI)),
    TAMIL("Tamil", setOf(OcrScript.TAMIL)),
    TELUGU("Telugu", setOf(OcrScript.TELUGU)),
    BENGALI("Bengali", setOf(OcrScript.BENGALI)),
}

/**
 * Represents a single scanned document page across the 4-step scanner pipeline.
 *
 * [quad] is stored in **normalized `[0f, 1f]` coordinates** relative to the
 * [originalPath] image after applying [rotationDegrees].
 */
data class ScannedPage(
    val id: String = UUID.randomUUID().toString(),
    val originalPath: String,
    val warpedPath: String? = null,
    val enhancedPath: String? = null,
    val quad: DocumentQuad = DocumentQuad.fullFrameInset(1f, 1f, 0.04f),
    val rotationDegrees: Int = 0,
    val filter: EnhancementFilter = EnhancementFilter.AUTO_ENHANCE,
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val sharpness: Float = 0f,
    val isEdgeDetected: Boolean = false,
) {
    fun enhancementParams(): EnhancementParams = EnhancementParams(
        filter = filter,
        brightness = brightness,
        contrast = contrast,
        sharpness = sharpness,
    )

    /** Best available output path for PDF/image export. */
    fun bestOutputPath(): String = enhancedPath ?: warpedPath ?: originalPath

    /** Base path fed into [org.paperkit.core.imaging.DocumentEnhancer]. */
    fun baseForEnhancePath(): String = warpedPath ?: originalPath
}

data class ScanExportResult(
    val displayName: String,
    val shareUri: Uri,
    val mimeType: String,
    val format: ScanExportFormat,
    val pageCount: Int,
    val totalSizeBytes: Long,
    val ocrApplied: Boolean = false,
    val ocrWarnings: List<String> = emptyList(),
    val mediaStoreWarnings: List<String> = emptyList(),
)

data class ScannerUiState(
    val step: ScannerStep = ScannerStep.CAMERA,
    val pages: List<ScannedPage> = emptyList(),
    val activePageIndex: Int = -1,
    val flashMode: ScannerFlashMode = ScannerFlashMode.OFF,
    val autoCaptureEnabled: Boolean = false,
    val liveQuad: DocumentQuad? = null,
    val liveQuadDetected: Boolean = false,
    val autoCaptureProgress: Float = 0f,
    val isCapturing: Boolean = false,
    val isProcessing: Boolean = false,
    val processingTitle: String = "",
    val processingMessage: String? = null,
    val processingProgress: Float? = null,
    val exportFormat: ScanExportFormat = ScanExportFormat.PDF,
    val searchablePdfEnabled: Boolean = false,
    val selectedOcrScript: OcrScriptOption = OcrScriptOption.ENGLISH,
    val ocrPackAvailability: Map<OcrScript, Boolean> = emptyMap(),
    val exportResult: ScanExportResult? = null,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
    val returnToReviewAfterEdit: Boolean = false,
    val returnToReviewOnCameraBack: Boolean = false,
    val replacingPageIndex: Int? = null,
    /** Unsaved draft enhancement parameters edited in ENHANCE_FILTER; committed on Save / Apply to All. */
    val enhancementDraft: EnhancementParams? = null,
    // In-memory preview bitmaps for the active edit step
    val activeOriginalBitmap: Bitmap? = null,
    val activeWarpedBitmap: Bitmap? = null,
    val activePreviewBitmap: Bitmap? = null,
    val filterThumbnails: Map<EnhancementFilter, Bitmap> = emptyMap(),
    val thumbnailsVersion: Int = 0,
    val pageThumbnails: Map<String, Bitmap> = emptyMap(),
) {
    val activePage: ScannedPage?
        get() = pages.getOrNull(activePageIndex)

    val isSelectedOcrAvailable: Boolean
        get() = selectedOcrScript.scripts.all { ocrPackAvailability[it] == true }
}

/**
 * Computes the next UI state for back navigation in the 4-step scanner flow.
 * Returns `null` when the host should exit the scanner, or the updated [ScannerUiState]
 * when navigation is handled internally. Strictly acyclic so Back can always exit.
 */
internal fun ScannerUiState.navigateBackState(): ScannerUiState? = when (step) {
    ScannerStep.CAMERA -> {
        if ((returnToReviewOnCameraBack || replacingPageIndex != null) && pages.isNotEmpty()) {
            copy(
                step = ScannerStep.REVIEW,
                returnToReviewOnCameraBack = false,
                returnToReviewAfterEdit = false,
                replacingPageIndex = null,
            )
        } else {
            null
        }
    }
    ScannerStep.CORNER_ADJUST -> {
        val goToReview = (returnToReviewAfterEdit || pages.size > 1) && pages.isNotEmpty()
        copy(
            step = if (goToReview) ScannerStep.REVIEW else ScannerStep.CAMERA,
            returnToReviewAfterEdit = false,
            returnToReviewOnCameraBack = false,
            replacingPageIndex = null,
        )
    }
    ScannerStep.ENHANCE_FILTER -> {
        if (returnToReviewAfterEdit && pages.isNotEmpty()) {
            copy(
                step = ScannerStep.REVIEW,
                returnToReviewAfterEdit = false,
                returnToReviewOnCameraBack = false,
                replacingPageIndex = null,
                enhancementDraft = null,
            )
        } else {
            copy(
                step = ScannerStep.CORNER_ADJUST,
                returnToReviewOnCameraBack = false,
                replacingPageIndex = null,
                enhancementDraft = null,
            )
        }
    }
    ScannerStep.REVIEW -> null
}

/**
 * Rotates a normalized `[0..1]` point clockwise by 90 degrees around the image center.
 */
internal fun Point2D.rotate90CwNormalized(): Point2D = Point2D(
    x = (1f - y).coerceIn(0f, 1f),
    y = x.coerceIn(0f, 1f),
)

/**
 * Rotates a normalized `[0..1]` quadrilateral 90° clockwise and re-sorts corners
 * canonically into `[TL, TR, BR, BL]`.
 */
internal fun DocumentQuad.rotate90CwNormalized(): DocumentQuad {
    return DocumentQuad(
        topLeft = bottomLeft.rotate90CwNormalized(),
        topRight = topLeft.rotate90CwNormalized(),
        bottomRight = topRight.rotate90CwNormalized(),
        bottomLeft = bottomRight.rotate90CwNormalized(),
    )
}
