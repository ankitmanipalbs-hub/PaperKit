package org.paperkit.feature.pdfeditor

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import org.paperkit.core.designsystem.theme.PaperKitColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PdfPageManagerSheet(
    pageCount: Int,
    currentPageIndex: Int,
    thumbnails: Map<Int, Bitmap>,
    failedThumbnails: Set<Int> = emptySet(),
    hasUnsavedEdits: Boolean = false,
    onSelectPage: (Int) -> Unit,
    onMovePage: (pageIndex: Int, delta: Int) -> Unit,
    onRotatePage: (pageIndex: Int) -> Unit,
    onDuplicatePage: (pageIndex: Int) -> Unit,
    onDeletePage: (pageIndex: Int) -> Unit,
    onInsertImages: () -> Unit,
    onInsertPdf: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val warningColor = if (isSystemInDarkTheme()) PaperKitColors.WarmAmber else Color(0xFFB45309)
    var pendingStructuralAction by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }

    val runStructural: (String, () -> Unit) -> Unit = { label, action ->
        if (hasUnsavedEdits) {
            pendingStructuralAction = label to action
        } else {
            action()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .heightIn(max = 600.dp)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Manage Pages ($pageCount)",
                    style = MaterialTheme.typography.titleLarge,
                )
            }

            if (hasUnsavedEdits) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = warningColor.copy(alpha = 0.14f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = warningColor,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "Page operations flatten pending edits and reset Undo/Redo history.",
                            style = MaterialTheme.typography.labelSmall,
                            color = warningColor,
                        )
                    }
                }
            }

            // Insert controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FilledTonalButton(
                    onClick = { runStructural("Insert images", onInsertImages) },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Insert Images", maxLines = 1)
                }
                OutlinedButton(
                    onClick = { runStructural("Insert PDF", onInsertPdf) },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.PictureAsPdf, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Insert PDF", maxLines = 1)
                }
            }

            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
            ) {
                items(pageCount) { index ->
                    val isCurrent = index == currentPageIndex
                    val thumb = thumbnails[index]
                    val thumbBitmap = remember(thumb) { thumb?.asImageBitmap() }
                    val thumbFailed = index in failedThumbnails

                    Surface(
                        onClick = {
                            onSelectPage(index)
                            onDismiss()
                        },
                        shape = RoundedCornerShape(14.dp),
                        color = if (isCurrent) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                        },
                        border = BorderStroke(
                            width = if (isCurrent) 2.dp else 1.dp,
                            color = if (isCurrent) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            },
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(0.74f)
                                    .background(Color.White, RoundedCornerShape(8.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                when {
                                    thumbBitmap != null -> {
                                        Image(
                                            bitmap = thumbBitmap,
                                            contentDescription = "Page ${index + 1}",
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    }
                                    thumbFailed -> {
                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            Icon(
                                                Icons.Rounded.BrokenImage,
                                                contentDescription = "Thumbnail unavailable",
                                                tint = MaterialTheme.colorScheme.outline,
                                            )
                                            Text(
                                                text = "No preview",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.outline,
                                            )
                                        }
                                    }
                                    else -> {
                                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                                    }
                                }
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = Color.Black.copy(alpha = 0.68f),
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(6.dp),
                                ) {
                                    Text(
                                        text = "${index + 1}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                            }

                            // Two compact rows prevent button clipping on narrow 360dp cards while keeping large hit targets.
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconButton(
                                    onClick = { runStructural("Move page ${index + 1}", { onMovePage(index, -1) }) },
                                    enabled = index > 0,
                                    modifier = Modifier.size(40.dp),
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Rounded.ArrowBack,
                                        contentDescription = "Move page left",
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                Text(
                                    text = "Page ${index + 1}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                IconButton(
                                    onClick = { runStructural("Move page ${index + 1}", { onMovePage(index, 1) }) },
                                    enabled = index < pageCount - 1,
                                    modifier = Modifier.size(40.dp),
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Rounded.ArrowForward,
                                        contentDescription = "Move page right",
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconButton(
                                    onClick = { runStructural("Rotate page ${index + 1}", { onRotatePage(index) }) },
                                    modifier = Modifier.size(40.dp),
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Rounded.RotateRight,
                                        contentDescription = "Rotate 90°",
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                IconButton(
                                    onClick = { runStructural("Duplicate page ${index + 1}", { onDuplicatePage(index) }) },
                                    modifier = Modifier.size(40.dp),
                                ) {
                                    Icon(
                                        Icons.Rounded.ContentCopy,
                                        contentDescription = "Duplicate page",
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                IconButton(
                                    onClick = { runStructural("Delete page ${index + 1}", { onDeletePage(index) }) },
                                    enabled = pageCount > 1,
                                    modifier = Modifier.size(40.dp),
                                ) {
                                    Icon(
                                        Icons.Rounded.DeleteOutline,
                                        contentDescription = "Delete page",
                                        tint = if (pageCount > 1) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outline,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
    }

    pendingStructuralAction?.let { (label, action) ->
        AlertDialog(
            onDismissRequest = { pendingStructuralAction = null },
            title = { Text("Apply pending edits?") },
            text = {
                Text("\"$label\" will flatten your pending edits into the working PDF and clear Undo/Redo history.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingStructuralAction = null
                        action()
                    },
                ) {
                    Text("Continue")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingStructuralAction = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}
