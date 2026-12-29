package org.paperkit.feature.pdfcompress

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import org.paperkit.core.common.RecentFileRepository
import org.paperkit.core.common.StorageManager
import org.paperkit.core.common.UnitConverter
import org.paperkit.core.designsystem.components.EmptyStateCard
import org.paperkit.core.designsystem.components.OfflinePrivacyBadge
import org.paperkit.core.designsystem.components.PaperKitTopBar
import org.paperkit.core.designsystem.components.ProcessingProgressDialog
import org.paperkit.core.designsystem.components.SizeDeltaBadge
import org.paperkit.core.designsystem.components.ToolActionChip
import org.paperkit.core.designsystem.theme.PaperKitColors
import org.paperkit.core.pdf.CompressionPreset
import kotlin.math.roundToInt

@Composable
fun PdfCompressRoute(
    storageManager: StorageManager,
    recentFileRepository: RecentFileRepository,
    defaultDpi: Int = 150,
    initialUri: Uri? = null,
    onBack: () -> Unit,
    onShareUri: (Uri, String) -> Unit = { _, _ -> },
    onOpenInTool: (String, Uri) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    val viewModel: PdfCompressViewModel = viewModel(
        factory = PdfCompressViewModel.Factory(
            context = context,
            storageManager = storageManager,
            recentFileRepository = recentFileRepository,
            defaultDpi = defaultDpi,
        ),
    )

    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val previewBitmap by viewModel.previewBitmap.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val isBusy = state.isImporting || state.isCompressing

    val multiPdfPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.addPdfs(uris)
        }
    }

    LaunchedEffect(initialUri) {
        viewModel.consumeInitialUri(initialUri)
    }

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.consumeSnackbar()
    }

    Scaffold(
        topBar = {
            PaperKitTopBar(
                title = "PDF Compressor",
                subtitle = if (state.queue.isEmpty()) {
                    "Shrink PDFs offline, keep text sharp"
                } else {
                    "${state.queue.size} file${if (state.queue.size == 1) "" else "s"} · ${UnitConverter.formatBytes(state.totalOriginalBytes)}"
                },
                onBack = onBack,
                actions = {
                    if (state.queue.isNotEmpty()) {
                        TextButton(
                            onClick = { viewModel.clearQueue() },
                            enabled = !isBusy,
                        ) {
                            Text("Clear")
                        }
                    }
                    IconButton(
                        onClick = { multiPdfPicker.launch(arrayOf("application/pdf")) },
                        enabled = !isBusy,
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = "Add PDFs")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (state.queue.isNotEmpty()) {
                Surface(
                    tonalElevation = 3.dp,
                    shadowElevation = 6.dp,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (state.completedCount > 0) {
                            OutlinedButton(
                                onClick = { viewModel.saveAllCompletedToDownloads() },
                                enabled = !isBusy && !state.isSavingAll && state.unsavedCompletedCount > 0,
                            ) {
                                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    when {
                                        state.isSavingAll -> "Saving…"
                                        state.unsavedCompletedCount == 0 -> "All Saved"
                                        else -> "Save All (${state.unsavedCompletedCount})"
                                    },
                                )
                            }
                        }
                        val targetValid = state.modeTab != CompressModeTab.TARGET_SIZE || state.targetSizeBytes != null
                        Button(
                            onClick = { viewModel.startBatchCompression() },
                            modifier = Modifier.weight(1f),
                            enabled = !isBusy && targetValid,
                        ) {
                            Icon(Icons.Rounded.Compress, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (state.queue.size == 1) {
                                    "Compress PDF"
                                } else {
                                    "Compress ${state.queue.size} PDFs"
                                },
                            )
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                OfflinePrivacyBadge(text = "100% On-Device · Vector Text Preserved")
            }

            // Configuration Card with Presets / Target Size / Custom tabs
            item {
                CompressionConfigCard(
                    state = state,
                    onSelectTab = viewModel::selectModeTab,
                    onSelectPreset = viewModel::selectPreset,
                    onApplyQuickTarget = viewModel::applyQuickTarget,
                    onTargetAmountChange = viewModel::updateTargetAmount,
                    onTargetUnitChange = viewModel::updateTargetUnit,
                    onTargetAllowRasterFlattenChange = viewModel::updateTargetAllowRasterFlatten,
                    onDpiChange = viewModel::updateCustomDpi,
                    onQualityChange = viewModel::updateCustomQuality,
                    onGrayscaleChange = viewModel::updateGrayscale,
                    onStripMetadataChange = viewModel::updateStripMetadata,
                    onAllowRasterFlattenChange = viewModel::updateAllowRasterFlatten,
                )
            }

            if (state.queue.isEmpty()) {
                item {
                    EmptyStateCard(
                        icon = Icons.Rounded.PictureAsPdf,
                        title = "No PDFs selected yet",
                        description = "Pick one or multiple PDFs to shrink them for email, WhatsApp, or government upload portals — completely offline.",
                        actionLabel = "Select PDFs",
                        onAction = {
                            if (!isBusy) multiPdfPicker.launch(arrayOf("application/pdf"))
                        },
                    )
                }
            } else {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Queue (${state.queue.size})",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        if (state.completedCount > 0) {
                            SizeDeltaBadge(
                                originalBytes = state.totalCompletedOriginalBytes,
                                newBytes = state.totalCompressedBytes,
                            )
                        }
                    }
                }

                items(state.queue, key = { it.id }) { item ->
                    val isItemSaving = state.isSavingAll || item.id in state.savingItemIds
                    QueueItemCard(
                        item = item,
                        isBusy = isBusy,
                        isSaving = isItemSaving,
                        onPreview = { viewModel.openPreview(item.id) },
                        onSave = { viewModel.saveItemToDownloads(item.id) },
                        onShare = {
                            val pair = viewModel.getShareUriForItem(item.id)
                            if (pair != null) {
                                onShareUri(pair.first, pair.second)
                            } else {
                                viewModel.reportMessage("Compressed file is unavailable to share.")
                            }
                        },
                        onEditPdf = {
                            val pair = viewModel.getShareUriForItem(item.id)
                            if (pair != null) {
                                onOpenInTool("pdfeditor", pair.first)
                            } else {
                                viewModel.reportMessage("Compressed file is unavailable to open in Editor.")
                            }
                        },
                        onRemove = { viewModel.removeItem(item.id) },
                    )
                }

                item {
                    OutlinedButton(
                        onClick = { multiPdfPicker.launch(arrayOf("application/pdf")) },
                        enabled = !isBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Add More PDFs")
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(8.dp)) }
        }
    }

    if (state.isImporting) {
        ProcessingProgressDialog(
            title = "Importing PDFs…",
            message = "Validating PDF structure, page count, and file sizes locally.",
        )
    }

    if (state.isCompressing) {
        ProcessingProgressDialog(
            title = "Compressing PDFs…",
            message = state.batchStatusText,
            progress = state.batchProgress,
            onCancel = { viewModel.cancelBatch() },
        )
    }

    val previewItem = state.previewItem
    if (previewItem != null) {
        PdfCompressPreviewDialog(
            item = previewItem,
            bitmap = previewBitmap,
            pageIndex = state.previewPageIndex,
            totalPages = state.previewTotalPages,
            isLoading = state.isPreviewLoading,
            isSaving = state.isSavingAll || previewItem.id in state.savingItemIds,
            onPrevPage = { viewModel.changePreviewPage(-1) },
            onNextPage = { viewModel.changePreviewPage(1) },
            onSaveToDownloads = { viewModel.saveItemToDownloads(previewItem.id) },
            onShare = {
                val pair = viewModel.getShareUriForItem(previewItem.id)
                if (pair != null) {
                    onShareUri(pair.first, pair.second)
                } else {
                    viewModel.reportMessage("Compressed file is unavailable to share.")
                }
            },
            onEditPdf = {
                val pair = viewModel.getShareUriForItem(previewItem.id)
                if (pair != null) {
                    viewModel.closePreview()
                    onOpenInTool("pdfeditor", pair.first)
                } else {
                    viewModel.reportMessage("Compressed file is unavailable to open in Editor.")
                }
            },
            onDismiss = { viewModel.closePreview() },
        )
    }
}

@Composable
private fun CompressionConfigCard(
    state: PdfCompressUiState,
    onSelectTab: (CompressModeTab) -> Unit,
    onSelectPreset: (CompressionPreset) -> Unit,
    onApplyQuickTarget: (QuickTargetChip) -> Unit,
    onTargetAmountChange: (String) -> Unit,
    onTargetUnitChange: (TargetSizeUnit) -> Unit,
    onTargetAllowRasterFlattenChange: (Boolean) -> Unit,
    onDpiChange: (Int) -> Unit,
    onQualityChange: (Int) -> Unit,
    onGrayscaleChange: (Boolean) -> Unit,
    onStripMetadataChange: (Boolean) -> Unit,
    onAllowRasterFlattenChange: (Boolean) -> Unit,
) {
    val warningColor = if (isSystemInDarkTheme()) PaperKitColors.WarmAmber else Color(0xFFB45309)

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            TabRow(
                selectedTabIndex = state.modeTab.ordinal,
                containerColor = MaterialTheme.colorScheme.surface,
            ) {
                CompressModeTab.entries.forEach { tab ->
                    Tab(
                        selected = state.modeTab == tab,
                        onClick = { onSelectTab(tab) },
                        text = {
                            Text(
                                text = tab.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (state.modeTab) {
                    CompressModeTab.PRESETS -> {
                        CompressionPreset.entries.forEach { preset ->
                            val selected = state.selectedPreset == preset
                            Surface(
                                onClick = { onSelectPreset(preset) },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                                },
                                border = BorderStroke(
                                    width = if (selected) 1.5.dp else 1.dp,
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.outlineVariant
                                    },
                                ),
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = preset.displayName,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            text = preset.description,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    if (selected) {
                                        Icon(
                                            imageVector = Icons.Rounded.CheckCircle,
                                            contentDescription = "Selected",
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    CompressModeTab.TARGET_SIZE -> {
                        val validation = state.targetValidation
                        Text(
                            text = "Ideal for government, exam & job upload portals.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            OutlinedTextField(
                                value = state.targetAmountInput,
                                onValueChange = onTargetAmountChange,
                                label = { Text("Max Size") },
                                singleLine = true,
                                isError = validation.errorMessage != null,
                                supportingText = {
                                    when {
                                        validation.errorMessage != null -> Text(validation.errorMessage)
                                        validation.warningMessage != null -> Text(
                                            text = validation.warningMessage,
                                            color = warningColor,
                                        )
                                    }
                                },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier.weight(1f),
                            )
                            SingleChoiceSegmentedButtonRow(
                                modifier = Modifier.padding(top = 8.dp),
                            ) {
                                TargetSizeUnit.entries.forEachIndexed { index, unit ->
                                    SegmentedButton(
                                        selected = state.targetUnit == unit,
                                        onClick = { onTargetUnitChange(unit) },
                                        shape = SegmentedButtonDefaults.itemShape(
                                            index = index,
                                            count = TargetSizeUnit.entries.size,
                                        ),
                                    ) {
                                        Text(unit.label)
                                    }
                                }
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            DefaultQuickTargetChips.forEach { chip ->
                                val isMatch = state.targetAmountInput == chip.displayAmount &&
                                    state.targetUnit == chip.unit
                                ToolActionChip(
                                    label = chip.label,
                                    selected = isMatch,
                                    onClick = { onApplyQuickTarget(chip) },
                                )
                            }
                        }
                        ToggleRow(
                            title = "Allow Raster Flatten if needed",
                            subtitle = "Falls back to flattened page images only if vector compression still exceeds target",
                            checked = state.targetAllowRasterFlatten,
                            onCheckedChange = onTargetAllowRasterFlattenChange,
                        )
                    }

                    CompressModeTab.CUSTOM -> {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text("Target Image DPI", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "${state.customDpi} DPI",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Slider(
                                value = state.customDpi.toFloat(),
                                onValueChange = { onDpiChange(it.roundToInt()) },
                                valueRange = 72f..300f,
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text("JPEG Quality", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "${state.customJpegQuality}%",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Slider(
                                value = state.customJpegQuality.toFloat(),
                                onValueChange = { onQualityChange(it.roundToInt()) },
                                valueRange = 15f..95f,
                            )
                        }
                        ToggleRow(
                            title = "Convert images to Grayscale",
                            subtitle = "Reduces size further for text-heavy scans",
                            checked = state.grayscale,
                            onCheckedChange = onGrayscaleChange,
                        )
                        ToggleRow(
                            title = "Strip Metadata & Thumbnails",
                            subtitle = "Removes EXIF/XMP/author info for privacy & smaller files",
                            checked = state.stripMetadata,
                            onCheckedChange = onStripMetadataChange,
                        )
                        ToggleRow(
                            title = "Allow Raster Flatten if needed",
                            subtitle = "Permits page rasterization only when falling back from target-size limits",
                            checked = state.allowRasterFlatten,
                            onCheckedChange = onAllowRasterFlattenChange,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun QueueItemCard(
    item: PdfQueueItem,
    isBusy: Boolean,
    isSaving: Boolean,
    onPreview: () -> Unit,
    onSave: () -> Unit,
    onShare: () -> Unit,
    onEditPdf: () -> Unit,
    onRemove: () -> Unit,
) {
    val warningColor = if (isSystemInDarkTheme()) PaperKitColors.WarmAmber else Color(0xFFB45309)

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PictureAsPdf,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(8.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${UnitConverter.formatBytes(item.originalSizeBytes)} · ${item.pageCount} page${if (item.pageCount == 1) "" else "s"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onPreview) {
                    Icon(Icons.Rounded.Visibility, contentDescription = "Preview PDF")
                }
                IconButton(
                    onClick = onRemove,
                    enabled = !isBusy,
                ) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove PDF")
                }
            }

            AnimatedVisibility(visible = item.status == QueueItemStatus.COMPRESSING) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    LinearProgressIndicator(
                        progress = { item.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = item.statusMessage ?: "Compressing…",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            val result = item.result
            if (item.status == QueueItemStatus.COMPLETED && result != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SizeDeltaBadge(
                        originalBytes = result.originalSizeBytes,
                        newBytes = result.compressedSizeBytes,
                    )
                    Text(
                        text = "${result.finalDpi} DPI · Q${result.finalQuality}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (!item.statusMessage.isNullOrBlank()) {
                    val isWarning = result.usedRasterFlatten || item.isNotShrunkWarning ||
                        result.compressedSizeBytes >= result.originalSizeBytes
                    Text(
                        text = if (result.usedRasterFlatten) {
                            item.statusMessage
                        } else {
                            "${item.statusMessage} (${result.imagesProcessed} img processed, ${result.duplicatesReused} deduped)"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isWarning) warningColor else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onShare,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Share", maxLines = 1)
                    }
                    FilledTonalButton(
                        onClick = onEditPdf,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.EditNote, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Edit", maxLines = 1)
                    }
                    Button(
                        onClick = onSave,
                        enabled = !item.savedToDownloads && !isSaving,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(if (item.savedToDownloads) "Saved" else if (isSaving) "Saving…" else "Save", maxLines = 1)
                    }
                }
            }

            if (item.status == QueueItemStatus.FAILED) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = item.errorMessage ?: "Compression failed",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}
