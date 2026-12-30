package org.paperkit.feature.scanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.paperkit.core.common.RecentFile
import org.paperkit.core.common.RecentFileRepository
import org.paperkit.core.common.StorageManager
import org.paperkit.core.common.ToolOrigin
import org.paperkit.core.imaging.DocumentCornerSorter
import org.paperkit.core.imaging.DocumentEdgeDetector
import org.paperkit.core.imaging.DocumentEnhancer
import org.paperkit.core.imaging.DocumentQuad
import org.paperkit.core.imaging.EnhancementFilter
import org.paperkit.core.imaging.EnhancementParams
import org.paperkit.core.imaging.PerspectiveWarper
import org.paperkit.core.ocr.CompositeOcrEngine
import org.paperkit.core.ocr.MissingModelPackException
import org.paperkit.core.ocr.OcrPackManager
import org.paperkit.core.ocr.OcrScript
import org.paperkit.core.ocr.PaddleOnnxOcrEngine
import org.paperkit.core.ocr.TesseractFallbackEngine
import org.paperkit.core.pdf.FontRegistry
import org.paperkit.core.pdf.ImagePageInput
import org.paperkit.core.pdf.PdfBoxInitializer
import org.paperkit.core.pdf.PdfPageOperations
import org.paperkit.core.pdf.SearchableTextLine
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

/**
 * Coordinates the 4-step offline document scanning pipeline:
 * Camera capture / Gallery import → Corner Adjust → Enhance Filters → Multi-page Review & Export.
 */
class ScannerViewModel(
    appContext: Context,
    private val storageManager: StorageManager,
    private val recentFileRepository: RecentFileRepository,
    private val defaultDpi: Int = 300,
    initialUri: Uri? = null,
) : ViewModel() {

    private val context: Context = appContext.applicationContext
    private val edgeDetector = DocumentEdgeDetector()
    private val liveEdgeDetector = DocumentEdgeDetector(maxDetectionDimension = 420)
    private val quadSmoother = DocumentCornerSorter.QuadEmaSmoother(alpha = 0.35f)
    private val ocrPackManager = OcrPackManager(context)
    private val paddleEngine = PaddleOnnxOcrEngine(ocrPackManager)
    private val tesseractEngine = TesseractFallbackEngine(ocrPackManager)
    private val ocrEngine = CompositeOcrEngine(paddleEngine, tesseractEngine)
    private val fontRegistry = FontRegistry(context)

    private val _uiState = MutableStateFlow(ScannerUiState())
    val uiState: StateFlow<ScannerUiState> = _uiState.asStateFlow()

    private val _autoCaptureEvents = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val autoCaptureEvents: SharedFlow<Unit> = _autoCaptureEvents.asSharedFlow()

    private val rotateMutex = Mutex()
    private var previewEnhanceJob: Job? = null
    private var lastStableQuad: DocumentQuad? = null
    private var stableSinceMs: Long = 0L
    private var lastAutoCaptureMs: Long = 0L
    private var lastHandledInitialUri: Uri? = null

    init {
        refreshOcrAvailability()
        handleInitialUri(initialUri)
    }

    fun handleInitialUri(uri: Uri?) {
        if (uri == null || uri == lastHandledInitialUri) return
        lastHandledInitialUri = uri

        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        val pathLower = uri.toString().lowercase(Locale.ROOT)
        val isPdf = mime == "application/pdf" || pathLower.endsWith(".pdf")
        if (isPdf) {
            _uiState.update {
                it.copy(
                    statusMessage = "PDF files open in PDF Editor rather than Document Scanner.",
                )
            }
            return
        }
        importGalleryImages(listOf(uri))
    }

    fun refreshOcrAvailability() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { ocrPackManager.ensureBundledAssetsExtracted() }
            val availability = OcrScript.entries.associateWith { script ->
                ocrEngine.isScriptAvailable(script)
            }
            _uiState.update { it.copy(ocrPackAvailability = availability) }
        }
    }

    // -------------------------------------------------------------------------
    // Camera / Live Edge Detection / Gallery Import
    // -------------------------------------------------------------------------

    fun cycleFlashMode() {
        _uiState.update { it.copy(flashMode = it.flashMode.next()) }
    }

    fun toggleAutoCapture() {
        lastStableQuad = null
        stableSinceMs = 0L
        lastAutoCaptureMs = 0L
        _uiState.update {
            it.copy(
                autoCaptureEnabled = !it.autoCaptureEnabled,
                autoCaptureProgress = 0f,
            )
        }
    }

    fun setCapturing(capturing: Boolean) {
        _uiState.update { it.copy(isCapturing = capturing) }
    }

    private fun resetStabilityTracker() {
        quadSmoother.reset()
        lastStableQuad = null
        stableSinceMs = 0L
    }

    /**
     * Called from CameraX `ImageAnalysis` background thread. Computes a smoothed
     * normalized `[0..1]` document quad and drives auto-capture stability tracking.
     */
    fun analyzeLiveFrame(bitmap: Bitmap) {
        val stateBefore = _uiState.value
        if (stateBefore.step != ScannerStep.CAMERA || stateBefore.isCapturing || stateBefore.isProcessing) {
            resetStabilityTracker()
            return
        }

        val result = liveEdgeDetector.detect(bitmap)

        // Re-check state after blocking detect() to prevent stale updates/auto-capture
        val stateAfter = _uiState.value
        if (stateAfter.step != ScannerStep.CAMERA || stateAfter.isCapturing || stateAfter.isProcessing) {
            resetStabilityTracker()
            return
        }

        if (!result.detected) {
            resetStabilityTracker()
            _uiState.update {
                it.copy(
                    liveQuad = null,
                    liveQuadDetected = false,
                    autoCaptureProgress = 0f,
                )
            }
            return
        }

        val normalized = result.quad
            .normalized(bitmap.width.toFloat(), bitmap.height.toFloat())
            .clamped(1f, 1f)
        val smoothed = quadSmoother.update(normalized, 1f, 1f)

        var progress = 0f
        var shouldTriggerCapture = false
        if (stateAfter.autoCaptureEnabled) {
            val now = SystemClock.elapsedRealtime()
            val prevStable = lastStableQuad
            if (prevStable == null || DocumentCornerSorter.maxCornerDelta(prevStable, smoothed) > 0.032f) {
                lastStableQuad = smoothed
                stableSinceMs = now
                progress = 0.05f
            } else {
                val heldMs = now - stableSinceMs
                progress = (heldMs.toFloat() / AUTO_CAPTURE_HOLD_MS).coerceIn(0f, 1f)
                if (heldMs >= AUTO_CAPTURE_HOLD_MS && now - lastAutoCaptureMs > AUTO_CAPTURE_COOLDOWN_MS) {
                    lastAutoCaptureMs = now
                    stableSinceMs = now
                    progress = 1f
                    shouldTriggerCapture = true
                }
            }
        } else {
            lastStableQuad = null
            stableSinceMs = 0L
        }

        _uiState.update { current ->
            if (current.step != ScannerStep.CAMERA || current.isCapturing || current.isProcessing) {
                current
            } else {
                current.copy(
                    liveQuad = smoothed,
                    liveQuadDetected = true,
                    autoCaptureProgress = if (current.autoCaptureEnabled) progress else 0f,
                )
            }
        }

        val latest = _uiState.value
        if (shouldTriggerCapture &&
            latest.step == ScannerStep.CAMERA &&
            latest.autoCaptureEnabled &&
            !latest.isCapturing &&
            !latest.isProcessing
        ) {
            _autoCaptureEvents.tryEmit(Unit)
        }
    }

    fun onPhotoCaptured(file: File) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isCapturing = false,
                    isProcessing = true,
                    processingTitle = "Detecting document edges…",
                    processingMessage = null,
                    processingProgress = null,
                )
            }
            try {
                val result = withContext(Dispatchers.Default) {
                    val bitmap = withContext(Dispatchers.IO) {
                        storageManager.decodeBitmapSafely(file, maxDimensionPx = MAX_WORK_DIMENSION)
                    }
                    val normalizedCopy = withContext(Dispatchers.IO) {
                        val dst = storageManager.createTempFile("scan_raw_", "jpg", "scanner")
                        ScannerBitmapUtils.saveBitmap(bitmap, dst, quality = 95)
                        dst
                    }

                    val detection = edgeDetector.detect(bitmap)
                    val normQuad = detection.quad
                        .normalized(bitmap.width.toFloat(), bitmap.height.toFloat())
                        .clamped(1f, 1f)

                    val thumb = ScannerBitmapUtils.scaleDownIfNeeded(bitmap, THUMBNAIL_MAX_DIM)
                    val displayCopy = if (thumb === bitmap) {
                        bitmap.copy(Bitmap.Config.ARGB_8888, false)
                    } else {
                        bitmap
                    }
                    Triple(
                        ScannedPage(
                            originalPath = normalizedCopy.absolutePath,
                            quad = normQuad,
                            rotationDegrees = 0,
                            isEdgeDetected = detection.detected,
                        ),
                        displayCopy,
                        thumb,
                    )
                }

                // Clean up raw CameraX temp file
                withContext(Dispatchers.IO) { runCatching { file.delete() } }

                val (page, originalBitmap, thumb) = result
                val replaceIdx = _uiState.value.replacingPageIndex
                var replacedPage: ScannedPage? = null
                _uiState.update { current ->
                    val updatedPages = if (replaceIdx != null && replaceIdx in current.pages.indices) {
                        replacedPage = current.pages[replaceIdx]
                        current.pages.toMutableList().apply { set(replaceIdx, page) }
                    } else {
                        current.pages + page
                    }
                    val targetIdx = if (replaceIdx != null && replaceIdx in updatedPages.indices) {
                        replaceIdx
                    } else {
                        updatedPages.lastIndex
                    }
                    val cleanedThumbs = replacedPage?.let { current.pageThumbnails - it.id } ?: current.pageThumbnails
                    current.copy(
                        pages = updatedPages,
                        activePageIndex = targetIdx,
                        step = ScannerStep.CORNER_ADJUST,
                        activeOriginalBitmap = originalBitmap,
                        activeWarpedBitmap = null,
                        activePreviewBitmap = null,
                        enhancementDraft = null,
                        filterThumbnails = emptyMap(),
                        pageThumbnails = cleanedThumbs + (page.id to thumb),
                        thumbnailsVersion = current.thumbnailsVersion + 1,
                        returnToReviewAfterEdit = current.returnToReviewOnCameraBack || current.replacingPageIndex != null,
                        returnToReviewOnCameraBack = false,
                        replacingPageIndex = null,
                        isProcessing = false,
                        processingTitle = "",
                        liveQuad = null,
                        liveQuadDetected = false,
                        autoCaptureProgress = 0f,
                    )
                }
                replacedPage?.let { deletePageFilesAsync(it) }
            } catch (e: CancellationException) {
                clearProcessingState(resetCapturing = true)
                throw e
            } catch (t: Throwable) {
                withContext(Dispatchers.IO) { runCatching { file.delete() } }
                _uiState.update {
                    it.copy(
                        isCapturing = false,
                        isProcessing = false,
                        errorMessage = "Could not load captured photo: ${t.message}",
                    )
                }
            }
        }
    }

    fun onCaptureFailed(message: String) {
        _uiState.update {
            it.copy(
                isCapturing = false,
                errorMessage = "Capture failed: $message",
            )
        }
    }

    /**
     * Imports one or more images via the Android Photo Picker (SAF fallback).
     * - Single image: opens `CORNER_ADJUST` for exact edge tuning.
     * - Multiple images: auto-detects, warps, and applies default filter, then opens `REVIEW`.
     */
    fun importGalleryImages(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            if (uris.size == 1) {
                _uiState.update {
                    it.copy(
                        isProcessing = true,
                        processingTitle = "Importing image…",
                        processingMessage = null,
                        processingProgress = null,
                    )
                }
                var tempFile: File? = null
                try {
                    tempFile = withContext(Dispatchers.IO) {
                        storageManager.copyUriToFile(
                            uris.first(),
                            storageManager.createTempFile("scan_import_", "jpg", "scanner"),
                        )
                    }
                    onPhotoCaptured(tempFile)
                } catch (e: CancellationException) {
                    clearProcessingState()
                    tempFile?.let { f -> runCatching { f.delete() } }
                    throw e
                } catch (t: Throwable) {
                    tempFile?.let { f -> withContext(Dispatchers.IO) { runCatching { f.delete() } } }
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            errorMessage = "Failed to import image: ${t.message}",
                        )
                    }
                }
                return@launch
            }

            // Batch multi-page import
            _uiState.update {
                it.copy(
                    isProcessing = true,
                    processingTitle = "Importing ${uris.size} pages…",
                    processingMessage = "Detecting edges & enhancing offline",
                    processingProgress = 0f,
                    replacingPageIndex = null,
                )
            }
            try {
                val importedPages = mutableListOf<ScannedPage>()
                val importedThumbs = mutableMapOf<String, Bitmap>()
                var skippedCount = 0

                uris.forEachIndexed { idx, uri ->
                    currentCoroutineContext().ensureActive()
                    _uiState.update {
                        it.copy(
                            processingMessage = "Processing page ${idx + 1} of ${uris.size}…",
                            processingProgress = idx.toFloat() / uris.size.toFloat(),
                        )
                    }
                    var importedRaw: File? = null
                    try {
                        val (page, thumb) = withContext(Dispatchers.Default) {
                            val raw = withContext(Dispatchers.IO) {
                                storageManager.copyUriToFile(
                                    uri,
                                    storageManager.createTempFile("scan_import_", "jpg", "scanner"),
                                )
                            }
                            importedRaw = raw
                            val original = withContext(Dispatchers.IO) {
                                storageManager.decodeBitmapSafely(raw, maxDimensionPx = MAX_WORK_DIMENSION)
                            }
                            val originalFile = withContext(Dispatchers.IO) {
                                val f = storageManager.createTempFile("scan_orig_", "jpg", "scanner")
                                ScannerBitmapUtils.saveBitmap(original, f, quality = 94)
                                runCatching { raw.delete() }
                                f
                            }
                            importedRaw = null

                            val detection = edgeDetector.detect(original)
                            val normQuad = detection.quad
                                .normalized(original.width.toFloat(), original.height.toFloat())
                                .clamped(1f, 1f)

                            val pixelQuad = normQuad.scaled(original.width.toFloat(), original.height.toFloat())
                            val warped = if (detection.detected) {
                                PerspectiveWarper.warp(original, pixelQuad, maxOutputDimension = MAX_WORK_DIMENSION)
                            } else {
                                original.copy(Bitmap.Config.ARGB_8888, false)
                            }
                            val warpedFile = withContext(Dispatchers.IO) {
                                val f = storageManager.createTempFile("scan_warp_", "jpg", "scanner")
                                ScannerBitmapUtils.saveBitmap(warped, f, quality = 94)
                                f
                            }

                            val params = EnhancementParams(filter = EnhancementFilter.AUTO_ENHANCE)
                            val enhanced = DocumentEnhancer.enhance(warped, params)
                            val enhancedFile = withContext(Dispatchers.IO) {
                                val f = storageManager.createTempFile("scan_enh_", "jpg", "scanner")
                                ScannerBitmapUtils.saveBitmap(enhanced, f, quality = 92)
                                f
                            }

                            val pageThumb = ScannerBitmapUtils.scaleDownIfNeeded(enhanced, THUMBNAIL_MAX_DIM)
                            if (pageThumb !== enhanced) enhanced.recycle()
                            if (warped !== original) warped.recycle()
                            original.recycle()

                            ScannedPage(
                                originalPath = originalFile.absolutePath,
                                warpedPath = warpedFile.absolutePath,
                                enhancedPath = enhancedFile.absolutePath,
                                quad = normQuad,
                                filter = EnhancementFilter.AUTO_ENHANCE,
                                isEdgeDetected = detection.detected,
                            ) to pageThumb
                        }
                        importedPages.add(page)
                        importedThumbs[page.id] = thumb
                    } catch (e: CancellationException) {
                        importedRaw?.let { f -> withContext(Dispatchers.IO) { runCatching { f.delete() } } }
                        throw e
                    } catch (_: Throwable) {
                        skippedCount++
                        importedRaw?.let { f -> withContext(Dispatchers.IO) { runCatching { f.delete() } } }
                    }
                }

                if (importedPages.isEmpty()) {
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            processingTitle = "",
                            processingMessage = null,
                            processingProgress = null,
                            replacingPageIndex = null,
                            errorMessage = "Could not import any of the selected images.",
                        )
                    }
                    return@launch
                }

                _uiState.update { current ->
                    val statusMsg = if (skippedCount > 0) {
                        "Imported ${importedPages.size} page(s); skipped $skippedCount unreadable file(s)."
                    } else {
                        "Imported ${importedPages.size} pages. Tap any page to adjust corners or filter."
                    }
                    current.copy(
                        pages = current.pages + importedPages,
                        activePageIndex = (current.pages.size + importedPages.size - 1).coerceAtLeast(0),
                        step = ScannerStep.REVIEW,
                        returnToReviewAfterEdit = false,
                        returnToReviewOnCameraBack = false,
                        replacingPageIndex = null,
                        enhancementDraft = null,
                        pageThumbnails = current.pageThumbnails + importedThumbs,
                        thumbnailsVersion = current.thumbnailsVersion + 1,
                        isProcessing = false,
                        processingTitle = "",
                        processingMessage = null,
                        processingProgress = null,
                        statusMessage = statusMsg,
                    )
                }
            } catch (e: CancellationException) {
                clearProcessingState(clearReplacing = true)
                throw e
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        replacingPageIndex = null,
                        errorMessage = "Batch import failed: ${t.message}",
                    )
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Corner Adjustment
    // -------------------------------------------------------------------------

    fun updateActiveQuad(quad: DocumentQuad) {
        val clamped = quad.clamped(1f, 1f)
        _uiState.update { state ->
            val idx = state.activePageIndex
            if (idx !in state.pages.indices) return@update state
            val updated = state.pages.toMutableList()
            updated[idx] = updated[idx].copy(quad = clamped)
            state.copy(pages = updated)
        }
    }

    fun resetQuadToFullPage() {
        updateActiveQuad(DocumentQuad.fullFrameInset(1f, 1f, 0.02f))
    }

    fun autoSnapActiveQuad() {
        val state = _uiState.value
        val bitmap = state.activeOriginalBitmap ?: return
        val idx = state.activePageIndex
        if (idx !in state.pages.indices) return

        viewModelScope.launch {
            val (normQuad, detected) = withContext(Dispatchers.Default) {
                val res = edgeDetector.detect(bitmap)
                res.quad.normalized(bitmap.width.toFloat(), bitmap.height.toFloat()).clamped(1f, 1f) to res.detected
            }
            _uiState.update { current ->
                if (idx !in current.pages.indices) return@update current
                val updated = current.pages.toMutableList()
                updated[idx] = updated[idx].copy(quad = normQuad, isEdgeDetected = detected)
                current.copy(
                    pages = updated,
                    statusMessage = if (detected) "Snapped to document edges" else "No sharp edge found — using inset frame",
                )
            }
        }
    }

    fun rotateActivePage90() {
        viewModelScope.launch {
            rotateMutex.withLock {
                val state = _uiState.value
                val currentBitmap = state.activeOriginalBitmap ?: return@withLock
                val idx = state.activePageIndex
                if (idx !in state.pages.indices) return@withLock

                val rotated = withContext(Dispatchers.Default) {
                    ScannerBitmapUtils.rotateBitmap(currentBitmap, 90)
                }
                _uiState.update { current ->
                    if (idx !in current.pages.indices) return@update current
                    val page = current.pages[idx]
                    val updatedPage = page.copy(
                        rotationDegrees = (page.rotationDegrees + 90) % 360,
                        quad = page.quad.rotate90CwNormalized(),
                    )
                    val updatedPages = current.pages.toMutableList().apply { set(idx, updatedPage) }
                    current.copy(
                        pages = updatedPages,
                        activeOriginalBitmap = rotated,
                    )
                }
            }
        }
    }

    fun confirmCornersAndWarp() {
        previewEnhanceJob?.cancel()
        val state = _uiState.value
        val idx = state.activePageIndex
        val page = state.pages.getOrNull(idx) ?: return

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isProcessing = true,
                    processingTitle = "Straightening page…",
                    processingMessage = "Applying perspective warp",
                    processingProgress = null,
                )
            }
            try {
                val draftParams = page.enhancementParams()
                val result = withContext(Dispatchers.Default) {
                    var ownsBase = false
                    val base = state.activeOriginalBitmap ?: run {
                        val decoded = withContext(Dispatchers.IO) {
                            storageManager.decodeBitmapSafely(File(page.originalPath), maxDimensionPx = MAX_WORK_DIMENSION)
                        }
                        if (page.rotationDegrees != 0) {
                            val rotated = ScannerBitmapUtils.rotateBitmap(decoded, page.rotationDegrees)
                            if (rotated !== decoded) decoded.recycle()
                            ownsBase = true
                            rotated
                        } else {
                            ownsBase = true
                            decoded
                        }
                    }

                    val pixelQuad = page.quad.scaled(base.width.toFloat(), base.height.toFloat())
                    val warped = PerspectiveWarper.warp(
                        source = base,
                        quad = pixelQuad,
                        maxOutputDimension = MAX_WORK_DIMENSION,
                    )
                    if (ownsBase && base !== warped && !base.isRecycled) {
                        base.recycle()
                    }
                    val outFile = withContext(Dispatchers.IO) {
                        val f = storageManager.createTempFile("scan_warp_", "jpg", "scanner")
                        ScannerBitmapUtils.saveBitmap(warped, f, quality = 95)
                        f
                    }

                    val previewBase = ScannerBitmapUtils.scaleDownIfNeeded(warped, PREVIEW_MAX_DIM)
                    val preview = DocumentEnhancer.enhancePreview(
                        previewBase,
                        draftParams,
                        maxPreviewDim = PREVIEW_MAX_DIM,
                    )
                    val thumbBase = ScannerBitmapUtils.scaleDownIfNeeded(warped, FILTER_THUMB_DIM)
                    val filterThumbs = EnhancementFilter.entries.associateWith { filter ->
                        DocumentEnhancer.enhance(thumbBase, filter)
                    }
                    if (thumbBase !== warped && thumbBase !== previewBase) thumbBase.recycle()

                    val pageThumb = ScannerBitmapUtils.scaleDownIfNeeded(warped, THUMBNAIL_MAX_DIM)
                    if (warped !== previewBase && warped !== pageThumb && !warped.isRecycled) {
                        warped.recycle()
                    }
                    WarpResult(outFile, previewBase, preview, filterThumbs, pageThumb)
                }

                val oldEnhancedPath = _uiState.value.pages.getOrNull(idx)?.enhancedPath
                val oldWarpedPath = _uiState.value.pages.getOrNull(idx)?.warpedPath
                _uiState.update { current ->
                    if (idx !in current.pages.indices) return@update current.copy(isProcessing = false)
                    val updatedPages = current.pages.toMutableList()
                    val targetPage = updatedPages[idx]
                    updatedPages[idx] = targetPage.copy(
                        warpedPath = result.warpedFile.absolutePath,
                        enhancedPath = null,
                    )
                    current.copy(
                        pages = updatedPages,
                        activeWarpedBitmap = result.warpedPreview,
                        activePreviewBitmap = result.enhancedPreview,
                        enhancementDraft = draftParams,
                        filterThumbnails = result.filterThumbs,
                        pageThumbnails = current.pageThumbnails + (targetPage.id to result.pageThumb),
                        thumbnailsVersion = current.thumbnailsVersion + 1,
                        step = ScannerStep.ENHANCE_FILTER,
                        isProcessing = false,
                        processingTitle = "",
                        processingMessage = null,
                    )
                }
                deleteFilesAsync(listOfNotNull(oldEnhancedPath, oldWarpedPath))
            } catch (e: CancellationException) {
                clearProcessingState()
                throw e
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        errorMessage = "Perspective warp failed: ${t.message}",
                    )
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Enhance Filters (Draft state committed on Save / Apply to All)
    // -------------------------------------------------------------------------

    fun selectFilter(filter: EnhancementFilter) {
        updateEnhancement { it.copy(filter = filter) }
    }

    fun updateBrightness(value: Float) {
        updateEnhancement { it.copy(brightness = value.coerceIn(-100f, 100f)) }
    }

    fun updateContrast(value: Float) {
        updateEnhancement { it.copy(contrast = value.coerceIn(-100f, 100f)) }
    }

    fun updateSharpness(value: Float) {
        updateEnhancement { it.copy(sharpness = value.coerceIn(0f, 100f)) }
    }

    fun resetEnhancementSliders() {
        updateEnhancement { it.copy(brightness = 0f, contrast = 0f, sharpness = 0f) }
    }

    private fun updateEnhancement(transform: (EnhancementParams) -> EnhancementParams) {
        val state = _uiState.value
        val page = state.activePage ?: return
        val currentDraft = state.enhancementDraft ?: page.enhancementParams()
        val updatedDraft = transform(currentDraft)
        _uiState.update { it.copy(enhancementDraft = updatedDraft) }
        renderEnhancementPreview(updatedDraft)
    }

    private fun renderEnhancementPreview(params: EnhancementParams) {
        val base = _uiState.value.activeWarpedBitmap ?: return
        previewEnhanceJob?.cancel()
        previewEnhanceJob = viewModelScope.launch {
            val preview = withContext(Dispatchers.Default) {
                DocumentEnhancer.enhancePreview(base, params, maxPreviewDim = PREVIEW_MAX_DIM)
            }
            _uiState.update { current ->
                if (current.step == ScannerStep.ENHANCE_FILTER) {
                    current.copy(activePreviewBitmap = preview)
                } else {
                    current
                }
            }
        }
    }

    fun confirmEnhancement() {
        previewEnhanceJob?.cancel()
        val state = _uiState.value
        val idx = state.activePageIndex
        val page = state.pages.getOrNull(idx) ?: return
        val params = state.enhancementDraft ?: page.enhancementParams()

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isProcessing = true,
                    processingTitle = "Applying enhancement…",
                    processingMessage = params.filter.displayName,
                    processingProgress = null,
                )
            }
            try {
                val (enhancedFile, thumb) = withContext(Dispatchers.Default) {
                    val baseBitmap = withContext(Dispatchers.IO) {
                        storageManager.decodeBitmapSafely(
                            File(page.baseForEnhancePath()),
                            maxDimensionPx = MAX_WORK_DIMENSION,
                        )
                    }
                    val enhanced = DocumentEnhancer.enhance(baseBitmap, params)
                    val outFile = withContext(Dispatchers.IO) {
                        val f = storageManager.createTempFile("scan_enh_", "jpg", "scanner")
                        ScannerBitmapUtils.saveBitmap(enhanced, f, quality = 93)
                        f
                    }
                    val pageThumb = ScannerBitmapUtils.scaleDownIfNeeded(enhanced, THUMBNAIL_MAX_DIM)
                    if (pageThumb !== enhanced) enhanced.recycle()
                    baseBitmap.recycle()
                    outFile to pageThumb
                }

                val oldEnhancedPath = _uiState.value.pages.getOrNull(idx)?.enhancedPath
                _uiState.update { current ->
                    if (idx !in current.pages.indices) return@update current.copy(isProcessing = false)
                    val updatedPages = current.pages.toMutableList()
                    updatedPages[idx] = updatedPages[idx].copy(
                        enhancedPath = enhancedFile.absolutePath,
                        filter = params.filter,
                        brightness = params.brightness,
                        contrast = params.contrast,
                        sharpness = params.sharpness,
                    )
                    current.copy(
                        pages = updatedPages,
                        pageThumbnails = current.pageThumbnails + (page.id to thumb),
                        thumbnailsVersion = current.thumbnailsVersion + 1,
                        enhancementDraft = null,
                        step = ScannerStep.REVIEW,
                        returnToReviewAfterEdit = false,
                        returnToReviewOnCameraBack = false,
                        isProcessing = false,
                        processingTitle = "",
                        processingMessage = null,
                    )
                }
                deleteFilesAsync(listOfNotNull(oldEnhancedPath))
            } catch (e: CancellationException) {
                clearProcessingState()
                throw e
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        errorMessage = "Enhancement failed: ${t.message}",
                    )
                }
            }
        }
    }

    fun applyEnhancementToAllPages() {
        previewEnhanceJob?.cancel()
        val state = _uiState.value
        val active = state.activePage ?: return
        val params = state.enhancementDraft ?: active.enhancementParams()
        val pagesSnapshot = state.pages

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isProcessing = true,
                    processingTitle = "Applying filter to all pages…",
                    processingMessage = "${params.filter.displayName} (0/${pagesSnapshot.size})",
                    processingProgress = 0f,
                )
            }
            try {
                val updatedPages = mutableListOf<ScannedPage>()
                val updatedThumbs = mutableMapOf<String, Bitmap>()
                val oldEnhancedPaths = mutableListOf<String>()

                pagesSnapshot.forEachIndexed { idx, p ->
                    currentCoroutineContext().ensureActive()
                    _uiState.update {
                        it.copy(
                            processingMessage = "${params.filter.displayName} (${idx + 1}/${pagesSnapshot.size})",
                            processingProgress = idx.toFloat() / pagesSnapshot.size.toFloat(),
                        )
                    }
                    val (enhFile, thumb) = withContext(Dispatchers.Default) {
                        val base = withContext(Dispatchers.IO) {
                            storageManager.decodeBitmapSafely(
                                File(p.baseForEnhancePath()),
                                maxDimensionPx = MAX_WORK_DIMENSION,
                            )
                        }
                        val enhanced = DocumentEnhancer.enhance(base, params)
                        val outFile = withContext(Dispatchers.IO) {
                            val f = storageManager.createTempFile("scan_enh_", "jpg", "scanner")
                            ScannerBitmapUtils.saveBitmap(enhanced, f, quality = 93)
                            f
                        }
                        val pageThumb = ScannerBitmapUtils.scaleDownIfNeeded(enhanced, THUMBNAIL_MAX_DIM)
                        if (pageThumb !== enhanced) enhanced.recycle()
                        base.recycle()
                        outFile to pageThumb
                    }
                    p.enhancedPath?.let { oldEnhancedPaths.add(it) }
                    updatedPages.add(
                        p.copy(
                            enhancedPath = enhFile.absolutePath,
                            filter = params.filter,
                            brightness = params.brightness,
                            contrast = params.contrast,
                            sharpness = params.sharpness,
                        ),
                    )
                    updatedThumbs[p.id] = thumb
                }

                _uiState.update { current ->
                    current.copy(
                        pages = updatedPages,
                        pageThumbnails = current.pageThumbnails + updatedThumbs,
                        thumbnailsVersion = current.thumbnailsVersion + 1,
                        enhancementDraft = null,
                        step = ScannerStep.REVIEW,
                        returnToReviewAfterEdit = false,
                        returnToReviewOnCameraBack = false,
                        isProcessing = false,
                        processingTitle = "",
                        processingMessage = null,
                        processingProgress = null,
                        statusMessage = "Applied ${params.filter.displayName} to all ${updatedPages.size} pages",
                    )
                }
                deleteFilesAsync(oldEnhancedPaths)
            } catch (e: CancellationException) {
                clearProcessingState()
                throw e
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        errorMessage = "Could not apply filter to all pages: ${t.message}",
                    )
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Review & Page Management
    // -------------------------------------------------------------------------

    fun openReview() {
        if (_uiState.value.pages.isEmpty()) return
        _uiState.update {
            it.copy(
                step = ScannerStep.REVIEW,
                returnToReviewAfterEdit = false,
                returnToReviewOnCameraBack = false,
                replacingPageIndex = null,
            )
        }
    }

    fun openCameraForNewPage() {
        quadSmoother.reset()
        _uiState.update {
            it.copy(
                step = ScannerStep.CAMERA,
                returnToReviewAfterEdit = false,
                returnToReviewOnCameraBack = it.pages.isNotEmpty(),
                replacingPageIndex = null,
                liveQuad = null,
                liveQuadDetected = false,
                autoCaptureProgress = 0f,
            )
        }
    }

    fun retakePage(index: Int) {
        if (index !in _uiState.value.pages.indices) return
        quadSmoother.reset()
        _uiState.update {
            it.copy(
                step = ScannerStep.CAMERA,
                returnToReviewAfterEdit = false,
                returnToReviewOnCameraBack = true,
                replacingPageIndex = index,
                liveQuad = null,
                liveQuadDetected = false,
                autoCaptureProgress = 0f,
            )
        }
    }

    fun movePageLeft(index: Int) {
        _uiState.update { state ->
            if (index <= 0 || index >= state.pages.size) return@update state
            val list = state.pages.toMutableList()
            val item = list.removeAt(index)
            list.add(index - 1, item)
            state.copy(pages = list, activePageIndex = index - 1)
        }
    }

    fun movePageRight(index: Int) {
        _uiState.update { state ->
            val last = state.pages.lastIndex
            if (index < 0 || index >= last) return@update state
            val list = state.pages.toMutableList()
            val item = list.removeAt(index)
            list.add(index + 1, item)
            state.copy(pages = list, activePageIndex = index + 1)
        }
    }

    fun deletePage(index: Int) {
        var removedPage: ScannedPage? = null
        _uiState.update { state ->
            if (index !in state.pages.indices) return@update state
            val removed = state.pages[index]
            removedPage = removed
            val list = state.pages.toMutableList().apply { removeAt(index) }
            val thumbs = state.pageThumbnails - removed.id
            val isEmpty = list.isEmpty()
            state.copy(
                pages = list,
                pageThumbnails = thumbs,
                thumbnailsVersion = state.thumbnailsVersion + 1,
                activePageIndex = list.lastIndex,
                step = if (isEmpty) ScannerStep.CAMERA else ScannerStep.REVIEW,
                returnToReviewAfterEdit = if (isEmpty) false else state.returnToReviewAfterEdit,
                returnToReviewOnCameraBack = if (isEmpty) false else state.returnToReviewOnCameraBack,
                replacingPageIndex = if (isEmpty) null else state.replacingPageIndex,
                activeOriginalBitmap = if (isEmpty) null else state.activeOriginalBitmap,
                activeWarpedBitmap = if (isEmpty) null else state.activeWarpedBitmap,
                activePreviewBitmap = if (isEmpty) null else state.activePreviewBitmap,
                filterThumbnails = if (isEmpty) emptyMap() else state.filterThumbnails,
                enhancementDraft = if (isEmpty) null else state.enhancementDraft,
            )
        }
        removedPage?.let { deletePageFilesAsync(it) }
    }

    fun editPageCorners(index: Int) {
        val page = _uiState.value.pages.getOrNull(index) ?: return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isProcessing = true,
                    processingTitle = "Loading page…",
                    processingMessage = null,
                )
            }
            try {
                val bitmap = withContext(Dispatchers.Default) {
                    val decoded = withContext(Dispatchers.IO) {
                        storageManager.decodeBitmapSafely(
                            File(page.originalPath),
                            maxDimensionPx = MAX_WORK_DIMENSION,
                        )
                    }
                    if (page.rotationDegrees != 0) {
                        val rotated = ScannerBitmapUtils.rotateBitmap(decoded, page.rotationDegrees)
                        if (rotated !== decoded) decoded.recycle()
                        rotated
                    } else {
                        decoded
                    }
                }
                _uiState.update {
                    it.copy(
                        activePageIndex = index,
                        activeOriginalBitmap = bitmap,
                        step = ScannerStep.CORNER_ADJUST,
                        returnToReviewAfterEdit = true,
                        returnToReviewOnCameraBack = false,
                        isProcessing = false,
                        processingTitle = "",
                    )
                }
            } catch (e: CancellationException) {
                clearProcessingState()
                throw e
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        processingTitle = "",
                        errorMessage = "Could not load page for corner editing: ${t.message}",
                    )
                }
            }
        }
    }

    fun editPageFilter(index: Int) {
        val page = _uiState.value.pages.getOrNull(index) ?: return
        previewEnhanceJob?.cancel()
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isProcessing = true,
                    processingTitle = "Loading filter studio…",
                    processingMessage = null,
                )
            }
            try {
                val draftParams = page.enhancementParams()
                val (base, preview, thumbs) = withContext(Dispatchers.Default) {
                    val warped = withContext(Dispatchers.IO) {
                        storageManager.decodeBitmapSafely(
                            File(page.baseForEnhancePath()),
                            maxDimensionPx = PREVIEW_MAX_DIM,
                        )
                    }
                    val enhancedPreview = DocumentEnhancer.enhancePreview(
                        warped,
                        draftParams,
                        maxPreviewDim = PREVIEW_MAX_DIM,
                    )
                    val thumbBase = ScannerBitmapUtils.scaleDownIfNeeded(warped, FILTER_THUMB_DIM)
                    val filterThumbs = EnhancementFilter.entries.associateWith { filter ->
                        DocumentEnhancer.enhance(thumbBase, filter)
                    }
                    if (thumbBase !== warped) thumbBase.recycle()
                    Triple(warped, enhancedPreview, filterThumbs)
                }
                _uiState.update {
                    it.copy(
                        activePageIndex = index,
                        activeWarpedBitmap = base,
                        activePreviewBitmap = preview,
                        enhancementDraft = draftParams,
                        filterThumbnails = thumbs,
                        step = ScannerStep.ENHANCE_FILTER,
                        returnToReviewAfterEdit = true,
                        returnToReviewOnCameraBack = false,
                        isProcessing = false,
                        processingTitle = "",
                    )
                }
            } catch (e: CancellationException) {
                clearProcessingState()
                throw e
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        processingTitle = "",
                        errorMessage = "Could not load filter studio: ${t.message}",
                    )
                }
            }
        }
    }

    /**
     * Handles back navigation within the 4-step scanner flow.
     * Returns `true` if handled internally, or `false` when the host should exit the scanner.
     */
    fun navigateBack(): Boolean {
        previewEnhanceJob?.cancel()
        var handled = false
        _uiState.update { current ->
            val next = current.navigateBackState()
            if (next != null) {
                handled = true
                next
            } else {
                handled = false
                current
            }
        }
        return handled
    }

    private fun clearProcessingState(resetCapturing: Boolean = false, clearReplacing: Boolean = false) {
        _uiState.update {
            it.copy(
                isCapturing = if (resetCapturing) false else it.isCapturing,
                isProcessing = false,
                processingTitle = "",
                processingMessage = null,
                processingProgress = null,
                replacingPageIndex = if (clearReplacing) null else it.replacingPageIndex,
            )
        }
    }

    // -------------------------------------------------------------------------
    // Export Options & Offline PDF/Image Generation
    // -------------------------------------------------------------------------

    fun setExportFormat(format: ScanExportFormat) {
        _uiState.update { it.copy(exportFormat = format) }
    }

    fun setSearchablePdfEnabled(enabled: Boolean) {
        _uiState.update { it.copy(searchablePdfEnabled = enabled) }
    }

    fun setOcrScriptOption(option: OcrScriptOption) {
        _uiState.update { it.copy(selectedOcrScript = option) }
    }

    fun dismissExportResult() {
        _uiState.update { it.copy(exportResult = null) }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun clearStatus() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    fun exportDocument() {
        val state = _uiState.value
        if (state.pages.isEmpty()) return

        viewModelScope.launch {
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val baseName = "PaperKit_Scan_$timestamp"
            val format = state.exportFormat

            _uiState.update {
                it.copy(
                    isProcessing = true,
                    processingTitle = "Exporting ${format.label}…",
                    processingMessage = "Preparing ${state.pages.size} page(s)",
                    processingProgress = 0f,
                )
            }

            try {
                val result = when (format) {
                    ScanExportFormat.PDF -> exportAsPdf(
                        pages = state.pages,
                        baseName = baseName,
                        searchable = state.searchablePdfEnabled,
                        ocrOption = state.selectedOcrScript,
                    )
                    ScanExportFormat.JPG, ScanExportFormat.PNG -> exportAsImages(
                        pages = state.pages,
                        baseName = baseName,
                        format = format,
                    )
                }

                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        processingTitle = "",
                        processingMessage = null,
                        processingProgress = null,
                        exportResult = result,
                    )
                }
            } catch (e: CancellationException) {
                clearProcessingState()
                throw e
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        processingTitle = "",
                        processingMessage = null,
                        processingProgress = null,
                        errorMessage = "Export failed: ${t.message}",
                    )
                }
            }
        }
    }

    private suspend fun exportAsPdf(
        pages: List<ScannedPage>,
        baseName: String,
        searchable: Boolean,
        ocrOption: OcrScriptOption,
    ): ScanExportResult {
        withContext(Dispatchers.IO) {
            PdfBoxInitializer.ensureInitialized(context)
        }

        val warnings = mutableListOf<String>()
        val mediaStoreWarnings = mutableListOf<String>()
        var ocrApplied = false
        var ocrPackMissing = false
        val pageInputs = mutableListOf<ImagePageInput>()

        pages.forEachIndexed { idx, page ->
            currentCoroutineContext().ensureActive()
            val progressBase = idx.toFloat() / max(1, pages.size).toFloat()
            val imageFile = File(page.bestOutputPath())

            val ocrLines = if (searchable && !ocrPackMissing) {
                _uiState.update {
                    it.copy(
                        processingTitle = "Running offline OCR…",
                        processingMessage = "Page ${idx + 1} of ${pages.size} (${ocrOption.label})",
                        processingProgress = progressBase * 0.8f,
                    )
                }
                val bitmap = withContext(Dispatchers.IO) {
                    val maxDim = (defaultDpi * 8.27f).toInt().coerceIn(1600, 3200)
                    storageManager.decodeBitmapSafely(imageFile, maxDimensionPx = maxDim)
                }
                try {
                    val ocrPage = ocrEngine.recognize(bitmap, ocrOption.scripts)
                    warnings.addAll(ocrPage.warnings)
                    ocrApplied = ocrApplied || ocrPage.lines.isNotEmpty()

                    // Scale OCR boxes to raw file dimensions so PdfPageOperations aligns text accurately
                    val (rawW, rawH) = withContext(Dispatchers.IO) {
                        val rawBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(imageFile.absolutePath, rawBounds)
                        rawBounds.outWidth to rawBounds.outHeight
                    }
                    val scaleX = if (rawW > 0 && bitmap.width > 0) {
                        rawW.toFloat() / bitmap.width.toFloat()
                    } else 1f
                    val scaleY = if (rawH > 0 && bitmap.height > 0) {
                        rawH.toFloat() / bitmap.height.toFloat()
                    } else 1f

                    ocrPage.lines.map { line ->
                        SearchableTextLine(
                            text = line.text,
                            leftPx = line.boundingBox.left * scaleX,
                            topPx = line.boundingBox.top * scaleY,
                            rightPx = line.boundingBox.right * scaleX,
                            bottomPx = line.boundingBox.bottom * scaleY,
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: MissingModelPackException) {
                    ocrPackMissing = true
                    warnings.add(e.message ?: "Offline OCR pack missing for ${ocrOption.label}.")
                    emptyList()
                } catch (t: Throwable) {
                    warnings.add("OCR skipped on page ${idx + 1}: ${t.message}")
                    emptyList()
                } finally {
                    // Recycle immediately so multi-page exports never hold multiple full-res bitmaps in RAM
                    if (!bitmap.isRecycled) bitmap.recycle()
                }
            } else {
                emptyList()
            }

            pageInputs.add(
                ImagePageInput(
                    imageFile = imageFile,
                    ocrLines = ocrLines,
                ),
            )
        }

        _uiState.update {
            it.copy(
                processingTitle = "Building PDF…",
                processingMessage = "Writing ${pages.size} page(s) offline",
                processingProgress = 0.88f,
            )
        }

        val outputFile = withContext(Dispatchers.IO) {
            storageManager.createOutputFile(baseName, "pdf")
        }
        val jpegQuality = when {
            defaultDpi >= 300 -> 0.88f
            defaultDpi >= 200 -> 0.84f
            else -> 0.78f
        }
        PdfPageOperations.imagesToPdf(
            pages = pageInputs,
            outputFile = outputFile,
            pageSize = PDRectangle.A4,
            marginPt = 0f,
            jpegQuality = jpegQuality,
            fitImageToPage = true,
            fontRegistry = fontRegistry,
        )

        // Save user-visible copy into Downloads/PaperKit
        runCatching {
            storageManager.saveFileToMediaStore(
                source = outputFile,
                displayName = outputFile.name,
                mimeType = "application/pdf",
            )
        }.onFailure { err ->
            mediaStoreWarnings.add("Could not copy PDF to Downloads/PaperKit: ${err.message ?: "storage error"}")
        }

        val sizeBytes = withContext(Dispatchers.IO) { outputFile.length() }
        recentFileRepository.add(
            RecentFile(
                title = outputFile.name,
                path = outputFile.absolutePath,
                mimeType = "application/pdf",
                sizeBytes = sizeBytes,
                toolOrigin = ToolOrigin.SCANNER,
                pageCount = pages.size,
            ),
        )

        val shareUri = storageManager.getUriForFile(outputFile)
        return ScanExportResult(
            displayName = outputFile.name,
            shareUri = shareUri,
            mimeType = "application/pdf",
            format = ScanExportFormat.PDF,
            pageCount = pages.size,
            totalSizeBytes = sizeBytes,
            ocrApplied = ocrApplied,
            ocrWarnings = warnings.distinct(),
            mediaStoreWarnings = mediaStoreWarnings,
        )
    }

    private suspend fun exportAsImages(
        pages: List<ScannedPage>,
        baseName: String,
        format: ScanExportFormat,
    ): ScanExportResult {
        val compressFormat = if (format == ScanExportFormat.PNG) {
            Bitmap.CompressFormat.PNG
        } else {
            Bitmap.CompressFormat.JPEG
        }
        val savedFiles = mutableListOf<File>()
        val mediaStoreWarnings = mutableListOf<String>()
        var totalBytes = 0L

        pages.forEachIndexed { idx, page ->
            currentCoroutineContext().ensureActive()
            _uiState.update {
                it.copy(
                    processingTitle = "Saving ${format.label}…",
                    processingMessage = "Page ${idx + 1} of ${pages.size}",
                    processingProgress = idx.toFloat() / max(1, pages.size).toFloat(),
                )
            }
            val (file, warning) = withContext(Dispatchers.IO) {
                val maxDim = (defaultDpi * 8.27f).toInt().coerceIn(1600, 3200)
                val bitmap = storageManager.decodeBitmapSafely(File(page.bestOutputPath()), maxDimensionPx = maxDim)
                try {
                    val name = if (pages.size == 1) baseName else "${baseName}_p${idx + 1}"
                    val outFile = storageManager.createOutputFile(name, format.extension)
                    ScannerBitmapUtils.saveBitmap(
                        bitmap = bitmap,
                        destination = outFile,
                        format = compressFormat,
                        quality = if (format == ScanExportFormat.PNG) 100 else 92,
                    )
                    val msError = runCatching {
                        storageManager.saveBitmapToMediaStore(
                            bitmap = bitmap,
                            displayName = outFile.name,
                            mimeType = format.mimeType,
                            quality = if (format == ScanExportFormat.PNG) 100 else 92,
                        )
                    }.exceptionOrNull()?.let { err ->
                        "Page ${idx + 1} could not be saved to Pictures/PaperKit: ${err.message ?: "storage error"}"
                    }
                    outFile to msError
                } finally {
                    if (!bitmap.isRecycled) bitmap.recycle()
                }
            }
            warning?.let { mediaStoreWarnings.add(it) }
            savedFiles.add(file)
            totalBytes += withContext(Dispatchers.IO) { file.length() }
        }

        val primary = savedFiles.first()
        recentFileRepository.add(
            RecentFile(
                title = if (savedFiles.size == 1) primary.name else "$baseName (${savedFiles.size} ${format.label})",
                path = primary.absolutePath,
                mimeType = format.mimeType,
                sizeBytes = totalBytes,
                toolOrigin = ToolOrigin.SCANNER,
                pageCount = pages.size,
            ),
        )

        val shareUri = storageManager.getUriForFile(primary)
        return ScanExportResult(
            displayName = if (savedFiles.size == 1) primary.name else "$baseName (${savedFiles.size} files)",
            shareUri = shareUri,
            mimeType = format.mimeType,
            format = format,
            pageCount = pages.size,
            totalSizeBytes = totalBytes,
            mediaStoreWarnings = mediaStoreWarnings,
        )
    }

    private fun deletePageFilesAsync(page: ScannedPage) {
        deleteFilesAsync(listOfNotNull(page.originalPath, page.warpedPath, page.enhancedPath))
    }

    private fun deleteFilesAsync(paths: List<String>) {
        if (paths.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            paths.forEach { path ->
                runCatching { File(path).delete() }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        previewEnhanceJob?.cancel()
        runCatching { paddleEngine.close() }
    }

    private data class WarpResult(
        val warpedFile: File,
        val warpedPreview: Bitmap,
        val enhancedPreview: Bitmap,
        val filterThumbs: Map<EnhancementFilter, Bitmap>,
        val pageThumb: Bitmap,
    )

    companion object {
        private const val MAX_WORK_DIMENSION = 2400
        private const val PREVIEW_MAX_DIM = 1000
        private const val THUMBNAIL_MAX_DIM = 420
        private const val FILTER_THUMB_DIM = 160
        private const val AUTO_CAPTURE_HOLD_MS = 1100L
        private const val AUTO_CAPTURE_COOLDOWN_MS = 2200L

        fun factory(
            context: Context,
            storageManager: StorageManager,
            recentFileRepository: RecentFileRepository,
            defaultDpi: Int,
            initialUri: Uri?,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return ScannerViewModel(
                    appContext = context.applicationContext,
                    storageManager = storageManager,
                    recentFileRepository = recentFileRepository,
                    defaultDpi = defaultDpi,
                    initialUri = initialUri,
                ) as T
            }
        }
    }
}
