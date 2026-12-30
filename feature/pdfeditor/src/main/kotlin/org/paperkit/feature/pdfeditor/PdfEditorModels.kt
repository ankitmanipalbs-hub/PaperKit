package org.paperkit.feature.pdfeditor

import android.net.Uri
import org.paperkit.core.ocr.OcrScript
import org.paperkit.core.pdf.FontMatchResult
import org.paperkit.core.pdf.PdfEdit
import org.paperkit.core.pdf.PdfPoint
import org.paperkit.core.pdf.PdfRect
import org.paperkit.core.pdf.PdfTextRun
import java.util.UUID
import kotlin.math.abs

enum class EditorToolMode(val label: String) {
    SELECT_MATCH("Select & Match"),
    ADD_TEXT("Add Text"),
    DRAW_SIGN("Draw / Sign"),
    HIGHLIGHT("Highlight"),
    REDACT("Redact"),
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

enum class BackgroundRemovalMode(val label: String) {
    SOLID_SAMPLE("Solid Sample"),
    OPENCV_INPAINT("OpenCV Inpaint"),
}

enum class EditorTextAlignment(val label: String) {
    LEFT("Left"),
    CENTER("Center"),
    RIGHT("Right"),
}

data class DetectedOcrLine(
    val id: String = UUID.randomUUID().toString(),
    val pageIndex: Int,
    val text: String,
    /** Bounding box in standard PDF bottom-left user-space points. */
    val bounds: PdfRect,
    val confidence: Float,
    val script: OcrScript,
)

data class StyleTemplate(
    val fontMatchId: String,
    val fontSizePt: Float,
    val isBold: Boolean,
    val isItalic: Boolean,
    val textColorArgb: Int,
    val horizontalScale: Float,
    val letterSpacingPt: Float = 0f,
    val sourceLabel: String,
    val rawFontName: String? = null,
)

data class TextMatchEditorState(
    val isAddNewMode: Boolean = false,
    val isOcrBlock: Boolean = false,
    val pageIndex: Int,
    val bounds: PdfRect,
    val addPosition: PdfPoint? = null,
    val originalText: String,
    val replacementText: String,
    val fontMatch: FontMatchResult,
    val selectedFontId: String,
    val fontSizePt: Float,
    val isBold: Boolean,
    val isItalic: Boolean,
    val textColorArgb: Int,
    val backgroundColorArgb: Int,
    val backgroundMode: BackgroundRemovalMode,
    val horizontalScale: Float = 1f,
    val letterSpacingPt: Float = 0f,
    val alignment: EditorTextAlignment = EditorTextAlignment.LEFT,
    val useVectorOutlineApi31: Boolean = false,
    val rotationDegrees: Float = 0f,
    val backgroundVariance: Double = 0.0,
    val styleSourceLabel: String? = null,
    val isManuallyAdjusted: Boolean = false,
    val originalFontName: String? = null,
    val embeddedFontDisplayName: String? = null,
    val hasEmbeddedOriginalFont: Boolean = false,
    val isFontFamilyManuallyChanged: Boolean = false,
    val originalFontSizePt: Float = fontSizePt,
    val originalIsBold: Boolean = isBold,
    val originalIsItalic: Boolean = isItalic,
    val originalTextColorArgb: Int = textColorArgb,
    val originalHorizontalScale: Float = horizontalScale,
    val originalLetterSpacingPt: Float = letterSpacingPt,
    val originalAlignment: EditorTextAlignment = alignment,
    val originalBackgroundMode: BackgroundRemovalMode = backgroundMode,
    val originalSelectedFontId: String = selectedFontId,
)

/**
 * Returns true when confirming a replace-text sheet would not change text, style,
 * font selection, shaping mode, or background removal mode relative to the original run.
 */
fun isNoOpReplaceEdit(sheet: TextMatchEditorState): Boolean {
    if (sheet.isAddNewMode) return false
    return sheet.replacementText == sheet.originalText &&
        abs(sheet.fontSizePt - sheet.originalFontSizePt) < 0.01f &&
        sheet.isBold == sheet.originalIsBold &&
        sheet.isItalic == sheet.originalIsItalic &&
        sheet.textColorArgb == sheet.originalTextColorArgb &&
        abs(sheet.horizontalScale - sheet.originalHorizontalScale) < 0.005f &&
        abs(sheet.letterSpacingPt - sheet.originalLetterSpacingPt) < 0.005f &&
        sheet.alignment == sheet.originalAlignment &&
        sheet.backgroundMode == sheet.originalBackgroundMode &&
        !sheet.useVectorOutlineApi31 &&
        !sheet.isFontFamilyManuallyChanged
}

data class ExportedPdfInfo(
    val filePath: String,
    val fileName: String,
    val sizeBytes: Long,
    val savedToDownloads: Boolean,
    val shareUri: Uri,
)

data class PdfEditorUiState(
    val sourceFilePath: String? = null,
    val displayName: String? = null,
    val pageCount: Int = 0,
    val currentPageIndex: Int = 0,
    val pageWidthPt: Float = 595f,
    val pageHeightPt: Float = 842f,
    val toolMode: EditorToolMode = EditorToolMode.SELECT_MATCH,
    val selectedOcrOption: OcrScriptOption = OcrScriptOption.ENGLISH_HINDI,
    val nativeRunsByPage: Map<Int, List<PdfTextRun>> = emptyMap(),
    val ocrLinesByPage: Map<Int, List<DetectedOcrLine>> = emptyMap(),
    val showOverlayBoxes: Boolean = true,
    val edits: List<PdfEdit> = emptyList(),
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val isDirty: Boolean = false,
    val isLoading: Boolean = false,
    val isOcrRunning: Boolean = false,
    val isExporting: Boolean = false,
    val progressMessage: String? = null,
    val isMatchingAnotherLine: Boolean = false,
    val sampledStyle: StyleTemplate? = null,
    val draftTextSheetBeforeMatch: TextMatchEditorState? = null,
    val activeTextSheet: TextMatchEditorState? = null,
    val showPageManager: Boolean = false,
    val failedThumbnails: Set<Int> = emptySet(),
    val showSignaturePad: Boolean = false,
    val showSearchReplace: Boolean = false,
    val showOcrPicker: Boolean = false,
    val showExitConfirmDialog: Boolean = false,
    val missingOcrPackMessage: String? = null,
    val searchQuery: String = "",
    val replaceQuery: String = "",
    val searchCaseSensitive: Boolean = false,
    val searchMatchCount: Int = 0,
    val exportedInfo: ExportedPdfInfo? = null,
    val inkColorArgb: Int = 0xFF0F766E.toInt(),
    val highlightColorArgb: Int = 0x66F59E0B,
    val snackbarMessage: String? = null,
) {
    val currentPageNativeRuns: List<PdfTextRun>
        get() = nativeRunsByPage[currentPageIndex].orEmpty()

    val currentPageOcrLines: List<DetectedOcrLine>
        get() = ocrLinesByPage[currentPageIndex].orEmpty()

    val currentPageEdits: List<PdfEdit>
        get() = edits.filter { it.pageIndex == currentPageIndex }

    val hasDocument: Boolean
        get() = !sourceFilePath.isNullOrBlank() && pageCount > 0
}
