package org.paperkit.feature.pdfeditor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.paperkit.core.common.RecentFile
import org.paperkit.core.common.RecentFileRepository
import org.paperkit.core.common.StorageManager
import org.paperkit.core.common.ToolOrigin
import org.paperkit.core.imaging.ImageInpainter
import org.paperkit.core.imaging.TextAppearanceEstimator
import org.paperkit.core.ocr.CompositeOcrEngine
import org.paperkit.core.ocr.MissingModelPackException
import org.paperkit.core.ocr.OcrPackManager
import org.paperkit.core.ocr.PaddleOnnxOcrEngine
import org.paperkit.core.ocr.TesseractFallbackEngine
import org.paperkit.core.pdf.AddImageEdit
import org.paperkit.core.pdf.AddTextEdit
import org.paperkit.core.pdf.FontMatchQuery
import org.paperkit.core.pdf.FontMatcherEngine
import org.paperkit.core.pdf.FontRegistry
import org.paperkit.core.pdf.HighlightEdit
import org.paperkit.core.pdf.ImagePageInput
import org.paperkit.core.pdf.IndicTextShaper
import org.paperkit.core.pdf.InkAnnotationEdit
import org.paperkit.core.pdf.PdfBoxInitializer
import org.paperkit.core.pdf.PdfEditApplier
import org.paperkit.core.pdf.PdfEditSession
import org.paperkit.core.pdf.PdfEmbeddedFontSupport
import org.paperkit.core.pdf.PdfPageOperations
import org.paperkit.core.pdf.PdfPoint
import org.paperkit.core.pdf.PdfRect
import org.paperkit.core.pdf.PdfRendererPool
import org.paperkit.core.pdf.PdfTextInspector
import org.paperkit.core.pdf.PdfTextRun
import org.paperkit.core.pdf.RedactEdit
import org.paperkit.core.pdf.ReplaceTextEdit
import org.paperkit.core.pdf.TextEditAlignment
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.Normalizer
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class PdfEditorViewModel(
    private val appContext: Context,
    private val storageManager: StorageManager,
    private val recentFileRepository: RecentFileRepository,
    private val defaultDpi: Int = 300,
) : ViewModel() {

    private val rendererPool = PdfRendererPool()
    private val fontRegistry = FontRegistry(appContext)
    private val editApplier = PdfEditApplier(fontRegistry)
    private val ocrPackManager = OcrPackManager(appContext)
    private val paddleEngine = PaddleOnnxOcrEngine(ocrPackManager)
    private val tesseractEngine = TesseractFallbackEngine(ocrPackManager)
    private val ocrEngine = CompositeOcrEngine(paddleEngine, tesseractEngine)

    private var editSession = PdfEditSession(sourcePdfPath = "")
    private var lastConsumedInitialUri: Uri? = null
    private var openPdfJob: Job? = null
    private var loadPageJob: Job? = null
    private var ocrJob: Job? = null
    private var thumbnailsJob: Job? = null
    private var searchCountJob: Job? = null
    private var fontPrewarmJob: Job? = null
    private val pageRequestId = AtomicLong(0L)
    private val trackedTempFiles = Collections.synchronizedSet(mutableSetOf<String>())
    private val trackedFontDirs = Collections.synchronizedSet(mutableSetOf<String>())
    private val extractedMissingFonts = Collections.synchronizedSet(mutableSetOf<String>())

    private val _uiState = MutableStateFlow(PdfEditorUiState())
    val uiState: StateFlow<PdfEditorUiState> = _uiState.asStateFlow()

    private val _pageBitmap = MutableStateFlow<Bitmap?>(null)
    val pageBitmap: StateFlow<Bitmap?> = _pageBitmap.asStateFlow()

    private val _thumbnails = MutableStateFlow<Map<Int, Bitmap>>(emptyMap())
    val thumbnails: StateFlow<Map<Int, Bitmap>> = _thumbnails.asStateFlow()

    private val _embeddedTypefaces = MutableStateFlow<Map<String, Typeface>>(emptyMap())
    val embeddedTypefaces: StateFlow<Map<String, Typeface>> = _embeddedTypefaces.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            PdfBoxInitializer.ensureInitialized(appContext)
        }
    }

    fun consumeInitialUri(uri: Uri?) {
        if (uri == null || uri == lastConsumedInitialUri) return
        lastConsumedInitialUri = uri
        openPdf(uri)
    }

    fun openPdf(uri: Uri) {
        openPdfJob?.cancel()
        loadPageJob?.cancel()
        ocrJob?.cancel()
        thumbnailsJob?.cancel()
        fontPrewarmJob?.cancel()
        openPdfJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, isOcrRunning = false, progressMessage = "Opening PDF…") }
            var createdWorkFile: File? = null
            try {
                val (workFile, displayName, count) = withContext(Dispatchers.IO) {
                    PdfBoxInitializer.ensureInitialized(appContext)
                    val name = storageManager.queryDisplayName(uri)
                        ?.takeIf { it.isNotBlank() }
                        ?: "document.pdf"
                    val file = storageManager.createTempFile("editor_work_", "pdf", subDir = "pdfeditor")
                    createdWorkFile = file
                    storageManager.copyUriToFile(uri, file)
                    validatePdfFile(file)
                    val pages = rendererPool.getPageCount(file)
                    if (pages <= 0) {
                        throw IllegalArgumentException("This PDF contains no pages.")
                    }
                    Triple(file, name, pages)
                }
                val oldWorkPath = _uiState.value.sourceFilePath
                trackedTempFiles.add(workFile.absolutePath)
                editSession = PdfEditSession(sourcePdfPath = workFile.absolutePath)
                _thumbnails.value = emptyMap()
                _pageBitmap.value = null
                _embeddedTypefaces.value = emptyMap()
                extractedMissingFonts.clear()
                _uiState.update {
                    PdfEditorUiState(
                        sourceFilePath = workFile.absolutePath,
                        displayName = displayName,
                        pageCount = count,
                        currentPageIndex = 0,
                        isLoading = false,
                        progressMessage = null,
                        snackbarMessage = "Opened $displayName ($count page${if (count == 1) "" else "s"})",
                    )
                }
                if (oldWorkPath != null && oldWorkPath != workFile.absolutePath) {
                    deleteTempFileAsync(oldWorkPath)
                }
                loadCurrentPage(0)
            } catch (ce: CancellationException) {
                createdWorkFile?.let { runCatching { it.delete() } }
                throw ce
            } catch (err: Throwable) {
                createdWorkFile?.let { runCatching { it.delete() } }
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        progressMessage = null,
                        snackbarMessage = "Failed to open PDF: ${toReadablePdfError(err)}",
                    )
                }
            }
        }
    }

    fun goToPage(pageIndex: Int) {
        val state = _uiState.value
        if (state.pageCount <= 0) return
        val clamped = pageIndex.coerceIn(0, state.pageCount - 1)
        if (clamped == state.currentPageIndex) return
        loadCurrentPage(clamped)
    }

    fun retryCurrentPage() {
        val state = _uiState.value
        if (!state.hasDocument) return
        loadCurrentPage(state.currentPageIndex)
    }

    fun cancelLoading() {
        openPdfJob?.cancel()
        openPdfJob = null
        loadPageJob?.cancel()
        loadPageJob = null
        pageRequestId.incrementAndGet()
        _uiState.update { it.copy(isLoading = false, progressMessage = null) }
    }

    fun cancelOcr() {
        ocrJob?.cancel()
        ocrJob = null
        _uiState.update {
            it.copy(
                isOcrRunning = false,
                progressMessage = null,
                snackbarMessage = "OCR cancelled.",
            )
        }
    }

    private fun loadCurrentPage(pageIndex: Int) {
        val path = _uiState.value.sourceFilePath ?: return
        val file = File(path)
        loadPageJob?.cancel()
        val reqId = pageRequestId.incrementAndGet()

        loadPageJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, progressMessage = "Rendering page ${pageIndex + 1}…") }
            try {
                val (sizePt, bmp, nativeRuns) = withContext(Dispatchers.IO) {
                    if (!file.exists()) throw IllegalStateException("Working PDF file is missing.")
                    val (wPt, hPt) = rendererPool.getPageSizePt(file, pageIndex)
                    val effectiveDpi = computeSafeRenderDpi(wPt, hPt, defaultDpi)
                    val rendered = rendererPool.renderPage(
                        pdfFile = file,
                        pageIndex = pageIndex,
                        dpi = effectiveDpi,
                        useCache = true,
                    )
                    val cached = _uiState.value.nativeRunsByPage[pageIndex]
                    val runs = cached ?: runCatching { PdfTextInspector.inspectPage(file, pageIndex) }.getOrDefault(emptyList())
                    Triple(Pair(wPt, hPt), rendered, runs)
                }
                if (reqId != pageRequestId.get()) return@launch
                _uiState.update { state ->
                    state.copy(
                        currentPageIndex = pageIndex,
                        pageWidthPt = sizePt.first,
                        pageHeightPt = sizePt.second,
                        nativeRunsByPage = state.nativeRunsByPage + (pageIndex to nativeRuns),
                        isLoading = false,
                        progressMessage = null,
                    )
                }
                _pageBitmap.value = bmp
                recomputeSearchMatchCount()
                prewarmEmbeddedFontsForPage(pageIndex, nativeRuns)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                if (reqId != pageRequestId.get()) return@launch
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        progressMessage = null,
                        snackbarMessage = "Render error: ${toReadablePdfError(err)}",
                    )
                }
            }
        }
    }

    fun selectToolMode(mode: EditorToolMode) {
        _uiState.update { state ->
            state.copy(
                toolMode = mode,
                isMatchingAnotherLine = false,
                draftTextSheetBeforeMatch = null,
            )
        }
    }

    fun toggleOverlayBoxes() {
        _uiState.update { it.copy(showOverlayBoxes = !it.showOverlayBoxes) }
    }

    fun openOcrPicker() {
        _uiState.update { it.copy(showOcrPicker = true) }
    }

    fun closeOcrPicker() {
        _uiState.update { it.copy(showOcrPicker = false) }
    }

    fun selectOcrOption(option: OcrScriptOption) {
        _uiState.update { it.copy(selectedOcrOption = option) }
    }

    fun dismissMissingOcrPackDialog() {
        _uiState.update { it.copy(missingOcrPackMessage = null) }
    }

    fun showExitConfirmDialog() {
        _uiState.update { it.copy(showExitConfirmDialog = true) }
    }

    fun dismissExitConfirmDialog() {
        _uiState.update { it.copy(showExitConfirmDialog = false) }
    }

    fun discardAndExit(onExit: () -> Unit) {
        editSession.clearAll()
        _uiState.update {
            it.copy(
                edits = emptyList(),
                canUndo = false,
                canRedo = false,
                isDirty = false,
                showExitConfirmDialog = false,
                activeTextSheet = null,
                draftTextSheetBeforeMatch = null,
                isMatchingAnotherLine = false,
            )
        }
        onExit()
    }

    fun runOcrOnCurrentPage(option: OcrScriptOption = _uiState.value.selectedOcrOption) {
        val state = _uiState.value
        val bmp = _pageBitmap.value
        if (!state.hasDocument || bmp == null) {
            _uiState.update { it.copy(snackbarMessage = "Open a PDF page before running OCR.") }
            return
        }

        _uiState.update {
            it.copy(
                showOcrPicker = false,
                selectedOcrOption = option,
                isOcrRunning = true,
                progressMessage = "Running offline OCR (${option.label})…",
            )
        }

        ocrJob?.cancel()
        ocrJob = viewModelScope.launch {
            try {
                val (lines, engineName, warnings) = withContext(Dispatchers.Default) {
                    ocrPackManager.ensureBundledAssetsExtracted()
                    val page = ocrEngine.recognize(bmp, option.scripts)
                    val ocrW = page.width.toFloat().coerceAtLeast(1f)
                    val ocrH = page.height.toFloat().coerceAtLeast(1f)
                    val pw = state.pageWidthPt
                    val ph = state.pageHeightPt

                    val converted = page.lines.map { line ->
                        val r = line.boundingBox
                        val pdfRect = PdfRect(
                            left = (r.left / ocrW) * pw,
                            top = ph - (r.top / ocrH) * ph,
                            right = (r.right / ocrW) * pw,
                            bottom = ph - (r.bottom / ocrH) * ph,
                        )
                        DetectedOcrLine(
                            pageIndex = state.currentPageIndex,
                            text = line.text,
                            bounds = pdfRect,
                            confidence = line.confidence,
                            script = line.script,
                        )
                    }
                    Triple(converted, page.engineName, page.warnings)
                }
                val warnSuffix = if (warnings.isNotEmpty()) " · Warning: ${warnings.joinToString("; ")}" else ""
                _uiState.update { cur ->
                    cur.copy(
                        ocrLinesByPage = cur.ocrLinesByPage + (state.currentPageIndex to lines),
                        isOcrRunning = false,
                        progressMessage = null,
                        showOverlayBoxes = true,
                        snackbarMessage = if (lines.isEmpty()) {
                            "OCR finished ($engineName): no text blocks detected.$warnSuffix"
                        } else {
                            "OCR found ${lines.size} text line${if (lines.size == 1) "" else "s"} ($engineName)$warnSuffix"
                        },
                    )
                }
                recomputeSearchMatchCount()
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: MissingModelPackException) {
                _uiState.update {
                    it.copy(
                        isOcrRunning = false,
                        progressMessage = null,
                        missingOcrPackMessage = (err.message ?: "Required offline OCR model pack is missing.") +
                            "\n\nImport it in Settings → Offline OCR Language Packs.",
                    )
                }
            } catch (err: Throwable) {
                _uiState.update {
                    it.copy(
                        isOcrRunning = false,
                        progressMessage = null,
                        snackbarMessage = "OCR failed: ${err.message ?: "unknown error"}",
                    )
                }
            }
        }
    }

    fun onNativeRunTapped(run: PdfTextRun) {
        val state = _uiState.value
        if (state.isMatchingAnotherLine) {
            val cleanName = stripSubsetPrefix(run.rawFontName)
            val hasEmbedded = _embeddedTypefaces.value.containsKey(cleanName) ||
                _embeddedTypefaces.value.containsKey(run.rawFontName)
            val sampled = StyleTemplate(
                fontMatchId = run.fontMatch.matchedFont.id,
                fontSizePt = run.effectiveFontSizePt,
                isBold = run.isBold,
                isItalic = run.isItalic,
                textColorArgb = run.colorArgb,
                horizontalScale = run.fontMatch.horizontalScale,
                sourceLabel = if (hasEmbedded) cleanName else run.fontMatch.matchedFont.displayName,
                rawFontName = run.rawFontName,
            )
            applySampledStyleAndRestoreDraft(sampled, "Sampled style: ${sampled.sourceLabel} · ${"%.1f".format(sampled.fontSizePt)} pt")
            return
        }

        viewModelScope.launch {
            val bgEstimate = sampleBackgroundForPdfRect(run.bounds, state.pageWidthPt, state.pageHeightPt)
            val embeddedTf = ensureEmbeddedTypeface(run.pageIndex, run.rawFontName)
            val cleanFontName = stripSubsetPrefix(run.rawFontName)
            val initialBgMode = if (bgEstimate.second > 225.0) {
                BackgroundRemovalMode.OPENCV_INPAINT
            } else {
                BackgroundRemovalMode.SOLID_SAMPLE
            }
            val sampled = state.sampledStyle
            val sampledChangesFont = sampled != null && (
                if (embeddedTf != null && sampled.rawFontName != null) {
                    stripSubsetPrefix(sampled.rawFontName) != cleanFontName
                } else {
                    sampled.fontMatchId != run.fontMatch.matchedFont.id
                }
            )
            val activeSheet = TextMatchEditorState(
                isAddNewMode = false,
                isOcrBlock = false,
                pageIndex = run.pageIndex,
                bounds = run.bounds,
                originalText = run.text,
                replacementText = run.text,
                fontMatch = run.fontMatch,
                selectedFontId = sampled?.fontMatchId ?: run.fontMatch.matchedFont.id,
                fontSizePt = sampled?.fontSizePt ?: run.effectiveFontSizePt,
                isBold = sampled?.isBold ?: run.isBold,
                isItalic = sampled?.isItalic ?: run.isItalic,
                textColorArgb = sampled?.textColorArgb ?: run.colorArgb,
                backgroundColorArgb = bgEstimate.first,
                backgroundMode = initialBgMode,
                horizontalScale = sampled?.horizontalScale ?: run.fontMatch.horizontalScale,
                letterSpacingPt = sampled?.letterSpacingPt ?: 0f,
                rotationDegrees = run.rotationDegrees,
                backgroundVariance = bgEstimate.second,
                styleSourceLabel = sampled?.sourceLabel,
                originalFontName = run.rawFontName,
                embeddedFontDisplayName = cleanFontName.takeIf { embeddedTf != null },
                hasEmbeddedOriginalFont = embeddedTf != null,
                isFontFamilyManuallyChanged = sampledChangesFont,
                originalFontSizePt = run.effectiveFontSizePt,
                originalIsBold = run.isBold,
                originalIsItalic = run.isItalic,
                originalTextColorArgb = run.colorArgb,
                originalHorizontalScale = run.fontMatch.horizontalScale,
                originalLetterSpacingPt = 0f,
                originalAlignment = EditorTextAlignment.LEFT,
                originalBackgroundMode = initialBgMode,
                originalSelectedFontId = run.fontMatch.matchedFont.id,
            )
            _uiState.update { it.copy(activeTextSheet = activeSheet) }
        }
    }

    fun onOcrLineTapped(line: DetectedOcrLine) {
        val state = _uiState.value
        viewModelScope.launch {
            val (inkColor, bgColor, bgVar, match, estimatedSizePt) = estimateOcrBlockStyle(
                line = line,
                pageWidthPt = state.pageWidthPt,
                pageHeightPt = state.pageHeightPt,
            )

            if (state.isMatchingAnotherLine) {
                val sampled = StyleTemplate(
                    fontMatchId = match.matchedFont.id,
                    fontSizePt = estimatedSizePt,
                    isBold = match.isBold,
                    isItalic = match.isItalic,
                    textColorArgb = inkColor,
                    horizontalScale = match.horizontalScale,
                    sourceLabel = match.matchedFont.displayName,
                )
                applySampledStyleAndRestoreDraft(sampled, "Sampled OCR style: ${sampled.sourceLabel} · ${"%.1f".format(sampled.fontSizePt)} pt")
                return@launch
            }

            val initialBgMode = if (bgVar > 225.0) {
                BackgroundRemovalMode.OPENCV_INPAINT
            } else {
                BackgroundRemovalMode.SOLID_SAMPLE
            }
            val sampled = state.sampledStyle
            val activeSheet = TextMatchEditorState(
                isAddNewMode = false,
                isOcrBlock = true,
                pageIndex = line.pageIndex,
                bounds = line.bounds,
                originalText = line.text,
                replacementText = line.text,
                fontMatch = match,
                selectedFontId = sampled?.fontMatchId ?: match.matchedFont.id,
                fontSizePt = sampled?.fontSizePt ?: estimatedSizePt,
                isBold = sampled?.isBold ?: match.isBold,
                isItalic = sampled?.isItalic ?: match.isItalic,
                textColorArgb = sampled?.textColorArgb ?: inkColor,
                backgroundColorArgb = bgColor,
                backgroundMode = initialBgMode,
                horizontalScale = sampled?.horizontalScale ?: match.horizontalScale,
                letterSpacingPt = sampled?.letterSpacingPt ?: 0f,
                backgroundVariance = bgVar,
                styleSourceLabel = sampled?.sourceLabel,
                isFontFamilyManuallyChanged = sampled != null && sampled.fontMatchId != match.matchedFont.id,
                originalFontSizePt = estimatedSizePt,
                originalIsBold = match.isBold,
                originalIsItalic = match.isItalic,
                originalTextColorArgb = inkColor,
                originalHorizontalScale = match.horizontalScale,
                originalLetterSpacingPt = 0f,
                originalAlignment = EditorTextAlignment.LEFT,
                originalBackgroundMode = initialBgMode,
                originalSelectedFontId = match.matchedFont.id,
            )
            _uiState.update { it.copy(activeTextSheet = activeSheet) }
        }
    }

    private fun applySampledStyleAndRestoreDraft(sampled: StyleTemplate, message: String) {
        _uiState.update { cur ->
            val draft = cur.draftTextSheetBeforeMatch
            val draftOriginalFont = draft?.originalFontName
            val sampledRawFont = sampled.rawFontName
            val fontActuallyDiffers = draft != null && if (
                draft.hasEmbeddedOriginalFont &&
                !draftOriginalFont.isNullOrBlank() &&
                !sampledRawFont.isNullOrBlank()
            ) {
                stripSubsetPrefix(sampledRawFont) != stripSubsetPrefix(draftOriginalFont)
            } else {
                sampled.fontMatchId != draft.originalSelectedFontId
            }
            val restored = draft?.copy(
                selectedFontId = sampled.fontMatchId,
                fontSizePt = sampled.fontSizePt,
                isBold = sampled.isBold,
                isItalic = sampled.isItalic,
                textColorArgb = sampled.textColorArgb,
                horizontalScale = sampled.horizontalScale,
                letterSpacingPt = sampled.letterSpacingPt,
                styleSourceLabel = sampled.sourceLabel,
                isManuallyAdjusted = false,
                isFontFamilyManuallyChanged = fontActuallyDiffers,
            )
            cur.copy(
                isMatchingAnotherLine = false,
                sampledStyle = sampled,
                draftTextSheetBeforeMatch = null,
                activeTextSheet = restored,
                snackbarMessage = message,
            )
        }
    }

    fun onCanvasTapForAddText(pointPt: PdfPoint) {
        val state = _uiState.value
        val sampled = state.sampledStyle
        val defaultMatch = FontMatcherEngine.match(
            FontMatchQuery(
                rawFontName = sampled?.fontMatchId ?: "NotoSans-Regular",
                textSample = "Sample text",
            ),
        )
        _uiState.update {
            it.copy(
                activeTextSheet = TextMatchEditorState(
                    isAddNewMode = true,
                    isOcrBlock = false,
                    pageIndex = state.currentPageIndex,
                    bounds = PdfRect(pointPt.x, pointPt.y, pointPt.x + 140f, pointPt.y + 20f),
                    addPosition = pointPt,
                    originalText = "",
                    replacementText = "",
                    fontMatch = defaultMatch,
                    selectedFontId = sampled?.fontMatchId ?: defaultMatch.matchedFont.id,
                    fontSizePt = sampled?.fontSizePt ?: 14f,
                    isBold = sampled?.isBold ?: false,
                    isItalic = sampled?.isItalic ?: false,
                    textColorArgb = sampled?.textColorArgb ?: 0xFF0F172A.toInt(),
                    backgroundColorArgb = Color.WHITE,
                    backgroundMode = BackgroundRemovalMode.SOLID_SAMPLE,
                    horizontalScale = sampled?.horizontalScale ?: 1f,
                    letterSpacingPt = sampled?.letterSpacingPt ?: 0f,
                    styleSourceLabel = sampled?.sourceLabel,
                ),
            )
        }
    }

    fun updateActiveTextSheet(transform: (TextMatchEditorState) -> TextMatchEditorState) {
        _uiState.update { state ->
            val current = state.activeTextSheet ?: return@update state
            state.copy(activeTextSheet = transform(current))
        }
    }

    fun startMatchAnotherLine() {
        _uiState.update {
            it.copy(
                draftTextSheetBeforeMatch = it.activeTextSheet,
                activeTextSheet = null,
                isMatchingAnotherLine = true,
                toolMode = EditorToolMode.SELECT_MATCH,
                snackbarMessage = "Tap any blue or amber text line to sample its style",
            )
        }
    }

    fun cancelMatchAnotherLine() {
        _uiState.update {
            it.copy(
                isMatchingAnotherLine = false,
                activeTextSheet = it.draftTextSheetBeforeMatch,
                draftTextSheetBeforeMatch = null,
            )
        }
    }

    fun clearSampledStyle() {
        _uiState.update { it.copy(sampledStyle = null) }
    }

    fun dismissTextSheet() {
        _uiState.update { it.copy(activeTextSheet = null, draftTextSheetBeforeMatch = null) }
    }

    fun confirmTextSheet() {
        val sheet = _uiState.value.activeTextSheet ?: return
        if (!sheet.isAddNewMode && isNoOpReplaceEdit(sheet)) {
            _uiState.update { it.copy(activeTextSheet = null, draftTextSheetBeforeMatch = null) }
            return
        }
        val newText = sheet.replacementText
        val script = FontMatcherEngine.detectScript(newText)
        val wantsShaping = script.requiresComplexShaping || sheet.useVectorOutlineApi31
        val pdfAlignment = sheet.alignment.toPdfAlignment()

        viewModelScope.launch {
            if (sheet.isAddNewMode) {
                if (newText.isBlank()) {
                    _uiState.update { it.copy(activeTextSheet = null) }
                    return@launch
                }
                val pos = sheet.addPosition ?: PdfPoint(sheet.bounds.left, sheet.bounds.bottom)
                editSession.addEdit(
                    AddTextEdit(
                        pageIndex = sheet.pageIndex,
                        position = pos,
                        text = newText,
                        fontMatchId = sheet.selectedFontId,
                        fontSizePt = sheet.fontSizePt,
                        textColorArgb = sheet.textColorArgb,
                        isBold = sheet.isBold,
                        isItalic = sheet.isItalic,
                        rotationDegrees = sheet.rotationDegrees,
                        letterSpacingPt = sheet.letterSpacingPt,
                        alignment = pdfAlignment,
                        widthScale = sheet.horizontalScale,
                    ),
                )
            } else {
                // Single atomic undoable ReplaceTextEdit (even with OpenCV Inpaint patch!)
                val patchFile = if (sheet.backgroundMode == BackgroundRemovalMode.OPENCV_INPAINT) {
                    createInpaintedPatchFile(sheet.bounds)
                } else {
                    null
                }
                if (patchFile != null) {
                    trackedTempFiles.add(patchFile.absolutePath)
                }
                editSession.addEdit(
                    ReplaceTextEdit(
                        pageIndex = sheet.pageIndex,
                        bounds = sheet.bounds,
                        originalText = sheet.originalText,
                        newText = newText,
                        fontMatchId = sheet.selectedFontId,
                        fontSizePt = sheet.fontSizePt,
                        textColorArgb = sheet.textColorArgb,
                        backgroundColorArgb = sheet.backgroundColorArgb,
                        isBold = sheet.isBold,
                        isItalic = sheet.isItalic,
                        widthScale = sheet.horizontalScale,
                        rotationDegrees = sheet.rotationDegrees,
                        useComplexShaping = wantsShaping,
                        letterSpacingPt = sheet.letterSpacingPt,
                        alignment = pdfAlignment,
                        inpaintedPatchPath = patchFile?.absolutePath,
                        originalFontName = sheet.originalFontName,
                        useOriginalPdfFont = !sheet.isFontFamilyManuallyChanged,
                    ),
                )
            }

            // Optional API 31+ vector outline inspection readout off the Main thread
            val api31Hint = if (sheet.useVectorOutlineApi31 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && newText.isNotBlank()) {
                withContext(Dispatchers.Default) {
                    val tf = fontRegistry.resolveTypeface(sheet.selectedFontId)
                    val info = runCatching {
                        IndicTextShaper.inspectShapedRunApi31(newText, tf, sheet.fontSizePt)
                    }.getOrNull()
                    if (info != null) " (${info.glyphCount} shaped glyphs)" else ""
                }
            } else {
                ""
            }

            syncSessionState(
                snackbar = if (sheet.isAddNewMode) "Added text$api31Hint" else "Queued replacement$api31Hint",
                closeSheet = true,
            )
        }
    }

    fun addInkStroke(pointsPt: List<PdfPoint>, strokeWidthPt: Float = 2.5f) {
        if (pointsPt.size < 2) return
        val state = _uiState.value
        editSession.addEdit(
            InkAnnotationEdit(
                pageIndex = state.currentPageIndex,
                points = pointsPt,
                strokeColorArgb = state.inkColorArgb,
                strokeWidthPt = strokeWidthPt,
            ),
        )
        syncSessionState()
    }

    fun addHighlightRect(rectPt: PdfRect) {
        if (rectPt.width < 4f || rectPt.height < 4f) return
        val state = _uiState.value
        editSession.addEdit(
            HighlightEdit(
                pageIndex = state.currentPageIndex,
                bounds = rectPt,
                colorArgb = state.highlightColorArgb,
            ),
        )
        syncSessionState()
    }

    fun addRedactRect(rectPt: PdfRect, label: String? = null) {
        if (rectPt.width < 4f || rectPt.height < 4f) return
        val state = _uiState.value
        editSession.addEdit(
            RedactEdit(
                pageIndex = state.currentPageIndex,
                bounds = rectPt,
                fillColorArgb = Color.BLACK,
                label = label,
            ),
        )
        syncSessionState()
    }

    fun setInkColor(argb: Int) {
        _uiState.update { it.copy(inkColorArgb = argb) }
    }

    fun setHighlightColor(argb: Int) {
        _uiState.update { it.copy(highlightColorArgb = argb) }
    }

    fun undo() {
        val popped = editSession.undo() ?: return
        syncSessionState(snackbar = "Undid ${popped::class.simpleName?.removeSuffix("Edit")}")
    }

    fun redo() {
        val restored = editSession.redo() ?: return
        syncSessionState(snackbar = "Redid ${restored::class.simpleName?.removeSuffix("Edit")}")
    }

    // ---- Signature Pad ----

    fun openSignaturePad() {
        _uiState.update { it.copy(showSignaturePad = true) }
    }

    fun closeSignaturePad() {
        _uiState.update { it.copy(showSignaturePad = false) }
    }

    fun placeSignatureStamp(
        strokes: List<List<Offset>>,
        canvasSize: IntSize,
        colorArgb: Int,
        strokeWidthPx: Float,
    ) {
        if (strokes.isEmpty()) return
        val state = _uiState.value
        viewModelScope.launch {
            val rendered = withContext(Dispatchers.IO) {
                var minX = Float.POSITIVE_INFINITY
                var minY = Float.POSITIVE_INFINITY
                var maxX = Float.NEGATIVE_INFINITY
                var maxY = Float.NEGATIVE_INFINITY
                strokes.forEach { pts ->
                    pts.forEach { pt ->
                        if (pt.x < minX) minX = pt.x
                        if (pt.y < minY) minY = pt.y
                        if (pt.x > maxX) maxX = pt.x
                        if (pt.y > maxY) maxY = pt.y
                    }
                }
                if (!minX.isFinite() || !minY.isFinite()) return@withContext null

                val pad = strokeWidthPx * 1.5f + 8f
                val cropL = floor(minX - pad).coerceAtLeast(0f)
                val cropT = floor(minY - pad).coerceAtLeast(0f)
                val cropR = ceil(maxX + pad).coerceAtLeast(cropL + strokeWidthPx + 4f)
                val cropB = ceil(maxY + pad).coerceAtLeast(cropT + strokeWidthPx + 4f)
                val cropW = (cropR - cropL).coerceAtLeast(16f)
                val cropH = (cropB - cropT).coerceAtLeast(16f)

                val scale = (if (cropW < 300f) 2f else 1.5f).coerceAtMost(1200f / max(cropW, cropH))
                val bmpW = (cropW * scale).roundToInt().coerceIn(32, 1600)
                val bmpH = (cropH * scale).roundToInt().coerceIn(32, 1600)

                val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = colorArgb
                    style = Paint.Style.STROKE
                    strokeWidth = strokeWidthPx * scale
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                }
                val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = colorArgb
                    style = Paint.Style.FILL
                }
                for (pts in strokes) {
                    if (pts.isEmpty()) continue
                    if (pts.size == 1) {
                        canvas.drawCircle(
                            (pts.first().x - cropL) * scale,
                            (pts.first().y - cropT) * scale,
                            (strokeWidthPx * scale) * 0.5f,
                            dotPaint,
                        )
                    } else {
                        val path = Path().apply {
                            moveTo((pts.first().x - cropL) * scale, (pts.first().y - cropT) * scale)
                            for (i in 1 until pts.size - 1) {
                                val midX = (((pts[i].x + pts[i + 1].x) * 0.5f) - cropL) * scale
                                val midY = (((pts[i].y + pts[i + 1].y) * 0.5f) - cropT) * scale
                                quadTo((pts[i].x - cropL) * scale, (pts[i].y - cropT) * scale, midX, midY)
                            }
                            lineTo((pts.last().x - cropL) * scale, (pts.last().y - cropT) * scale)
                        }
                        canvas.drawPath(path, strokePaint)
                    }
                }
                val file = storageManager.createTempFile("sig_", "png", subDir = "pdfeditor")
                FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bmp.recycle()
                Triple(file, bmpW, bmpH)
            } ?: return@launch

            val (outFile, bmpW, bmpH) = rendered
            trackedTempFiles.add(outFile.absolutePath)

            // Aspect-preserving clamp inside maxBoxW x maxBoxH
            val maxBoxW = (state.pageWidthPt * 0.34f).coerceIn(60f, 220f)
            val maxBoxH = (state.pageHeightPt * 0.16f).coerceIn(36f, 120f)
            val aspect = bmpW.toFloat() / bmpH.coerceAtLeast(1).toFloat()
            val (stampW, stampH) = if (aspect >= (maxBoxW / maxBoxH)) {
                val w = maxBoxW
                val h = (w / aspect).coerceAtLeast(12f)
                w to h
            } else {
                val h = maxBoxH
                val w = (h * aspect).coerceAtLeast(12f)
                w to h
            }
            val cx = state.pageWidthPt * 0.5f
            val bottom = state.pageHeightPt * 0.14f
            editSession.addEdit(
                AddImageEdit(
                    pageIndex = state.currentPageIndex,
                    bounds = PdfRect(
                        left = cx - stampW * 0.5f,
                        bottom = bottom,
                        right = cx + stampW * 0.5f,
                        top = bottom + stampH,
                    ),
                    imagePath = outFile.absolutePath,
                    opacity = 1f,
                ),
            )
            _uiState.update { it.copy(showSignaturePad = false) }
            syncSessionState(snackbar = "Signature stamp added to page ${state.currentPageIndex + 1}")
        }
    }

    // ---- Search & Replace ----

    fun openSearchReplace() {
        _uiState.update { it.copy(showSearchReplace = true) }
        recomputeSearchMatchCount()
    }

    fun closeSearchReplace() {
        _uiState.update { it.copy(showSearchReplace = false) }
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        recomputeSearchMatchCount()
    }

    fun updateReplaceQuery(query: String) {
        _uiState.update { it.copy(replaceQuery = query) }
    }

    fun updateSearchCaseSensitive(enabled: Boolean) {
        _uiState.update { it.copy(searchCaseSensitive = enabled) }
        recomputeSearchMatchCount()
    }

    private fun recomputeSearchMatchCount() {
        val snapshot = _uiState.value
        val query = snapshot.searchQuery
        if (query.isEmpty()) {
            _uiState.update { it.copy(searchMatchCount = 0) }
            return
        }
        searchCountJob?.cancel()
        searchCountJob = viewModelScope.launch {
            val count = withContext(Dispatchers.Default) {
                countSearchMatchesInternal(
                    nativeRunsByPage = snapshot.nativeRunsByPage,
                    ocrLinesByPage = snapshot.ocrLinesByPage,
                    query = query,
                    caseSensitive = snapshot.searchCaseSensitive,
                )
            }
            _uiState.update { it.copy(searchMatchCount = count) }
        }
    }

    fun countSearchMatches(query: String, caseSensitive: Boolean): Int {
        val state = _uiState.value
        return countSearchMatchesInternal(state.nativeRunsByPage, state.ocrLinesByPage, query, caseSensitive)
    }

    private fun countSearchMatchesInternal(
        nativeRunsByPage: Map<Int, List<PdfTextRun>>,
        ocrLinesByPage: Map<Int, List<DetectedOcrLine>>,
        query: String,
        caseSensitive: Boolean,
    ): Int {
        if (query.isEmpty()) return 0
        var total = 0
        val allPages = nativeRunsByPage.keys + ocrLinesByPage.keys
        for (p in allPages) {
            val natives = nativeRunsByPage[p].orEmpty()
            val ocrs = ocrLinesByPage[p].orEmpty()
            total += natives.count { containsIndicSafe(it.text, query, caseSensitive) }
            total += ocrs.count { ocr ->
                !overlapsAnyNativeRun(ocr.bounds, natives) && containsIndicSafe(ocr.text, query, caseSensitive)
            }
        }
        return total
    }

    fun replaceAllMatches() {
        val state = _uiState.value
        val query = state.searchQuery
        val replacement = state.replaceQuery
        val path = state.sourceFilePath ?: return
        if (query.isEmpty()) {
            _uiState.update { it.copy(snackbarMessage = "Enter text to search for.") }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, progressMessage = "Searching all pages…") }
            try {
                val (updatedNative, updatedOcr, newEdits) = withContext(Dispatchers.IO) {
                    val file = File(path)
                    val allNative = state.nativeRunsByPage.toMutableMap()
                    val missingPages = (0 until state.pageCount).filter { !allNative.containsKey(it) }
                    if (missingPages.isNotEmpty()) {
                        PDDocument.load(file).use { doc ->
                            for (p in missingPages) {
                                currentCoroutineContext().ensureActive()
                                allNative[p] = runCatching { PdfTextInspector.inspectPage(doc, p) }.getOrDefault(emptyList())
                            }
                        }
                    }

                    val nextNative = allNative.toMutableMap()
                    val nextOcr = state.ocrLinesByPage.toMutableMap()
                    val editsToAdd = mutableListOf<ReplaceTextEdit>()

                    for ((pageIdx, runs) in allNative) {
                        currentCoroutineContext().ensureActive()
                        val modifiedRuns = runs.map { run ->
                            if (containsIndicSafe(run.text, query, state.searchCaseSensitive)) {
                                val updated = replaceIndicSafe(run.text, query, replacement, state.searchCaseSensitive)
                                val script = FontMatcherEngine.detectScript(updated)
                                editsToAdd.add(
                                    ReplaceTextEdit(
                                        pageIndex = pageIdx,
                                        bounds = run.bounds,
                                        originalText = run.text,
                                        newText = updated,
                                        fontMatchId = run.fontMatch.matchedFont.id,
                                        fontSizePt = run.effectiveFontSizePt,
                                        textColorArgb = run.colorArgb,
                                        backgroundColorArgb = Color.WHITE,
                                        isBold = run.isBold,
                                        isItalic = run.isItalic,
                                        widthScale = run.fontMatch.horizontalScale,
                                        rotationDegrees = run.rotationDegrees,
                                        useComplexShaping = script.requiresComplexShaping,
                                        originalFontName = run.rawFontName,
                                        useOriginalPdfFont = true,
                                    ),
                                )
                                run.copy(text = updated)
                            } else {
                                run
                            }
                        }
                        nextNative[pageIdx] = modifiedRuns
                    }

                    for ((pageIdx, ocrLines) in state.ocrLinesByPage) {
                        currentCoroutineContext().ensureActive()
                        val pageNatives = allNative[pageIdx].orEmpty()
                        val modifiedOcr = ocrLines.map { line ->
                            if (!overlapsAnyNativeRun(line.bounds, pageNatives) &&
                                containsIndicSafe(line.text, query, state.searchCaseSensitive)
                            ) {
                                val updated = replaceIndicSafe(line.text, query, replacement, state.searchCaseSensitive)
                                val script = FontMatcherEngine.detectScript(updated)
                                val match = FontMatcherEngine.match(FontMatchQuery(textSample = updated))
                                editsToAdd.add(
                                    ReplaceTextEdit(
                                        pageIndex = pageIdx,
                                        bounds = line.bounds,
                                        originalText = line.text,
                                        newText = updated,
                                        fontMatchId = match.matchedFont.id,
                                        fontSizePt = (line.bounds.height * 0.78f).coerceIn(8f, 48f),
                                        textColorArgb = Color.BLACK,
                                        backgroundColorArgb = Color.WHITE,
                                        isBold = match.isBold,
                                        isItalic = match.isItalic,
                                        useComplexShaping = script.requiresComplexShaping,
                                        originalFontName = null,
                                        useOriginalPdfFont = false,
                                    ),
                                )
                                line.copy(text = updated)
                            } else {
                                line
                            }
                        }
                        nextOcr[pageIdx] = modifiedOcr
                    }
                    Triple(nextNative, nextOcr, editsToAdd)
                }

                newEdits.forEach { editSession.addEdit(it) }

                _uiState.update {
                    it.copy(
                        nativeRunsByPage = updatedNative,
                        ocrLinesByPage = updatedOcr,
                        isLoading = false,
                        progressMessage = null,
                        showSearchReplace = false,
                    )
                }
                recomputeSearchMatchCount()
                syncSessionState(
                    snackbar = if (newEdits.isNotEmpty()) {
                        "Replaced ${newEdits.size} matching line${if (newEdits.size == 1) "" else "s"} across pages"
                    } else {
                        "No matches found for \"$query\""
                    },
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        progressMessage = null,
                        snackbarMessage = "Search & Replace failed: ${err.message ?: "unknown error"}",
                    )
                }
            }
        }
    }

    // ---- Page Manager ----

    fun openPageManager() {
        _uiState.update { it.copy(showPageManager = true, failedThumbnails = emptySet()) }
        loadAllThumbnails()
    }

    fun closePageManager() {
        thumbnailsJob?.cancel()
        thumbnailsJob = null
        _thumbnails.value = emptyMap()
        _uiState.update { it.copy(showPageManager = false, failedThumbnails = emptySet()) }
    }

    private fun loadAllThumbnails() {
        val state = _uiState.value
        val path = state.sourceFilePath ?: return
        val pageCount = state.pageCount
        val file = File(path)
        thumbnailsJob?.cancel()
        _thumbnails.value = emptyMap()
        _uiState.update { it.copy(failedThumbnails = emptySet()) }

        thumbnailsJob = viewModelScope.launch {
            val map = LinkedHashMap<Int, Bitmap>()
            val failed = mutableSetOf<Int>()
            for (p in 0 until pageCount) {
                currentCoroutineContext().ensureActive()
                val bmp = withContext(Dispatchers.IO) {
                    runCatching { rendererPool.renderPageAtWidth(file, p, targetWidthPx = 220) }.getOrNull()
                }
                if (bmp != null) {
                    map[p] = bmp
                    _thumbnails.value = HashMap(map)
                } else {
                    failed.add(p)
                    _uiState.update { it.copy(failedThumbnails = failed.toSet()) }
                }
            }
        }
    }

    fun movePage(pageIndex: Int, delta: Int) {
        val count = _uiState.value.pageCount
        val target = pageIndex + delta
        if (target !in 0 until count) return
        val order = (0 until count).toMutableList()
        val moved = order.removeAt(pageIndex)
        order.add(target, moved)
        applyStructuralOperation("Reordering pages…") { src, out ->
            PdfPageOperations.reorderPages(src, order, out)
        }
    }

    fun rotatePage(pageIndex: Int, degreesDelta: Int = 90) {
        applyStructuralOperation("Rotating page ${pageIndex + 1}…") { src, out ->
            PdfPageOperations.rotatePages(src, degreesDelta, out, pageIndices = setOf(pageIndex))
        }
    }

    fun duplicatePage(pageIndex: Int) {
        val count = _uiState.value.pageCount
        val order = mutableListOf<Int>()
        for (i in 0 until count) {
            order.add(i)
            if (i == pageIndex) order.add(i)
        }
        applyStructuralOperation("Duplicating page ${pageIndex + 1}…") { src, out ->
            PdfPageOperations.extractPages(src, order, out)
        }
    }

    fun deletePage(pageIndex: Int) {
        val count = _uiState.value.pageCount
        if (count <= 1) {
            _uiState.update { it.copy(snackbarMessage = "A PDF must have at least one page.") }
            return
        }
        applyStructuralOperation("Deleting page ${pageIndex + 1}…") { src, out ->
            PdfPageOperations.deletePages(src, setOf(pageIndex), out)
        }
    }

    fun insertImagesAsPages(uris: List<Uri>) {
        if (uris.isEmpty()) return
        applyStructuralOperation("Inserting ${uris.size} image page(s)…") { src, out ->
            val tempImgFiles = mutableListOf<File>()
            var tempPdf: File? = null
            try {
                for (uri in uris) {
                    currentCoroutineContext().ensureActive()
                    val imgFile = storageManager.createTempFile("ins_img_", storageManager.guessExtension(uri), subDir = "pdfeditor")
                    val copied = runCatching { storageManager.copyUriToFile(uri, imgFile) }.isSuccess
                    if (copied && imgFile.length() > 0L) {
                        tempImgFiles.add(imgFile)
                    } else {
                        runCatching { imgFile.delete() }
                    }
                }
                if (tempImgFiles.isEmpty()) {
                    src.copyTo(out, overwrite = true)
                } else {
                    val inputs = tempImgFiles.map { ImagePageInput(imageFile = it) }
                    val createdPdf = storageManager.createTempFile("img_pages_", "pdf", subDir = "pdfeditor")
                    tempPdf = createdPdf
                    PdfPageOperations.imagesToPdf(inputs, createdPdf)
                    PdfPageOperations.mergePdfs(listOf(src, createdPdf), out)
                }
            } finally {
                tempImgFiles.forEach { runCatching { it.delete() } }
                tempPdf?.let { runCatching { it.delete() } }
            }
            out
        }
    }

    fun insertPdfPages(uri: Uri) {
        applyStructuralOperation("Appending PDF pages…") { src, out ->
            val incoming = storageManager.createTempFile("merge_in_", "pdf", subDir = "pdfeditor")
            try {
                storageManager.copyUriToFile(uri, incoming)
                validatePdfFile(incoming)
                PdfPageOperations.mergePdfs(listOf(src, incoming), out)
            } finally {
                runCatching { incoming.delete() }
            }
            out
        }
    }

    private fun applyStructuralOperation(
        message: String,
        operation: suspend (source: File, output: File) -> File,
    ) {
        val currentPath = _uiState.value.sourceFilePath ?: return
        thumbnailsJob?.cancel()
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, progressMessage = message) }
            var flushedFile: File? = null
            var nextWorkFile: File? = null
            try {
                val (nextFile, newCount) = withContext(Dispatchers.IO) {
                    val baseSource = File(currentPath)
                    val flushedSource = if (editSession.isDirty) {
                        val flattened = storageManager.createTempFile("flushed_", "pdf", subDir = "pdfeditor")
                        flushedFile = flattened
                        editApplier.applyAndSave(editSession, flattened, indicPatchDpi = 300)
                    } else {
                        baseSource
                    }
                    val targetFile = storageManager.createTempFile("struct_", "pdf", subDir = "pdfeditor")
                    nextWorkFile = targetFile
                    operation(flushedSource, targetFile)
                    rendererPool.evictFile(baseSource)
                    val pages = rendererPool.getPageCount(targetFile)
                    if (pages <= 0) throw IllegalStateException("Resulting PDF has no pages.")
                    targetFile to pages
                }

                flushedFile?.let { deleteTempFileAsync(it.absolutePath) }
                if (currentPath != nextFile.absolutePath) {
                    deleteTempFileAsync(currentPath)
                }
                trackedTempFiles.add(nextFile.absolutePath)

                editSession = PdfEditSession(sourcePdfPath = nextFile.absolutePath)
                _embeddedTypefaces.value = emptyMap()
                extractedMissingFonts.clear()
                val safePage = _uiState.value.currentPageIndex.coerceIn(0, (newCount - 1).coerceAtLeast(0))
                _uiState.update {
                    it.copy(
                        sourceFilePath = nextFile.absolutePath,
                        pageCount = newCount,
                        currentPageIndex = safePage,
                        nativeRunsByPage = emptyMap(),
                        ocrLinesByPage = emptyMap(),
                        edits = emptyList(),
                        canUndo = false,
                        canRedo = false,
                        isDirty = false,
                        isLoading = false,
                        progressMessage = null,
                        snackbarMessage = "Updated pages ($newCount total)",
                    )
                }
                loadCurrentPage(safePage)
                if (_uiState.value.showPageManager) {
                    loadAllThumbnails()
                }
            } catch (ce: CancellationException) {
                flushedFile?.let { runCatching { it.delete() } }
                nextWorkFile?.let { runCatching { it.delete() } }
                throw ce
            } catch (err: Throwable) {
                flushedFile?.let { runCatching { it.delete() } }
                nextWorkFile?.let { runCatching { it.delete() } }
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        progressMessage = null,
                        snackbarMessage = "Page operation failed: ${toReadablePdfError(err)}",
                    )
                }
            }
        }
    }

    // ---- Export / Save ----

    fun exportPdf(onSaved: (() -> Unit)? = null) {
        val state = _uiState.value
        val srcPath = state.sourceFilePath ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isExporting = true, progressMessage = "Applying edits & exporting PDF…") }
            try {
                val info = withContext(Dispatchers.IO) {
                    val baseName = (state.displayName ?: "edited_document")
                        .removeSuffix(".pdf")
                        .removeSuffix(".PDF")
                    val outFile = storageManager.createOutputFile("${baseName}_edited", "pdf")
                    val patchDpi = defaultDpi.coerceIn(200, 450)
                    if (editSession.isDirty) {
                        editApplier.applyAndSave(
                            sourcePdfFile = File(srcPath),
                            edits = editSession.edits,
                            outputFile = outFile,
                            indicPatchDpi = patchDpi,
                        )
                    } else {
                        File(srcPath).copyTo(outFile, overwrite = true)
                    }
                    val shareUri = storageManager.getUriForFile(outFile)
                    runCatching {
                        recentFileRepository.add(
                            RecentFile(
                                title = outFile.name,
                                path = outFile.absolutePath,
                                mimeType = "application/pdf",
                                sizeBytes = outFile.length(),
                                originalSizeBytes = File(srcPath).length(),
                                toolOrigin = ToolOrigin.PDF_EDITOR,
                                pageCount = state.pageCount,
                            ),
                        )
                    }
                    ExportedPdfInfo(
                        filePath = outFile.absolutePath,
                        fileName = outFile.name,
                        sizeBytes = outFile.length(),
                        savedToDownloads = false,
                        shareUri = shareUri,
                    )
                }
                editSession.markSaved()
                val snapshot = editSession.state
                _uiState.update {
                    it.copy(
                        isDirty = snapshot.isDirty,
                        isExporting = false,
                        progressMessage = null,
                        exportedInfo = if (onSaved == null) info else null,
                        snackbarMessage = "Exported ${info.fileName}",
                    )
                }
                onSaved?.invoke()
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                _uiState.update {
                    it.copy(
                        isExporting = false,
                        progressMessage = null,
                        snackbarMessage = "Export failed: ${err.message ?: "unknown error"}",
                    )
                }
            }
        }
    }

    fun saveExportedToDownloads() {
        val info = _uiState.value.exportedInfo ?: return
        viewModelScope.launch {
            val file = File(info.filePath)
            val exists = withContext(Dispatchers.IO) { file.exists() }
            if (!exists) {
                _uiState.update { it.copy(snackbarMessage = "Exported file not found.") }
                return@launch
            }
            runCatching {
                storageManager.saveFileToMediaStore(
                    source = file,
                    displayName = file.name,
                    mimeType = "application/pdf",
                )
            }.onSuccess {
                _uiState.update { state ->
                    state.copy(
                        exportedInfo = state.exportedInfo?.copy(savedToDownloads = true),
                        snackbarMessage = "Saved to Downloads/PaperKit/${file.name}",
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(snackbarMessage = "Save failed: ${err.message}") }
            }
        }
    }

    fun dismissExportDialog() {
        _uiState.update { it.copy(exportedInfo = null) }
    }

    fun getFontCatalogGrouped() = FontMatcherEngine.catalog.groupBy { it.supportedScripts.first() }

    fun consumeSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    // ---- Internal Helpers ----

    private fun syncSessionState(snackbar: String? = null, closeSheet: Boolean = false) {
        val snapshot = editSession.state
        _uiState.update { state ->
            state.copy(
                edits = snapshot.edits,
                canUndo = snapshot.canUndo,
                canRedo = snapshot.canRedo,
                isDirty = snapshot.isDirty,
                activeTextSheet = if (closeSheet) null else state.activeTextSheet,
                draftTextSheetBeforeMatch = if (closeSheet) null else state.draftTextSheetBeforeMatch,
                snackbarMessage = snackbar ?: state.snackbarMessage,
            )
        }
    }

    private suspend fun sampleBackgroundForPdfRect(
        bounds: PdfRect,
        pageWidthPt: Float,
        pageHeightPt: Float,
    ): Pair<Int, Double> = withContext(Dispatchers.Default) {
        val bmp = _pageBitmap.value ?: return@withContext (Color.WHITE to 0.0)
        val rect = pdfRectToBitmapRect(bounds, pageWidthPt, pageHeightPt, bmp.width, bmp.height)
        val est = runCatching { ImageInpainter.estimateBorderBackground(bmp, rect, borderPx = 3) }.getOrNull()
        if (est != null) est.colorArgb to est.variance else (Color.WHITE to 0.0)
    }

    private data class OcrStyleResult(
        val inkColor: Int,
        val bgColor: Int,
        val bgVariance: Double,
        val fontMatch: org.paperkit.core.pdf.FontMatchResult,
        val estimatedSizePt: Float,
    )

    private suspend fun estimateOcrBlockStyle(
        line: DetectedOcrLine,
        pageWidthPt: Float,
        pageHeightPt: Float,
    ): OcrStyleResult = withContext(Dispatchers.Default) {
        val bmp = _pageBitmap.value
        if (bmp == null) {
            val match = FontMatcherEngine.match(FontMatchQuery(textSample = line.text))
            val fallbackSize = (line.bounds.height * 0.78f).coerceIn(8f, 48f)
            return@withContext OcrStyleResult(Color.BLACK, Color.WHITE, 0.0, match, fallbackSize)
        }
        val rect = pdfRectToBitmapRect(line.bounds, pageWidthPt, pageHeightPt, bmp.width, bmp.height)
        val appearance = runCatching { TextAppearanceEstimator.estimate(bmp, rect) }.getOrNull()
        val bgEst = runCatching { ImageInpainter.estimateBorderBackground(bmp, rect, borderPx = 3) }.getOrNull()

        val estimatedSizePt = if (appearance != null && bmp.height > 0) {
            ((appearance.capHeightPx / bmp.height.toFloat()) * pageHeightPt * 1.15f).coerceIn(7f, 72f)
        } else {
            (line.bounds.height * 0.78f).coerceIn(8f, 48f)
        }

        val match = FontMatcherEngine.match(
            FontMatchQuery(
                textSample = line.text,
                scannedStrokeRatio = appearance?.strokeWeightRatio,
                scannedSerifScore = appearance?.serifScore,
                scannedSlantDeg = appearance?.italicSlantDegrees,
                observedWidthPt = line.bounds.width,
                fontSizePt = estimatedSizePt,
            ),
        )
        OcrStyleResult(
            inkColor = appearance?.inkColorArgb ?: Color.BLACK,
            bgColor = bgEst?.colorArgb ?: appearance?.backgroundColorArgb ?: Color.WHITE,
            bgVariance = bgEst?.variance ?: 0.0,
            fontMatch = match,
            estimatedSizePt = estimatedSizePt,
        )
    }

    private suspend fun createInpaintedPatchFile(bounds: PdfRect): File? = withContext(Dispatchers.IO) {
        val bmp = _pageBitmap.value ?: return@withContext null
        val state = _uiState.value
        val rect = pdfRectToBitmapRect(bounds, state.pageWidthPt, state.pageHeightPt, bmp.width, bmp.height)
        runCatching {
            val cleanedFull = ImageInpainter.removeForegroundText(
                source = bmp,
                region = rect,
                borderPx = 4,
                forceTelea = true,
            )
            val crop = Bitmap.createBitmap(
                cleanedFull,
                rect.left.coerceIn(0, cleanedFull.width - 1),
                rect.top.coerceIn(0, cleanedFull.height - 1),
                rect.width().coerceIn(1, cleanedFull.width - rect.left.coerceAtLeast(0)),
                rect.height().coerceIn(1, cleanedFull.height - rect.top.coerceAtLeast(0)),
            )
            if (cleanedFull !== bmp) cleanedFull.recycle()
            val file = storageManager.createTempFile("inpaint_", "png", subDir = "pdfeditor")
            FileOutputStream(file).use { crop.compress(Bitmap.CompressFormat.PNG, 100, it) }
            crop.recycle()
            file
        }.getOrNull()
    }

    private fun pdfRectToBitmapRect(
        bounds: PdfRect,
        pageWidthPt: Float,
        pageHeightPt: Float,
        bmpW: Int,
        bmpH: Int,
    ): Rect {
        val l = ((bounds.left / pageWidthPt) * bmpW).roundToInt().coerceIn(0, bmpW - 1)
        val r = ((bounds.right / pageWidthPt) * bmpW).roundToInt().coerceIn(l + 1, bmpW)
        val t = (((pageHeightPt - bounds.top) / pageHeightPt) * bmpH).roundToInt().coerceIn(0, bmpH - 1)
        val b = (((pageHeightPt - bounds.bottom) / pageHeightPt) * bmpH).roundToInt().coerceIn(t + 1, bmpH)
        return Rect(l, t, r, b)
    }

    private fun computeSafeRenderDpi(pageW: Float, pageH: Float, requestedDpi: Int): Int {
        val maxPt = max(pageW, pageH).coerceAtLeast(1f)
        val maxAllowedDpi = ((2200f / maxPt) * 72f).toInt()
        return requestedDpi.coerceAtMost(maxAllowedDpi).coerceIn(96, 300)
    }

    private fun overlapsAnyNativeRun(ocrBounds: PdfRect, natives: List<PdfTextRun>): Boolean {
        val ocrArea = ocrBounds.width * ocrBounds.height
        if (ocrArea <= 0f) return false
        return natives.any { run ->
            val ix = (min(ocrBounds.right, run.bounds.right) - max(ocrBounds.left, run.bounds.left)).coerceAtLeast(0f)
            val iy = (min(ocrBounds.top, run.bounds.top) - max(ocrBounds.bottom, run.bounds.bottom)).coerceAtLeast(0f)
            val interArea = ix * iy
            interArea / ocrArea >= 0.35f
        }
    }

    private fun containsIndicSafe(haystack: String, needle: String, caseSensitive: Boolean): Boolean {
        val normHay = Normalizer.normalize(haystack, Normalizer.Form.NFC)
        val normNeedle = Normalizer.normalize(needle, Normalizer.Form.NFC)
        return normHay.contains(normNeedle, ignoreCase = !caseSensitive)
    }

    private fun replaceIndicSafe(
        source: String,
        needle: String,
        replacement: String,
        caseSensitive: Boolean,
    ): String {
        val normSrc = Normalizer.normalize(source, Normalizer.Form.NFC)
        val normNeedle = Normalizer.normalize(needle, Normalizer.Form.NFC)
        val normRepl = Normalizer.normalize(replacement, Normalizer.Form.NFC)
        if (caseSensitive) return normSrc.replace(normNeedle, normRepl)
        val regex = Regex(Regex.escape(normNeedle), RegexOption.IGNORE_CASE)
        return regex.replace(normSrc) { normRepl }
    }

    private fun EditorTextAlignment.toPdfAlignment(): TextEditAlignment = when (this) {
        EditorTextAlignment.LEFT -> TextEditAlignment.LEFT
        EditorTextAlignment.CENTER -> TextEditAlignment.CENTER
        EditorTextAlignment.RIGHT -> TextEditAlignment.RIGHT
    }

    private fun validatePdfFile(file: File) {
        if (!file.exists() || file.length() <= 0L) {
            throw IllegalArgumentException("PDF file is empty.")
        }
        val header = ByteArray(1024)
        val read = FileInputStream(file).use { it.read(header) }
        if (read < 5) {
            throw IllegalArgumentException("File is too small to be a valid PDF.")
        }
        val headerStr = String(header, 0, read, Charsets.US_ASCII)
        if (!headerStr.contains("%PDF-")) {
            throw IllegalArgumentException("Selected file is not a valid PDF document.")
        }
    }

    private fun toReadablePdfError(err: Throwable): String {
        val msg = err.message.orEmpty()
        return when {
            err is SecurityException ||
                msg.contains("password", ignoreCase = true) ||
                msg.contains("encrypt", ignoreCase = true) ->
                "Password-protected PDFs are not supported."
            else -> msg.ifBlank { "Corrupted or unreadable PDF file." }
        }
    }

    private fun stripSubsetPrefix(rawFontName: String): String =
        if (rawFontName.length > 7 && rawFontName[6] == '+' && rawFontName.substring(0, 6).all { it in 'A'..'Z' }) {
            rawFontName.substring(7)
        } else {
            rawFontName
        }

    private fun prewarmEmbeddedFontsForPage(pageIndex: Int, runs: List<PdfTextRun>) {
        val uniqueNames = runs.map { it.rawFontName }.filter { it.isNotBlank() }.distinct()
        if (uniqueNames.isEmpty()) return
        fontPrewarmJob?.cancel()
        fontPrewarmJob = viewModelScope.launch {
            for (name in uniqueNames) {
                currentCoroutineContext().ensureActive()
                ensureEmbeddedTypeface(pageIndex, name)
            }
        }
    }

    private suspend fun ensureEmbeddedTypeface(
        pageIndex: Int,
        rawFontName: String?,
    ): Typeface? {
        if (rawFontName.isNullOrBlank()) return null
        val cleanName = stripSubsetPrefix(rawFontName)
        val existing = _embeddedTypefaces.value[cleanName] ?: _embeddedTypefaces.value[rawFontName]
        if (existing != null) return existing
        val srcPath = _uiState.value.sourceFilePath ?: return null
        val missingKey = "$pageIndex:$cleanName"
        if (missingKey in extractedMissingFonts) return null

        val pdfFile = File(srcPath)
        val loaded = withContext(Dispatchers.IO) {
            if (!pdfFile.exists()) return@withContext null
            val outDir = File(appContext.cacheDir, "embedded_fonts/${pdfFile.nameWithoutExtension}").apply { mkdirs() }
            trackedFontDirs.add(outDir.absolutePath)
            val fontFile = runCatching {
                PdfEmbeddedFontSupport.extractEmbeddedFontFile(
                    pdfFile = pdfFile,
                    pageIndex = pageIndex,
                    fontBaseName = cleanName,
                    outputDir = outDir,
                )
            }.getOrNull() ?: return@withContext null
            runCatching { Typeface.createFromFile(fontFile) }.getOrNull()
        }

        if (loaded == null) {
            extractedMissingFonts.add(missingKey)
            return null
        }

        _embeddedTypefaces.update { cur ->
            cur + (rawFontName to loaded) + (cleanName to loaded)
        }
        return loaded
    }

    private fun deleteTempFileAsync(path: String) {
        trackedTempFiles.remove(path)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { File(path).delete() }
        }
    }

    override fun onCleared() {
        super.onCleared()
        openPdfJob?.cancel()
        loadPageJob?.cancel()
        ocrJob?.cancel()
        thumbnailsJob?.cancel()
        searchCountJob?.cancel()
        fontPrewarmJob?.cancel()
        val filesToDelete = synchronized(trackedTempFiles) {
            val copy = trackedTempFiles.toList()
            trackedTempFiles.clear()
            copy
        }
        val fontDirsToDelete = synchronized(trackedFontDirs) {
            val copy = trackedFontDirs.toList()
            trackedFontDirs.clear()
            copy
        }
        Thread {
            runCatching { paddleEngine.close() }
            runCatching { rendererPool.close() }
            filesToDelete.forEach { path ->
                runCatching { File(path).delete() }
            }
            fontDirsToDelete.forEach { dirPath ->
                runCatching { File(dirPath).deleteRecursively() }
            }
        }.apply {
            isDaemon = true
            name = "pdfeditor-cleanup"
            start()
        }
    }

    class Factory(
        private val context: Context,
        private val storageManager: StorageManager,
        private val recentFileRepository: RecentFileRepository,
        private val defaultDpi: Int,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return PdfEditorViewModel(
                appContext = context.applicationContext,
                storageManager = storageManager,
                recentFileRepository = recentFileRepository,
                defaultDpi = defaultDpi,
            ) as T
        }
    }
}
