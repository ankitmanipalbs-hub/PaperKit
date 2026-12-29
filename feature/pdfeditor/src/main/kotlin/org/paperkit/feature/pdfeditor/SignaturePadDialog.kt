package org.paperkit.feature.pdfeditor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private val SignatureColors = listOf(
    0xFF0F172A.toInt() to "Ink Black",
    0xFF1E3A8A.toInt() to "Royal Blue",
    0xFF0F766E.toInt() to "Teal",
    0xFF991B1B.toInt() to "Crimson",
)

/**
 * Smooth quadratic-Bezier signature pad dialog that outputs normalized strokes
 * (including single-tap dots) for stamping onto the current PDF page as a cropped transparent PNG.
 */
@Composable
fun SignaturePadDialog(
    onConfirm: (strokes: List<List<Offset>>, canvasSize: IntSize, colorArgb: Int, strokeWidthPx: Float) -> Unit,
    onDismiss: () -> Unit,
) {
    val strokes = remember { mutableStateListOf<List<Offset>>() }
    val activeStroke = remember { mutableStateListOf<Offset>() }
    var selectedColor by remember { mutableIntStateOf(SignatureColors.first().first) }
    var strokeWidthPx by remember { mutableFloatStateOf(7f) }
    var canvasSize by remember { mutableStateOf(IntSize(600, 260)) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .systemBarsPadding()
                .padding(16.dp),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Draw Signature Stamp",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close")
                    }
                }

                // Drawing canvas (supports both smooth strokes and single-tap dots)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(210.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFFFAFAFA))
                        .border(1.5.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
                        .onSizeChanged { if (it.width > 0 && it.height > 0) canvasSize = it }
                        .pointerInput(Unit) {
                            detectTapGestures { tap ->
                                strokes.add(listOf(tap))
                            }
                        }
                        .pointerInput(Unit) {
                            detectDragGestures(
                                onDragStart = { start ->
                                    activeStroke.clear()
                                    activeStroke.add(start)
                                },
                                onDrag = { change, _ ->
                                    change.consume()
                                    activeStroke.add(change.position)
                                },
                                onDragEnd = {
                                    if (activeStroke.isNotEmpty()) {
                                        strokes.add(activeStroke.toList())
                                    }
                                    activeStroke.clear()
                                },
                                onDragCancel = {
                                    activeStroke.clear()
                                },
                            )
                        },
                ) {
                    Canvas(modifier = Modifier.matchParentSize()) {
                        val guideY = size.height * 0.78f
                        drawLine(
                            color = Color(0xFFCBD5E1),
                            start = Offset(24.dp.toPx(), guideY),
                            end = Offset(size.width - 24.dp.toPx(), guideY),
                            strokeWidth = 1.dp.toPx(),
                        )

                        val composeColor = Color(selectedColor)
                        val drawSmoothStroke: (List<Offset>) -> Unit = { pts ->
                            if (pts.size == 1) {
                                drawCircle(
                                    color = composeColor,
                                    radius = strokeWidthPx * 0.5f,
                                    center = pts.first(),
                                )
                            } else if (pts.size >= 2) {
                                val path = Path().apply {
                                    moveTo(pts.first().x, pts.first().y)
                                    for (i in 1 until pts.size - 1) {
                                        val midX = (pts[i].x + pts[i + 1].x) * 0.5f
                                        val midY = (pts[i].y + pts[i + 1].y) * 0.5f
                                        quadraticTo(pts[i].x, pts[i].y, midX, midY)
                                    }
                                    lineTo(pts.last().x, pts.last().y)
                                }
                                drawPath(
                                    path = path,
                                    color = composeColor,
                                    style = Stroke(
                                        width = strokeWidthPx,
                                        cap = StrokeCap.Round,
                                        join = StrokeJoin.Round,
                                    ),
                                )
                            }
                        }

                        strokes.forEach(drawSmoothStroke)
                        if (activeStroke.isNotEmpty()) {
                            drawSmoothStroke(activeStroke)
                        }
                    }

                    if (strokes.isEmpty() && activeStroke.isEmpty()) {
                        Text(
                            text = "Sign here with your finger or stylus",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF64748B),
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                }

                // Ink color + thickness (48dp touch targets & full TalkBack labels)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    SignatureColors.forEach { (argb, label) ->
                        val isSelected = selectedColor == argb
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .semantics {
                                    contentDescription = if (isSelected) "$label ink color (selected)" else "$label ink color"
                                    role = Role.RadioButton
                                    selected = isSelected
                                }
                                .clickable { selectedColor = argb },
                            contentAlignment = Alignment.Center,
                        ) {
                            Surface(
                                modifier = Modifier.size(32.dp),
                                shape = CircleShape,
                                color = Color(argb),
                                border = if (isSelected) {
                                    BorderStroke(2.5.dp, MaterialTheme.colorScheme.primary)
                                } else {
                                    BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                },
                            ) {
                                if (isSelected) {
                                    Icon(
                                        Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.padding(6.dp),
                                    )
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = "Width",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Slider(
                    value = strokeWidthPx,
                    onValueChange = { strokeWidthPx = it },
                    valueRange = 3f..16f,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            strokes.clear()
                            activeStroke.clear()
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Clear, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.size(4.dp))
                        Text("Clear")
                    }
                    Button(
                        onClick = { onConfirm(strokes.toList(), canvasSize, selectedColor, strokeWidthPx) },
                        enabled = strokes.isNotEmpty(),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.size(4.dp))
                        Text("Place Stamp")
                    }
                }
            }
        }
    }
}
