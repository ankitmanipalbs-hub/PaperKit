package org.paperkit.feature.pdfeditor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.paperkit.core.designsystem.components.ZoomablePanBox
import org.paperkit.core.designsystem.theme.PaperKitColors
import org.paperkit.core.pdf.AddImageEdit
import org.paperkit.core.pdf.AddTextEdit
import org.paperkit.core.pdf.HighlightEdit
import org.paperkit.core.pdf.InkAnnotationEdit
import org.paperkit.core.pdf.PdfEdit
import org.paperkit.core.pdf.PdfPoint
import org.paperkit.core.pdf.PdfRect
import org.paperkit.core.pdf.PdfTextRun
import org.paperkit.core.pdf.RedactEdit
import org.paperkit.core.pdf.ReplaceTextEdit
import org.paperkit.core.pdf.TextEditAlignment
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Interactive high-DPI PDF page canvas with:
 * - Accurate aspect-preserving sizing via [BoxWithConstraints] (no distortion on landscape/tall PDFs)
 * - Pinch-zoom & pan via [ZoomablePanBox] (resets on [pageIndex] change)
 * - Blue outlines for native digital text lines ([PdfTextRun])
 * - Amber outlines for scanned OCR text blocks ([DetectedOcrLine])
 * - Live preview rendering of queued [PdfEdit] commands including signature/inpaint bitmaps
 * - Direct drag interactions for Freehand Ink, Highlight, and Redact modes
 */
@Composable
fun PdfPageCanvas(
    pageBitmap: Bitmap,
    pageWidthPt: Float,
    pageHeightPt: Float,
    toolMode: EditorToolMode,
    nativeRuns: List<PdfTextRun>,
    ocrLines: List<DetectedOcrLine>,
    edits: List<PdfEdit>,
    showOverlayBoxes: Boolean,
    isMatchingAnotherLine: Boolean,
    inkColorArgb: Int,
    highlightColorArgb: Int,
    onNativeRunTap: (PdfTextRun) -> Unit,
    onOcrLineTap: (DetectedOcrLine) -> Unit,
    onAddTextTap: (PdfPoint) -> Unit,
    onInkStrokeComplete: (List<PdfPoint>) -> Unit,
    onHighlightRectComplete: (PdfRect) -> Unit,
    onRedactRectComplete: (PdfRect) -> Unit,
    modifier: Modifier = Modifier,
    pageIndex: Int = 0,
    selectedBounds: PdfRect? = null,
    embeddedTypefaces: Map<String, Typeface> = emptyMap(),
) {
    val activeStroke = remember { mutableStateListOf<Offset>() }
    var dragStart by remember { mutableStateOf<Offset?>(null) }
    var dragCurrent by remember { mutableStateOf<Offset?>(null) }
    val pageImageBitmap = remember(pageBitmap) {
        if (!pageBitmap.isRecycled) pageBitmap.asImageBitmap() else null
    }

    // Cache decoded bitmaps for AddImageEdit and ReplaceTextEdit.inpaintedPatchPath off the Main thread.
    val editImagePaths = remember(edits) {
        buildSet {
            edits.forEach { edit ->
                when (edit) {
                    is AddImageEdit -> add(edit.imagePath)
                    is ReplaceTextEdit -> edit.inpaintedPatchPath?.let { add(it) }
                    else -> Unit
                }
            }
        }
    }
    val cachedEditBitmaps by produceState<Map<String, androidx.compose.ui.graphics.ImageBitmap>>(
        initialValue = emptyMap(),
        key1 = editImagePaths,
    ) {
        value = withContext(Dispatchers.IO) {
            val map = LinkedHashMap<String, androidx.compose.ui.graphics.ImageBitmap>()
            editImagePaths.forEach { path ->
                val file = File(path)
                if (file.exists()) {
                    val bmp = decodeThumbnailBounded(file, maxDim = 1024)
                    if (bmp != null) {
                        map[path] = bmp.asImageBitmap()
                    }
                }
            }
            map
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF1E293B).copy(alpha = 0.08f))
            .padding(10.dp),
        contentAlignment = Alignment.Center,
    ) {
        val safePageW = pageWidthPt.coerceAtLeast(1f)
        val safePageH = pageHeightPt.coerceAtLeast(1f)
        val maxW = maxWidth
        val maxH = maxHeight
        val scale = min(maxW.value / safePageW, maxH.value / safePageH).coerceAtLeast(0.01f)
        val surfaceW = (safePageW * scale).dp
        val surfaceH = (safePageH * scale).dp

        val innerContent: @Composable () -> Unit = {
            Box(
                modifier = Modifier
                    .size(width = surfaceW, height = surfaceH)
                    .shadow(elevation = 4.dp, clip = false)
                    .background(Color.White),
            ) {
                Box(modifier = Modifier.fillMaxSize().background(Color.White)) {
                    if (pageImageBitmap != null && !pageBitmap.isRecycled) {
                        Image(
                            bitmap = pageImageBitmap,
                            contentDescription = "PDF page ${pageIndex + 1}",
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }

                    val gestureModifier = when (toolMode) {
                        EditorToolMode.SELECT_MATCH, EditorToolMode.ADD_TEXT -> {
                            Modifier.pointerInput(toolMode, nativeRuns, ocrLines, safePageW, safePageH) {
                                detectTapGestures { offset ->
                                    val w = size.width.toFloat().coerceAtLeast(1f)
                                    val h = size.height.toFloat().coerceAtLeast(1f)
                                    val pdfX = (offset.x / w) * safePageW
                                    val pdfY = safePageH - (offset.y / h) * safePageH

                                    if (toolMode == EditorToolMode.ADD_TEXT) {
                                        onAddTextTap(PdfPoint(pdfX, pdfY))
                                        return@detectTapGestures
                                    }

                                    // Prefer exact containment (pad = 0f) before expanded pad = 3f so adjacent boxes don't steal taps.
                                    // Skip blank/whitespace-only runs and break area ties by closest center distance.
                                    fun findHitNative(pad: Float): PdfTextRun? =
                                        nativeRuns
                                            .filter { r ->
                                                r.text.isNotBlank() &&
                                                    pdfX in (r.bounds.left - pad)..(r.bounds.right + pad) &&
                                                    pdfY in (r.bounds.bottom - pad)..(r.bounds.top + pad)
                                            }
                                            .minWithOrNull(
                                                compareBy<PdfTextRun> { it.bounds.width * it.bounds.height }
                                                    .thenBy { hypot(pdfX - it.bounds.centerX, pdfY - it.bounds.centerY) },
                                            )

                                    fun findHitOcr(pad: Float): DetectedOcrLine? =
                                        ocrLines
                                            .filter { l ->
                                                l.text.isNotBlank() &&
                                                    pdfX in (l.bounds.left - pad)..(l.bounds.right + pad) &&
                                                    pdfY in (l.bounds.bottom - pad)..(l.bounds.top + pad)
                                            }
                                            .minWithOrNull(
                                                compareBy<DetectedOcrLine> { it.bounds.width * it.bounds.height }
                                                    .thenBy { hypot(pdfX - it.bounds.centerX, pdfY - it.bounds.centerY) },
                                            )

                                    val exactNative = findHitNative(0f)
                                    if (exactNative != null) {
                                        onNativeRunTap(exactNative)
                                        return@detectTapGestures
                                    }
                                    val exactOcr = findHitOcr(0f)
                                    if (exactOcr != null) {
                                        onOcrLineTap(exactOcr)
                                        return@detectTapGestures
                                    }
                                    val paddedNative = findHitNative(3f)
                                    if (paddedNative != null) {
                                        onNativeRunTap(paddedNative)
                                        return@detectTapGestures
                                    }
                                    val paddedOcr = findHitOcr(3f)
                                    if (paddedOcr != null) {
                                        onOcrLineTap(paddedOcr)
                                    }
                                }
                            }
                        }

                        EditorToolMode.DRAW_SIGN -> {
                            Modifier.pointerInput(safePageW, safePageH) {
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
                                        val w = size.width.toFloat().coerceAtLeast(1f)
                                        val h = size.height.toFloat().coerceAtLeast(1f)
                                        val pts = activeStroke.map { o ->
                                            PdfPoint(
                                                x = (o.x / w) * safePageW,
                                                y = safePageH - (o.y / h) * safePageH,
                                            )
                                        }
                                        activeStroke.clear()
                                        onInkStrokeComplete(pts)
                                    },
                                    onDragCancel = { activeStroke.clear() },
                                )
                            }
                        }

                        EditorToolMode.HIGHLIGHT, EditorToolMode.REDACT -> {
                            Modifier.pointerInput(toolMode, safePageW, safePageH) {
                                detectDragGestures(
                                    onDragStart = { start ->
                                        dragStart = start
                                        dragCurrent = start
                                    },
                                    onDrag = { change, _ ->
                                        change.consume()
                                        dragCurrent = change.position
                                    },
                                    onDragEnd = {
                                        val s = dragStart
                                        val e = dragCurrent
                                        dragStart = null
                                        dragCurrent = null
                                        if (s != null && e != null) {
                                            val w = size.width.toFloat().coerceAtLeast(1f)
                                            val h = size.height.toFloat().coerceAtLeast(1f)
                                            val l = (min(s.x, e.x) / w) * safePageW
                                            val r = (max(s.x, e.x) / w) * safePageW
                                            val t = safePageH - (min(s.y, e.y) / h) * safePageH
                                            val b = safePageH - (max(s.y, e.y) / h) * safePageH
                                            val rect = PdfRect(l, b, r, t)
                                            if (toolMode == EditorToolMode.HIGHLIGHT) {
                                                onHighlightRectComplete(rect)
                                            } else {
                                                onRedactRectComplete(rect)
                                            }
                                        }
                                    },
                                    onDragCancel = {
                                        dragStart = null
                                        dragCurrent = null
                                    },
                                )
                            }
                        }
                    }

                    Canvas(modifier = Modifier.fillMaxSize().then(gestureModifier)) {
                        val sx = size.width / safePageW
                        val sy = size.height / safePageH

                        fun toCanvasTop(pdfY: Float): Float = (safePageH - pdfY) * sy

                        // 1. Live detection overlays
                        if (showOverlayBoxes) {
                            val nativeStrokeColor = if (isMatchingAnotherLine) {
                                PaperKitColors.RoyalTeal
                            } else {
                                Color(0xFF2563EB)
                            }
                            nativeRuns.forEach { run ->
                                if (run.text.isBlank()) return@forEach
                                val left = run.bounds.left * sx
                                val top = toCanvasTop(run.bounds.top)
                                val rectW = (run.bounds.width * sx).coerceAtLeast(2f)
                                val rectH = (run.bounds.height * sy).coerceAtLeast(2f)
                                drawRect(
                                    color = nativeStrokeColor.copy(alpha = 0.08f),
                                    topLeft = Offset(left, top),
                                    size = Size(rectW, rectH),
                                )
                                drawRect(
                                    color = nativeStrokeColor.copy(alpha = 0.72f),
                                    topLeft = Offset(left, top),
                                    size = Size(rectW, rectH),
                                    style = Stroke(width = 1.dp.toPx()),
                                )
                            }

                            val ocrStrokeColor = PaperKitColors.WarmAmber
                            ocrLines.forEach { line ->
                                if (line.text.isBlank()) return@forEach
                                val left = line.bounds.left * sx
                                val top = toCanvasTop(line.bounds.top)
                                val rectW = (line.bounds.width * sx).coerceAtLeast(2f)
                                val rectH = (line.bounds.height * sy).coerceAtLeast(2f)
                                drawRect(
                                    color = ocrStrokeColor.copy(alpha = 0.12f),
                                    topLeft = Offset(left, top),
                                    size = Size(rectW, rectH),
                                )
                                drawRect(
                                    color = ocrStrokeColor.copy(alpha = 0.90f),
                                    topLeft = Offset(left, top),
                                    size = Size(rectW, rectH),
                                    style = Stroke(width = 1.2.dp.toPx()),
                                )
                            }
                        }

                        // Highlight currently selected/active box even when boxes overlap
                        if (selectedBounds != null) {
                            val left = selectedBounds.left * sx
                            val top = toCanvasTop(selectedBounds.top)
                            val rectW = (selectedBounds.width * sx).coerceAtLeast(2f)
                            val rectH = (selectedBounds.height * sy).coerceAtLeast(2f)
                            drawRect(
                                color = PaperKitColors.RoyalTeal.copy(alpha = 0.18f),
                                topLeft = Offset(left, top),
                                size = Size(rectW, rectH),
                            )
                            drawRect(
                                color = PaperKitColors.RoyalTeal,
                                topLeft = Offset(left, top),
                                size = Size(rectW, rectH),
                                style = Stroke(width = 2.dp.toPx()),
                            )
                        }

                        // 2. Live preview overlays for queued PdfEditSession edits
                        edits.forEach { edit ->
                            when (edit) {
                                is ReplaceTextEdit -> {
                                    val left = edit.bounds.left * sx
                                    val top = toCanvasTop(edit.bounds.top)
                                    val w = (edit.bounds.width * sx).coerceAtLeast(1f)
                                    val h = (edit.bounds.height * sy).coerceAtLeast(1f)
                                    val padX = (1.5f * sx).coerceAtLeast(1f)
                                    val padY = (1.5f * sy).coerceAtLeast(1f)
                                    val patchBmp = edit.inpaintedPatchPath?.let { cachedEditBitmaps[it] }
                                    val hasRotation = abs(edit.rotationDegrees) > 0.1f
                                    if (patchBmp != null) {
                                        drawImage(
                                            image = patchBmp,
                                            dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                                            dstSize = IntSize(w.roundToInt().coerceAtLeast(1), h.roundToInt().coerceAtLeast(1)),
                                        )
                                    } else {
                                        val opaqueBg = 0xFF000000.toInt() or edit.backgroundColorArgb
                                        drawIntoCanvas { canvas ->
                                            val nc = canvas.nativeCanvas
                                            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                                color = opaqueBg
                                                style = Paint.Style.FILL
                                            }
                                            nc.save()
                                            if (hasRotation) {
                                                nc.rotate(-edit.rotationDegrees, left + w * 0.5f, top + h * 0.5f)
                                            }
                                            nc.drawRect(
                                                left - padX,
                                                top - padY,
                                                left + w + padX,
                                                top + h + padY,
                                                bgPaint,
                                            )
                                            nc.restore()
                                        }
                                    }
                                    drawRect(
                                        color = PaperKitColors.RoyalTeal.copy(alpha = 0.55f),
                                        topLeft = Offset(left, top),
                                        size = Size(w, h),
                                        style = Stroke(width = 1.dp.toPx()),
                                    )
                                    if (edit.newText.isNotBlank()) {
                                        drawIntoCanvas { canvas ->
                                            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                                                color = 0xFF000000.toInt() or edit.textColorArgb
                                                textSize = (edit.fontSizePt * sy).coerceAtLeast(6f)
                                                val exactEmbedded = if (edit.useOriginalPdfFont && !edit.originalFontName.isNullOrBlank()) {
                                                    val raw = edit.originalFontName!!
                                                    embeddedTypefaces[raw] ?: embeddedTypefaces[raw.substringAfter('+')]
                                                } else {
                                                    null
                                                }
                                                typeface = exactEmbedded ?: resolvePreviewTypeface(
                                                    fontMatchId = edit.fontMatchId,
                                                    isBold = edit.isBold,
                                                    isItalic = edit.isItalic,
                                                )
                                                textScaleX = edit.widthScale.coerceIn(0.65f, 1.45f)
                                                letterSpacing = (edit.letterSpacingPt / edit.fontSizePt.coerceAtLeast(1f)).coerceIn(-0.25f, 0.8f)
                                                textAlign = when (edit.alignment) {
                                                    TextEditAlignment.CENTER -> Paint.Align.CENTER
                                                    TextEditAlignment.RIGHT -> Paint.Align.RIGHT
                                                    TextEditAlignment.LEFT -> Paint.Align.LEFT
                                                }
                                            }
                                            val anchorX = when (edit.alignment) {
                                                TextEditAlignment.CENTER -> left + w * 0.5f
                                                TextEditAlignment.RIGHT -> left + w
                                                TextEditAlignment.LEFT -> left
                                            }
                                            val lines = edit.newText.split('\n')
                                            val lineHeight = paint.textSize * 1.18f
                                            val baseY = top + h * 0.78f
                                            val nc = canvas.nativeCanvas
                                            nc.save()
                                            if (hasRotation) {
                                                nc.rotate(-edit.rotationDegrees, left + w * 0.5f, top + h * 0.5f)
                                            }
                                            lines.forEachIndexed { idx, lineText ->
                                                nc.drawText(lineText, anchorX, baseY + idx * lineHeight, paint)
                                            }
                                            nc.restore()
                                        }
                                    }
                                }

                                is AddTextEdit -> {
                                    val x = edit.position.x * sx
                                    val y = toCanvasTop(edit.position.y)
                                    drawIntoCanvas { canvas ->
                                        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                                            color = 0xFF000000.toInt() or edit.textColorArgb
                                            textSize = (edit.fontSizePt * sy).coerceAtLeast(6f)
                                            typeface = resolvePreviewTypeface(
                                                fontMatchId = edit.fontMatchId,
                                                isBold = edit.isBold,
                                                isItalic = edit.isItalic,
                                            )
                                            textScaleX = edit.widthScale.coerceIn(0.65f, 1.45f)
                                            letterSpacing = (edit.letterSpacingPt / edit.fontSizePt.coerceAtLeast(1f)).coerceIn(-0.25f, 0.8f)
                                            textAlign = when (edit.alignment) {
                                                TextEditAlignment.CENTER -> Paint.Align.CENTER
                                                TextEditAlignment.RIGHT -> Paint.Align.RIGHT
                                                TextEditAlignment.LEFT -> Paint.Align.LEFT
                                            }
                                        }
                                        val lines = edit.text.split('\n')
                                        val lineHeight = paint.textSize * 1.18f
                                        val nc = canvas.nativeCanvas
                                        nc.save()
                                        if (abs(edit.rotationDegrees) > 0.1f) {
                                            nc.rotate(-edit.rotationDegrees, x, y)
                                        }
                                        lines.forEachIndexed { idx, lineText ->
                                            nc.drawText(lineText, x, y + idx * lineHeight, paint)
                                        }
                                        nc.restore()
                                    }
                                }

                                is AddImageEdit -> {
                                    val left = edit.bounds.left * sx
                                    val top = toCanvasTop(edit.bounds.top)
                                    val w = (edit.bounds.width * sx).coerceAtLeast(1f)
                                    val h = (edit.bounds.height * sy).coerceAtLeast(1f)
                                    val img = cachedEditBitmaps[edit.imagePath]
                                    if (img != null) {
                                        drawImage(
                                            image = img,
                                            dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                                            dstSize = IntSize(w.roundToInt().coerceAtLeast(1), h.roundToInt().coerceAtLeast(1)),
                                            alpha = edit.opacity.coerceIn(0f, 1f),
                                        )
                                    } else {
                                        drawRect(
                                            color = PaperKitColors.RoyalTeal.copy(alpha = 0.14f),
                                            topLeft = Offset(left, top),
                                            size = Size(w, h),
                                        )
                                    }
                                    drawRect(
                                        color = PaperKitColors.RoyalTeal.copy(alpha = 0.55f),
                                        topLeft = Offset(left, top),
                                        size = Size(w, h),
                                        style = Stroke(width = 1.dp.toPx()),
                                    )
                                }

                                is InkAnnotationEdit -> {
                                    if (edit.points.size >= 2) {
                                        val path = Path().apply {
                                            moveTo(edit.points.first().x * sx, toCanvasTop(edit.points.first().y))
                                            for (i in 1 until edit.points.size) {
                                                lineTo(edit.points[i].x * sx, toCanvasTop(edit.points[i].y))
                                            }
                                        }
                                        drawPath(
                                            path = path,
                                            color = Color(edit.strokeColorArgb),
                                            style = Stroke(
                                                width = (edit.strokeWidthPt * sx).coerceAtLeast(1.5f),
                                                cap = StrokeCap.Round,
                                                join = StrokeJoin.Round,
                                            ),
                                        )
                                    }
                                }

                                is HighlightEdit -> {
                                    val left = edit.bounds.left * sx
                                    val top = toCanvasTop(edit.bounds.top)
                                    drawRect(
                                        color = Color(edit.colorArgb),
                                        topLeft = Offset(left, top),
                                        size = Size(edit.bounds.width * sx, edit.bounds.height * sy),
                                    )
                                }

                                is RedactEdit -> {
                                    val left = edit.bounds.left * sx
                                    val top = toCanvasTop(edit.bounds.top)
                                    drawRect(
                                        color = Color(edit.fillColorArgb),
                                        topLeft = Offset(left, top),
                                        size = Size(edit.bounds.width * sx, edit.bounds.height * sy),
                                    )
                                }
                            }
                        }

                        // 3. Active gesture preview (ink / highlight / redact)
                        if (activeStroke.size >= 2) {
                            val path = Path().apply {
                                moveTo(activeStroke.first().x, activeStroke.first().y)
                                for (i in 1 until activeStroke.size) {
                                    lineTo(activeStroke[i].x, activeStroke[i].y)
                                }
                            }
                            drawPath(
                                path = path,
                                color = Color(inkColorArgb),
                                style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                            )
                        }

                        val ds = dragStart
                        val dc = dragCurrent
                        if (ds != null && dc != null) {
                            val tl = Offset(min(ds.x, dc.x), min(ds.y, dc.y))
                            val sz = Size(kotlin.math.abs(dc.x - ds.x), kotlin.math.abs(dc.y - ds.y))
                            val previewColor = if (toolMode == EditorToolMode.HIGHLIGHT) {
                                Color(highlightColorArgb)
                            } else {
                                Color.Black.copy(alpha = 0.75f)
                            }
                            drawRect(color = previewColor, topLeft = tl, size = sz)
                        }
                    }
                }
            }
        }

        if (toolMode == EditorToolMode.SELECT_MATCH || toolMode == EditorToolMode.ADD_TEXT) {
            key(pageIndex) {
                ZoomablePanBox(
                    modifier = Modifier.fillMaxSize(),
                    minScale = 1f,
                    maxScale = 5f,
                ) {
                    innerContent()
                }
            }
        } else {
            innerContent()
        }
    }
}

private fun resolvePreviewTypeface(
    fontMatchId: String,
    isBold: Boolean,
    isItalic: Boolean,
): Typeface {
    val base = when {
        fontMatchId.contains("Mono", ignoreCase = true) -> Typeface.MONOSPACE
        fontMatchId.contains("Serif", ignoreCase = true) -> Typeface.SERIF
        else -> Typeface.SANS_SERIF
    }
    val style = when {
        isBold && isItalic -> Typeface.BOLD_ITALIC
        isBold -> Typeface.BOLD
        isItalic -> Typeface.ITALIC
        else -> Typeface.NORMAL
    }
    return Typeface.create(base, style)
}

private fun decodeThumbnailBounded(file: File, maxDim: Int): Bitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
    var sample = 1
    while ((max(bounds.outWidth, bounds.outHeight) / sample) > maxDim) {
        sample *= 2
    }
    BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
}.getOrNull()
