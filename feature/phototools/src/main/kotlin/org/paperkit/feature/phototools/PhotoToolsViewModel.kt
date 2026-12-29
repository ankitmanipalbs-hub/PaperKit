package org.paperkit.feature.phototools

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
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
import org.paperkit.core.imaging.ImageFormat
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

class PhotoToolsViewModel(
    private val storageManager: StorageManager,
    private val recentFileRepository: RecentFileRepository,
    @Suppress("unused") private val defaultDpi: Int = 300,
) : ViewModel() {

    private val _uiState = MutableStateFlow(PhotoToolsUiState())
    val uiState: StateFlow<PhotoToolsUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null
    private var baseTransformJob: Job? = null
    private var previewJob: Job? = null
    private var batchJob: Job? = null
    private val loadRequestId = AtomicLong(0L)
    private val baseTransformRequestId = AtomicLong(0L)
    private val previewRequestId = AtomicLong(0L)

    private var currentSourceFullBitmap: Bitmap? = null
    private var currentSourceItemId: String? = null
    private var lastLoadedInitialUri: Uri? = null

    fun loadInitialUriIfNeeded(uri: Uri?) {
        if (uri == null || uri == lastLoadedInitialUri) return
        lastLoadedInitialUri = uri
        addImages(listOf(uri))
    }

    fun addImages(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingImage = true, errorMessage = null, previewFailed = false) }
            val (loadedItems, failedCount) = withContext(Dispatchers.IO) {
                var failed = 0
                val items = uris.mapNotNull { uri ->
                    runCatching {
                        val name = storageManager.queryDisplayName(uri) ?: "photo_${System.currentTimeMillis()}.jpg"
                        val (size, widthPx, heightPx) = probeImageInfo(uri)
                        PhotoItem(
                            id = UUID.randomUUID().toString(),
                            uri = uri,
                            displayName = name,
                            originalSizeBytes = size,
                            widthPx = widthPx,
                            heightPx = heightPx,
                        )
                    }.onFailure { failed++ }.getOrNull()
                }
                items to failed
            }
            if (loadedItems.isEmpty()) {
                _uiState.update {
                    it.copy(
                        isLoadingImage = false,
                        previewFailed = it.items.isEmpty(),
                        errorMessage = "Unable to read the selected image(s).",
                    )
                }
                return@launch
            }

            var shouldLoadPreview = false
            _uiState.update { state ->
                val prevCount = state.items.size
                shouldLoadPreview = prevCount == 0
                val newItems = state.items + loadedItems
                val newIdx = if (prevCount == 0) 0 else state.selectedItemIndex
                val first = newItems.getOrNull(newIdx)
                val updatedCompress = if (state.compress.exactWidthInput.isBlank() && first != null && first.widthPx > 0 && first.heightPx > 0) {
                    state.compress.copy(
                        exactWidthInput = first.widthPx.toString(),
                        exactHeightInput = first.heightPx.toString(),
                    )
                } else {
                    state.compress
                }
                state.copy(
                    items = newItems,
                    selectedItemIndex = newIdx,
                    compress = updatedCompress,
                    isLoadingImage = shouldLoadPreview,
                    results = emptyList(),
                    failedBatchNames = emptyList(),
                    showResultsSheet = false,
                    statusMessage = if (failedCount > 0) {
                        "Added ${loadedItems.size} photo(s) ($failedCount couldn't be read)"
                    } else {
                        state.statusMessage
                    },
                )
            }
            if (shouldLoadPreview) {
                loadSelectedItemPreview()
            }
        }
    }

    fun removeItem(index: Int) {
        val currentState = _uiState.value
        val current = currentState.items
        if (index !in current.indices) return
        val curIdx = currentState.selectedItemIndex
        val newList = current.toMutableList().also { it.removeAt(index) }
        val newIdx = when {
            newList.isEmpty() -> 0
            index < curIdx -> curIdx - 1
            index == curIdx -> curIdx.coerceAtMost(newList.lastIndex)
            else -> curIdx
        }
        val activeChanged = newList.isEmpty() || index == curIdx

        if (newList.isEmpty()) {
            loadRequestId.incrementAndGet()
            baseTransformRequestId.incrementAndGet()
            previewRequestId.incrementAndGet()
            loadJob?.cancel()
            baseTransformJob?.cancel()
            previewJob?.cancel()
            currentSourceFullBitmap = null
            currentSourceItemId = null
        }

        _uiState.update { state ->
            if (newList.isEmpty()) {
                state.copy(
                    items = emptyList(),
                    selectedItemIndex = 0,
                    isLoadingImage = false,
                    previewFailed = false,
                    isPreviewUpdating = false,
                    previewBaseBitmap = null,
                    previewBeforeBitmap = null,
                    previewAfterBitmap = null,
                    estimatedOutputBytes = null,
                    estimatedOutputWidth = 0,
                    estimatedOutputHeight = 0,
                    estimatedQualityUsed = null,
                    estimatedTargetMet = true,
                    results = emptyList(),
                    failedBatchNames = emptyList(),
                    showResultsSheet = false,
                )
            } else {
                state.copy(
                    items = newList,
                    selectedItemIndex = newIdx,
                    results = emptyList(),
                    failedBatchNames = emptyList(),
                )
            }
        }
        if (newList.isNotEmpty() && activeChanged) {
            loadSelectedItemPreview()
        }
    }

    fun selectItem(index: Int) {
        val items = _uiState.value.items
        if (index !in items.indices || index == _uiState.value.selectedItemIndex) return
        _uiState.update { it.copy(selectedItemIndex = index, previewFailed = false) }
        loadSelectedItemPreview()
    }

    fun retryPreviewLoad() {
        if (_uiState.value.items.isNotEmpty()) {
            loadSelectedItemPreview()
        }
    }

    fun setTab(tab: PhotoToolsTab) {
        _uiState.update { it.copy(activeTab = tab) }
        if (tab == PhotoToolsTab.COMPRESS) {
            scheduleLivePreview(immediate = true)
        }
    }

    fun applyQuickPreset(preset: QuickPreset) {
        _uiState.update { state ->
            var nextTransform = state.transform
            var nextCompress = state.compress

            preset.format?.let { fmt -> nextCompress = nextCompress.copy(format = fmt) }
            preset.targetKb?.let { kb ->
                nextCompress = nextCompress.copy(
                    mode = CompressMode.TARGET_SIZE,
                    targetSizeInput = kb.toString(),
                    targetSizeUnit = SizeUnit.KB,
                    allowDownscaleForTarget = true,
                )
                // Clear stale exact resize (e.g., Signature 140x60) when applying a pure KB target preset.
                if (preset.exactWidth == null && preset.exactHeight == null) {
                    nextCompress = nextCompress.copy(resizeMode = ResizeMode.ORIGINAL)
                }
            }
            if (preset.exactWidth != null && preset.exactHeight != null) {
                nextCompress = nextCompress.copy(
                    resizeMode = ResizeMode.EXACT,
                    exactWidthInput = preset.exactWidth.toString(),
                    exactHeightInput = preset.exactHeight.toString(),
                    lockAspectRatio = false,
                )
            }
            preset.aspectPreset?.let { aspect ->
                val bmp = state.previewBaseBitmap
                val rect = if (bmp != null) {
                    PhotoToolsProcessor.computeAspectLockedRect(bmp.width, bmp.height, aspect.ratio)
                } else {
                    NormalizedCropRect.FULL
                }
                nextTransform = nextTransform.copy(aspectPreset = aspect, cropRect = rect)
            }

            state.copy(
                activePreset = preset,
                transform = nextTransform,
                compress = nextCompress,
                activeTab = if (preset == QuickPreset.SQUARE_1_1) PhotoToolsTab.TRANSFORM else PhotoToolsTab.COMPRESS,
                statusMessage = "Preset applied: ${preset.label}",
            )
        }
        scheduleLivePreview(immediate = true)
    }

    fun setAspectPreset(preset: AspectPreset) {
        _uiState.update { state ->
            val bmp = state.previewBaseBitmap
            val rect = if (bmp != null) {
                PhotoToolsProcessor.computeAspectLockedRect(bmp.width, bmp.height, preset.ratio)
            } else {
                NormalizedCropRect.FULL
            }
            state.copy(
                activePreset = null,
                transform = state.transform.copy(aspectPreset = preset, cropRect = rect),
            )
        }
        scheduleLivePreview(immediate = false)
    }

    fun updateCropRect(rect: NormalizedCropRect) {
        _uiState.update { state ->
            state.copy(transform = state.transform.copy(cropRect = rect.clamped()))
        }
        scheduleLivePreview(immediate = false)
    }

    fun rotate90() {
        _uiState.update { state ->
            val nextRot = (state.transform.rotationDegrees + 90f) % 360f
            state.copy(
                activePreset = null,
                transform = state.transform.copy(
                    rotationDegrees = nextRot,
                    aspectPreset = AspectPreset.FREE,
                    cropRect = NormalizedCropRect.FULL,
                ),
            )
        }
        updatePreviewBaseAndCompress(debounceMs = 0L)
    }

    fun toggleFlipHorizontal() {
        _uiState.update { state ->
            state.copy(transform = state.transform.copy(flipHorizontal = !state.transform.flipHorizontal))
        }
        updatePreviewBaseAndCompress(debounceMs = 0L)
    }

    fun toggleFlipVertical() {
        _uiState.update { state ->
            state.copy(transform = state.transform.copy(flipVertical = !state.transform.flipVertical))
        }
        updatePreviewBaseAndCompress(debounceMs = 0L)
    }

    fun setStraightenDegrees(degrees: Float) {
        _uiState.update { state ->
            state.copy(transform = state.transform.copy(straightenDegrees = degrees.coerceIn(-45f, 45f)))
        }
        updatePreviewBaseAndCompress(debounceMs = 90L)
    }

    fun resetTransform() {
        _uiState.update { state ->
            state.copy(
                activePreset = null,
                transform = PhotoTransformState(),
            )
        }
        updatePreviewBaseAndCompress(debounceMs = 0L)
    }

    fun setOutputFormat(format: OutputFormatOption) {
        _uiState.update { state ->
            state.copy(activePreset = null, compress = state.compress.copy(format = format))
        }
        scheduleLivePreview(immediate = false)
    }

    fun setCompressMode(mode: CompressMode) {
        _uiState.update { state ->
            state.copy(activePreset = null, compress = state.compress.copy(mode = mode))
        }
        scheduleLivePreview(immediate = false)
    }

    fun setQuality(quality: Int) {
        _uiState.update { state ->
            state.copy(activePreset = null, compress = state.compress.copy(quality = quality.coerceIn(10, 100)))
        }
        scheduleLivePreview(immediate = false)
    }

    fun setTargetSizeInput(input: String) {
        // Keep raw characters (digits, '.', '-', ',') so inline validation surfaces honest errors.
        val limited = input.take(12)
        _uiState.update { state ->
            state.copy(activePreset = null, compress = state.compress.copy(targetSizeInput = limited))
        }
        scheduleLivePreview(immediate = false)
    }

    fun setTargetSizeUnit(unit: SizeUnit) {
        _uiState.update { state ->
            state.copy(activePreset = null, compress = state.compress.copy(targetSizeUnit = unit))
        }
        scheduleLivePreview(immediate = false)
    }

    fun setAllowDownscaleForTarget(allow: Boolean) {
        _uiState.update { state ->
            state.copy(compress = state.compress.copy(allowDownscaleForTarget = allow))
        }
        scheduleLivePreview(immediate = false)
    }

    fun setResizeMode(mode: ResizeMode) {
        _uiState.update { state ->
            val item = state.selectedItem
            val validDims = item != null && item.widthPx > 0 && item.heightPx > 0
            val next = state.compress.copy(
                resizeMode = mode,
                exactWidthInput = if (mode == ResizeMode.EXACT && state.compress.exactWidthInput.isBlank() && validDims) {
                    item!!.widthPx.toString()
                } else {
                    state.compress.exactWidthInput
                },
                exactHeightInput = if (mode == ResizeMode.EXACT && state.compress.exactHeightInput.isBlank() && validDims) {
                    item!!.heightPx.toString()
                } else {
                    state.compress.exactHeightInput
                },
            )
            state.copy(activePreset = null, compress = next)
        }
        scheduleLivePreview(immediate = false)
    }

    fun setResizePercentage(percent: Float) {
        _uiState.update { state ->
            state.copy(activePreset = null, compress = state.compress.copy(resizePercentage = percent.coerceIn(10f, 200f)))
        }
        scheduleLivePreview(immediate = false)
    }

    fun setExactWidth(input: String) {
        val digits = input.filter { it.isDigit() }.take(5)
        _uiState.update { state ->
            val item = state.selectedItem
            val nextH = if (state.compress.lockAspectRatio && digits.isNotBlank() && item != null && item.widthPx > 0 && item.heightPx > 0) {
                val w = digits.toIntOrNull()
                if (w != null && w > 0) {
                    val isQuarter = ((state.transform.rotationDegrees.roundToInt() % 180) + 180) % 180 == 90
                    val rotW = if (isQuarter) item.heightPx.toFloat() else item.widthPx.toFloat()
                    val rotH = if (isQuarter) item.widthPx.toFloat() else item.heightPx.toFloat()
                    val cropW = (rotW * state.transform.cropRect.width).coerceAtLeast(1f)
                    val cropH = (rotH * state.transform.cropRect.height).coerceAtLeast(1f)
                    (w * (cropH / cropW)).roundToInt().coerceAtLeast(1).toString()
                } else state.compress.exactHeightInput
            } else state.compress.exactHeightInput
            state.copy(
                activePreset = null,
                compress = state.compress.copy(exactWidthInput = digits, exactHeightInput = nextH),
            )
        }
        scheduleLivePreview(immediate = false)
    }

    fun setExactHeight(input: String) {
        val digits = input.filter { it.isDigit() }.take(5)
        _uiState.update { state ->
            val item = state.selectedItem
            val nextW = if (state.compress.lockAspectRatio && digits.isNotBlank() && item != null && item.widthPx > 0 && item.heightPx > 0) {
                val h = digits.toIntOrNull()
                if (h != null && h > 0) {
                    val isQuarter = ((state.transform.rotationDegrees.roundToInt() % 180) + 180) % 180 == 90
                    val rotW = if (isQuarter) item.heightPx.toFloat() else item.widthPx.toFloat()
                    val rotH = if (isQuarter) item.widthPx.toFloat() else item.heightPx.toFloat()
                    val cropW = (rotW * state.transform.cropRect.width).coerceAtLeast(1f)
                    val cropH = (rotH * state.transform.cropRect.height).coerceAtLeast(1f)
                    (h * (cropW / cropH)).roundToInt().coerceAtLeast(1).toString()
                } else state.compress.exactWidthInput
            } else state.compress.exactWidthInput
            state.copy(
                activePreset = null,
                compress = state.compress.copy(exactHeightInput = digits, exactWidthInput = nextW),
            )
        }
        scheduleLivePreview(immediate = false)
    }

    fun toggleLockAspectRatio() {
        _uiState.update { state ->
            state.copy(compress = state.compress.copy(lockAspectRatio = !state.compress.lockAspectRatio))
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null, errorMessage = null) }
    }

    fun dismissResultsSheet() {
        _uiState.update { it.copy(showResultsSheet = false) }
    }

    fun cancelBatch() {
        batchJob?.cancel()
        batchJob = null
        _uiState.update { it.copy(isBatchProcessing = false, batchProgress = 0f, batchStatusText = "") }
    }

    fun processBatchAndSave(saveToGallery: Boolean = true) {
        val state = _uiState.value
        if (state.items.isEmpty() || state.isBatchProcessing) return
        if (state.compress.mode == CompressMode.TARGET_SIZE) {
            val validation = state.compress.targetSizeValidation()
            if (validation.bytes == null) {
                _uiState.update { it.copy(errorMessage = validation.errorMessage ?: "Enter a valid target size greater than 0.") }
                return
            }
        }

        val itemsToRun = state.items
        val transformSnapshot = state.transform
        val compressSnapshot = state.compress

        batchJob?.cancel()
        batchJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBatchProcessing = true,
                    batchProgress = 0f,
                    batchStatusText = "Starting batch...",
                    failedBatchNames = emptyList(),
                    errorMessage = null,
                )
            }
            val outputResults = mutableListOf<ProcessedItemResult>()
            val failedNames = mutableListOf<String>()
            try {
                val total = itemsToRun.size
                itemsToRun.forEachIndexed { idx, item ->
                    currentCoroutineContext().ensureActive()
                    _uiState.update {
                        it.copy(
                            batchProgress = idx.toFloat() / total.toFloat(),
                            batchStatusText = "Processing ${idx + 1} of $total: ${item.displayName}",
                        )
                    }
                    try {
                        val result = withContext(Dispatchers.Default) {
                            val decoded = storageManager.decodeBitmapSafely(item.uri, maxDimensionPx = 2400)
                            try {
                                val compressed = PhotoToolsProcessor.processBitmap(
                                    source = decoded,
                                    transform = transformSnapshot,
                                    compress = compressSnapshot,
                                )
                                currentCoroutineContext().ensureActive()

                                val baseName = item.displayName.substringBeforeLast('.').ifBlank { "photo" }
                                val outputName = "${baseName}_paperkit.${compressed.format.extension}"
                                val outFile = withContext(Dispatchers.IO) {
                                    storageManager.createOutputFile(outputName, compressed.format.extension).also { f ->
                                        f.writeBytes(compressed.bytes)
                                    }
                                }
                                currentCoroutineContext().ensureActive()

                                val savedMedia = if (saveToGallery) {
                                    try {
                                        storageManager.saveFileToMediaStore(
                                            source = outFile,
                                            displayName = outFile.name,
                                            mimeType = compressed.format.mimeType,
                                            relativeSubdir = "PaperKit/Photos",
                                        )
                                        true
                                    } catch (ce: CancellationException) {
                                        throw ce
                                    } catch (_: Throwable) {
                                        false
                                    }
                                } else {
                                    false
                                }
                                currentCoroutineContext().ensureActive()

                                val shareUri = storageManager.getUriForFile(outFile)
                                try {
                                    recentFileRepository.add(
                                        RecentFile(
                                            title = outFile.name,
                                            path = outFile.absolutePath,
                                            mimeType = compressed.format.mimeType,
                                            sizeBytes = outFile.length(),
                                            originalSizeBytes = item.originalSizeBytes.takeIf { it > 0L },
                                            toolOrigin = ToolOrigin.PHOTO_TOOLS,
                                            pageCount = 1,
                                        ),
                                    )
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (_: Throwable) {
                                    // Non-fatal history logging failure
                                }
                                ProcessedItemResult(
                                    itemId = item.id,
                                    displayName = outFile.name,
                                    originalSizeBytes = item.originalSizeBytes,
                                    outputSizeBytes = outFile.length(),
                                    outputWidth = compressed.width,
                                    outputHeight = compressed.height,
                                    format = compressed.format,
                                    qualityUsed = compressed.quality,
                                    targetMet = compressed.targetMet,
                                    outputFile = outFile,
                                    shareUri = shareUri,
                                    savedToMediaStore = savedMedia,
                                )
                            } finally {
                                if (!decoded.isRecycled) decoded.recycle()
                            }
                        }
                        outputResults.add(result)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        failedNames.add(item.displayName)
                    }
                }

                val savedGalleryCount = outputResults.count { it.savedToMediaStore }
                val summary = when {
                    outputResults.isEmpty() -> null
                    saveToGallery && savedGalleryCount < outputResults.size ->
                        "Saved ${outputResults.size} image(s) ($savedGalleryCount to Gallery)" +
                            if (failedNames.isNotEmpty()) " · ${failedNames.size} failed" else ""
                    else ->
                        "Saved ${outputResults.size} image(s)" +
                            (if (saveToGallery) " to Gallery & PaperKit" else "") +
                            if (failedNames.isNotEmpty()) " · ${failedNames.size} failed" else ""
                }

                _uiState.update {
                    it.copy(
                        isBatchProcessing = false,
                        batchProgress = 1f,
                        batchStatusText = "",
                        results = outputResults,
                        failedBatchNames = failedNames,
                        showResultsSheet = outputResults.isNotEmpty(),
                        statusMessage = summary,
                        errorMessage = if (outputResults.isEmpty()) {
                            "Failed to process ${failedNames.size} image(s)."
                        } else {
                            null
                        },
                    )
                }
            } catch (_: CancellationException) {
                _uiState.update {
                    it.copy(
                        isBatchProcessing = false,
                        batchProgress = 0f,
                        batchStatusText = "",
                        statusMessage = if (outputResults.isNotEmpty()) {
                            "Cancelled after saving ${outputResults.size} image(s)"
                        } else {
                            "Processing cancelled"
                        },
                        results = outputResults,
                        failedBatchNames = failedNames,
                    )
                }
            }
        }
    }

    private fun loadSelectedItemPreview() {
        val item = _uiState.value.selectedItem ?: return
        loadJob?.cancel()
        baseTransformJob?.cancel()
        previewJob?.cancel()
        val reqId = loadRequestId.incrementAndGet()

        loadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoadingImage = true,
                    previewFailed = false,
                    errorMessage = null,
                    previewBaseBitmap = null,
                    previewBeforeBitmap = null,
                    previewAfterBitmap = null,
                )
            }
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    storageManager.decodeBitmapSafely(item.uri, maxDimensionPx = 1280)
                }.getOrNull()
            }
            if (reqId != loadRequestId.get() || _uiState.value.selectedItem?.id != item.id) return@launch
            if (loaded == null) {
                currentSourceFullBitmap = null
                currentSourceItemId = null
                _uiState.update {
                    it.copy(
                        isLoadingImage = false,
                        previewFailed = true,
                        errorMessage = "Could not load image preview.",
                    )
                }
                return@launch
            }
            currentSourceFullBitmap = loaded
            currentSourceItemId = item.id

            // Recompute aspect-locked cropRect for active aspectPreset when switching/loading images.
            _uiState.update { state ->
                val aspect = state.transform.aspectPreset
                val nextTransform = if (aspect != AspectPreset.FREE) {
                    val isQuarter = ((state.transform.rotationDegrees.roundToInt() % 180) + 180) % 180 == 90
                    val rotW = if (isQuarter) loaded.height else loaded.width
                    val rotH = if (isQuarter) loaded.width else loaded.height
                    state.transform.copy(
                        cropRect = PhotoToolsProcessor.computeAspectLockedRect(rotW, rotH, aspect.ratio),
                    )
                } else {
                    state.transform
                }
                state.copy(isLoadingImage = false, previewFailed = false, transform = nextTransform)
            }
            updatePreviewBaseAndCompress(debounceMs = 0L)
        }
    }

    private fun updatePreviewBaseAndCompress(debounceMs: Long = 0L) {
        val stateCheck = _uiState.value
        if (stateCheck.items.isEmpty()) return
        val src = currentSourceFullBitmap ?: return
        val itemId = currentSourceItemId ?: return

        baseTransformJob?.cancel()
        val reqId = baseTransformRequestId.incrementAndGet()
        baseTransformJob = viewModelScope.launch {
            if (debounceMs > 0L) delay(debounceMs)
            val state = _uiState.value
            if (state.items.isEmpty() || state.selectedItem?.id != itemId) return@launch
            val bgColor = if (state.compress.format.imageFormat == ImageFormat.JPEG) Color.WHITE else Color.TRANSPARENT
            val baseTransformed = withContext(Dispatchers.Default) {
                runCatching {
                    PhotoToolsProcessor.applyTransform(src, state.transform, applyCrop = false, backgroundColor = bgColor)
                }.getOrNull()
            }
            if (reqId != baseTransformRequestId.get() || _uiState.value.items.isEmpty()) return@launch
            if (baseTransformed != null) {
                _uiState.update { it.copy(previewBaseBitmap = baseTransformed) }
            }
            scheduleLivePreview(immediate = true)
        }
    }

    private fun scheduleLivePreview(immediate: Boolean) {
        val current = _uiState.value
        if (current.items.isEmpty()) return
        val src = currentSourceFullBitmap ?: return
        val itemId = currentSourceItemId ?: return

        previewJob?.cancel()
        val reqId = previewRequestId.incrementAndGet()
        previewJob = viewModelScope.launch {
            if (!immediate) delay(220L)
            val state = _uiState.value
            val selected = state.selectedItem ?: return@launch
            if (selected.id != itemId) return@launch
            if (state.compress.mode == CompressMode.TARGET_SIZE && state.compress.targetBytesOrNull() == null) {
                _uiState.update {
                    it.copy(
                        isPreviewUpdating = false,
                        estimatedOutputBytes = null,
                        estimatedQualityUsed = null,
                        estimatedTargetMet = false,
                    )
                }
                return@launch
            }

            _uiState.update { it.copy(isPreviewUpdating = true) }
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    val format = state.compress.format.imageFormat
                    val bgColor = if (format == ImageFormat.JPEG) Color.WHITE else Color.TRANSPARENT
                    val before = PhotoToolsProcessor.applyTransform(src, state.transform, applyCrop = true, backgroundColor = bgColor)
                    val encoded = PhotoToolsProcessor.processBitmap(src, state.transform, state.compress)
                    val after = decodeBytesBounded(encoded.bytes, maxDim = 1280) ?: before

                    // Estimate actual output dimensions from original resolution (not preview maxDim).
                    val (estW, estH) = if (state.compress.mode == CompressMode.TARGET_SIZE && encoded.scale < 0.999f) {
                        encoded.width to encoded.height
                    } else {
                        PhotoToolsProcessor.estimateDimensions(
                            sourceWidth = selected.widthPx,
                            sourceHeight = selected.heightPx,
                            transform = state.transform,
                            compress = state.compress,
                        )
                    }

                    // Scale preview byte size up if source preview was downscaled relative to original.
                    val scaleFactor = if (src.width > 0 && selected.widthPx > src.width &&
                        state.compress.resizeMode == ResizeMode.ORIGINAL &&
                        state.compress.mode == CompressMode.QUALITY
                    ) {
                        val areaRatio = (selected.widthPx.toDouble() * selected.heightPx.toDouble()) /
                            (src.width.toDouble() * src.height.toDouble())
                        areaRatio.coerceIn(1.0, 20.0)
                    } else {
                        1.0
                    }
                    val estBytes = if (state.compress.mode == CompressMode.TARGET_SIZE) {
                        encoded.sizeBytes
                    } else {
                        (encoded.sizeBytes * scaleFactor).toLong()
                    }
                    LivePreviewOutput(
                        before = before,
                        after = after,
                        estimatedBytes = estBytes,
                        estimatedWidth = estW,
                        estimatedHeight = estH,
                        qualityUsed = encoded.quality,
                        targetMet = encoded.targetMet,
                    )
                }.getOrNull()
            }
            if (reqId != previewRequestId.get() || _uiState.value.items.isEmpty()) return@launch
            if (result != null) {
                _uiState.update {
                    it.copy(
                        isPreviewUpdating = false,
                        previewBeforeBitmap = result.before,
                        previewAfterBitmap = result.after,
                        estimatedOutputBytes = result.estimatedBytes,
                        estimatedOutputWidth = result.estimatedWidth,
                        estimatedOutputHeight = result.estimatedHeight,
                        estimatedQualityUsed = result.qualityUsed,
                        estimatedTargetMet = result.targetMet,
                    )
                }
            } else {
                _uiState.update { it.copy(isPreviewUpdating = false) }
            }
        }
    }

    private fun decodeBytesBounded(bytes: ByteArray, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while ((maxOf(bounds.outWidth, bounds.outHeight) / sample) > maxDim) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private suspend fun probeImageInfo(uri: Uri): Triple<Long, Int, Int> {
        val tmp = storageManager.createTempFile("probe_", storageManager.guessExtension(uri), subDir = "phototools")
        return try {
            storageManager.copyUriToFile(uri, tmp)
            val sizeBytes = tmp.length()
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(tmp.absolutePath, opts)
            var w = opts.outWidth.coerceAtLeast(0)
            var h = opts.outHeight.coerceAtLeast(0)
            val orientation = runCatching {
                ExifInterface(tmp.absolutePath).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
            if (orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
                orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
                orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
                orientation == ExifInterface.ORIENTATION_TRANSVERSE
            ) {
                val swap = w
                w = h
                h = swap
            }
            Triple(sizeBytes, w, h)
        } catch (_: Throwable) {
            val fallbackSize = if (uri.scheme == "file") uri.path?.let { File(it).length() } ?: 0L else 0L
            Triple(fallbackSize, 0, 0)
        } finally {
            tmp.delete()
        }
    }

    override fun onCleared() {
        super.onCleared()
        loadJob?.cancel()
        baseTransformJob?.cancel()
        previewJob?.cancel()
        batchJob?.cancel()
        currentSourceFullBitmap = null
    }

    private data class LivePreviewOutput(
        val before: Bitmap,
        val after: Bitmap,
        val estimatedBytes: Long,
        val estimatedWidth: Int,
        val estimatedHeight: Int,
        val qualityUsed: Int,
        val targetMet: Boolean,
    )
}
