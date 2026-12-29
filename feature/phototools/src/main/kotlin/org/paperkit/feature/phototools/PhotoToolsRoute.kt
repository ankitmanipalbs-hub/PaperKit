package org.paperkit.feature.phototools

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import org.paperkit.core.common.RecentFileRepository
import org.paperkit.core.common.StorageManager
import org.paperkit.core.common.UnitConverter
import org.paperkit.core.designsystem.components.BeforeAfterSlider
import org.paperkit.core.designsystem.components.EmptyStateCard
import org.paperkit.core.designsystem.components.OfflinePrivacyBadge
import org.paperkit.core.designsystem.components.PaperKitTopBar
import org.paperkit.core.designsystem.components.ProcessingProgressDialog
import org.paperkit.core.designsystem.components.ToolActionChip

@Composable
fun PhotoToolsRoute(
    storageManager: StorageManager,
    recentFileRepository: RecentFileRepository,
    defaultDpi: Int = 300,
    initialUri: Uri? = null,
    onBack: () -> Unit,
    onShareUri: (Uri, String) -> Unit = { _, _ -> },
) {
    val factory = remember(storageManager, recentFileRepository, defaultDpi) {
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return PhotoToolsViewModel(storageManager, recentFileRepository, defaultDpi) as T
            }
        }
    }
    val vm: PhotoToolsViewModel = viewModel(factory = factory)
    val state by vm.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    val beforeImageBitmap = remember(state.previewBeforeBitmap) {
        state.previewBeforeBitmap?.asImageBitmap()
    }
    val afterImageBitmap = remember(state.previewAfterBitmap) {
        state.previewAfterBitmap?.asImageBitmap()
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

    val pickMultipleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 25),
    ) { uris ->
        if (uris.isNotEmpty()) vm.addImages(uris)
    }

    val launchPicker = {
        pickMultipleLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    val targetValid = state.compress.mode != CompressMode.TARGET_SIZE || state.compress.targetBytesOrNull() != null

    Scaffold(
        topBar = {
            PaperKitTopBar(
                title = "Photo Tools",
                subtitle = if (state.items.isEmpty()) "Compress, Resize & Crop" else "${state.items.size} image(s) queued",
                onBack = onBack,
                actions = {
                    IconButton(onClick = launchPicker) {
                        Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = "Add photos")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (state.items.isNotEmpty()) {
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
                        val latest = state.results.lastOrNull()
                        if (latest != null) {
                            OutlinedButton(
                                onClick = { onShareUri(latest.shareUri, latest.format.mimeType) },
                            ) {
                                Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Share")
                            }
                        }
                        Button(
                            onClick = { vm.processBatchAndSave(saveToGallery = true) },
                            enabled = !state.isBatchProcessing && targetValid,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (state.items.size > 1) {
                                    "Save All (${state.items.size})"
                                } else {
                                    "Compress & Save"
                                },
                            )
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
            if (state.items.isEmpty()) {
                OfflinePrivacyBadge("100% On-Device · EXIF-Safe")
                EmptyStateCard(
                    icon = Icons.Rounded.Image,
                    title = "Pick Photos to Compress, Resize or Crop",
                    description = "Batch-process single or multiple photos offline. Hit exact upload limits like Under 20 KB, 50 KB, 100 KB, or Signature 140×60 px.",
                    actionLabel = "Select Photos",
                    onAction = launchPicker,
                )
                Text("Quick Presets", style = MaterialTheme.typography.titleSmall)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    QuickPreset.entries.forEach { preset ->
                        ToolActionChip(
                            label = preset.label,
                            selected = state.activePreset == preset,
                            onClick = {
                                vm.applyQuickPreset(preset)
                                launchPicker()
                            },
                        )
                    }
                }
            } else {
                // Quick preset strip
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    QuickPreset.entries.forEach { preset ->
                        ToolActionChip(
                            label = preset.label,
                            selected = state.activePreset == preset,
                            onClick = { vm.applyQuickPreset(preset) },
                        )
                    }
                }

                // Queue strip (shown even for 1 photo so users can remove it)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    state.items.forEachIndexed { idx, item ->
                        val selected = idx == state.selectedItemIndex
                        Surface(
                            onClick = { vm.selectItem(idx) },
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            },
                            border = BorderStroke(
                                1.dp,
                                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                            ),
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 12.dp, end = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "${idx + 1}. ${item.displayName}",
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.width(104.dp),
                                )
                                IconButton(
                                    onClick = { vm.removeItem(idx) },
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = "Remove ${item.displayName}",
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                // Selected item info line
                state.selectedItem?.let { item ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = item.displayName,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        val dims = if (item.widthPx > 0 && item.heightPx > 0) "${item.widthPx}×${item.heightPx} · " else ""
                        Text(
                            text = "$dims${UnitConverter.formatBytes(item.originalSizeBytes)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                // Main Preview Area
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(290.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        state.isLoadingImage -> CircularProgressIndicator()
                        state.previewFailed -> {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "Unable to decode preview for this image.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error,
                                )
                                OutlinedButton(onClick = vm::retryPreviewLoad) {
                                    Text("Retry")
                                }
                            }
                        }
                        state.activeTab == PhotoToolsTab.TRANSFORM && state.previewBaseBitmap != null -> {
                            InteractiveCropOverlay(
                                bitmap = state.previewBaseBitmap!!,
                                cropRect = state.transform.cropRect,
                                aspectRatio = state.transform.aspectPreset.ratio,
                                onCropRectChange = vm::updateCropRect,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        state.activeTab == PhotoToolsTab.COMPRESS &&
                            beforeImageBitmap != null &&
                            afterImageBitmap != null -> {
                            BeforeAfterSlider(
                                before = beforeImageBitmap,
                                after = afterImageBitmap,
                                beforeLabel = if (state.transform.hasChanges) "Transformed" else "Original",
                                afterLabel = state.estimatedOutputBytes?.let { UnitConverter.formatBytes(it) } ?: "Compressed",
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        state.isPreviewUpdating -> CircularProgressIndicator()
                        else -> {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = if (state.compress.mode == CompressMode.TARGET_SIZE && !targetValid) {
                                        "Enter a valid target size to preview compression."
                                    } else {
                                        "Preview unavailable."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                OutlinedButton(onClick = vm::retryPreviewLoad) {
                                    Text("Retry")
                                }
                            }
                        }
                    }
                }

                // Mode Tabs
                TabRow(selectedTabIndex = state.activeTab.ordinal) {
                    PhotoToolsTab.entries.forEach { tab ->
                        Tab(
                            selected = state.activeTab == tab,
                            onClick = { vm.setTab(tab) },
                            text = { Text(tab.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            icon = {
                                Icon(
                                    imageVector = if (tab == PhotoToolsTab.TRANSFORM) {
                                        Icons.Rounded.Crop
                                    } else {
                                        Icons.Rounded.Compress
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                        )
                    }
                }

                // Active Tab Controls
                when (state.activeTab) {
                    PhotoToolsTab.TRANSFORM -> {
                        TransformTabContent(
                            transform = state.transform,
                            onAspectPreset = vm::setAspectPreset,
                            onRotate90 = vm::rotate90,
                            onFlipH = vm::toggleFlipHorizontal,
                            onFlipV = vm::toggleFlipVertical,
                            onStraightenChange = vm::setStraightenDegrees,
                            onReset = vm::resetTransform,
                        )
                    }
                    PhotoToolsTab.COMPRESS -> {
                        CompressTabContent(
                            compress = state.compress,
                            originalSizeBytes = state.selectedItem?.originalSizeBytes ?: 0L,
                            estimatedBytes = state.estimatedOutputBytes,
                            estimatedWidth = state.estimatedOutputWidth,
                            estimatedHeight = state.estimatedOutputHeight,
                            estimatedQualityUsed = state.estimatedQualityUsed,
                            estimatedTargetMet = state.estimatedTargetMet,
                            isPreviewUpdating = state.isPreviewUpdating,
                            onFormatChange = vm::setOutputFormat,
                            onModeChange = vm::setCompressMode,
                            onQualityChange = vm::setQuality,
                            onTargetInputChange = vm::setTargetSizeInput,
                            onTargetUnitChange = vm::setTargetSizeUnit,
                            onAllowDownscaleChange = vm::setAllowDownscaleForTarget,
                            onResizeModeChange = vm::setResizeMode,
                            onResizePercentChange = vm::setResizePercentage,
                            onExactWidthChange = vm::setExactWidth,
                            onExactHeightChange = vm::setExactHeight,
                            onToggleAspectLock = vm::toggleLockAspectRatio,
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
            }
        }
    }

    if (state.isBatchProcessing) {
        ProcessingProgressDialog(
            title = "Processing Photos",
            message = state.batchStatusText,
            progress = state.batchProgress,
            onCancel = vm::cancelBatch,
        )
    }

    if (state.showResultsSheet && state.results.isNotEmpty()) {
        BatchResultsSheet(
            results = state.results,
            failedNames = state.failedBatchNames,
            onDismiss = vm::dismissResultsSheet,
            onShare = onShareUri,
        )
    }
}
