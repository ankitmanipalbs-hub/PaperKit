package org.paperkit.feature.scanner

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.AddAPhoto
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import org.paperkit.core.common.UnitConverter
import org.paperkit.core.designsystem.components.EmptyStateCard
import org.paperkit.core.designsystem.components.PaperKitTopBar
import org.paperkit.core.designsystem.components.ToolActionChip
import org.paperkit.core.designsystem.theme.PaperKitColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ScanReviewScreen(
    uiState: ScannerUiState,
    onBack: () -> Unit,
    onAddPage: () -> Unit,
    onMoveLeft: (Int) -> Unit,
    onMoveRight: (Int) -> Unit,
    onEditCorners: (Int) -> Unit,
    onEditFilter: (Int) -> Unit,
    onRetakePage: (Int) -> Unit,
    onDeletePage: (Int) -> Unit,
    onSelectExportFormat: (ScanExportFormat) -> Unit,
    onToggleSearchablePdf: (Boolean) -> Unit,
    onSelectOcrScript: (OcrScriptOption) -> Unit,
    onExport: () -> Unit,
) {
    Scaffold(
        topBar = {
            PaperKitTopBar(
                title = "Review & Export",
                subtitle = "${uiState.pages.size} page${if (uiState.pages.size == 1) "" else "s"} · 100% offline",
                onBack = onBack,
                actions = {
                    TextButton(onClick = onAddPage) {
                        Icon(
                            imageVector = Icons.Rounded.AddAPhoto,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Add Page")
                    }
                },
            )
        },
        bottomBar = {
            Surface(
                tonalElevation = 4.dp,
                shadowElevation = 8.dp,
                color = MaterialTheme.colorScheme.surface,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // Format selector row
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Format:",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.align(Alignment.CenterVertically),
                        )
                        ScanExportFormat.entries.forEach { format ->
                            ToolActionChip(
                                label = format.label,
                                selected = uiState.exportFormat == format,
                                onClick = { onSelectExportFormat(format) },
                                icon = if (format == ScanExportFormat.PDF) {
                                    Icons.Rounded.PictureAsPdf
                                } else {
                                    Icons.Rounded.Image
                                },
                            )
                        }
                    }

                    // Offline searchable OCR options when exporting PDF
                    if (uiState.exportFormat == ScanExportFormat.PDF) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Make PDF searchable (offline OCR)",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        Text(
                                            text = "Embeds invisible text using PP-OCRv5 / Tesseract",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Switch(
                                        checked = uiState.searchablePdfEnabled,
                                        onCheckedChange = onToggleSearchablePdf,
                                    )
                                }

                                if (uiState.searchablePdfEnabled) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        OcrScriptOption.entries.forEach { option ->
                                            ToolActionChip(
                                                label = option.label,
                                                selected = uiState.selectedOcrScript == option,
                                                onClick = { onSelectOcrScript(option) },
                                            )
                                        }
                                    }

                                    if (!uiState.isSelectedOcrAvailable && uiState.ocrPackAvailability.isNotEmpty()) {
                                        val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
                                        val warningColor = if (isDark) PaperKitColors.WarmAmber else Color(0xFFB45309)
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Info,
                                                contentDescription = null,
                                                tint = warningColor,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Text(
                                                text = "Offline pack not installed yet. Import in Settings → Offline OCR Language Packs (PDF will still save).",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Export CTA
                    Button(
                        onClick = onExport,
                        enabled = uiState.pages.isNotEmpty() && !uiState.isProcessing,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FileDownload,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        val label = when (uiState.exportFormat) {
                            ScanExportFormat.PDF -> if (uiState.searchablePdfEnabled) {
                                "Export Searchable PDF"
                            } else {
                                "Export & Save PDF"
                            }
                            ScanExportFormat.JPG -> "Save ${uiState.pages.size} JPG Image${if (uiState.pages.size == 1) "" else "s"}"
                            ScanExportFormat.PNG -> "Save ${uiState.pages.size} PNG Image${if (uiState.pages.size == 1) "" else "s"}"
                        }
                        Text(label)
                    }
                }
            }
        },
    ) { innerPadding ->
        if (uiState.pages.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                EmptyStateCard(
                    icon = Icons.Rounded.AddAPhoto,
                    title = "No pages scanned yet",
                    description = "Capture a document page or import photos from your gallery to build a multi-page PDF.",
                    actionLabel = "Open Camera",
                    onAction = onAddPage,
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                itemsIndexed(
                    items = uiState.pages,
                    key = { _, page -> page.id },
                ) { index, page ->
                    val thumb = uiState.pageThumbnails[page.id]
                    val thumbImage = remember(thumb, uiState.thumbnailsVersion) {
                        thumb?.asImageBitmap()
                    }
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surface,
                        tonalElevation = 2.dp,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Column {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(0.75f)
                                    .background(Color(0xFF0F172A)),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (thumbImage != null) {
                                    Image(
                                        bitmap = thumbImage,
                                        contentDescription = "Page ${index + 1}",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                                // Page number badge
                                Surface(
                                    shape = CircleShape,
                                    color = PaperKitColors.DeepOceanIndigo.copy(alpha = 0.86f),
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(8.dp),
                                ) {
                                    Text(
                                        text = "${index + 1}",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White,
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                                    )
                                }
                                // Filter badge
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = PaperKitColors.RoyalTeal.copy(alpha = 0.86f),
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(8.dp),
                                ) {
                                    Text(
                                        text = page.filter.displayName,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                            }

                            // Reorder & quick edit actions (2 rows of 3 to avoid clipping on 360dp cards)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 2.dp, vertical = 2.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    IconButton(
                                        onClick = { onMoveLeft(index) },
                                        enabled = index > 0,
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(44.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                            contentDescription = "Move page left",
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    IconButton(
                                        onClick = { onEditCorners(index) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(44.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Crop,
                                            contentDescription = "Edit corners",
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    IconButton(
                                        onClick = { onEditFilter(index) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(44.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Tune,
                                            contentDescription = "Edit filter",
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    IconButton(
                                        onClick = { onRetakePage(index) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(44.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.AddAPhoto,
                                            contentDescription = "Retake page",
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    IconButton(
                                        onClick = { onMoveRight(index) },
                                        enabled = index < uiState.pages.lastIndex,
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(44.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                            contentDescription = "Move page right",
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    IconButton(
                                        onClick = { onDeletePage(index) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(44.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.DeleteOutline,
                                            contentDescription = "Delete page",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ExportSuccessDialog(
    result: ScanExportResult,
    onDismiss: () -> Unit,
    onShare: (Uri, String) -> Unit,
    onOpenInTool: (String, Uri) -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = PaperKitColors.EmeraldSuccess,
                        modifier = Modifier.size(30.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Saved Offline",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = "${result.pageCount} page(s) · ${UnitConverter.formatBytes(result.totalSizeBytes)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = result.displayName,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(12.dp),
                    )
                }

                val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
                val warningColor = if (isDark) PaperKitColors.WarmAmber else Color(0xFFB45309)

                if (result.ocrApplied) {
                    Text(
                        text = "Searchable text layer embedded offline.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                result.ocrWarnings.forEach { warning ->
                    Text(
                        text = warning,
                        style = MaterialTheme.typography.bodySmall,
                        color = warningColor,
                    )
                }
                result.mediaStoreWarnings.forEach { warning ->
                    Text(
                        text = warning,
                        style = MaterialTheme.typography.bodySmall,
                        color = warningColor,
                    )
                }
                if (result.format != ScanExportFormat.PDF && result.pageCount > 1) {
                    Text(
                        text = "Note: Share sends page 1. All ${result.pageCount} ${result.format.label} images are saved in Pictures/PaperKit.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Button(
                    onClick = { onShare(result.shareUri, result.mimeType) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        if (result.format != ScanExportFormat.PDF && result.pageCount > 1) {
                            "Share Page 1 (${result.format.label})"
                        } else {
                            "Share ${result.format.label}"
                        },
                    )
                }

                if (result.format == ScanExportFormat.PDF) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                onDismiss()
                                onOpenInTool("pdfcompress", result.shareUri)
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Compress, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Compress PDF", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        OutlinedButton(
                            onClick = {
                                onDismiss()
                                onOpenInTool("pdfeditor", result.shareUri)
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.EditNote, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Edit PDF", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }

                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.End),
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                ) {
                    Text("Done")
                }
            }
        }
    }
}
