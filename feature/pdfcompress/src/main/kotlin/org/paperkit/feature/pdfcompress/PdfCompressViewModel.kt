package org.paperkit.feature.pdfcompress

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
import org.paperkit.core.common.UnitConverter
import org.paperkit.core.pdf.CompressionPreset
import org.paperkit.core.pdf.PdfBoxInitializer
import org.paperkit.core.pdf.PdfCompressionConfig
import org.paperkit.core.pdf.PdfCompressor
import org.paperkit.core.pdf.PdfRendererPool
import java.io.File
import java.io.FileInputStream
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class PdfCompressViewModel(
    private val appContext: Context,
    private val storageManager: StorageManager,
    private val recentFileRepository: RecentFileRepository,
    defaultDpi: Int = 150,
) : ViewModel() {

    private val rendererPool = PdfRendererPool()
    private val compressor = PdfCompressor(rendererPool = rendererPool)

    private val _uiState = MutableStateFlow(
        PdfCompressUiState(
            customDpi = defaultDpi.coerceIn(72, 300),
            selectedPreset = when {
                defaultDpi >= 190 -> CompressionPreset.LOW
                defaultDpi <= 115 -> CompressionPreset.EXTREME
                else -> CompressionPreset.RECOMMENDED
            },
        ),
    )
    val uiState: StateFlow<PdfCompressUiState> = _uiState.asStateFlow()

    private val _previewBitmap = MutableStateFlow<Bitmap?>(null)
    val previewBitmap: StateFlow<Bitmap?> = _previewBitmap.asStateFlow()

    private var batchJob: Job? = null
    private var importJob: Job? = null
    private var previewJob: Job? = null
    private val previewRequestId = AtomicLong(0L)
    private val fallbackDocCounter = AtomicInteger(0)
    private var lastConsumedInitialUri: Uri? = null
    private val trackedTempFiles = Collections.synchronizedSet(mutableSetOf<String>())

    init {
        viewModelScope.launch(Dispatchers.IO) {
            PdfBoxInitializer.ensureInitialized(appContext)
        }
    }

    fun consumeInitialUri(uri: Uri?) {
        if (uri == null || uri == lastConsumedInitialUri) return
        lastConsumedInitialUri = uri
        addPdfs(listOf(uri))
    }

    fun addPdfs(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val currentState = _uiState.value
        if (currentState.isImporting || currentState.isCompressing) return

        importJob?.cancel()
        importJob = viewModelScope.launch {
            _uiState.update { it.copy(isImporting = true) }
            val imported = mutableListOf<PdfQueueItem>()
            var failedCount = 0
            var lastError: String? = null
            var fatalError: String? = null
            var cancelled = false
            val existingUris = _uiState.value.queue.mapTo(HashSet()) { it.sourceUri.toString() }

            try {
                withContext(Dispatchers.IO) {
                    PdfBoxInitializer.ensureInitialized(appContext)
                    for (uri in uris) {
                        if (!existingUris.add(uri.toString())) continue
                        var tempFile: File? = null
                        try {
                            val displayName = storageManager.queryDisplayName(uri)
                                ?.takeIf { it.isNotBlank() }
                                ?: "document_${fallbackDocCounter.incrementAndGet()}.pdf"
                            val file = storageManager.createTempFile("compress_in_", "pdf", subDir = "pdfcompress")
                            tempFile = file
                            storageManager.copyUriToFile(uri, file)
                            validatePdfFile(file)
                            val pageCount = getValidatedPageCount(file)
                            trackedTempFiles.add(file.absolutePath)
                            imported.add(
                                PdfQueueItem(
                                    sourceUri = uri,
                                    localInputPath = file.absolutePath,
                                    displayName = displayName,
                                    originalSizeBytes = file.length(),
                                    pageCount = pageCount,
                                ),
                            )
                        } catch (ce: CancellationException) {
                            tempFile?.let { runCatching { it.delete() } }
                            throw ce
                        } catch (err: Throwable) {
                            tempFile?.let { runCatching { it.delete() } }
                            failedCount++
                            lastError = toReadablePdfError(err)
                        }
                    }
                }
            } catch (ce: CancellationException) {
                cancelled = true
                throw ce
            } catch (err: Throwable) {
                fatalError = toReadablePdfError(err)
            } finally {
                if (cancelled) {
                    _uiState.update { it.copy(isImporting = false) }
                } else {
                    val snackbar = when {
                        imported.isNotEmpty() && failedCount > 0 ->
                            "Added ${imported.size} PDF${if (imported.size == 1) "" else "s"} ($failedCount failed: ${lastError ?: "invalid file"})"
                        imported.isNotEmpty() ->
                            "Added ${imported.size} PDF${if (imported.size == 1) "" else "s"}"
                        fatalError != null ->
                            "Could not import PDF: $fatalError"
                        failedCount > 0 ->
                            "Could not import PDF: ${lastError ?: "invalid file"}"
                        else -> null
                    }

                    _uiState.update { state ->
                        state.copy(
                            queue = if (imported.isEmpty()) state.queue else state.queue + imported,
                            isImporting = false,
                            snackbarMessage = snackbar ?: state.snackbarMessage,
                        )
                    }
                }
            }
        }
    }

    fun removeItem(itemId: String) {
        val currentState = _uiState.value
        if (currentState.isImporting || currentState.isCompressing) return
        val target = currentState.queue.firstOrNull { it.id == itemId } ?: return
        val wasPreviewed = currentState.previewItemId == itemId

        if (wasPreviewed) {
            previewRequestId.incrementAndGet()
            previewJob?.cancel()
            previewJob = null
            _previewBitmap.value = null
        }

        _uiState.update { state ->
            state.copy(
                queue = state.queue.filterNot { it.id == itemId },
                previewItemId = if (wasPreviewed) null else state.previewItemId,
                isPreviewLoading = if (wasPreviewed) false else state.isPreviewLoading,
            )
        }

        viewModelScope.launch(Dispatchers.IO) {
            val file = File(target.localInputPath)
            runCatching { rendererPool.evictFile(file) }
            runCatching { file.delete() }
            trackedTempFiles.remove(target.localInputPath)
        }
    }

    fun clearQueue() {
        val currentState = _uiState.value
        if (currentState.isImporting) return
        val activeBatch = batchJob
        cancelBatch()
        previewRequestId.incrementAndGet()
        previewJob?.cancel()
        previewJob = null
        _previewBitmap.value = null

        val oldQueue = currentState.queue
        _uiState.update {
            it.copy(
                queue = emptyList(),
                previewItemId = null,
                previewPageIndex = 0,
                previewTotalPages = 0,
                isPreviewLoading = false,
                batchProgress = 0f,
                batchStatusText = null,
            )
        }

        viewModelScope.launch(Dispatchers.IO) {
            activeBatch?.join()
            oldQueue.forEach { item ->
                val f = File(item.localInputPath)
                runCatching { rendererPool.evictFile(f) }
                runCatching { f.delete() }
                trackedTempFiles.remove(item.localInputPath)
            }
        }
    }

    fun selectModeTab(tab: CompressModeTab) {
        _uiState.update { it.copy(modeTab = tab) }
    }

    fun selectPreset(preset: CompressionPreset) {
        _uiState.update {
            it.copy(selectedPreset = preset)
        }
    }

    fun applyQuickTarget(chip: QuickTargetChip) {
        _uiState.update {
            it.copy(
                modeTab = CompressModeTab.TARGET_SIZE,
                targetAmountInput = chip.displayAmount,
                targetUnit = chip.unit,
            )
        }
    }

    fun updateTargetAmount(input: String) {
        // Keep raw characters (digits, '.', '-', ',') so inline validation surfaces honest errors
        // instead of silently turning "-500" into "500" or "1,5" into "15".
        val limited = input.take(12)
        _uiState.update { it.copy(targetAmountInput = limited) }
    }

    fun updateTargetUnit(unit: TargetSizeUnit) {
        _uiState.update { it.copy(targetUnit = unit) }
    }

    fun updateTargetAllowRasterFlatten(enabled: Boolean) {
        _uiState.update { it.copy(targetAllowRasterFlatten = enabled) }
    }

    fun updateCustomDpi(dpi: Int) {
        _uiState.update { it.copy(customDpi = dpi.coerceIn(72, 300)) }
    }

    fun updateCustomQuality(quality: Int) {
        _uiState.update { it.copy(customJpegQuality = quality.coerceIn(15, 95)) }
    }

    fun updateGrayscale(enabled: Boolean) {
        _uiState.update { it.copy(grayscale = enabled) }
    }

    fun updateStripMetadata(enabled: Boolean) {
        _uiState.update { it.copy(stripMetadata = enabled) }
    }

    fun updateAllowRasterFlatten(enabled: Boolean) {
        _uiState.update { it.copy(allowRasterFlatten = enabled) }
    }

    fun startBatchCompression() {
        val current = _uiState.value
        if (current.queue.isEmpty() || current.isCompressing || current.isImporting) return

        val config = buildActiveConfig(current)
        if (current.modeTab == CompressModeTab.TARGET_SIZE && config.targetSizeBytes == null) {
            _uiState.update {
                it.copy(snackbarMessage = current.targetSizeError ?: "Enter a valid target size greater than 0.")
            }
            return
        }

        val itemsToProcess = current.queue
        val oldOutputPaths = itemsToProcess.mapNotNull { it.result?.outputPath }

        batchJob?.cancel()
        batchJob = viewModelScope.launch {
            if (oldOutputPaths.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    oldOutputPaths.forEach { path ->
                        val f = File(path)
                        runCatching { rendererPool.evictFile(f) }
                    }
                }
            }

            val total = itemsToProcess.size
            _uiState.update { state ->
                state.copy(
                    isCompressing = true,
                    batchProgress = 0f,
                    batchStatusText = "Starting compression (0/$total)...",
                    queue = state.queue.map {
                        it.copy(
                            status = QueueItemStatus.PENDING,
                            progress = 0f,
                            statusMessage = "Queued",
                            result = null,
                            savedToDownloads = false,
                            savedMediaStoreUri = null,
                            errorMessage = null,
                            isNotShrunkWarning = false,
                        )
                    },
                )
            }

            try {
                withContext(Dispatchers.IO) {
                    PdfBoxInitializer.ensureInitialized(appContext)
                }

                for ((index, item) in itemsToProcess.withIndex()) {
                    _uiState.update { state ->
                        state.copy(
                            batchStatusText = "Compressing ${index + 1}/$total: ${item.displayName}",
                            queue = state.queue.map {
                                if (it.id == item.id) {
                                    it.copy(
                                        status = QueueItemStatus.COMPRESSING,
                                        progress = 0.05f,
                                        statusMessage = "Analyzing images...",
                                    )
                                } else {
                                    it
                                }
                            },
                        )
                    }

                    val baseName = item.displayName.removeSuffix(".pdf").removeSuffix(".PDF")
                    val outputFile = withContext(Dispatchers.IO) {
                        storageManager.createOutputFile("${baseName}_compressed", "pdf")
                    }

                    try {
                        val result = compressor.compress(
                            inputFile = File(item.localInputPath),
                            outputFile = outputFile,
                            config = config,
                            onProgress = { progress, msg ->
                                _uiState.update { state ->
                                    val overall = (index + progress.coerceIn(0f, 1f)) / total
                                    state.copy(
                                        batchProgress = overall,
                                        queue = state.queue.map {
                                            if (it.id == item.id) {
                                                it.copy(progress = progress, statusMessage = msg)
                                            } else {
                                                it
                                            }
                                        },
                                    )
                                }
                            },
                        )

                        runCatching {
                            recentFileRepository.add(
                                RecentFile(
                                    title = outputFile.name,
                                    path = outputFile.absolutePath,
                                    mimeType = "application/pdf",
                                    sizeBytes = result.compressedSizeBytes,
                                    originalSizeBytes = result.originalSizeBytes,
                                    toolOrigin = ToolOrigin.PDF_COMPRESS,
                                    pageCount = item.pageCount,
                                ),
                            )
                        }

                        val notShrunk = result.compressedSizeBytes >= result.originalSizeBytes
                        _uiState.update { state ->
                            state.copy(
                                batchProgress = (index + 1f) / total,
                                queue = state.queue.map {
                                    if (it.id == item.id) {
                                        it.copy(
                                            status = QueueItemStatus.COMPLETED,
                                            progress = 1f,
                                            statusMessage = buildResultSummary(
                                                usedRasterFlatten = result.usedRasterFlatten,
                                                reachedTarget = result.reachedTargetSize,
                                                hasTarget = config.targetSizeBytes != null,
                                                notShrunk = notShrunk,
                                            ),
                                            result = result,
                                            savedToDownloads = false,
                                            savedMediaStoreUri = null,
                                            isNotShrunkWarning = notShrunk,
                                        )
                                    } else {
                                        it
                                    }
                                },
                            )
                        }
                    } catch (ce: CancellationException) {
                        withContext(Dispatchers.IO) {
                            runCatching { if (outputFile.exists()) outputFile.delete() }
                        }
                        throw ce
                    } catch (err: Throwable) {
                        withContext(Dispatchers.IO) {
                            runCatching { if (outputFile.exists()) outputFile.delete() }
                        }
                        _uiState.update { state ->
                            state.copy(
                                batchProgress = (index + 1f) / total,
                                queue = state.queue.map {
                                    if (it.id == item.id) {
                                        it.copy(
                                            status = QueueItemStatus.FAILED,
                                            progress = 0f,
                                            errorMessage = toReadablePdfError(err),
                                            statusMessage = "Failed",
                                        )
                                    } else {
                                        it
                                    }
                                },
                            )
                        }
                    }
                }

                val doneState = _uiState.value
                val completedOriginal = doneState.totalCompletedOriginalBytes
                val completedNew = doneState.totalCompressedBytes
                val saved = (completedOriginal - completedNew).coerceAtLeast(0L)
                val notShrunkCount = doneState.queue.count { it.status == QueueItemStatus.COMPLETED && it.isNotShrunkWarning }
                val failedCount = doneState.queue.count { it.status == QueueItemStatus.FAILED }
                val msg = when {
                    doneState.completedCount == 0 -> "No PDFs could be compressed"
                    notShrunkCount == doneState.completedCount ->
                        "Processed ${doneState.completedCount}/$total PDFs — already optimal (no size reduction)"
                    else -> buildString {
                        append("Compressed ${doneState.completedCount}/$total PDFs (saved ${UnitConverter.formatBytes(saved)})")
                        if (notShrunkCount > 0) append(" · $notShrunkCount not shrunk")
                        if (failedCount > 0) append(" · $failedCount failed")
                    }
                }
                _uiState.update {
                    it.copy(
                        isCompressing = false,
                        batchProgress = 1f,
                        batchStatusText = null,
                        snackbarMessage = msg,
                    )
                }
            } catch (_: CancellationException) {
                _uiState.update { state ->
                    state.copy(
                        isCompressing = false,
                        batchProgress = 0f,
                        batchStatusText = null,
                        snackbarMessage = "Compression cancelled",
                        queue = state.queue.map {
                            if (it.status == QueueItemStatus.COMPRESSING) {
                                it.copy(
                                    status = QueueItemStatus.PENDING,
                                    progress = 0f,
                                    statusMessage = "Cancelled",
                                )
                            } else {
                                it
                            }
                        },
                    )
                }
            }
        }
    }

    fun cancelBatch() {
        batchJob?.cancel()
        batchJob = null
    }

    fun saveItemToDownloads(itemId: String) {
        val currentState = _uiState.value
        if (currentState.isSavingAll || itemId in currentState.savingItemIds) return
        val item = currentState.queue.firstOrNull { it.id == itemId } ?: return
        val outPath = item.result?.outputPath ?: return

        viewModelScope.launch {
            _uiState.update { it.copy(savingItemIds = it.savingItemIds + itemId) }
            try {
                val file = File(outPath)
                val exists = withContext(Dispatchers.IO) { file.exists() }
                if (!exists) {
                    _uiState.update { it.copy(snackbarMessage = "Output file not found.") }
                    return@launch
                }
                val uri = storageManager.saveFileToMediaStore(
                    source = file,
                    displayName = file.name,
                    mimeType = "application/pdf",
                )
                _uiState.update { state ->
                    state.copy(
                        queue = state.queue.map {
                            if (it.id == itemId) it.copy(savedToDownloads = true, savedMediaStoreUri = uri)
                            else it
                        },
                        snackbarMessage = "Saved to Downloads/PaperKit/${file.name}",
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                _uiState.update { it.copy(snackbarMessage = "Save failed: ${err.message ?: "unknown error"}") }
            } finally {
                _uiState.update { it.copy(savingItemIds = it.savingItemIds - itemId) }
            }
        }
    }

    fun saveAllCompletedToDownloads() {
        val currentState = _uiState.value
        if (currentState.isSavingAll || currentState.isCompressing) return
        val completed = currentState.queue.filter {
            it.status == QueueItemStatus.COMPLETED && !it.savedToDownloads && it.result != null
        }
        if (completed.isEmpty()) return

        viewModelScope.launch {
            _uiState.update { it.copy(isSavingAll = true) }
            var savedCount = 0
            var failedCount = 0
            try {
                for (item in completed) {
                    val outPath = item.result?.outputPath
                    if (outPath == null) {
                        failedCount++
                        continue
                    }
                    val file = File(outPath)
                    val exists = withContext(Dispatchers.IO) { file.exists() }
                    if (!exists) {
                        failedCount++
                        continue
                    }
                    try {
                        val uri = storageManager.saveFileToMediaStore(
                            source = file,
                            displayName = file.name,
                            mimeType = "application/pdf",
                        )
                        savedCount++
                        _uiState.update { state ->
                            state.copy(
                                queue = state.queue.map {
                                    if (it.id == item.id) it.copy(savedToDownloads = true, savedMediaStoreUri = uri)
                                    else it
                                },
                            )
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        failedCount++
                    }
                }
                val message = when {
                    savedCount > 0 && failedCount > 0 ->
                        "Saved $savedCount PDF${if (savedCount == 1) "" else "s"} to Downloads/PaperKit ($failedCount failed)"
                    savedCount > 0 ->
                        "Saved $savedCount PDF${if (savedCount == 1) "" else "s"} to Downloads/PaperKit"
                    else ->
                        "Failed to save $failedCount PDF${if (failedCount == 1) "" else "s"} to Downloads"
                }
                _uiState.update { it.copy(snackbarMessage = message) }
            } finally {
                _uiState.update { it.copy(isSavingAll = false) }
            }
        }
    }

    fun getShareUriForItem(itemId: String): Pair<Uri, String>? {
        val item = _uiState.value.queue.firstOrNull { it.id == itemId } ?: return null
        val path = item.result?.outputPath ?: return null
        val file = File(path)
        if (!file.exists()) return null
        return runCatching { storageManager.getUriForFile(file) to "application/pdf" }.getOrNull()
    }

    fun openPreview(itemId: String) {
        val item = _uiState.value.queue.firstOrNull { it.id == itemId } ?: return
        val path = item.result?.outputPath ?: item.localInputPath
        val file = File(path)

        previewJob?.cancel()
        _previewBitmap.value = null
        _uiState.update {
            it.copy(
                previewItemId = itemId,
                previewPageIndex = 0,
                previewTotalPages = item.pageCount,
                isPreviewLoading = true,
            )
        }
        renderPreviewPage(file = file, requestedPageIndex = 0, commitPageIndex = 0)
    }

    fun changePreviewPage(delta: Int) {
        val state = _uiState.value
        val item = state.previewItem ?: return
        val maxIdx = (state.previewTotalPages - 1).coerceAtLeast(0)
        val next = (state.previewPageIndex + delta).coerceIn(0, maxIdx)
        if (next == state.previewPageIndex) return
        val path = item.result?.outputPath ?: item.localInputPath
        _uiState.update { it.copy(isPreviewLoading = true) }
        renderPreviewPage(file = File(path), requestedPageIndex = next, commitPageIndex = next)
    }

    fun closePreview() {
        previewRequestId.incrementAndGet()
        previewJob?.cancel()
        previewJob = null
        _uiState.update { it.copy(previewItemId = null, isPreviewLoading = false) }
        _previewBitmap.value = null
    }

    fun reportMessage(message: String) {
        _uiState.update { it.copy(snackbarMessage = message) }
    }

    fun consumeSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    private fun renderPreviewPage(file: File, requestedPageIndex: Int, commitPageIndex: Int) {
        previewJob?.cancel()
        val reqId = previewRequestId.incrementAndGet()
        previewJob = viewModelScope.launch {
            try {
                val (count, safeIdx, bmp) = withContext(Dispatchers.IO) {
                    if (!file.exists()) throw IllegalStateException("PDF file is missing.")
                    val c = rendererPool.getPageCount(file)
                    if (c <= 0) throw IllegalStateException("PDF contains no pages.")
                    val idx = requestedPageIndex.coerceIn(0, c - 1)
                    val rendered = rendererPool.renderPage(
                        pdfFile = file,
                        pageIndex = idx,
                        dpi = 144,
                        useCache = true,
                    )
                    Triple(c, idx, rendered)
                }
                if (reqId != previewRequestId.get() || _uiState.value.previewItemId == null) return@launch
                _previewBitmap.value = bmp
                _uiState.update {
                    it.copy(
                        previewPageIndex = safeIdx,
                        previewTotalPages = count,
                        isPreviewLoading = false,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                if (reqId != previewRequestId.get()) return@launch
                _uiState.update {
                    it.copy(
                        isPreviewLoading = false,
                        snackbarMessage = "Preview failed: ${toReadablePdfError(err)}",
                    )
                }
            }
        }
    }

    private fun buildActiveConfig(state: PdfCompressUiState): PdfCompressionConfig =
        when (state.modeTab) {
            CompressModeTab.PRESETS -> PdfCompressionConfig.fromPreset(state.selectedPreset)
            CompressModeTab.TARGET_SIZE -> PdfCompressionConfig(
                targetDpi = state.customDpi,
                jpegQuality = state.customJpegQuality,
                grayscale = state.grayscale,
                stripMetadata = state.stripMetadata,
                allowRasterFlatten = state.targetAllowRasterFlatten,
                targetSizeBytes = state.targetSizeBytes,
                maxSearchIterations = 7,
            )
            CompressModeTab.CUSTOM -> PdfCompressionConfig(
                targetDpi = state.customDpi,
                jpegQuality = state.customJpegQuality,
                grayscale = state.grayscale,
                stripMetadata = state.stripMetadata,
                allowRasterFlatten = state.allowRasterFlatten,
            )
        }

    private fun buildResultSummary(
        usedRasterFlatten: Boolean,
        reachedTarget: Boolean,
        hasTarget: Boolean,
        notShrunk: Boolean,
    ): String = when {
        notShrunk -> "Already optimal — output was not smaller than original"
        usedRasterFlatten && reachedTarget -> "Target met (raster flattened)"
        usedRasterFlatten -> "Raster flattened (closest size)"
        hasTarget && !reachedTarget -> "Smallest lossless-text result"
        else -> "Compressed (vector text kept)"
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

    private suspend fun getValidatedPageCount(file: File): Int {
        val count = rendererPool.getPageCount(file)
        if (count <= 0) {
            throw IllegalArgumentException("PDF document has no pages.")
        }
        return count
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

    override fun onCleared() {
        super.onCleared()
        importJob?.cancel()
        batchJob?.cancel()
        previewJob?.cancel()
        val filesToDelete = synchronized(trackedTempFiles) {
            val copy = trackedTempFiles.toList()
            trackedTempFiles.clear()
            copy
        }
        Thread {
            filesToDelete.forEach { path ->
                runCatching { File(path).delete() }
            }
            runCatching { rendererPool.close() }
        }.apply {
            isDaemon = true
            name = "pdfcompress-cleanup"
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
            return PdfCompressViewModel(
                appContext = context.applicationContext,
                storageManager = storageManager,
                recentFileRepository = recentFileRepository,
                defaultDpi = defaultDpi,
            ) as T
        }
    }
}
