package org.paperkit.feature.passport

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import org.paperkit.core.common.RecentFileRepository
import org.paperkit.core.common.StorageManager
import org.paperkit.core.designsystem.components.PaperKitTopBar
import org.paperkit.core.designsystem.components.ProcessingProgressDialog

@Composable
fun PassportRoute(
    storageManager: StorageManager,
    recentFileRepository: RecentFileRepository,
    defaultDpi: Int = 300,
    initialUri: Uri? = null,
    onBack: () -> Unit,
    onShareUri: (Uri, String) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current.applicationContext
    val factory = remember(context, storageManager, recentFileRepository, defaultDpi) {
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                val savedStateHandle = runCatching { extras.createSavedStateHandle() }.getOrNull()
                return PassportViewModel(
                    appContext = context,
                    storageManager = storageManager,
                    recentFileRepository = recentFileRepository,
                    defaultDpi = defaultDpi,
                    savedStateHandle = savedStateHandle,
                ) as T
            }
        }
    }
    val vm: PassportViewModel = viewModel(factory = factory)
    val state by vm.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var showCustomColorDialog by remember { mutableStateOf(false) }

    val handleBack = {
        when (state.step) {
            PassportStep.PRINT_SHEET -> vm.setStep(PassportStep.CROP_BG)
            PassportStep.CROP_BG -> vm.setStep(PassportStep.SETUP)
            PassportStep.SETUP -> onBack()
        }
    }

    BackHandler(enabled = state.step != PassportStep.SETUP) {
        handleBack()
    }

    LaunchedEffect(initialUri) {
        vm.loadInitialUriIfNeeded(initialUri)
    }

    LaunchedEffect(state.statusMessage, state.errorMessage) {
        val msg = state.errorMessage ?: state.statusMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            vm.clearStatusMessage()
        }
    }

    val pickPhotoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) vm.loadSourcePhoto(uri, advanceToCrop = true)
    }

    val takePictureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture(),
    ) { success ->
        vm.onCameraCaptureResult(success)
    }

    val launchCameraIntent: () -> Unit = {
        runCatching {
            val captureUri = vm.createCameraCaptureUri()
            takePictureLauncher.launch(captureUri)
        }.onFailure { err ->
            vm.onCameraCaptureResult(false)
            scope.launch {
                snackbarHostState.showSnackbar(err.message ?: "No camera app available.")
            }
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            launchCameraIntent()
        } else {
            scope.launch {
                snackbarHostState.showSnackbar("Camera permission is required to take a passport photo.")
            }
        }
    }

    val canExport = !state.isExporting &&
        state.sourceBitmap != null &&
        (state.layoutResult?.copyCount ?: 0) > 0

    Scaffold(
        topBar = {
            PaperKitTopBar(
                title = "Passport Studio",
                subtitle = state.effectivePhotoPreset.let { "${it.name} · ${it.displayDimension}" },
                onBack = handleBack,
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            Surface(
                tonalElevation = 3.dp,
                color = MaterialTheme.colorScheme.surface,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (state.step != PassportStep.SETUP) {
                        OutlinedButton(onClick = handleBack) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Back")
                        }
                    }

                    when (state.step) {
                        PassportStep.SETUP -> {
                            Button(
                                onClick = { vm.setStep(PassportStep.CROP_BG) },
                                enabled = state.sourceBitmap != null,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Continue to Crop")
                                Spacer(Modifier.width(6.dp))
                                Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                        }
                        PassportStep.CROP_BG -> {
                            Button(
                                onClick = { vm.setStep(PassportStep.PRINT_SHEET) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Print Sheet Layout")
                                Spacer(Modifier.width(6.dp))
                                Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                        }
                        PassportStep.PRINT_SHEET -> {
                            Button(
                                onClick = vm::exportAndSave,
                                enabled = canExport,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Export ${state.sheetConfig.exportFormat.label}")
                            }
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            PassportStepBar(
                currentStep = state.step,
                hasPhoto = state.sourceBitmap != null,
                onStepSelected = vm::setStep,
            )

            when (state.step) {
                PassportStep.SETUP -> {
                    PassportSetupStep(
                        state = state,
                        onSelectPreset = vm::selectPreset,
                        onCustomChange = vm::updateCustomDimensions,
                        onPickGallery = {
                            runCatching {
                                pickPhotoLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            }.onFailure { err ->
                                scope.launch {
                                    snackbarHostState.showSnackbar(err.message ?: "Unable to open gallery picker.")
                                }
                            }
                        },
                        onLaunchCamera = {
                            val hasPermission = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.CAMERA,
                            ) == PackageManager.PERMISSION_GRANTED
                            if (hasPermission) {
                                launchCameraIntent()
                            } else {
                                runCatching {
                                    cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                                }.onFailure { err ->
                                    scope.launch {
                                        snackbarHostState.showSnackbar(err.message ?: "Unable to request camera permission.")
                                    }
                                }
                            }
                        },
                    )
                }
                PassportStep.CROP_BG -> {
                    PassportCropBgStep(
                        state = state,
                        onCropTransformChange = vm::updateCropTransform,
                        onRotate90 = vm::rotate90,
                        onToggleHeadGuide = vm::toggleHeadGuide,
                        onRemoveBackground = vm::runBackgroundRemoval,
                        onSetBgRemovalEnabled = vm::setBgRemovalEnabled,
                        onSelectSwatch = vm::selectBgSwatch,
                        onOpenCustomColor = { showCustomColorDialog = true },
                        onFeatherHaloChange = vm::updateFeatherAndHalo,
                        onColorAdjustChange = vm::updateColorAdjustments,
                        onResetColors = vm::resetColorAdjustments,
                        onToggleCutBorder = vm::toggleCutBorder,
                    )
                }
                PassportStep.PRINT_SHEET -> {
                    PassportPrintSheetStep(
                        state = state,
                        onConfigChange = vm::updateSheetConfig,
                        onMaxFill = vm::setMaxFillCopies,
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
        }
    }

    if (showCustomColorDialog) {
        CustomBgColorDialog(
            initialColorArgb = state.adjustments.customBgColorArgb,
            onDismiss = { showCustomColorDialog = false },
            onColorSelected = { color ->
                showCustomColorDialog = false
                vm.setCustomBgColor(color)
            },
        )
    }

    if (state.isExporting) {
        ProcessingProgressDialog(
            title = "Generating Passport Sheet",
            message = "Rendering ${state.sheetConfig.exportFormat.label} at ${state.sheetConfig.dpi} DPI...",
        )
    }

    state.exportResult?.let { res ->
        PassportExportResultDialog(
            result = res,
            onDismiss = vm::dismissExportResult,
            onShare = onShareUri,
        )
    }
}
