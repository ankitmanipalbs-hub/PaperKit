package org.paperkit.feature.scanner

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import org.paperkit.core.designsystem.components.PaperKitTopBar
import org.paperkit.core.designsystem.theme.PaperKitColors
import org.paperkit.core.imaging.DocumentQuad
import org.paperkit.core.imaging.Point2D
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

private enum class CornerHandle {
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_RIGHT,
    BOTTOM_LEFT,
}

@Composable
internal fun CornerAdjustScreen(
    uiState: ScannerUiState,
    onBack: () -> Unit,
    onQuadChange: (DocumentQuad) -> Unit,
    onAutoSnap: () -> Unit,
    onFullPage: () -> Unit,
    onRotate90: () -> Unit,
    onConfirm: () -> Unit,
) {
    val page = uiState.activePage
    val bitmap = uiState.activeOriginalBitmap
    val imageBitmap = remember(bitmap) { bitmap?.asImageBitmap() }

    Scaffold(
        topBar = {
            PaperKitTopBar(
                title = "Adjust Corners",
                subtitle = if (page?.isEdgeDetected == true) {
                    "Page ${uiState.activePageIndex + 1} · Edges auto-detected"
                } else {
                    "Page ${uiState.activePageIndex + 1} · Drag corners to fit"
                },
                onBack = onBack,
                actions = {
                    IconButton(onClick = onAutoSnap) {
                        Icon(
                            imageVector = Icons.Rounded.AutoFixHigh,
                            contentDescription = "Auto-snap corners",
                        )
                    }
                    IconButton(onClick = onRotate90) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.RotateRight,
                            contentDescription = "Rotate 90 degrees",
                        )
                    }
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
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onFullPage,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.CropFree, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Full")
                        }
                        OutlinedButton(
                            onClick = onAutoSnap,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Auto-Snap")
                        }
                        OutlinedButton(
                            onClick = onRotate90,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.RotateRight, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Rotate")
                        }
                    }

                    Button(
                        onClick = onConfirm,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = bitmap != null,
                    ) {
                        Text("Confirm & Enhance")
                        Spacer(modifier = Modifier.width(8.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(Color(0xFF0B1120))
                .padding(16.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (page == null || bitmap == null || imageBitmap == null) {
                Text(
                    text = "No image loaded",
                    color = Color.White.copy(alpha = 0.7f),
                    style = MaterialTheme.typography.bodyLarge,
                )
                return@BoxWithConstraints
            }

            val density = LocalDensity.current
            val containerW = constraints.maxWidth.toFloat()
            val containerH = constraints.maxHeight.toFloat()

            // Compute exact ContentScale.Fit display rect inside container
            val scale = min(
                containerW / bitmap.width.toFloat().coerceAtLeast(1f),
                containerH / bitmap.height.toFloat().coerceAtLeast(1f),
            )
            val dispW = bitmap.width * scale
            val dispH = bitmap.height * scale
            val dispLeft = (containerW - dispW) * 0.5f
            val dispTop = (containerH - dispH) * 0.5f
            val imageRect = Rect(dispLeft, dispTop, dispLeft + dispW, dispTop + dispH)

            var activeHandle by remember(page.id) { mutableStateOf<CornerHandle?>(null) }
            val currentQuad = page.quad
            val latestQuad by rememberUpdatedState(currentQuad)
            val latestOnQuadChange by rememberUpdatedState(onQuadChange)
            val touchRadiusPx = with(density) { 42.dp.toPx() }
            val loupeRadiusPx = with(density) { 58.dp.toPx() }
            val loupeOffsetPx = with(density) { 96.dp.toPx() }

            fun toScreen(pt: Point2D): Offset = Offset(
                x = imageRect.left + pt.x * imageRect.width,
                y = imageRect.top + pt.y * imageRect.height,
            )

            fun toNormalized(pos: Offset): Point2D = Point2D(
                x = ((pos.x - imageRect.left) / imageRect.width.coerceAtLeast(1f)).coerceIn(0f, 1f),
                y = ((pos.y - imageRect.top) / imageRect.height.coerceAtLeast(1f)).coerceIn(0f, 1f),
            )

            fun updateHandle(quad: DocumentQuad, handle: CornerHandle, normPt: Point2D): DocumentQuad = when (handle) {
                CornerHandle.TOP_LEFT -> quad.copy(topLeft = normPt)
                CornerHandle.TOP_RIGHT -> quad.copy(topRight = normPt)
                CornerHandle.BOTTOM_RIGHT -> quad.copy(bottomRight = normPt)
                CornerHandle.BOTTOM_LEFT -> quad.copy(bottomLeft = normPt)
            }

            fun findNearestHandle(quad: DocumentQuad, pos: Offset): CornerHandle? {
                val candidates = listOf(
                    CornerHandle.TOP_LEFT to toScreen(quad.topLeft),
                    CornerHandle.TOP_RIGHT to toScreen(quad.topRight),
                    CornerHandle.BOTTOM_RIGHT to toScreen(quad.bottomRight),
                    CornerHandle.BOTTOM_LEFT to toScreen(quad.bottomLeft),
                )
                return candidates
                    .map { (h, pt) -> h to hypot(pos.x - pt.x, pos.y - pt.y) }
                    .filter { (_, d) -> d <= touchRadiusPx }
                    .minByOrNull { (_, d) -> d }
                    ?.first
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(page.id, imageRect) {
                        detectDragGestures(
                            onDragStart = { start ->
                                activeHandle = findNearestHandle(latestQuad, start)
                            },
                            onDragEnd = { activeHandle = null },
                            onDragCancel = { activeHandle = null },
                            onDrag = { change, _ ->
                                val handle = activeHandle ?: return@detectDragGestures
                                change.consume()
                                val norm = toNormalized(change.position)
                                latestOnQuadChange(updateHandle(latestQuad, handle, norm))
                            },
                        )
                    },
            ) {
                // Base document photo
                Image(
                    bitmap = imageBitmap,
                    contentDescription = "Captured document",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )

                // Interactive quad mask, edge outlines, draggable handles, and magnifying loupe
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val tl = toScreen(currentQuad.topLeft)
                    val tr = toScreen(currentQuad.topRight)
                    val br = toScreen(currentQuad.bottomRight)
                    val bl = toScreen(currentQuad.bottomLeft)

                    val quadPath = Path().apply {
                        moveTo(tl.x, tl.y)
                        lineTo(tr.x, tr.y)
                        lineTo(br.x, br.y)
                        lineTo(bl.x, bl.y)
                        close()
                    }

                    // Dimmed scrim outside the selected document polygon
                    val scrimPath = Path().apply {
                        fillType = PathFillType.EvenOdd
                        addRect(Rect(0f, 0f, size.width, size.height))
                        addPath(quadPath)
                    }
                    drawPath(
                        path = scrimPath,
                        color = Color.Black.copy(alpha = 0.52f),
                    )

                    // Crisp teal polygon border
                    drawPath(
                        path = quadPath,
                        color = PaperKitColors.TealBright,
                        style = Stroke(width = 2.5.dp.toPx(), join = StrokeJoin.Round, cap = StrokeCap.Round),
                    )

                    // Subtle midpoint guide ticks
                    val edges = listOf(tl to tr, tr to br, br to bl, bl to tl)
                    edges.forEach { (a, b) ->
                        val mid = Offset((a.x + b.x) * 0.5f, (a.y + b.y) * 0.5f)
                        drawCircle(
                            color = Color.White.copy(alpha = 0.85f),
                            radius = 4.dp.toPx(),
                            center = mid,
                        )
                    }

                    // Corner handles
                    val handleMap = listOf(
                        CornerHandle.TOP_LEFT to tl,
                        CornerHandle.TOP_RIGHT to tr,
                        CornerHandle.BOTTOM_RIGHT to br,
                        CornerHandle.BOTTOM_LEFT to bl,
                    )
                    handleMap.forEach { (handle, pt) ->
                        val isActive = handle == activeHandle
                        val outerR = if (isActive) 18.dp.toPx() else 13.dp.toPx()
                        drawCircle(
                            color = PaperKitColors.RoyalTeal.copy(alpha = if (isActive) 0.45f else 0.25f),
                            radius = outerR + 4.dp.toPx(),
                            center = pt,
                        )
                        drawCircle(
                            color = if (isActive) PaperKitColors.CyanAccent else Color.White,
                            radius = outerR,
                            center = pt,
                        )
                        drawCircle(
                            color = PaperKitColors.RoyalTeal,
                            radius = outerR,
                            center = pt,
                            style = Stroke(width = 2.5.dp.toPx()),
                        )
                        drawCircle(
                            color = PaperKitColors.RoyalTeal,
                            radius = 4.dp.toPx(),
                            center = pt,
                        )
                    }

                    // Circular Magnifier Loupe rendered near active drag point
                    val dragging = activeHandle
                    if (dragging != null) {
                        val normCorner = when (dragging) {
                            CornerHandle.TOP_LEFT -> currentQuad.topLeft
                            CornerHandle.TOP_RIGHT -> currentQuad.topRight
                            CornerHandle.BOTTOM_RIGHT -> currentQuad.bottomRight
                            CornerHandle.BOTTOM_LEFT -> currentQuad.bottomLeft
                        }
                        val cornerScreen = toScreen(normCorner)

                        // Position loupe above finger (flip below if near top edge)
                        val loupeX = cornerScreen.x.coerceIn(
                            loupeRadiusPx + 8f,
                            (size.width - loupeRadiusPx - 8f).coerceAtLeast(loupeRadiusPx + 8f),
                        )
                        val minCenterY = loupeRadiusPx + 8f
                        val maxCenterY = (size.height - loupeRadiusPx - 8f).coerceAtLeast(minCenterY)
                        val preferAboveY = cornerScreen.y - loupeOffsetPx
                        val loupeY = if (preferAboveY > minCenterY) {
                            preferAboveY.coerceIn(minCenterY, maxCenterY)
                        } else {
                            (cornerScreen.y + loupeOffsetPx).coerceIn(minCenterY, maxCenterY)
                        }
                        val loupeCenter = Offset(loupeX, loupeY)

                        // Sample ~1/6th of bitmap width/height centered at corner for ~2.8x zoom
                        val minDim = min(imageBitmap.width, imageBitmap.height).coerceAtLeast(1)
                        val minCropSize = min(64, minDim)
                        val srcCropSize = (minDim * 0.16f)
                            .roundToInt()
                            .coerceIn(minCropSize, minDim)
                        val centerPxX = (normCorner.x * imageBitmap.width).roundToInt()
                        val centerPxY = (normCorner.y * imageBitmap.height).roundToInt()
                        val srcLeft = (centerPxX - srcCropSize / 2)
                            .coerceIn(0, (imageBitmap.width - srcCropSize).coerceAtLeast(0))
                        val srcTop = (centerPxY - srcCropSize / 2)
                            .coerceIn(0, (imageBitmap.height - srcCropSize).coerceAtLeast(0))

                        val clipCircle = Path().apply {
                            addOval(
                                Rect(
                                    loupeCenter.x - loupeRadiusPx,
                                    loupeCenter.y - loupeRadiusPx,
                                    loupeCenter.x + loupeRadiusPx,
                                    loupeCenter.y + loupeRadiusPx,
                                ),
                            )
                        }

                        // Soft drop ring behind loupe
                        drawCircle(
                            color = Color.Black.copy(alpha = 0.5f),
                            radius = loupeRadiusPx + 4.dp.toPx(),
                            center = loupeCenter,
                        )

                        clipPath(clipCircle, ClipOp.Intersect) {
                            drawImage(
                                image = imageBitmap,
                                srcOffset = IntOffset(srcLeft, srcTop),
                                srcSize = IntSize(srcCropSize, srcCropSize),
                                dstOffset = IntOffset(
                                    (loupeCenter.x - loupeRadiusPx).roundToInt(),
                                    (loupeCenter.y - loupeRadiusPx).roundToInt(),
                                ),
                                dstSize = IntSize(
                                    (loupeRadiusPx * 2).roundToInt(),
                                    (loupeRadiusPx * 2).roundToInt(),
                                ),
                            )
                            // Crosshair inside loupe aligned to the exact sampled corner pixel
                            val relX = ((centerPxX - srcLeft).toFloat() / srcCropSize.toFloat())
                            val relY = ((centerPxY - srcTop).toFloat() / srcCropSize.toFloat())
                            val crossX = loupeCenter.x - loupeRadiusPx + relX * loupeRadiusPx * 2f
                            val crossY = loupeCenter.y - loupeRadiusPx + relY * loupeRadiusPx * 2f
                            val arm = 16.dp.toPx()

                            drawLine(
                                color = PaperKitColors.CyanAccent,
                                start = Offset(crossX - arm, crossY),
                                end = Offset(crossX + arm, crossY),
                                strokeWidth = 2.dp.toPx(),
                            )
                            drawLine(
                                color = PaperKitColors.CyanAccent,
                                start = Offset(crossX, crossY - arm),
                                end = Offset(crossX, crossY + arm),
                                strokeWidth = 2.dp.toPx(),
                            )
                            drawCircle(
                                color = PaperKitColors.RoyalTeal,
                                radius = 4.dp.toPx(),
                                center = Offset(crossX, crossY),
                                style = Stroke(width = 1.5.dp.toPx()),
                            )
                        }

                        // Crisp outer rim
                        drawCircle(
                            color = PaperKitColors.TealBright,
                            radius = loupeRadiusPx,
                            center = loupeCenter,
                            style = Stroke(width = 3.dp.toPx()),
                        )
                        drawCircle(
                            color = Color.White,
                            radius = loupeRadiusPx - 2.dp.toPx(),
                            center = loupeCenter,
                            style = Stroke(width = 1.5.dp.toPx()),
                        )
                    }
                }
            }
        }
    }
}
