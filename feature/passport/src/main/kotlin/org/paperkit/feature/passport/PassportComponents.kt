package org.paperkit.feature.passport

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import org.paperkit.core.common.LengthUnit
import org.paperkit.core.common.UnitConverter
import org.paperkit.core.designsystem.components.OfflinePrivacyBadge
import org.paperkit.core.designsystem.components.ToolActionChip
import org.paperkit.core.designsystem.theme.PaperKitColors
import org.paperkit.core.imaging.SheetLayoutCalculator
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun PassportStepBar(
    currentStep: PassportStep,
    hasPhoto: Boolean,
    onStepSelected: (PassportStep) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PassportStep.entries.forEach { step ->
            val selected = step == currentStep
            val enabled = step == PassportStep.SETUP || hasPhoto
            Surface(
                onClick = { if (enabled) onStepSelected(step) },
                enabled = enabled,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                color = when {
                    selected -> MaterialTheme.colorScheme.primaryContainer
                    else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (enabled) 0.5f else 0.25f)
                },
                border = BorderStroke(
                    1.dp,
                    if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                ),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${step.stepNumber}. ${step.label}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = when {
                            selected -> MaterialTheme.colorScheme.onPrimaryContainer
                            enabled -> MaterialTheme.colorScheme.onSurface
                            else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
fun PassportSetupStep(
    state: PassportUiState,
    onSelectPreset: (PassportPhotoPreset) -> Unit,
    onCustomChange: (String?, String?, LengthUnit?) -> Unit,
    onPickGallery: () -> Unit,
    onLaunchCamera: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        OfflinePrivacyBadge("100% Offline Studio · Zero Cloud Upload")

        // Source photo picker buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FilledTonalButton(
                onClick = onLaunchCamera,
                modifier = Modifier
                    .weight(1f)
                    .height(54.dp),
                shape = RoundedCornerShape(14.dp),
            ) {
                Icon(Icons.Rounded.CameraAlt, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Take Photo")
            }
            Button(
                onClick = onPickGallery,
                modifier = Modifier
                    .weight(1f)
                    .height(54.dp),
                shape = RoundedCornerShape(14.dp),
            ) {
                Icon(Icons.Rounded.PhotoLibrary, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Gallery")
            }
        }

        if (state.isLoadingImage) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(10.dp))
                Text("Loading photo...", style = MaterialTheme.typography.bodyMedium)
            }
        }

        Text("Regional Photo Standards", style = MaterialTheme.typography.titleMedium)

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PassportPhotoPreset.ALL.forEach { preset ->
                val isSelected = state.selectedPreset.id == preset.id
                Surface(
                    onClick = { onSelectPreset(preset) },
                    shape = RoundedCornerShape(14.dp),
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
                    border = BorderStroke(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                    ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.size(38.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = preset.regionLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = preset.name,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = if (preset.isCustom) state.effectivePhotoPreset.displayDimension else preset.displayDimension,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (isSelected) {
                            Icon(
                                Icons.Rounded.CheckCircle,
                                contentDescription = "Selected",
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }

        if (state.selectedPreset.isCustom) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(14.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("Custom Dimensions", style = MaterialTheme.typography.titleSmall)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = state.customWidthInput,
                            onValueChange = { onCustomChange(it, null, null) },
                            label = { Text("Width") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = state.customHeightInput,
                            onValueChange = { onCustomChange(null, it, null) },
                            label = { Text("Height") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Units:",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        ToolActionChip(
                            label = "mm",
                            selected = state.customUnit == LengthUnit.MM,
                            onClick = { onCustomChange(null, null, LengthUnit.MM) },
                        )
                        ToolActionChip(
                            label = "in",
                            selected = state.customUnit == LengthUnit.IN,
                            onClick = { onCustomChange(null, null, LengthUnit.IN) },
                        )
                    }
                    state.customAspectWarning?.let { warning ->
                        val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
                        val warnColor = if (isDark) PaperKitColors.WarmAmber else Color(0xFFB45309)
                        Text(
                            text = warning,
                            style = MaterialTheme.typography.bodySmall,
                            color = warnColor,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun PassportCropBgStep(
    state: PassportUiState,
    onCropTransformChange: (PassportCropTransform) -> Unit,
    onRotate90: () -> Unit,
    onToggleHeadGuide: () -> Unit,
    onRemoveBackground: () -> Unit,
    onSetBgRemovalEnabled: (Boolean) -> Unit,
    onSelectSwatch: (String) -> Unit,
    onOpenCustomColor: () -> Unit,
    onFeatherHaloChange: (Float?, Int?) -> Unit,
    onColorAdjustChange: (Float?, Float?, Float?) -> Unit,
    onResetColors: () -> Unit,
    onToggleCutBorder: () -> Unit,
) {
    val preset = state.effectivePhotoPreset
    val currentTransform by rememberUpdatedState(state.cropTransform)
    val onTransformUpdated by rememberUpdatedState(onCropTransformChange)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Aspect-locked passport preview + oval compliance guide
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(320.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF0F172A)),
            contentAlignment = Alignment.Center,
        ) {
            val previewBmp = state.composedPhotoBitmap ?: state.croppedPreviewBitmap ?: state.sourceBitmap
            val previewImage = remember(previewBmp) { previewBmp?.asImageBitmap() }
            Box(
                modifier = Modifier
                    .padding(16.dp)
                    .aspectRatio(preset.aspectRatio)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.White)
                    .pointerInput(preset.aspectRatio) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val cur = currentTransform
                            val nextZoom = (cur.zoom * zoom).coerceIn(1f, 4f)
                            val zoomFactor = (1.6f / nextZoom).coerceAtLeast(0.4f)
                            val sensX = zoomFactor / size.width.coerceAtLeast(1)
                            val sensY = zoomFactor / size.height.coerceAtLeast(1)
                            val nextPanX = (cur.panX + pan.x * sensX).coerceIn(-1f, 1f)
                            val nextPanY = (cur.panY + pan.y * sensY).coerceIn(-1f, 1f)
                            onTransformUpdated(cur.copy(zoom = nextZoom, panX = nextPanX, panY = nextPanY))
                        }
                    },
            ) {
                if (previewImage != null) {
                    Image(
                        bitmap = previewImage,
                        contentDescription = "Passport photo preview",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                // Translucent oval head-size & eye-line guide (60–75% height compliance)
                if (state.adjustments.showHeadGuide) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val w = size.width
                        val h = size.height
                        val dash = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                        val guideColor = PaperKitColors.CyanAccent.copy(alpha = 0.85f)

                        // Head oval centered vertically covering ~68% height (inside 60–75% band)
                        val ovalW = w * 0.58f
                        val ovalH = h * 0.68f
                        val ovalLeft = (w - ovalW) / 2f
                        val ovalTop = h * 0.10f
                        drawOval(
                            color = guideColor,
                            topLeft = Offset(ovalLeft, ovalTop),
                            size = Size(ovalW, ovalH),
                            style = Stroke(width = 2.dp.toPx(), pathEffect = dash),
                        )

                        // Eye line (~42% from top)
                        val eyeY = h * 0.42f
                        drawLine(
                            color = PaperKitColors.WarmAmber.copy(alpha = 0.85f),
                            start = Offset(w * 0.08f, eyeY),
                            end = Offset(w * 0.92f, eyeY),
                            strokeWidth = 1.5.dp.toPx(),
                            pathEffect = dash,
                        )

                        // Center vertical symmetry axis
                        drawLine(
                            color = Color.White.copy(alpha = 0.45f),
                            start = Offset(w / 2f, 0f),
                            end = Offset(w / 2f, h),
                            strokeWidth = 1.dp.toPx(),
                            pathEffect = dash,
                        )

                        // Chin reference line (~78% from top)
                        val chinY = ovalTop + ovalH
                        drawLine(
                            color = guideColor.copy(alpha = 0.6f),
                            start = Offset(w * 0.25f, chinY),
                            end = Offset(w * 0.75f, chinY),
                            strokeWidth = 1.2.dp.toPx(),
                        )
                    }
                }
            }

            if (state.isRemovingBackground) {
                Surface(
                    color = Color.Black.copy(alpha = 0.65f),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(
                            color = PaperKitColors.CyanAccent,
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.5.dp,
                        )
                        Text(
                            "Removing background offline...",
                            color = Color.White,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }

        // Quick crop action row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalButton(onClick = onRotate90) {
                Icon(Icons.AutoMirrored.Rounded.RotateRight, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Rotate")
            }
            ToolActionChip(
                label = if (state.adjustments.showHeadGuide) "Guide On" else "Guide Off",
                selected = state.adjustments.showHeadGuide,
                onClick = onToggleHeadGuide,
                icon = if (state.adjustments.showHeadGuide) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = preset.displayDimension,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // Zoom slider (complements pinch-zoom gesture)
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Zoom / Frame", style = MaterialTheme.typography.bodyMedium)
                Text(
                    String.format(Locale.US, "%.2f×", state.cropTransform.zoom),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Slider(
                value = state.cropTransform.zoom,
                onValueChange = { onCropTransformChange(state.cropTransform.copy(zoom = it)) },
                valueRange = 1f..4f,
            )
        }

        HorizontalDivider()

        // Offline Background Removal Card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
            shape = RoundedCornerShape(14.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val engineLabel = state.segmentationEngine?.displayName ?: if (state.isMediaPipeModelAvailable) {
                    "MediaPipe Selfie Segmenter (On-Device)"
                } else {
                    "OpenCV GrabCut (On-Device, Apache 2.0)"
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Offline Background Removal", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = engineLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = state.adjustments.bgRemovalEnabled,
                        onCheckedChange = onSetBgRemovalEnabled,
                    )
                }

                Button(
                    onClick = onRemoveBackground,
                    enabled = !state.isRemovingBackground,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (state.cutoutBitmap == null) "Remove Background" else "Re-run with Edge Settings")
                }

                // Background color swatches
                Text("Background Color", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BgColorSwatch.PRESETS.forEach { swatch ->
                        val isSelected = state.adjustments.bgRemovalEnabled && state.adjustments.selectedSwatchId == swatch.id
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .widthIn(min = 48.dp)
                                .semantics(mergeDescendants = true) {
                                    contentDescription = "${swatch.label} background"
                                    role = Role.Button
                                    selected = isSelected
                                }
                                .clickable { onSelectSwatch(swatch.id) }
                                .padding(horizontal = 2.dp, vertical = 4.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(Color(swatch.colorArgb))
                                    .border(
                                        width = if (isSelected) 2.5.dp else 1.dp,
                                        color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                        shape = CircleShape,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (isSelected) {
                                    val checkTint = if (swatch.id == "white" || swatch.id == "off_white" || swatch.id == "light_gray" || swatch.id == "light_blue") {
                                        Color(0xFF0F172A)
                                    } else {
                                        Color.White
                                    }
                                    Icon(
                                        Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = checkTint,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                            Text(swatch.label, style = MaterialTheme.typography.labelSmall)
                        }
                    }

                    // Custom color picker swatch
                    val customSelected = state.adjustments.bgRemovalEnabled && state.adjustments.selectedSwatchId == "custom"
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .widthIn(min = 48.dp)
                            .semantics(mergeDescendants = true) {
                                contentDescription = "Custom background color"
                                role = Role.Button
                                selected = customSelected
                            }
                            .clickable { onOpenCustomColor() }
                            .padding(horizontal = 2.dp, vertical = 4.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(
                                    if (customSelected) Color(state.adjustments.customBgColorArgb)
                                    else MaterialTheme.colorScheme.surface,
                                )
                                .border(
                                    width = if (customSelected) 2.5.dp else 1.dp,
                                    color = if (customSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                    shape = CircleShape,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Rounded.Palette,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Text("Custom", style = MaterialTheme.typography.labelSmall)
                    }
                }

                // Feather & Halo edge controls
                Column {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Edge Feather", style = MaterialTheme.typography.bodySmall)
                        Text(String.format(Locale.US, "%.1f px", state.adjustments.featherRadiusPx), style = MaterialTheme.typography.labelSmall)
                    }
                    Slider(
                        value = state.adjustments.featherRadiusPx,
                        onValueChange = { onFeatherHaloChange(it, null) },
                        valueRange = 0f..8f,
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Halo Shrink", style = MaterialTheme.typography.bodySmall)
                        Text("${state.adjustments.haloErodePx} px", style = MaterialTheme.typography.labelSmall)
                    }
                    Slider(
                        value = state.adjustments.haloErodePx.toFloat(),
                        onValueChange = { onFeatherHaloChange(null, it.roundToInt()) },
                        valueRange = 0f..4f,
                        steps = 3,
                    )
                }
            }
        }

        // Photo tone adjustments
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Tone Adjustments", style = MaterialTheme.typography.titleSmall)
            TextButton(onClick = onResetColors) { Text("Reset") }
        }
        Column {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Exposure", style = MaterialTheme.typography.bodySmall)
                Text(String.format(Locale.US, "%+.2f", state.adjustments.exposure), style = MaterialTheme.typography.labelSmall)
            }
            Slider(
                value = state.adjustments.exposure,
                onValueChange = { onColorAdjustChange(it, null, null) },
                valueRange = -1f..1f,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Contrast", style = MaterialTheme.typography.bodySmall)
                Text(String.format(Locale.US, "%.2f×", state.adjustments.contrast), style = MaterialTheme.typography.labelSmall)
            }
            Slider(
                value = state.adjustments.contrast,
                onValueChange = { onColorAdjustChange(null, it, null) },
                valueRange = 0.6f..1.6f,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Warmth", style = MaterialTheme.typography.bodySmall)
                Text(String.format(Locale.US, "%+.2f", state.adjustments.warmth), style = MaterialTheme.typography.labelSmall)
            }
            Slider(
                value = state.adjustments.warmth,
                onValueChange = { onColorAdjustChange(null, null, it) },
                valueRange = -1f..1f,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Thin cut border", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Adds a subtle hairline outline around each photo for easy trimming",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = state.adjustments.cutBorderEnabled, onCheckedChange = { onToggleCutBorder() })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PassportPrintSheetStep(
    state: PassportUiState,
    onConfigChange: ((PrintSheetConfig) -> PrintSheetConfig) -> Unit,
    onMaxFill: () -> Unit,
) {
    val cfg = state.sheetConfig
    val layout = state.layoutResult
    val photoBmp = state.composedPhotoBitmap ?: state.croppedPreviewBitmap

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Live scaled print sheet canvas preview
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(260.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF0F172A))
                .padding(14.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (layout != null) {
                PrintSheetCanvasPreview(
                    layout = layout,
                    photoBitmap = photoBmp,
                    showCutGuides = cfg.showCutGuides && !cfg.isSinglePhoto,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        if (layout != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${layout.copyCount} photo(s)" + if (!cfg.isSinglePhoto) " · ${layout.cols}×${layout.rows} grid" else "",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "${String.format(Locale.US, "%.0f", layout.pageWidthMm)}×${String.format(Locale.US, "%.0f", layout.pageHeightMm)} mm @ ${cfg.dpi} DPI",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (layout.copyCount <= 0) {
                val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
                val warnColor = if (isDark) PaperKitColors.WarmAmber else Color(0xFFB45309)
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = warnColor.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, warnColor.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = warnColor,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "Photo + margins exceed this paper size. Reduce margins or choose a larger sheet to enable export.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }

        // Page presets
        Text("Paper / Output Size", style = MaterialTheme.typography.titleSmall)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SheetLayoutCalculator.PagePreset.entries.forEach { preset ->
                ToolActionChip(
                    label = preset.displayName,
                    selected = cfg.pagePreset == preset,
                    onClick = {
                        onConfigChange { it.copy(pagePreset = preset, requestedCopies = null) }
                    },
                )
            }
        }

        if (cfg.pagePreset == SheetLayoutCalculator.PagePreset.CUSTOM) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = cfg.customWidthMmInput,
                    onValueChange = { v -> onConfigChange { it.copy(customWidthMmInput = sanitizeDecimalInput(v)) } },
                    label = { Text("Page W (mm)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = cfg.customHeightMmInput,
                    onValueChange = { v -> onConfigChange { it.copy(customHeightMmInput = sanitizeDecimalInput(v)) } },
                    label = { Text("Page H (mm)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
            }
        }

        if (!cfg.isSinglePhoto) {
            // Orientation
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SheetLayoutCalculator.PageOrientation.entries.forEach { orient ->
                    ToolActionChip(
                        label = if (orient == SheetLayoutCalculator.PageOrientation.PORTRAIT) "Portrait" else "Landscape",
                        selected = cfg.orientation == orient,
                        onClick = { onConfigChange { it.copy(orientation = orient, requestedCopies = null) } },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // Copy count & Max fill
            val maxCopies = layout?.maxPossibleCopies ?: 0
            val activeCopies = layout?.copyCount ?: 0
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Copies", style = MaterialTheme.typography.titleSmall)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    IconButton(
                        onClick = {
                            onConfigChange { it.copy(requestedCopies = (activeCopies - 1).coerceAtLeast(1)) }
                        },
                        enabled = activeCopies > 1,
                    ) {
                        Icon(Icons.Rounded.Remove, contentDescription = "Decrease copies")
                    }
                    Text(
                        text = "$activeCopies / $maxCopies",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    IconButton(
                        onClick = {
                            onConfigChange { it.copy(requestedCopies = (activeCopies + 1).coerceAtMost(maxCopies)) }
                        },
                        enabled = activeCopies < maxCopies,
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = "Increase copies")
                    }
                    FilledTonalButton(
                        onClick = onMaxFill,
                        enabled = maxCopies > 0,
                    ) {
                        Text("Max Fill")
                    }
                }
            }

            // Margin & Spacing sliders
            Column {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Margins", style = MaterialTheme.typography.bodySmall)
                    Text(String.format(Locale.US, "%.1f mm", cfg.marginMm), style = MaterialTheme.typography.labelSmall)
                }
                Slider(
                    value = cfg.marginMm,
                    onValueChange = { v -> onConfigChange { it.copy(marginMm = v, requestedCopies = null) } },
                    valueRange = 0f..15f,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Gap Spacing", style = MaterialTheme.typography.bodySmall)
                    Text(String.format(Locale.US, "%.1f mm", cfg.spacingMm), style = MaterialTheme.typography.labelSmall)
                }
                Slider(
                    value = cfg.spacingMm,
                    onValueChange = { v -> onConfigChange { it.copy(spacingMm = v, requestedCopies = null) } },
                    valueRange = 0f..12f,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Cut-guide dashed lines", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = cfg.showCutGuides,
                    onCheckedChange = { checked -> onConfigChange { it.copy(showCutGuides = checked) } },
                )
            }
        }

        HorizontalDivider()

        // DPI Selector
        Text("Resolution (DPI)", style = MaterialTheme.typography.titleSmall)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(200, 300, 600).forEach { dpi ->
                ToolActionChip(
                    label = "$dpi DPI",
                    selected = cfg.dpi == dpi,
                    onClick = { onConfigChange { it.copy(dpi = dpi) } },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // Export Format Selector
        Text("Export Format", style = MaterialTheme.typography.titleSmall)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PassportExportFormat.entries.forEach { fmt ->
                ToolActionChip(
                    label = fmt.label,
                    selected = cfg.exportFormat == fmt,
                    onClick = { onConfigChange { it.copy(exportFormat = fmt) } },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // Optional target-KB compression for single digital upload
        if (cfg.isSinglePhoto && cfg.exportFormat != PassportExportFormat.PDF) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(12.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Target KB cap (for portals)", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = cfg.singleTargetKbEnabled,
                            onCheckedChange = { checked -> onConfigChange { it.copy(singleTargetKbEnabled = checked) } },
                        )
                    }
                    if (cfg.singleTargetKbEnabled) {
                        OutlinedTextField(
                            value = cfg.singleTargetKbInput,
                            onValueChange = { v -> onConfigChange { it.copy(singleTargetKbInput = v.filter { c -> c.isDigit() }) } },
                            label = { Text("Max KB") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            listOf("20", "50", "100").forEach { preset ->
                                ToolActionChip(
                                    label = "$preset KB",
                                    selected = cfg.singleTargetKbInput == preset,
                                    onClick = { onConfigChange { it.copy(singleTargetKbInput = preset) } },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PrintSheetCanvasPreview(
    layout: SheetLayoutCalculator.SheetLayoutResult,
    photoBitmap: Bitmap?,
    showCutGuides: Boolean,
    modifier: Modifier = Modifier,
) {
    val imageBitmap = remember(photoBitmap) { photoBitmap?.asImageBitmap() }
    Canvas(modifier = modifier) {
        if (layout.pageWidthMm <= 0.0 || layout.pageHeightMm <= 0.0) return@Canvas
        val pageAspect = (layout.pageWidthMm / layout.pageHeightMm).toFloat()
        val boxAspect = if (size.height > 0f) size.width / size.height else 1f
        val (sheetW, sheetH) = if (pageAspect > boxAspect) {
            size.width to (size.width / pageAspect)
        } else {
            (size.height * pageAspect) to size.height
        }
        val originX = (size.width - sheetW) / 2f
        val originY = (size.height - sheetH) / 2f
        val pxPerMm = sheetW / layout.pageWidthMm.toFloat()

        // White sheet paper background
        drawRect(
            color = Color.White,
            topLeft = Offset(originX, originY),
            size = Size(sheetW, sheetH),
        )

        // Photo slots
        for (slot in layout.slots) {
            val l = originX + slot.rectMm.left.toFloat() * pxPerMm
            val t = originY + slot.rectMm.top.toFloat() * pxPerMm
            val w = slot.rectMm.width.toFloat() * pxPerMm
            val h = slot.rectMm.height.toFloat() * pxPerMm
            if (imageBitmap != null) {
                drawImage(
                    image = imageBitmap,
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(imageBitmap.width, imageBitmap.height),
                    dstOffset = IntOffset(l.roundToInt(), t.roundToInt()),
                    dstSize = IntSize(w.roundToInt().coerceAtLeast(1), h.roundToInt().coerceAtLeast(1)),
                )
            } else {
                drawRect(
                    color = PaperKitColors.CyanContainerLight,
                    topLeft = Offset(l, t),
                    size = Size(w, h),
                )
            }
        }

        // Dashed cut guides
        if (showCutGuides) {
            val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 5f), 0f)
            val guideColor = Color(0xFF64748B).copy(alpha = 0.75f)
            for (g in layout.cutGuides) {
                drawLine(
                    color = guideColor,
                    start = Offset(
                        originX + g.startXMm.toFloat() * pxPerMm,
                        originY + g.startYMm.toFloat() * pxPerMm,
                    ),
                    end = Offset(
                        originX + g.endXMm.toFloat() * pxPerMm,
                        originY + g.endYMm.toFloat() * pxPerMm,
                    ),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = dash,
                )
            }
        }
    }
}

@Composable
fun CustomBgColorDialog(
    initialColorArgb: Int,
    onDismiss: () -> Unit,
    onColorSelected: (Int) -> Unit,
) {
    var r by remember { mutableFloatStateOf(AndroidColor.red(initialColorArgb).toFloat()) }
    var g by remember { mutableFloatStateOf(AndroidColor.green(initialColorArgb).toFloat()) }
    var b by remember { mutableFloatStateOf(AndroidColor.blue(initialColorArgb).toFloat()) }
    val previewColor = AndroidColor.rgb(r.roundToInt(), g.roundToInt(), b.roundToInt())

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Custom Background Color") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(previewColor))
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp)),
                )
                Text("Red: ${r.roundToInt()}", style = MaterialTheme.typography.labelSmall)
                Slider(value = r, onValueChange = { r = it }, valueRange = 0f..255f)
                Text("Green: ${g.roundToInt()}", style = MaterialTheme.typography.labelSmall)
                Slider(value = g, onValueChange = { g = it }, valueRange = 0f..255f)
                Text("Blue: ${b.roundToInt()}", style = MaterialTheme.typography.labelSmall)
                Slider(value = b, onValueChange = { b = it }, valueRange = 0f..255f)
            }
        },
        confirmButton = {
            Button(onClick = { onColorSelected(previewColor) }) {
                Text("Apply")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
fun PassportExportResultDialog(
    result: PassportExportResult,
    onDismiss: () -> Unit,
    onShare: (Uri, String) -> Unit,
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val warnColor = if (isDark) PaperKitColors.WarmAmber else Color(0xFFB45309)

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = PaperKitColors.EmeraldSuccess,
                modifier = Modifier.size(36.dp),
            )
        },
        title = { Text("Passport Sheet Saved") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(result.outputFile.name, style = MaterialTheme.typography.titleSmall)
                Text(
                    "${result.copyCount} photo(s) · ${result.dpi} DPI · ${result.widthPx}×${result.heightPx} px",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "File size: ${UnitConverter.formatBytes(result.fileSizeBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (result.downscaledForMemory) {
                    Text(
                        "Scaled to fit device memory safely; effective resolution is ${result.dpi} DPI.",
                        style = MaterialTheme.typography.bodySmall,
                        color = warnColor,
                    )
                }
                if (result.targetKbRequested != null && !result.targetKbMet) {
                    Text(
                        "Could not compress below ${result.targetKbRequested} KB target (closest size saved). Try JPG for smaller files.",
                        style = MaterialTheme.typography.bodySmall,
                        color = warnColor,
                    )
                }
                if (result.savedToMediaStore) {
                    Text(
                        "Saved to PaperKit folder on device.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                result.mediaStoreWarning?.let { warning ->
                    Text(
                        warning,
                        style = MaterialTheme.typography.bodySmall,
                        color = warnColor,
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = { onShare(result.shareUri, result.mimeType) }) {
                Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Share")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("Done") }
        },
    )
}
