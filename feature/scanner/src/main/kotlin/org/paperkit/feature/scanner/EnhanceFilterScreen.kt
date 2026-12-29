package org.paperkit.feature.scanner

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.paperkit.core.designsystem.components.BeforeAfterSlider
import org.paperkit.core.designsystem.components.PaperKitTopBar
import org.paperkit.core.designsystem.components.ToolActionChip
import org.paperkit.core.designsystem.theme.PaperKitColors
import org.paperkit.core.imaging.EnhancementFilter
import kotlin.math.roundToInt

@Composable
internal fun EnhanceFilterScreen(
    uiState: ScannerUiState,
    onBack: () -> Unit,
    onSelectFilter: (EnhancementFilter) -> Unit,
    onBrightnessChange: (Float) -> Unit,
    onContrastChange: (Float) -> Unit,
    onSharpnessChange: (Float) -> Unit,
    onResetSliders: () -> Unit,
    onApplyToAll: () -> Unit,
    onConfirm: () -> Unit,
) {
    val page = uiState.activePage
    val draftParams = uiState.enhancementDraft ?: page?.enhancementParams()
    val beforeBitmap = uiState.activeWarpedBitmap
    val afterBitmap = uiState.activePreviewBitmap ?: beforeBitmap
    val beforeImage = remember(beforeBitmap) { beforeBitmap?.asImageBitmap() }
    val afterImage = remember(afterBitmap) { afterBitmap?.asImageBitmap() }

    var showBeforeAfter by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            PaperKitTopBar(
                title = "Enhance Scan",
                subtitle = if (page != null && draftParams != null) {
                    "Page ${uiState.activePageIndex + 1} · ${draftParams.filter.displayName}"
                } else null,
                onBack = onBack,
                actions = {
                    ToolActionChip(
                        label = "Compare",
                        selected = showBeforeAfter,
                        onClick = { showBeforeAfter = !showBeforeAfter },
                        icon = Icons.Rounded.Compare,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                },
            )
        },
        bottomBar = {
            Surface(
                tonalElevation = 3.dp,
                shadowElevation = 6.dp,
                color = MaterialTheme.colorScheme.surface,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // Filter thumbnail carousel
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(EnhancementFilter.entries) { filter ->
                            val isSelected = draftParams?.filter == filter
                            val thumb = uiState.filterThumbnails[filter]
                            val thumbImage = remember(thumb) { thumb?.asImageBitmap() }

                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                                },
                                border = BorderStroke(
                                    width = if (isSelected) 2.dp else 1.dp,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.outlineVariant
                                    },
                                ),
                                modifier = Modifier
                                    .width(74.dp)
                                    .clickable { onSelectFilter(filter) },
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier.padding(4.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(58.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Color.White),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (thumbImage != null) {
                                            Image(
                                                bitmap = thumbImage,
                                                contentDescription = filter.displayName,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize(),
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = filter.displayName,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (isSelected) {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }

                    // Brightness / Contrast / Sharpness sliders
                    if (draftParams != null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Fine-tune",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                TextButton(
                                    onClick = onResetSliders,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.RestartAlt,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Reset", style = MaterialTheme.typography.labelMedium)
                                }
                            }

                            EnhancementSliderRow(
                                label = "Brightness",
                                value = draftParams.brightness,
                                valueRange = -100f..100f,
                                onValueChange = onBrightnessChange,
                            )
                            EnhancementSliderRow(
                                label = "Contrast",
                                value = draftParams.contrast,
                                valueRange = -100f..100f,
                                onValueChange = onContrastChange,
                            )
                            EnhancementSliderRow(
                                label = "Sharpness",
                                value = draftParams.sharpness,
                                valueRange = 0f..100f,
                                onValueChange = onSharpnessChange,
                            )
                        }
                    }

                    // Action buttons
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (uiState.pages.size > 1) {
                            OutlinedButton(
                                onClick = onApplyToAll,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DoneAll,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Apply to All", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Button(
                            onClick = onConfirm,
                            modifier = Modifier.weight(1f),
                            enabled = afterImage != null,
                        ) {
                            Text("Save & Review")
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(Color(0xFF0B1120))
                .padding(16.dp),
            contentAlignment = Alignment.Center,
        ) {
            when {
                beforeImage != null && afterImage != null && showBeforeAfter -> {
                    BeforeAfterSlider(
                        before = beforeImage,
                        after = afterImage,
                        beforeLabel = "Original",
                        afterLabel = draftParams?.filter?.displayName ?: "Enhanced",
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                afterImage != null -> {
                    Image(
                        bitmap = afterImage,
                        contentDescription = "Enhanced scan preview",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(MaterialTheme.shapes.medium),
                    )
                }
                else -> {
                    Text(
                        text = "Rendering preview…",
                        color = Color.White.copy(alpha = 0.7f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}

@Composable
private fun EnhancementSliderRow(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.width(68.dp),
        )
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            modifier = Modifier
                .weight(1f)
                .height(28.dp),
        )
        Text(
            text = value.roundToInt().toString(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.width(32.dp),
        )
    }
}
