package org.paperkit.feature.phototools

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Flip
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.paperkit.core.common.UnitConverter
import org.paperkit.core.designsystem.components.SizeDeltaBadge
import org.paperkit.core.designsystem.components.ToolActionChip
import org.paperkit.core.designsystem.theme.PaperKitColors
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

private enum class CropDragHandle {
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_RIGHT,
    INSIDE,
}

@Composable
fun InteractiveCropOverlay(
    bitmap: Bitmap,
    cropRect: NormalizedCropRect,
    aspectRatio: Float?,
    onCropRectChange: (NormalizedCropRect) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentRect by rememberUpdatedState(cropRect)
    val currentAspect by rememberUpdatedState(aspectRatio)
    val currentCallback by rememberUpdatedState(onCropRectChange)
    var activeHandle by remember { mutableStateOf<CropDragHandle?>(null) }
    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }

    BoxWithConstraints(
        modifier = modifier
            .clip(MaterialTheme.shapes.medium)
            .background(Color(0xFF0B1220)),
        contentAlignment = Alignment.Center,
    ) {
        val imgAspect = if (bitmap.height > 0) bitmap.width.toFloat() / bitmap.height.toFloat() else 1f
        val boxAspect = if (constraints.maxHeight > 0) {
            constraints.maxWidth.toFloat() / constraints.maxHeight.toFloat()
        } else 1f

        val (drawW, drawH) = if (imgAspect > boxAspect) {
            val w = constraints.maxWidth.toFloat()
            w to (w / imgAspect)
        } else {
            val h = constraints.maxHeight.toFloat()
            (h * imgAspect) to h
        }
        val offsetX = (constraints.maxWidth - drawW) / 2f
        val offsetY = (constraints.maxHeight - drawH) / 2f

        Box(modifier = Modifier.fillMaxSize()) {
            Image(
                bitmap = imageBitmap,
                contentDescription = "Crop preview",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )

            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(drawW, drawH, offsetX, offsetY) {
                        val handleHitPx = 32.dp.toPx()
                        detectDragGestures(
                            onDragStart = { pos ->
                                if (drawW <= 1f || drawH <= 1f) return@detectDragGestures
                                val nx = ((pos.x - offsetX) / drawW).coerceIn(0f, 1f)
                                val ny = ((pos.y - offsetY) / drawH).coerceIn(0f, 1f)
                                val r = currentRect
                                val corners = listOf(
                                    CropDragHandle.TOP_LEFT to Offset(offsetX + r.left * drawW, offsetY + r.top * drawH),
                                    CropDragHandle.TOP_RIGHT to Offset(offsetX + r.right * drawW, offsetY + r.top * drawH),
                                    CropDragHandle.BOTTOM_LEFT to Offset(offsetX + r.left * drawW, offsetY + r.bottom * drawH),
                                    CropDragHandle.BOTTOM_RIGHT to Offset(offsetX + r.right * drawW, offsetY + r.bottom * drawH),
                                )
                                val nearestCorner = corners
                                    .map { (handle, pt) -> handle to hypot(pos.x - pt.x, pos.y - pt.y) }
                                    .filter { it.second <= handleHitPx }
                                    .minByOrNull { it.second }
                                    ?.first
                                activeHandle = nearestCorner ?: if (nx in r.left..r.right && ny in r.top..r.bottom) {
                                    CropDragHandle.INSIDE
                                } else {
                                    null
                                }
                            },
                            onDragEnd = { activeHandle = null },
                            onDragCancel = { activeHandle = null },
                            onDrag = { change, dragAmount ->
                                val handle = activeHandle ?: return@detectDragGestures
                                change.consume()
                                if (drawW <= 1f || drawH <= 1f) return@detectDragGestures
                                val dx = dragAmount.x / drawW
                                val dy = dragAmount.y / drawH
                                val r = currentRect
                                val minSize = 0.08f
                                val updated = when (handle) {
                                    CropDragHandle.INSIDE -> {
                                        val w = r.width
                                        val h = r.height
                                        val nl = (r.left + dx).coerceIn(0f, 1f - w)
                                        val nt = (r.top + dy).coerceIn(0f, 1f - h)
                                        NormalizedCropRect(nl, nt, nl + w, nt + h)
                                    }
                                    else -> {
                                        val ratio = currentAspect
                                        if (ratio == null) {
                                            var l = r.left
                                            var t = r.top
                                            var ri = r.right
                                            var b = r.bottom
                                            when (handle) {
                                                CropDragHandle.TOP_LEFT -> {
                                                    l = (l + dx).coerceIn(0f, ri - minSize)
                                                    t = (t + dy).coerceIn(0f, b - minSize)
                                                }
                                                CropDragHandle.TOP_RIGHT -> {
                                                    ri = (ri + dx).coerceIn(l + minSize, 1f)
                                                    t = (t + dy).coerceIn(0f, b - minSize)
                                                }
                                                CropDragHandle.BOTTOM_LEFT -> {
                                                    l = (l + dx).coerceIn(0f, ri - minSize)
                                                    b = (b + dy).coerceIn(t + minSize, 1f)
                                                }
                                                CropDragHandle.BOTTOM_RIGHT -> {
                                                    ri = (ri + dx).coerceIn(l + minSize, 1f)
                                                    b = (b + dy).coerceIn(t + minSize, 1f)
                                                }
                                                CropDragHandle.INSIDE -> Unit
                                            }
                                            NormalizedCropRect(l, t, ri, b).clamped(minSize)
                                        } else {
                                            // Anchor the opposite corner and drive size from the dominant drag axis.
                                            val anchorRight = handle == CropDragHandle.TOP_LEFT || handle == CropDragHandle.BOTTOM_LEFT
                                            val anchorBottom = handle == CropDragHandle.TOP_LEFT || handle == CropDragHandle.TOP_RIGHT
                                            val anchorX = if (anchorRight) r.right else r.left
                                            val anchorY = if (anchorBottom) r.bottom else r.top
                                            val maxW = (if (anchorRight) anchorX else 1f - anchorX).coerceAtLeast(minSize)
                                            val maxH = (if (anchorBottom) anchorY else 1f - anchorY).coerceAtLeast(minSize)

                                            val normRatio = (ratio / (drawW / drawH)).coerceAtLeast(0.05f)
                                            val maxFeasibleW = min(maxW, maxH * normRatio).coerceAtLeast(minSize)
                                            val minFeasibleW = maxOf(minSize, minSize * normRatio).coerceAtMost(maxFeasibleW)

                                            val candidateW = if (abs(dx) >= abs(dy)) {
                                                if (anchorRight) anchorX - (r.left + dx) else (r.right + dx) - anchorX
                                            } else {
                                                val candH = if (anchorBottom) anchorY - (r.top + dy) else (r.bottom + dy) - anchorY
                                                candH * normRatio
                                            }
                                            val finalW = candidateW.coerceIn(minFeasibleW, maxFeasibleW)
                                            val finalH = (finalW / normRatio).coerceIn(minSize, maxH)

                                            val l = if (anchorRight) anchorX - finalW else anchorX
                                            val ri = if (anchorRight) anchorX else anchorX + finalW
                                            val t = if (anchorBottom) anchorY - finalH else anchorY
                                            val b = if (anchorBottom) anchorY else anchorY + finalH
                                            NormalizedCropRect(l, t, ri, b).clamped(minSize)
                                        }
                                    }
                                }
                                currentCallback(updated)
                            },
                        )
                    },
            ) {
                val r = currentRect
                val left = offsetX + r.left * drawW
                val top = offsetY + r.top * drawH
                val right = offsetX + r.right * drawW
                val bottom = offsetY + r.bottom * drawH
                val rectW = (right - left).coerceAtLeast(1f)
                val rectH = (bottom - top).coerceAtLeast(1f)

                val scrim = Color.Black.copy(alpha = 0.56f)
                drawRect(scrim, Offset(offsetX, offsetY), Size(drawW, (top - offsetY).coerceAtLeast(0f)))
                drawRect(scrim, Offset(offsetX, bottom), Size(drawW, (offsetY + drawH - bottom).coerceAtLeast(0f)))
                drawRect(scrim, Offset(offsetX, top), Size((left - offsetX).coerceAtLeast(0f), rectH))
                drawRect(scrim, Offset(right, top), Size((offsetX + drawW - right).coerceAtLeast(0f), rectH))

                // Rule-of-thirds grid
                val gridColor = Color.White.copy(alpha = 0.45f)
                val gridStroke = 1.dp.toPx()
                for (i in 1..2) {
                    val gx = left + rectW * (i / 3f)
                    val gy = top + rectH * (i / 3f)
                    drawLine(gridColor, Offset(gx, top), Offset(gx, bottom), strokeWidth = gridStroke)
                    drawLine(gridColor, Offset(left, gy), Offset(right, gy), strokeWidth = gridStroke)
                }

                // Crop border
                drawRect(
                    color = Color.White,
                    topLeft = Offset(left, top),
                    size = Size(rectW, rectH),
                    style = Stroke(width = 2.dp.toPx()),
                )

                // L-shaped corner handles
                val handleLen = 18.dp.toPx()
                val handleWidth = 4.dp.toPx()
                val handleColor = PaperKitColors.TealBright

                drawLine(handleColor, Offset(left, top), Offset(left + handleLen, top), handleWidth)
                drawLine(handleColor, Offset(left, top), Offset(left, top + handleLen), handleWidth)
                drawLine(handleColor, Offset(right, top), Offset(right - handleLen, top), handleWidth)
                drawLine(handleColor, Offset(right, top), Offset(right, top + handleLen), handleWidth)
                drawLine(handleColor, Offset(left, bottom), Offset(left + handleLen, bottom), handleWidth)
                drawLine(handleColor, Offset(left, bottom), Offset(left, bottom - handleLen), handleWidth)
                drawLine(handleColor, Offset(right, bottom), Offset(right - handleLen, bottom), handleWidth)
                drawLine(handleColor, Offset(right, bottom), Offset(right, bottom - handleLen), handleWidth)
            }
        }
    }
}

@Composable
fun TransformTabContent(
    transform: PhotoTransformState,
    onAspectPreset: (AspectPreset) -> Unit,
    onRotate90: () -> Unit,
    onFlipH: () -> Unit,
    onFlipV: () -> Unit,
    onStraightenChange: (Float) -> Unit,
    onReset: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Aspect Ratio", style = MaterialTheme.typography.titleSmall)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AspectPreset.entries.forEach { preset ->
                ToolActionChip(
                    label = preset.label,
                    selected = transform.aspectPreset == preset,
                    onClick = { onAspectPreset(preset) },
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilledTonalButton(
                onClick = onRotate90,
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.AutoMirrored.Rounded.RotateRight, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("90°")
            }
            FilledTonalButton(
                onClick = onFlipH,
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Rounded.Flip, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Flip H")
            }
            FilledTonalButton(
                onClick = onFlipV,
                modifier = Modifier.weight(1f),
            ) {
                Text("Flip V")
            }
            IconButton(onClick = onReset) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Reset transform")
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Straighten", style = MaterialTheme.typography.titleSmall)
                Text(
                    text = String.format(java.util.Locale.US, "%+.1f°", transform.straightenDegrees),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (abs(transform.straightenDegrees) > 0.1f) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            Slider(
                value = transform.straightenDegrees,
                onValueChange = onStraightenChange,
                valueRange = -45f..45f,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("-45°", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { onStraightenChange(0f) }) {
                    Text("Zero")
                }
                Text("+45°", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CompressTabContent(
    compress: PhotoCompressState,
    originalSizeBytes: Long,
    estimatedBytes: Long?,
    estimatedWidth: Int,
    estimatedHeight: Int,
    estimatedQualityUsed: Int?,
    estimatedTargetMet: Boolean,
    isPreviewUpdating: Boolean,
    onFormatChange: (OutputFormatOption) -> Unit,
    onModeChange: (CompressMode) -> Unit,
    onQualityChange: (Int) -> Unit,
    onTargetInputChange: (String) -> Unit,
    onTargetUnitChange: (SizeUnit) -> Unit,
    onAllowDownscaleChange: (Boolean) -> Unit,
    onResizeModeChange: (ResizeMode) -> Unit,
    onResizePercentChange: (Float) -> Unit,
    onExactWidthChange: (String) -> Unit,
    onExactHeightChange: (String) -> Unit,
    onToggleAspectLock: () -> Unit,
) {
    val warningColor = if (isSystemInDarkTheme()) PaperKitColors.WarmAmber else Color(0xFFB45309)
    val isLossy = compress.format.imageFormat.supportsLossyQuality
    val targetValidation = compress.targetSizeValidation()

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Estimate summary banner
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)),
            shape = MaterialTheme.shapes.medium,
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
                    Text(
                        text = if (isPreviewUpdating) "Updating estimate..." else "Estimated Output",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (estimatedWidth > 0 && estimatedHeight > 0) {
                        val qualitySuffix = if (isLossy && estimatedQualityUsed != null) {
                            " · Q$estimatedQualityUsed"
                        } else {
                            ""
                        }
                        Text(
                            text = "${estimatedWidth}×${estimatedHeight} px$qualitySuffix",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                if (estimatedBytes != null && originalSizeBytes > 0L) {
                    SizeDeltaBadge(originalBytes = originalSizeBytes, newBytes = estimatedBytes)
                } else if (estimatedBytes != null) {
                    Text(
                        text = "≈ ${UnitConverter.formatBytes(estimatedBytes)}",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                if (compress.mode == CompressMode.TARGET_SIZE && targetValidation.bytes != null && !estimatedTargetMet) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = warningColor,
                            modifier = Modifier.size(16.dp),
                        )
                        val hint = when {
                            !isLossy && compress.allowDownscaleForTarget ->
                                "Target is tight for lossless PNG (downscaled as far as possible); try switching to JPEG or WebP."
                            !isLossy ->
                                "Target is tight for lossless PNG; enable progressive downscale or switch to JPEG/WebP."
                            compress.allowDownscaleForTarget ->
                                "Target is very tight even at minimum quality & size; try a slightly larger limit."
                            else ->
                                "Target is tight for current dimensions; try enabling progressive downscale or switching to JPEG."
                        }
                        Text(
                            text = hint,
                            style = MaterialTheme.typography.labelSmall,
                            color = warningColor,
                        )
                    }
                }
            }
        }

        // Format selector
        Text("Output Format", style = MaterialTheme.typography.titleSmall)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutputFormatOption.entries.forEach { fmt ->
                ToolActionChip(
                    label = fmt.label,
                    selected = compress.format == fmt,
                    onClick = { onFormatChange(fmt) },
                )
            }
        }

        // Mode switch
        Text("Compression Mode", style = MaterialTheme.typography.titleSmall)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CompressMode.entries.forEach { mode ->
                ToolActionChip(
                    label = mode.label,
                    selected = compress.mode == mode,
                    onClick = { onModeChange(mode) },
                )
            }
        }

        when (compress.mode) {
            CompressMode.QUALITY -> {
                if (!isLossy) {
                    Text(
                        text = "PNG is lossless. Switch to JPEG or WebP for quality slider control, or use Resize / Target File Size (which shrinks pixel dimensions down to 128 px).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Quality", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${compress.quality}%",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Slider(
                            value = compress.quality.toFloat(),
                            onValueChange = { onQualityChange(it.roundToInt()) },
                            valueRange = 10f..100f,
                        )
                    }
                }
            }
            CompressMode.TARGET_SIZE -> {
                if (!isLossy) {
                    Text(
                        text = "PNG is lossless — Target File Size can only shrink pixel dimensions (down to 128 px). Switch to JPEG or WebP for much smaller files.",
                        style = MaterialTheme.typography.bodySmall,
                        color = warningColor,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    OutlinedTextField(
                        value = compress.targetSizeInput,
                        onValueChange = onTargetInputChange,
                        label = { Text("Max File Size") },
                        singleLine = true,
                        isError = targetValidation.errorMessage != null,
                        supportingText = {
                            when {
                                targetValidation.errorMessage != null -> Text(targetValidation.errorMessage)
                                targetValidation.warningMessage != null -> Text(
                                    text = targetValidation.warningMessage,
                                    color = warningColor,
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f),
                    )
                    FlowRow(
                        modifier = Modifier.padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        SizeUnit.entries.forEach { unit ->
                            ToolActionChip(
                                label = unit.label,
                                selected = compress.targetSizeUnit == unit,
                                onClick = { onTargetUnitChange(unit) },
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Allow progressive downscale", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Shrinks dimensions gently if min quality still exceeds target",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = compress.allowDownscaleForTarget, onCheckedChange = onAllowDownscaleChange)
                }
            }
        }

        HorizontalDivider()

        // Resize options
        Text("Resize Dimensions", style = MaterialTheme.typography.titleSmall)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ResizeMode.entries.forEach { mode ->
                ToolActionChip(
                    label = mode.label,
                    selected = compress.resizeMode == mode,
                    onClick = { onResizeModeChange(mode) },
                )
            }
        }

        when (compress.resizeMode) {
            ResizeMode.ORIGINAL -> Unit
            ResizeMode.PERCENTAGE -> {
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Scale", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "${compress.resizePercentage.roundToInt()}%",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Slider(
                        value = compress.resizePercentage,
                        onValueChange = onResizePercentChange,
                        valueRange = 10f..200f,
                    )
                }
            }
            ResizeMode.EXACT -> {
                val rawW = compress.exactWidthInput.toIntOrNull()
                val rawH = compress.exactHeightInput.toIntOrNull()
                val outOfRange = (rawW != null && rawW !in 16..12000) || (rawH != null && rawH !in 16..12000)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = compress.exactWidthInput,
                        onValueChange = onExactWidthChange,
                        label = { Text("Width (px)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onToggleAspectLock) {
                        Icon(
                            imageVector = if (compress.lockAspectRatio) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                            contentDescription = "Lock aspect ratio",
                            tint = if (compress.lockAspectRatio) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    OutlinedTextField(
                        value = compress.exactHeightInput,
                        onValueChange = onExactHeightChange,
                        label = { Text("Height (px)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                }
                if (outOfRange) {
                    Text(
                        text = "Dimensions are clamped to 16–12,000 px on export.",
                        style = MaterialTheme.typography.labelSmall,
                        color = warningColor,
                    )
                }
            }
        }

        HorizontalDivider()

        // Honest EXIF privacy note (Android Bitmap.compress always strips EXIF metadata)
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Shield,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "EXIF Metadata Always Stripped",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "Re-encoding on Android automatically removes GPS location, camera model, and timestamps for your privacy.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BatchResultsSheet(
    results: List<ProcessedItemResult>,
    failedNames: List<String> = emptyList(),
    onDismiss: () -> Unit,
    onShare: (Uri, String) -> Unit,
) {
    val warningColor = if (isSystemInDarkTheme()) PaperKitColors.WarmAmber else Color(0xFFB45309)
    val gallerySavedCount = results.count { it.savedToMediaStore }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = PaperKitColors.EmeraldSuccess,
                )
                Column {
                    Text(
                        text = "Saved ${results.size} Image(s)",
                        style = MaterialTheme.typography.titleLarge,
                    )
                    if (gallerySavedCount < results.size) {
                        Text(
                            text = "$gallerySavedCount of ${results.size} copied to Gallery (all saved in PaperKit)",
                            style = MaterialTheme.typography.labelSmall,
                            color = warningColor,
                        )
                    }
                }
            }
            if (failedNames.isNotEmpty()) {
                Text(
                    text = "Failed (${failedNames.size}): ${failedNames.joinToString(", ")}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(results, key = { it.itemId }) { item ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = item.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${item.outputWidth}×${item.outputHeight} px · ${item.format.name} · ${UnitConverter.formatBytes(item.outputSizeBytes)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (item.originalSizeBytes > 0L) {
                                    SizeDeltaBadge(
                                        originalBytes = item.originalSizeBytes,
                                        newBytes = item.outputSizeBytes,
                                    )
                                }
                                if (!item.savedToMediaStore) {
                                    Text(
                                        text = "Saved in PaperKit only (Gallery export failed)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = warningColor,
                                    )
                                }
                            }
                            IconButton(onClick = { onShare(item.shareUri, item.format.mimeType) }) {
                                Icon(Icons.Rounded.Share, contentDescription = "Share ${item.displayName}")
                            }
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Done")
                }
                if (results.isNotEmpty()) {
                    val latest = results.last()
                    Button(
                        onClick = { onShare(latest.shareUri, latest.format.mimeType) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Share Latest")
                    }
                }
            }
        }
    }
}
