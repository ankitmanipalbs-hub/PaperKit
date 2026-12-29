package org.paperkit.feature.pdfcompress

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.NavigateBefore
import androidx.compose.material.icons.automirrored.rounded.NavigateNext
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.paperkit.core.designsystem.components.SizeDeltaBadge
import org.paperkit.core.designsystem.components.ZoomablePanBox

@Composable
fun PdfCompressPreviewDialog(
    item: PdfQueueItem,
    bitmap: Bitmap?,
    pageIndex: Int,
    totalPages: Int,
    isLoading: Boolean,
    isSaving: Boolean = false,
    onPrevPage: () -> Unit,
    onNextPage: () -> Unit,
    onSaveToDownloads: () -> Unit,
    onShare: () -> Unit,
    onEditPdf: () -> Unit,
    onDismiss: () -> Unit,
) {
    val imageBitmap = remember(bitmap) { bitmap?.asImageBitmap() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(12.dp),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val result = item.result
                        if (result != null) {
                            Spacer(modifier = Modifier.height(4.dp))
                            SizeDeltaBadge(
                                originalBytes = result.originalSizeBytes,
                                newBytes = result.compressedSizeBytes,
                            )
                        }
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close preview")
                    }
                }

                // Zoomable page view (keyed so zoom/pan resets on page or item change)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                        .padding(12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isLoading && imageBitmap == null) {
                        CircularProgressIndicator()
                    } else if (imageBitmap != null) {
                        key(item.id, pageIndex) {
                            ZoomablePanBox(
                                modifier = Modifier.fillMaxSize(),
                                minScale = 1f,
                                maxScale = 5f,
                            ) {
                                Surface(
                                    shadowElevation = 4.dp,
                                    color = Color.White,
                                ) {
                                    Image(
                                        bitmap = imageBitmap,
                                        contentDescription = "PDF page ${pageIndex + 1}",
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            }
                        }
                    } else {
                        Text(
                            text = "Unable to render preview page.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    if (isLoading && imageBitmap != null) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .size(24.dp),
                            strokeWidth = 2.5.dp,
                        )
                    }
                }

                // Page pager
                if (totalPages > 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = onPrevPage,
                            enabled = pageIndex > 0,
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.NavigateBefore, contentDescription = "Previous page")
                        }
                        Text(
                            text = "Page ${pageIndex + 1} of $totalPages",
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(horizontal = 12.dp),
                        )
                        IconButton(
                            onClick = onNextPage,
                            enabled = pageIndex < totalPages - 1,
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.NavigateNext, contentDescription = "Next page")
                        }
                    }
                }

                // Action bar
                if (item.result != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onShare,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.size(6.dp))
                            Text("Share", maxLines = 1)
                        }
                        FilledTonalButton(
                            onClick = onEditPdf,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.EditNote, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.size(6.dp))
                            Text("Edit PDF", maxLines = 1)
                        }
                        Button(
                            onClick = onSaveToDownloads,
                            modifier = Modifier.weight(1f),
                            enabled = !item.savedToDownloads && !isSaving,
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.size(6.dp))
                            Text(if (item.savedToDownloads) "Saved" else if (isSaving) "Saving…" else "Save", maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}
