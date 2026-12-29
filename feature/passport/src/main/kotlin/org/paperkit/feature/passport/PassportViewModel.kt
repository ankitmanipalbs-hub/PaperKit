package org.paperkit.feature.passport

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.paperkit.core.common.LengthUnit
import org.paperkit.core.common.RecentFile
import org.paperkit.core.common.RecentFileRepository
import org.paperkit.core.common.StorageManager
import org.paperkit.core.common.ToolOrigin
import org.paperkit.core.common.UnitConverter
import org.paperkit.core.imaging.PassportBackgroundRemover
import org.paperkit.core.imaging.SegmentationEngine
import org.paperkit.core.imaging.SheetLayoutCalculator
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

class PassportViewModel(
    private val appContext: Context,
    private val storageManager: StorageManager,
    private val recentFileRepository: RecentFileRepository,
    defaultDpi: Int = 300,
    private val savedStateHandle: SavedStateHandle? = null,
) : ViewModel() {

    private val backgroundRemover = PassportBackgroundRemover(appContext.applicationContext)

    private val _uiState = MutableStateFlow(
        PassportUiState(
            sheetConfig = PrintSheetConfig(dpi = if (defaultDpi in listOf(200, 300, 600)) defaultDpi else 300),
            isMediaPipeModelAvailable = runCatching { backgroundRemover.isMediaPipeModelPresent() }.getOrDefault(false),
        ),
    )
    val uiState: StateFlow<PassportUiState> = _uiState.asStateFlow()

    private var composeJob: Job? = null
    private var bgRemovalJob: Job? = null
    private var loadImageJob: Job? = null
    private var lastInitialUri: Uri? = null
    private var inMemoryPendingCameraPath: String? = null

    init {
        recalculateLayout()
    }

    fun loadInitialUriIfNeeded(uri: Uri?) {
        if (uri == null || uri == lastInitialUri) return
        lastInitialUri = uri

        val mime = runCatching { appContext.contentResolver.getType(uri) }.getOrNull()
        val pathLower = uri.toString().lowercase(Locale.ROOT)
        if (mime == "application/pdf" || pathLower.endsWith(".pdf")) {
            _uiState.update {
                it.copy(errorMessage = "PDF files cannot be opened in Passport Studio. Select an image instead.")
            }
            return
        }
        loadSourcePhoto(uri, advanceToCrop = true)
    }

    private fun savePendingCameraPath(path: String?) {
        inMemoryPendingCameraPath = path
        savedStateHandle?.set(KEY_PENDING_CAMERA_PATH, path)
    }

    private fun consumePendingCameraPath(): String? {
        val path = savedStateHandle?.get<String>(KEY_PENDING_CAMERA_PATH) ?: inMemoryPendingCameraPath
        savePendingCameraPath(null)
        return path
    }

    fun createCameraCaptureUri(): Uri {
        val file = storageManager.createTempFile("passport_cam_", "jpg", subDir = "passport")
        savePendingCameraPath(file.absolutePath)
        return storageManager.getUriForFile(file)
    }

    fun onCameraCaptureResult(success: Boolean) {
        val path = consumePendingCameraPath()
        val file = path?.let { File(it) }
        if (!success || file == null || !file.exists() || file.length() == 0L) {
            if (file != null) {
                viewModelScope.launch(Dispatchers.IO) { runCatching { file.delete() } }
            }
            return
        }
        val uri = storageManager.getUriForFile(file)
        loadSourcePhoto(uri, advanceToCrop = true)
    }

    fun loadSourcePhoto(uri: Uri, advanceToCrop: Boolean = true) {
        loadImageJob?.cancel()
        bgRemovalJob?.cancel()
        composeJob?.cancel()
        loadImageJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingImage = true, errorMessage = null) }
            val decoded = try {
                withContext(Dispatchers.IO) {
                    storageManager.decodeBitmapSafely(uri, maxDimensionPx = 2048)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
            if (decoded == null) {
                _uiState.update {
                    it.copy(isLoadingImage = false, errorMessage = "Unable to decode the selected photo.")
                }
                return@launch
            }
            _uiState.update { state ->
                state.copy(
                    sourceUri = uri,
                    sourceBitmap = decoded,
                    cutoutBitmap = null,
                    cutoutCacheKey = null,
                    segmentationEngine = null,
                    foregroundCoverage = null,
                    adjustments = state.adjustments.copy(bgRemovalEnabled = false),
                    cropTransform = PassportCropTransform(),
                    isLoadingImage = false,
                    isRemovingBackground = false,
                    step = if (advanceToCrop) PassportStep.CROP_BG else state.step,
                )
            }
            recomputeComposedPhoto(immediate = true)
            recalculateLayout()
        }
    }

    fun setStep(step: PassportStep) {
        if (step != PassportStep.SETUP && _uiState.value.sourceBitmap == null) {
            _uiState.update { it.copy(errorMessage = "Select or capture a photo first.") }
            return
        }
        _uiState.update { it.copy(step = step) }
        if (step == PassportStep.PRINT_SHEET) {
            recalculateLayout()
        }
    }

    fun selectPreset(preset: PassportPhotoPreset) {
        bgRemovalJob?.cancel()
        _uiState.update { state ->
            state.copy(
                selectedPreset = preset,
                cutoutBitmap = null,
                cutoutCacheKey = null,
                segmentationEngine = null,
                foregroundCoverage = null,
                isRemovingBackground = false,
                adjustments = state.adjustments.copy(bgRemovalEnabled = false),
                cropTransform = PassportCropTransform(rotationDegrees = state.cropTransform.rotationDegrees),
            )
        }
        recomputeComposedPhoto(immediate = true)
        recalculateLayout()
    }

    fun updateCustomDimensions(width: String? = null, height: String? = null, unit: LengthUnit? = null) {
        bgRemovalJob?.cancel()
        _uiState.update { state ->
            val targetUnit = unit ?: state.customUnit
            val nextWidth: String
            val nextHeight: String
            if (unit != null && unit != state.customUnit) {
                val parsedW = state.customWidthInput.toDoubleOrNull()?.takeIf { it > 0.0 }
                val parsedH = state.customHeightInput.toDoubleOrNull()?.takeIf { it > 0.0 }
                nextWidth = parsedW?.let {
                    formatDimensionInput(UnitConverter.convert(it, state.customUnit, unit), unit)
                } ?: state.customWidthInput
                nextHeight = parsedH?.let {
                    formatDimensionInput(UnitConverter.convert(it, state.customUnit, unit), unit)
                } ?: state.customHeightInput
            } else {
                nextWidth = width?.let(::sanitizeDecimalInput) ?: state.customWidthInput
                nextHeight = height?.let(::sanitizeDecimalInput) ?: state.customHeightInput
            }
            val dimsChanged = nextWidth != state.customWidthInput ||
                nextHeight != state.customHeightInput ||
                targetUnit != state.customUnit
            state.copy(
                customWidthInput = nextWidth,
                customHeightInput = nextHeight,
                customUnit = targetUnit,
                cutoutBitmap = if (dimsChanged) null else state.cutoutBitmap,
                cutoutCacheKey = if (dimsChanged) null else state.cutoutCacheKey,
                segmentationEngine = if (dimsChanged) null else state.segmentationEngine,
                foregroundCoverage = if (dimsChanged) null else state.foregroundCoverage,
                isRemovingBackground = if (dimsChanged) false else state.isRemovingBackground,
                adjustments = if (dimsChanged) state.adjustments.copy(bgRemovalEnabled = false) else state.adjustments,
            )
        }
        recomputeComposedPhoto(immediate = false)
        recalculateLayout()
    }

    fun updateCropTransform(transform: PassportCropTransform) {
        val clamped = transform.copy(
            zoom = transform.zoom.coerceIn(1f, 4f),
            panX = transform.panX.coerceIn(-1f, 1f),
            panY = transform.panY.coerceIn(-1f, 1f),
        )
        val current = _uiState.value.cropTransform
        if (clamped == current) return

        bgRemovalJob?.cancel()
        _uiState.update { state ->
            state.copy(
                cropTransform = clamped,
                cutoutBitmap = null,
                cutoutCacheKey = null,
                segmentationEngine = null,
                foregroundCoverage = null,
                isRemovingBackground = false,
                adjustments = state.adjustments.copy(bgRemovalEnabled = false),
            )
        }
        recomputeComposedPhoto(immediate = false)
    }

    fun rotate90() {
        val current = _uiState.value.cropTransform
        updateCropTransform(
            current.copy(
                rotationDegrees = (current.rotationDegrees + 90f) % 360f,
                panX = 0f,
                panY = 0f,
            ),
        )
    }

    fun toggleHeadGuide() {
        _uiState.update { it.copy(adjustments = it.adjustments.copy(showHeadGuide = !it.adjustments.showHeadGuide)) }
    }

    fun toggleCutBorder() {
        _uiState.update { it.copy(adjustments = it.adjustments.copy(cutBorderEnabled = !it.adjustments.cutBorderEnabled)) }
        recomputeComposedPhoto(immediate = true)
    }

    fun selectBgSwatch(swatchId: String) {
        _uiState.update { state ->
            state.copy(
                adjustments = state.adjustments.copy(
                    selectedSwatchId = swatchId,
                    bgRemovalEnabled = state.cutoutBitmap != null,
                ),
            )
        }
        val state = _uiState.value
        if (state.cutoutBitmap == null || state.cutoutCacheKey != buildCutoutCacheKey(state)) {
            runBackgroundRemoval()
        } else {
            recomputeComposedPhoto(immediate = true)
        }
    }

    fun setCustomBgColor(colorArgb: Int) {
        _uiState.update { state ->
            state.copy(
                adjustments = state.adjustments.copy(
                    selectedSwatchId = "custom",
                    customBgColorArgb = colorArgb,
                    bgRemovalEnabled = state.cutoutBitmap != null,
                ),
            )
        }
        val state = _uiState.value
        if (state.cutoutBitmap == null || state.cutoutCacheKey != buildCutoutCacheKey(state)) {
            runBackgroundRemoval()
        } else {
            recomputeComposedPhoto(immediate = true)
        }
    }

    fun setBgRemovalEnabled(enabled: Boolean) {
        if (enabled) {
            val state = _uiState.value
            if (state.cutoutBitmap != null && state.cutoutCacheKey == buildCutoutCacheKey(state)) {
                _uiState.update { it.copy(adjustments = it.adjustments.copy(bgRemovalEnabled = true)) }
                recomputeComposedPhoto(immediate = true)
            } else {
                runBackgroundRemoval()
            }
        } else {
            bgRemovalJob?.cancel()
            _uiState.update {
                it.copy(
                    isRemovingBackground = false,
                    adjustments = it.adjustments.copy(bgRemovalEnabled = false),
                )
            }
            recomputeComposedPhoto(immediate = true)
        }
    }

    fun updateFeatherAndHalo(feather: Float? = null, haloErode: Int? = null) {
        _uiState.update { state ->
            state.copy(
                adjustments = state.adjustments.copy(
                    featherRadiusPx = feather?.coerceIn(0f, 8f) ?: state.adjustments.featherRadiusPx,
                    haloErodePx = haloErode?.coerceIn(0, 4) ?: state.adjustments.haloErodePx,
                ),
            )
        }
    }

    fun updateColorAdjustments(exposure: Float? = null, contrast: Float? = null, warmth: Float? = null) {
        _uiState.update { state ->
            state.copy(
                adjustments = state.adjustments.copy(
                    exposure = exposure?.coerceIn(-1f, 1f) ?: state.adjustments.exposure,
                    contrast = contrast?.coerceIn(0.6f, 1.6f) ?: state.adjustments.contrast,
                    warmth = warmth?.coerceIn(-1f, 1f) ?: state.adjustments.warmth,
                ),
            )
        }
        recomputeComposedPhoto(immediate = false)
    }

    fun resetColorAdjustments() {
        _uiState.update { state ->
            state.copy(
                adjustments = state.adjustments.copy(
                    exposure = 0f,
                    contrast = 1f,
                    warmth = 0f,
                ),
            )
        }
        recomputeComposedPhoto(immediate = true)
    }

    fun runBackgroundRemoval() {
        val state = _uiState.value
        val src = state.sourceBitmap ?: return
        val expectedKey = buildCutoutCacheKey(state)

        bgRemovalJob?.cancel()
        bgRemovalJob = viewModelScope.launch {
            _uiState.update { it.copy(isRemovingBackground = true, errorMessage = null) }
            val result = try {
                withContext(Dispatchers.Default) {
                    val cropped = PassportImageEngine.cropAspectLocked(
                        source = src,
                        targetAspect = state.effectivePhotoPreset.aspectRatio,
                        crop = state.cropTransform,
                        outputWidthPx = 900,
                    )
                    val removal = backgroundRemover.removeBackground(
                        source = cropped,
                        featherRadiusPx = state.adjustments.featherRadiusPx,
                        haloErodePx = state.adjustments.haloErodePx,
                    )
                    Triple(cropped, removal, expectedKey)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }

            // Ignore stale result if crop/preset/edge settings changed while segmenting
            if (buildCutoutCacheKey(_uiState.value) != expectedKey) {
                return@launch
            }

            if (result == null) {
                _uiState.update {
                    it.copy(
                        isRemovingBackground = false,
                        adjustments = it.adjustments.copy(bgRemovalEnabled = false),
                        errorMessage = "Background removal failed; keeping original photo.",
                    )
                }
                recomputeComposedPhoto(immediate = true)
                return@launch
            }

            val (cropped, removal, key) = result
            val succeeded = removal.engine != SegmentationEngine.NONE
            _uiState.update {
                it.copy(
                    isRemovingBackground = false,
                    croppedPreviewBitmap = cropped,
                    cutoutBitmap = if (succeeded) removal.cutoutBitmap else null,
                    cutoutCacheKey = if (succeeded) key else null,
                    segmentationEngine = removal.engine,
                    foregroundCoverage = if (succeeded) removal.foregroundCoverage else null,
                    adjustments = it.adjustments.copy(bgRemovalEnabled = succeeded),
                    statusMessage = if (succeeded) {
                        "Background removed (${removal.engine.displayName})"
                    } else {
                        "Could not segment foreground; keeping original background."
                    },
                )
            }
            recomputeComposedPhoto(immediate = true)
        }
    }

    fun updateSheetConfig(transform: (PrintSheetConfig) -> PrintSheetConfig) {
        _uiState.update { it.copy(sheetConfig = transform(it.sheetConfig)) }
        recalculateLayout()
    }

    fun setMaxFillCopies() {
        _uiState.update { it.copy(sheetConfig = it.sheetConfig.copy(requestedCopies = null)) }
        recalculateLayout()
    }

    fun exportAndSave() {
        val state = _uiState.value
        val src = state.sourceBitmap ?: return
        if (state.isExporting) return

        viewModelScope.launch {
            val layout = runCatching { computeLayout(state) }.getOrNull()
            if (layout == null || layout.copyCount <= 0) {
                _uiState.update {
                    it.copy(
                        errorMessage = "No photos fit on this paper size. Reduce margins or choose a larger sheet.",
                    )
                }
                return@launch
            }

            _uiState.update { it.copy(isExporting = true, errorMessage = null) }
            try {
                val preset = state.effectivePhotoPreset
                val cfg = state.sheetConfig
                val currentCacheKey = buildCutoutCacheKey(state)

                val exportResult = withContext(Dispatchers.Default) {
                    // Respect requested DPI directly for SINGLE exports (no bogus 300..1800 clamp)
                    val targetPhotoWidthPx = if (cfg.isSinglePhoto) {
                        SheetLayoutCalculator.mmToPx(preset.widthMm, cfg.dpi).coerceIn(32, 4800)
                    } else {
                        SheetLayoutCalculator.mmToPx(preset.widthMm, cfg.dpi).coerceIn(64, 3600)
                    }
                    val croppedHiRes = PassportImageEngine.cropAspectLocked(
                        source = src,
                        targetAspect = preset.aspectRatio,
                        crop = state.cropTransform,
                        outputWidthPx = targetPhotoWidthPx,
                    )

                    val cutoutHiRes = if (state.adjustments.bgRemovalEnabled) {
                        val existing = state.cutoutBitmap
                        if (existing != null && !existing.isRecycled && state.cutoutCacheKey == currentCacheKey) {
                            Bitmap.createScaledBitmap(existing, croppedHiRes.width, croppedHiRes.height, true)
                        } else {
                            val removal = backgroundRemover.removeBackground(
                                source = croppedHiRes,
                                featherRadiusPx = state.adjustments.featherRadiusPx,
                                haloErodePx = state.adjustments.haloErodePx,
                            )
                            if (removal.engine != SegmentationEngine.NONE) removal.cutoutBitmap else null
                        }
                    } else null

                    val effectiveAdjustments = if (state.adjustments.bgRemovalEnabled && cutoutHiRes == null) {
                        state.adjustments.copy(bgRemovalEnabled = false)
                    } else {
                        state.adjustments
                    }
                    val borderPx = (croppedHiRes.width * 0.0045f).coerceAtLeast(1.5f)
                    val photoFinal = PassportImageEngine.composePassportPhoto(
                        croppedSource = croppedHiRes,
                        cutoutBitmap = cutoutHiRes,
                        adjustments = effectiveAdjustments,
                        borderWidthPxOverride = borderPx,
                    )

                    val baseLabel = preset.id + if (cfg.isSinglePhoto) "_single" else "_${cfg.pagePreset.name.lowercase()}"
                    val outputFile = withContext(Dispatchers.IO) {
                        storageManager.createOutputFile(
                            displayName = "passport_${baseLabel}_${cfg.dpi}dpi.${cfg.exportFormat.extension}",
                            extension = cfg.exportFormat.extension,
                        )
                    }

                    var outW: Int
                    var outH: Int
                    var effectiveDpi = cfg.dpi
                    var targetKbRequested: Int? = null
                    var targetKbMet = true
                    var downscaledForMemory = false

                    when (cfg.exportFormat) {
                        PassportExportFormat.PDF -> {
                            withContext(Dispatchers.IO) {
                                PassportImageEngine.exportPrintSheetPdf(
                                    photo = photoFinal,
                                    layout = layout,
                                    showCutGuides = cfg.showCutGuides && !cfg.isSinglePhoto,
                                    outputFile = outputFile,
                                )
                            }
                            if (cfg.isSinglePhoto) {
                                outW = photoFinal.width
                                outH = photoFinal.height
                            } else {
                                outW = layout.pageWidthPx
                                outH = layout.pageHeightPx
                            }
                        }
                        PassportExportFormat.PNG, PassportExportFormat.JPEG -> {
                            val sheetBmp = if (cfg.isSinglePhoto) {
                                photoFinal
                            } else {
                                PassportImageEngine.renderSheetBitmap(
                                    photo = photoFinal,
                                    layout = layout,
                                    showCutGuides = cfg.showCutGuides,
                                )
                            }
                            val targetKb = if (cfg.isSinglePhoto && cfg.singleTargetKbEnabled) {
                                cfg.singleTargetKbInput.toIntOrNull()?.takeIf { it > 0 }
                            } else null
                            targetKbRequested = targetKb

                            val compression = withContext(Dispatchers.IO) {
                                PassportImageEngine.exportRaster(
                                    bitmap = sheetBmp,
                                    format = cfg.exportFormat,
                                    outputFile = outputFile,
                                    targetKb = targetKb,
                                )
                            }
                            val unscaledExpectedW = if (cfg.isSinglePhoto) photoFinal.width else layout.pageWidthPx
                            outW = compression.width
                            outH = compression.height
                            targetKbMet = compression.targetMet
                            if (!cfg.isSinglePhoto && sheetBmp.width < layout.pageWidthPx) {
                                downscaledForMemory = true
                            }
                            if (unscaledExpectedW > 0 && outW < unscaledExpectedW) {
                                effectiveDpi = (cfg.dpi.toFloat() * outW.toFloat() / unscaledExpectedW.toFloat())
                                    .roundToInt()
                                    .coerceAtLeast(1)
                            }
                            if (sheetBmp !== photoFinal && !sheetBmp.isRecycled) sheetBmp.recycle()
                        }
                    }

                    // P0 fix: never recycle live sourceBitmap or state.cutoutBitmap
                    if (!photoFinal.isRecycled) photoFinal.recycle()
                    if (cutoutHiRes != null && cutoutHiRes !== state.cutoutBitmap && !cutoutHiRes.isRecycled) {
                        cutoutHiRes.recycle()
                    }
                    if (croppedHiRes !== src && !croppedHiRes.isRecycled) {
                        croppedHiRes.recycle()
                    }

                    val mediaStoreResult = withContext(Dispatchers.IO) {
                        runCatching {
                            storageManager.saveFileToMediaStore(
                                source = outputFile,
                                displayName = outputFile.name,
                                mimeType = cfg.exportFormat.mimeType,
                                relativeSubdir = "PaperKit/Passport",
                            )
                        }
                    }
                    val savedMedia = mediaStoreResult.isSuccess
                    val mediaStoreWarning = mediaStoreResult.exceptionOrNull()?.let { err ->
                        "Saved inside app storage only; could not copy to PaperKit folder (${err.message ?: "storage error"})."
                    }

                    val sizeBytes = withContext(Dispatchers.IO) { outputFile.length() }
                    val shareUri = storageManager.getUriForFile(outputFile)
                    recentFileRepository.add(
                        RecentFile(
                            title = outputFile.name,
                            path = outputFile.absolutePath,
                            mimeType = cfg.exportFormat.mimeType,
                            sizeBytes = sizeBytes,
                            originalSizeBytes = null,
                            toolOrigin = ToolOrigin.PASSPORT,
                            pageCount = 1,
                        ),
                    )

                    PassportExportResult(
                        outputFile = outputFile,
                        shareUri = shareUri,
                        mimeType = cfg.exportFormat.mimeType,
                        fileSizeBytes = sizeBytes,
                        copyCount = layout.copyCount,
                        dpi = effectiveDpi,
                        widthPx = outW,
                        heightPx = outH,
                        savedToMediaStore = savedMedia,
                        targetKbRequested = targetKbRequested,
                        targetKbMet = targetKbMet,
                        mediaStoreWarning = mediaStoreWarning,
                        downscaledForMemory = downscaledForMemory,
                    )
                }

                val statusMsg = when {
                    exportResult.targetKbRequested != null && !exportResult.targetKbMet ->
                        "Saved ${exportResult.outputFile.name} (could not compress below ${exportResult.targetKbRequested} KB)"
                    else -> "Saved ${exportResult.outputFile.name}"
                }
                _uiState.update {
                    it.copy(
                        isExporting = false,
                        exportResult = exportResult,
                        statusMessage = statusMsg,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isExporting = false,
                        errorMessage = t.message ?: "Failed to export passport sheet.",
                    )
                }
            }
        }
    }

    fun dismissExportResult() {
        _uiState.update { it.copy(exportResult = null) }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null, errorMessage = null) }
    }

    private fun recomputeComposedPhoto(immediate: Boolean) {
        val src = _uiState.value.sourceBitmap ?: return
        composeJob?.cancel()
        composeJob = viewModelScope.launch {
            if (!immediate) delay(30L)
            val state = _uiState.value
            val pair = try {
                withContext(Dispatchers.Default) {
                    val cropped = PassportImageEngine.cropAspectLocked(
                        source = src,
                        targetAspect = state.effectivePhotoPreset.aspectRatio,
                        crop = state.cropTransform,
                        outputWidthPx = 720,
                    )
                    val cutout = if (
                        state.adjustments.bgRemovalEnabled &&
                        state.cutoutBitmap != null &&
                        !state.cutoutBitmap.isRecycled &&
                        state.cutoutCacheKey == buildCutoutCacheKey(state)
                    ) {
                        state.cutoutBitmap
                    } else null
                    val composed = PassportImageEngine.composePassportPhoto(
                        croppedSource = cropped,
                        cutoutBitmap = cutout,
                        adjustments = state.adjustments,
                    )
                    cropped to composed
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
            if (pair != null) {
                _uiState.update {
                    it.copy(
                        croppedPreviewBitmap = pair.first,
                        composedPhotoBitmap = pair.second,
                    )
                }
            }
        }
    }

    private fun recalculateLayout() {
        val state = _uiState.value
        val result = runCatching { computeLayout(state) }.getOrNull()
        _uiState.update { it.copy(layoutResult = result) }
    }

    private fun computeLayout(state: PassportUiState): SheetLayoutCalculator.SheetLayoutResult {
        val cfg = state.sheetConfig
        val customW = cfg.customWidthMmInput.toDoubleOrNull()?.coerceIn(40.0, 600.0) ?: 210.0
        val customH = cfg.customHeightMmInput.toDoubleOrNull()?.coerceIn(40.0, 600.0) ?: 297.0
        return SheetLayoutCalculator.calculate(
            SheetLayoutCalculator.SheetLayoutRequest(
                photoSize = state.effectivePhotoPreset.toPhotoSizeMm(),
                pagePreset = cfg.pagePreset,
                orientation = cfg.orientation,
                dpi = cfg.dpi,
                marginMm = cfg.marginMm.toDouble().coerceAtLeast(0.0),
                spacingMm = cfg.spacingMm.toDouble().coerceAtLeast(0.0),
                customPageWidthMm = customW,
                customPageHeightMm = customH,
                maxCopies = cfg.requestedCopies,
                centerGrid = true,
            ),
        )
    }

    private fun buildCutoutCacheKey(state: PassportUiState): String {
        val p = state.effectivePhotoPreset
        val c = state.cropTransform
        val a = state.adjustments
        return "${(p.widthMm * 10).roundToInt()}x${(p.heightMm * 10).roundToInt()}" +
            "_${(c.zoom * 100).roundToInt()}" +
            "_${(c.panX * 100).roundToInt()}" +
            "_${(c.panY * 100).roundToInt()}" +
            "_${c.rotationDegrees.roundToInt()}" +
            "_f${(a.featherRadiusPx * 10).roundToInt()}" +
            "_h${a.haloErodePx}"
    }

    private fun formatDimensionInput(value: Double, unit: LengthUnit): String {
        return when (unit) {
            LengthUnit.MM -> String.format(Locale.US, "%.1f", value).removeSuffix(".0")
            LengthUnit.IN -> String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')
            LengthUnit.CM, LengthUnit.PT -> String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')
            LengthUnit.PX -> value.roundToInt().toString()
        }
    }

    override fun onCleared() {
        super.onCleared()
        composeJob?.cancel()
        bgRemovalJob?.cancel()
        loadImageJob?.cancel()
        backgroundRemover.close()
    }

    companion object {
        private const val KEY_PENDING_CAMERA_PATH = "passport_pending_camera_file_path"
    }
}
