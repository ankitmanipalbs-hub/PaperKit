package org.paperkit.feature.scanner

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import org.paperkit.core.common.RecentFileRepository
import org.paperkit.core.common.StorageManager
import org.paperkit.core.designsystem.components.ProcessingProgressDialog

/**
 * Entry composable for PaperKit Tool 1 — CamScanner-style offline Document Scanner.
 */
@Composable
fun ScannerRoute(
    storageManager: StorageManager,
    recentFileRepository: RecentFileRepository,
    defaultDpi: Int = 300,
    initialUri: Uri? = null,
    onBack: () -> Unit,
    onShareUri: (Uri, String) -> Unit = { _, _ -> },
    onOpenInTool: (String, Uri) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    val viewModel: ScannerViewModel = viewModel(
        factory = ScannerViewModel.factory(
            context = context,
            storageManager = storageManager,
            recentFileRepository = recentFileRepository,
            defaultDpi = defaultDpi,
            initialUri = initialUri,
        ),
    )

    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(initialUri) {
        viewModel.handleInitialUri(initialUri)
    }

    LaunchedEffect(uiState.statusMessage) {
        val msg = uiState.statusMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearStatus()
        }
    }

    val handleBack = {
        if (!viewModel.navigateBack()) {
            onBack()
        }
    }

    BackHandler(onBack = handleBack)

    Box(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize()) {
            when (uiState.step) {
                    ScannerStep.CAMERA -> ScannerCameraScreen(
                        uiState = uiState,
                        autoCaptureEvents = viewModel.autoCaptureEvents,
                        onBack = handleBack,
                        onCreateCaptureFile = {
                            storageManager.createTempFile("cam_capture_", "jpg", "scanner")
                        },
                        onPhotoCaptured = viewModel::onPhotoCaptured,
                        onCaptureFailed = viewModel::onCaptureFailed,
                        onSetCapturing = viewModel::setCapturing,
                        onAnalyzeFrame = viewModel::analyzeLiveFrame,
                        onCycleFlash = viewModel::cycleFlashMode,
                        onToggleAutoCapture = viewModel::toggleAutoCapture,
                        onImportGallery = viewModel::importGalleryImages,
                        onDoneToReview = viewModel::openReview,
                    )

                    ScannerStep.CORNER_ADJUST -> CornerAdjustScreen(
                        uiState = uiState,
                        onBack = handleBack,
                        onQuadChange = viewModel::updateActiveQuad,
                        onAutoSnap = viewModel::autoSnapActiveQuad,
                        onFullPage = viewModel::resetQuadToFullPage,
                        onRotate90 = viewModel::rotateActivePage90,
                        onConfirm = viewModel::confirmCornersAndWarp,
                    )

                    ScannerStep.ENHANCE_FILTER -> EnhanceFilterScreen(
                        uiState = uiState,
                        onBack = handleBack,
                        onSelectFilter = viewModel::selectFilter,
                        onBrightnessChange = viewModel::updateBrightness,
                        onContrastChange = viewModel::updateContrast,
                        onSharpnessChange = viewModel::updateSharpness,
                        onResetSliders = viewModel::resetEnhancementSliders,
                        onApplyToAll = viewModel::applyEnhancementToAllPages,
                        onConfirm = viewModel::confirmEnhancement,
                    )

                    ScannerStep.REVIEW -> ScanReviewScreen(
                        uiState = uiState,
                        onBack = handleBack,
                        onAddPage = viewModel::openCameraForNewPage,
                        onMoveLeft = viewModel::movePageLeft,
                        onMoveRight = viewModel::movePageRight,
                        onEditCorners = viewModel::editPageCorners,
                        onEditFilter = viewModel::editPageFilter,
                        onRetakePage = viewModel::retakePage,
                        onDeletePage = viewModel::deletePage,
                        onSelectExportFormat = viewModel::setExportFormat,
                        onToggleSearchablePdf = viewModel::setSearchablePdfEnabled,
                        onSelectOcrScript = viewModel::setOcrScriptOption,
                        onExport = viewModel::exportDocument,
                    )
                }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(androidx.compose.ui.Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(
                    start = 16.dp,
                    end = 16.dp,
                    bottom = if (uiState.step == ScannerStep.CAMERA) 112.dp else 16.dp,
                ),
        )

        if (uiState.isProcessing) {
            ProcessingProgressDialog(
                title = uiState.processingTitle.ifBlank { "Processing…" },
                message = uiState.processingMessage,
                progress = uiState.processingProgress,
            )
        }

        uiState.exportResult?.let { result ->
            ExportSuccessDialog(
                result = result,
                onDismiss = viewModel::dismissExportResult,
                onShare = onShareUri,
                onOpenInTool = onOpenInTool,
            )
        }

        uiState.errorMessage?.let { error ->
            AlertDialog(
                onDismissRequest = viewModel::clearError,
                title = { Text("Scanner Error") },
                text = { Text(error) },
                confirmButton = {
                    TextButton(onClick = viewModel::clearError) {
                        Text("OK")
                    }
                },
            )
        }
    }
}
