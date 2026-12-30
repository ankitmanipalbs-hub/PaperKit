package org.paperkit.core.pdf

import android.graphics.Color
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Applies immutable commands from a [PdfEditSession] non-destructively onto a copy
 * of the source PDF during Save-As export.
 *
 * All edit coordinates are interpreted in displayed rotated-`CropBox` PDF points
 * (matching `PdfRenderer` and [PdfTextInspector]) and transformed into raw unrotated
 * PDF user space via [PdfPageGeometry.displayToRawMatrix].
 *
 * Complex Indic edits are shaped accurately via HarfBuzz ([IndicTextShaper]) as crisp
 * 300–600 DPI patches paired with an invisible searchable Unicode text layer
 * (`RenderingMode.NEITHER`).
 */
class PdfEditApplier(
    private val fontRegistry: FontRegistry,
) {

    suspend fun applyAndSave(
        session: PdfEditSession,
        outputFile: File,
        indicPatchDpi: Int = 300,
    ): File = applyAndSave(
        sourcePdfFile = File(session.state.sourcePdfPath),
        edits = session.edits,
        outputFile = outputFile,
        indicPatchDpi = indicPatchDpi,
    )

    suspend fun applyAndSave(
        sourcePdfFile: File,
        edits: List<PdfEdit>,
        outputFile: File,
        indicPatchDpi: Int = 300,
    ): File = withContext(Dispatchers.IO) {
        require(sourcePdfFile.exists()) { "Source PDF does not exist: ${sourcePdfFile.absolutePath}" }
        require(sourcePdfFile.length() > 0L) { "Source PDF is empty: ${sourcePdfFile.absolutePath}" }
        outputFile.parentFile?.mkdirs()

        val ctx = currentCoroutineContext()
        val editsByPage = edits.groupBy { it.pageIndex }

        PdfIoUtils.saveAtomically(outputFile) { tmp ->
            PDDocument.load(sourcePdfFile, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                val fontCache = mutableMapOf<String, PDFont>()

                for ((pageIndex, pageEdits) in editsByPage) {
                    ctx.ensureActive()
                    if (pageIndex !in 0 until doc.numberOfPages) continue
                    val page = doc.getPage(pageIndex)
                    val cropBox = PdfPageGeometry.effectiveCropBox(page)
                    val displayToRaw = PdfPageGeometry.displayToRawMatrix(cropBox, page.rotation)

                    PDPageContentStream(
                        doc,
                        page,
                        PDPageContentStream.AppendMode.APPEND,
                        true,
                        true,
                    ).use { stream ->
                        stream.saveGraphicsState()
                        stream.transform(displayToRaw)
                        for (edit in pageEdits) {
                            ctx.ensureActive()
                            when (edit) {
                                is ReplaceTextEdit -> applyReplaceText(doc, page, stream, edit, indicPatchDpi, fontCache)
                                is AddTextEdit -> applyAddText(doc, stream, edit, indicPatchDpi, fontCache)
                                is AddImageEdit -> applyAddImage(doc, stream, edit)
                                is InkAnnotationEdit -> applyInk(stream, edit)
                                is HighlightEdit -> applyHighlight(stream, edit)
                                is RedactEdit -> applyRedact(doc, stream, edit, fontCache)
                            }
                        }
                        stream.restoreGraphicsState()
                    }
                }
                doc.save(tmp)
            }
        }
        outputFile
    }

    private fun loadCachedFont(
        doc: PDDocument,
        descriptor: NotoFontDescriptor,
        fontCache: MutableMap<String, PDFont>,
    ): PDFont = fontCache.getOrPut(descriptor.id) {
        fontRegistry.loadPdfFont(doc, descriptor)
    }

    private fun applyReplaceText(
        doc: PDDocument,
        page: PDPage,
        stream: PDPageContentStream,
        edit: ReplaceTextEdit,
        indicPatchDpi: Int,
        fontCache: MutableMap<String, PDFont>,
    ) {
        val bounds = edit.bounds.normalized()
        // 1. Restore original region via lossless inpainted patch (when present) or matched solid fill.
        val inpaintFile = edit.inpaintedPatchPath?.let { File(it) }?.takeIf { it.exists() && it.length() > 0L }
        var drewInpaintPatch = false
        if (inpaintFile != null) {
            val patchBmp = PdfIoUtils.decodeBitmapBounded(
                file = inpaintFile,
                maxDimensionPx = MAX_INPAINT_DECODE_DIM_PX,
                applyExifOrientation = true,
            )
            if (patchBmp != null) {
                try {
                    val pdPatch = LosslessFactory.createFromImage(doc, patchBmp)
                    stream.saveGraphicsState()
                    stream.drawImage(pdPatch, bounds.left, bounds.bottom, bounds.width, bounds.height)
                    stream.restoreGraphicsState()
                    drewInpaintPatch = true
                } finally {
                    patchBmp.recycle()
                }
            }
        }
        if (!drewInpaintPatch) {
            stream.saveGraphicsState()
            setNonStrokingColorArgb(stream, edit.backgroundColorArgb)
            val pad = 1.0f
            stream.addRect(
                bounds.left - pad,
                bounds.bottom - pad,
                bounds.width + pad * 2f,
                bounds.height + pad * 2f,
            )
            stream.fill()
            stream.restoreGraphicsState()
        }

        if (edit.newText.isBlank()) return

        val descriptor = fontRegistry.resolveDescriptor(edit.fontMatchId, edit.isBold, edit.isItalic)
        val script = FontMatcherEngine.detectScript(edit.newText)
        val needsShaping = edit.useComplexShaping || script.requiresComplexShaping
        val safeScale = edit.widthScale.takeIf { it.isFinite() }?.coerceIn(0.60f, 1.50f) ?: 1f
        val safeSpacing = edit.letterSpacingPt.takeIf { it.isFinite() }?.coerceIn(-2f, 12f) ?: 0f
        val safeFontSize = edit.fontSizePt.takeIf { it.isFinite() }?.coerceIn(4f, 144f) ?: 12f

        // Prefer reusing the exact original embedded PDF font (plus embedded legacy Rupee font for ₹)
        if (!needsShaping && edit.useOriginalPdfFont && !edit.originalFontName.isNullOrBlank()) {
            val drewOriginal = tryDrawWithOriginalEmbeddedFonts(
                page = page,
                stream = stream,
                edit = edit,
                bounds = bounds,
                safeFontSize = safeFontSize,
                safeScale = safeScale,
                safeSpacing = safeSpacing,
            )
            if (drewOriginal) return
        }

        if (needsShaping) {
            // Pass TRANSPARENT background since the region was already restored above (avoids double opaque patch).
            drawShapedIndicText(
                doc = doc,
                stream = stream,
                text = edit.newText,
                descriptor = descriptor,
                fontSizePt = edit.fontSizePt,
                textColorArgb = edit.textColorArgb,
                backgroundColorArgb = Color.TRANSPARENT,
                x = bounds.left,
                topY = bounds.top,
                maxWidthPt = bounds.width.takeIf { it > 4f },
                alignment = edit.alignment,
                horizontalScale = safeScale,
                rotationDegrees = edit.rotationDegrees,
                dpi = indicPatchDpi,
                fontCache = fontCache,
            )
            return
        }

        // Direct vector PDF text for Latin scripts; fall back to HarfBuzz shaped patch when the
        // selected PDF font cannot encode every glyph (e.g. ₹ U+20B9 with Type1 WinAnsi fallback).
        val pdfFont = loadCachedFont(doc, descriptor, fontCache)
        if (!canEncodeWithFont(pdfFont, edit.newText)) {
            val drewShaped = try {
                drawShapedIndicText(
                    doc = doc,
                    stream = stream,
                    text = edit.newText,
                    descriptor = descriptor,
                    fontSizePt = edit.fontSizePt,
                    textColorArgb = edit.textColorArgb,
                    backgroundColorArgb = Color.TRANSPARENT,
                    x = bounds.left,
                    topY = bounds.top,
                    maxWidthPt = bounds.width.takeIf { it > 4f },
                    alignment = edit.alignment,
                    horizontalScale = safeScale,
                    rotationDegrees = edit.rotationDegrees,
                    dpi = indicPatchDpi,
                    fontCache = fontCache,
                )
                true
            } catch (_: Throwable) {
                false
            }
            if (drewShaped) return
        }
        val alignedX = computeAlignedX(
            baseX = bounds.left,
            boxWidth = bounds.width,
            textWidthPt = measureTextWidthPt(pdfFont, edit.newText, safeFontSize, safeScale, safeSpacing),
            alignment = edit.alignment,
        )
        val baselineY = bounds.bottom + bounds.height * 0.22f

        stream.saveGraphicsState()
        stream.beginText()
        setNonStrokingColorArgb(stream, edit.textColorArgb)
        stream.setFont(pdfFont, safeFontSize)
        stream.setHorizontalScaling(safeScale * 100f)
        if (safeSpacing != 0f) {
            stream.setCharacterSpacing(safeSpacing)
        }
        if (edit.rotationDegrees != 0f) {
            val rad = Math.toRadians(edit.rotationDegrees.toDouble())
            stream.setTextMatrix(Matrix.getRotateInstance(rad, alignedX, baselineY))
        } else {
            stream.setTextMatrix(Matrix.getTranslateInstance(alignedX, baselineY))
        }
        drawTextSafely(stream, pdfFont, edit.newText)
        stream.endText()
        stream.restoreGraphicsState()
    }

    private data class EmbeddedTextSegment(
        val font: PDFont,
        val encodedText: String,
    )

    private data class TextRunChunk(
        val text: String,
        val isRupee: Boolean,
    )

    /**
     * Attempts to draw [edit.newText] using the exact embedded PDF font matching
     * [edit.originalFontName] (or its bold/italic embedded sibling when toggled),
     * switching cleanly to the page's embedded legacy Rupee font (`RonBsc*`, byte `0x60`)
     * for `₹` characters. Returns `false` if any character cannot be encoded identically.
     */
    private fun tryDrawWithOriginalEmbeddedFonts(
        page: PDPage,
        stream: PDPageContentStream,
        edit: ReplaceTextEdit,
        bounds: PdfRect,
        safeFontSize: Float,
        safeScale: Float,
        safeSpacing: Float,
    ): Boolean {
        val originalName = edit.originalFontName ?: return false
        val baseFont = PdfEmbeddedFontSupport.findEmbeddedFontByBaseName(page, originalName)
        val resolvedTextFont: PDFont? = when {
            baseFont == null -> null
            PdfEmbeddedFontSupport.isLegacyRupeeFont(baseFont) -> null
            !PdfEmbeddedFontSupport.hasEmbeddedFontStream(baseFont) -> null
            PdfEmbeddedFontSupport.isFontBold(baseFont) == edit.isBold &&
                PdfEmbeddedFontSupport.isFontItalic(baseFont) == edit.isItalic -> baseFont
            else -> PdfEmbeddedFontSupport.findSiblingEmbeddedFont(
                page = page,
                baseName = originalName,
                wantBold = edit.isBold,
                wantItalic = edit.isItalic,
            )
        }
        val rupeeFont = PdfEmbeddedFontSupport.findEmbeddedRupeeFont(
            page = page,
            preferBold = edit.isBold,
        )

        val chunks = splitRupeeChunks(edit.newText)
        val planned = ArrayList<EmbeddedTextSegment>(chunks.size)
        for (chunk in chunks) {
            if (chunk.isRupee) {
                val chosenFont = when {
                    resolvedTextFont != null && PdfEmbeddedFontSupport.canEncodeExact(resolvedTextFont, chunk.text) ->
                        resolvedTextFont
                    rupeeFont != null && PdfEmbeddedFontSupport.canEncodeExact(rupeeFont, chunk.text) ->
                        rupeeFont
                    else -> return false
                }
                val drawText = if (PdfEmbeddedFontSupport.isLegacyRupeeFont(chosenFont)) {
                    chunk.text.replace(PdfEmbeddedFontSupport.RUPEE_CHAR, PdfEmbeddedFontSupport.LEGACY_RUPEE_CHAR)
                } else {
                    chunk.text
                }
                planned.add(EmbeddedTextSegment(font = chosenFont, encodedText = drawText))
            } else {
                val textFont = resolvedTextFont ?: return false
                if (!PdfEmbeddedFontSupport.canEncodeExact(textFont, chunk.text)) return false
                planned.add(EmbeddedTextSegment(font = textFont, encodedText = chunk.text))
            }
        }
        if (planned.isEmpty()) return false

        // Measure total advance width across all segments (including inter-segment character spacing).
        var totalWidthPt = 0f
        planned.forEachIndexed { idx, seg ->
            totalWidthPt += measureTextWidthPt(seg.font, seg.encodedText, safeFontSize, safeScale, safeSpacing)
            if (idx > 0 && safeSpacing != 0f) {
                totalWidthPt += safeSpacing * safeScale
            }
        }
        totalWidthPt = totalWidthPt.coerceAtLeast(0f)

        val alignedX = computeAlignedX(
            baseX = bounds.left,
            boxWidth = bounds.width,
            textWidthPt = totalWidthPt,
            alignment = edit.alignment,
        )
        val baselineY = bounds.bottom + bounds.height * 0.22f

        return try {
            stream.saveGraphicsState()
            stream.beginText()
            setNonStrokingColorArgb(stream, edit.textColorArgb)
            stream.setHorizontalScaling(safeScale * 100f)
            if (safeSpacing != 0f) {
                stream.setCharacterSpacing(safeSpacing)
            }
            if (edit.rotationDegrees != 0f) {
                val rad = Math.toRadians(edit.rotationDegrees.toDouble())
                stream.setTextMatrix(Matrix.getRotateInstance(rad, alignedX, baselineY))
            } else {
                stream.setTextMatrix(Matrix.getTranslateInstance(alignedX, baselineY))
            }
            var currentFont: PDFont? = null
            for (seg in planned) {
                if (seg.font !== currentFont) {
                    stream.setFont(seg.font, safeFontSize)
                    currentFont = seg.font
                }
                stream.showText(seg.encodedText)
            }
            stream.endText()
            stream.restoreGraphicsState()
            true
        } catch (_: Throwable) {
            runCatching { stream.endText() }
            runCatching { stream.restoreGraphicsState() }
            false
        }
    }

    private fun splitRupeeChunks(text: String): List<TextRunChunk> {
        if (text.isEmpty()) return emptyList()
        val result = mutableListOf<TextRunChunk>()
        var start = 0
        var inRupee = text[0] == PdfEmbeddedFontSupport.RUPEE_CHAR
        for (i in 1 until text.length) {
            val chIsRupee = text[i] == PdfEmbeddedFontSupport.RUPEE_CHAR
            if (chIsRupee != inRupee) {
                result.add(TextRunChunk(text.substring(start, i), inRupee))
                start = i
                inRupee = chIsRupee
            }
        }
        result.add(TextRunChunk(text.substring(start), inRupee))
        return result
    }

    private fun applyAddText(
        doc: PDDocument,
        stream: PDPageContentStream,
        edit: AddTextEdit,
        indicPatchDpi: Int,
        fontCache: MutableMap<String, PDFont>,
    ) {
        if (edit.text.isBlank()) return
        val descriptor = fontRegistry.resolveDescriptor(edit.fontMatchId, edit.isBold, edit.isItalic)
        val safeFontSize = edit.fontSizePt.takeIf { it.isFinite() }?.coerceIn(4f, 144f) ?: 12f
        val safeScale = edit.widthScale.takeIf { it.isFinite() }?.coerceIn(0.60f, 1.50f) ?: 1f
        val safeSpacing = edit.letterSpacingPt.takeIf { it.isFinite() }?.coerceIn(-2f, 12f) ?: 0f

        val script = FontMatcherEngine.detectScript(edit.text)
        if (script.requiresComplexShaping) {
            drawShapedIndicText(
                doc = doc,
                stream = stream,
                text = edit.text,
                descriptor = descriptor,
                fontSizePt = safeFontSize,
                textColorArgb = edit.textColorArgb,
                backgroundColorArgb = Color.TRANSPARENT,
                x = edit.position.x,
                topY = edit.position.y + safeFontSize,
                maxWidthPt = edit.maxWidthPt,
                alignment = edit.alignment,
                horizontalScale = safeScale,
                rotationDegrees = edit.rotationDegrees,
                dpi = indicPatchDpi,
                fontCache = fontCache,
            )
            return
        }

        val pdfFont = loadCachedFont(doc, descriptor, fontCache)
        if (!canEncodeWithFont(pdfFont, edit.text)) {
            val drewShaped = try {
                drawShapedIndicText(
                    doc = doc,
                    stream = stream,
                    text = edit.text,
                    descriptor = descriptor,
                    fontSizePt = safeFontSize,
                    textColorArgb = edit.textColorArgb,
                    backgroundColorArgb = Color.TRANSPARENT,
                    x = edit.position.x,
                    topY = edit.position.y + safeFontSize,
                    maxWidthPt = edit.maxWidthPt,
                    alignment = edit.alignment,
                    horizontalScale = safeScale,
                    rotationDegrees = edit.rotationDegrees,
                    dpi = indicPatchDpi,
                    fontCache = fontCache,
                )
                true
            } catch (_: Throwable) {
                false
            }
            if (drewShaped) return
        }
        val lines = edit.text.split('\n')
        val lineHeight = safeFontSize * 1.25f

        stream.saveGraphicsState()
        stream.beginText()
        setNonStrokingColorArgb(stream, edit.textColorArgb)
        stream.setFont(pdfFont, safeFontSize)
        stream.setHorizontalScaling(safeScale * 100f)
        if (safeSpacing != 0f) {
            stream.setCharacterSpacing(safeSpacing)
        }
        stream.setLeading(lineHeight)

        val boxW = edit.maxWidthPt?.takeIf { it > 0f }
        lines.forEachIndexed { idx, line ->
            val lineX = if (boxW != null) {
                computeAlignedX(
                    baseX = edit.position.x,
                    boxWidth = boxW,
                    textWidthPt = measureTextWidthPt(pdfFont, line, safeFontSize, safeScale, safeSpacing),
                    alignment = edit.alignment,
                )
            } else {
                edit.position.x
            }
            val lineY = edit.position.y - idx * lineHeight
            if (edit.rotationDegrees != 0f) {
                val rad = Math.toRadians(edit.rotationDegrees.toDouble())
                stream.setTextMatrix(Matrix.getRotateInstance(rad, lineX, lineY))
            } else {
                stream.setTextMatrix(Matrix.getTranslateInstance(lineX, lineY))
            }
            drawTextSafely(stream, pdfFont, line)
        }
        stream.endText()
        stream.restoreGraphicsState()
    }

    /**
     * Draws HarfBuzz-shaped Indic text patch paired with an invisible searchable
     * Unicode text layer (`RenderingMode.NEITHER`) aligned to the exact baseline,
     * horizontal scale, and rotation of the rendered patch.
     */
    private fun drawShapedIndicText(
        doc: PDDocument,
        stream: PDPageContentStream,
        text: String,
        descriptor: NotoFontDescriptor,
        fontSizePt: Float,
        textColorArgb: Int,
        backgroundColorArgb: Int,
        x: Float,
        topY: Float,
        maxWidthPt: Float?,
        alignment: TextEditAlignment,
        horizontalScale: Float,
        rotationDegrees: Float,
        dpi: Int,
        fontCache: MutableMap<String, PDFont>,
    ) {
        val typeface = fontRegistry.resolveTypeface(descriptor)
        val patch = IndicTextShaper.shapeToBitmap(
            text = text,
            typeface = typeface,
            fontSizePt = fontSizePt,
            textColorArgb = textColorArgb,
            backgroundColorArgb = backgroundColorArgb,
            maxWidthPt = maxWidthPt,
            horizontalScale = horizontalScale,
            dpi = dpi,
        )
        try {
            val pdImage = LosslessFactory.createFromImage(doc, patch.bitmap)
            val drawX = if (maxWidthPt != null && maxWidthPt > 0f) {
                computeAlignedX(x, maxWidthPt, patch.widthPt, alignment)
            } else {
                x
            }
            val drawY = topY - patch.heightPt
            val baselineOffset = patch.baselineOffsetPt.takeIf { it > 0f } ?: (patch.heightPt * 0.8f)
            val baselineY = topY - baselineOffset

            stream.saveGraphicsState()
            if (rotationDegrees != 0f) {
                stream.transform(Matrix.getRotateInstance(Math.toRadians(rotationDegrees.toDouble()), drawX, drawY))
                stream.drawImage(pdImage, 0f, 0f, patch.widthPt, patch.heightPt)
            } else {
                stream.drawImage(pdImage, drawX, drawY, patch.widthPt, patch.heightPt)
            }
            stream.restoreGraphicsState()

            // Pair with invisible searchable Unicode text layer matching rotation, scale, and baseline.
            try {
                val pdfFont = loadCachedFont(doc, descriptor, fontCache)
                val safeFontSize = fontSizePt.takeIf { it.isFinite() }?.coerceIn(4f, 144f) ?: 12f
                stream.saveGraphicsState()
                stream.beginText()
                stream.setRenderingMode(RenderingMode.NEITHER)
                stream.setFont(pdfFont, safeFontSize)
                stream.setHorizontalScaling(horizontalScale.coerceIn(0.60f, 1.50f) * 100f)
                if (rotationDegrees != 0f) {
                    val rad = Math.toRadians(rotationDegrees.toDouble())
                    stream.setTextMatrix(Matrix.getRotateInstance(rad, drawX, baselineY))
                } else {
                    stream.setTextMatrix(Matrix.getTranslateInstance(drawX, baselineY))
                }
                drawTextSafely(stream, pdfFont, text.replace('\n', ' '))
                stream.endText()
                stream.restoreGraphicsState()
            } catch (_: Throwable) {
                // Skip invisible Unicode layer only if fallback font cannot encode script glyphs
            }
        } finally {
            patch.bitmap.recycle()
        }
    }

    private fun applyAddImage(
        doc: PDDocument,
        stream: PDPageContentStream,
        edit: AddImageEdit,
    ) {
        val file = File(edit.imagePath)
        if (!file.exists() || file.length() <= 0L) return
        val bitmap = PdfIoUtils.decodeBitmapBounded(
            file = file,
            maxDimensionPx = MAX_IMAGE_DECODE_DIM_PX,
            applyExifOrientation = true,
        ) ?: return
        val bounds = edit.bounds.normalized()
        try {
            val pdImage = if (bitmap.hasAlpha()) {
                LosslessFactory.createFromImage(doc, bitmap)
            } else {
                JPEGFactory.createFromImage(doc, bitmap, 0.90f)
            }
            stream.saveGraphicsState()
            if (edit.opacity < 0.99f) {
                val gs = PDExtendedGraphicsState().apply {
                    nonStrokingAlphaConstant = edit.opacity.coerceIn(0f, 1f)
                }
                stream.setGraphicsStateParameters(gs)
            }
            if (edit.rotationDegrees != 0f) {
                val cx = bounds.centerX
                val cy = bounds.centerY
                stream.transform(Matrix.getTranslateInstance(cx, cy))
                stream.transform(Matrix.getRotateInstance(Math.toRadians(edit.rotationDegrees.toDouble()), 0f, 0f))
                stream.drawImage(
                    pdImage,
                    -bounds.width * 0.5f,
                    -bounds.height * 0.5f,
                    bounds.width,
                    bounds.height,
                )
            } else {
                stream.drawImage(
                    pdImage,
                    bounds.left,
                    bounds.bottom,
                    bounds.width,
                    bounds.height,
                )
            }
            stream.restoreGraphicsState()
        } finally {
            bitmap.recycle()
        }
    }

    private fun applyInk(
        stream: PDPageContentStream,
        edit: InkAnnotationEdit,
    ) {
        if (edit.points.size < 2) return
        stream.saveGraphicsState()
        if (edit.opacity < 0.99f) {
            val gs = PDExtendedGraphicsState().apply {
                strokingAlphaConstant = edit.opacity.coerceIn(0f, 1f)
            }
            stream.setGraphicsStateParameters(gs)
        }
        setStrokingColorArgb(stream, edit.strokeColorArgb)
        stream.setLineWidth(edit.strokeWidthPt.coerceIn(0.5f, 24f))
        stream.setLineCapStyle(1) // round cap
        stream.setLineJoinStyle(1) // round join
        stream.moveTo(edit.points[0].x, edit.points[0].y)
        for (i in 1 until edit.points.size) {
            stream.lineTo(edit.points[i].x, edit.points[i].y)
        }
        stream.stroke()
        stream.restoreGraphicsState()
    }

    private fun applyHighlight(
        stream: PDPageContentStream,
        edit: HighlightEdit,
    ) {
        val bounds = edit.bounds.normalized()
        val alpha = (Color.alpha(edit.colorArgb) / 255f).coerceIn(0.05f, 0.85f)
        stream.saveGraphicsState()
        val gs = PDExtendedGraphicsState().apply {
            nonStrokingAlphaConstant = alpha
        }
        stream.setGraphicsStateParameters(gs)
        setNonStrokingColorArgb(stream, edit.colorArgb)
        stream.addRect(bounds.left, bounds.bottom, bounds.width, bounds.height)
        stream.fill()
        stream.restoreGraphicsState()
    }

    /**
     * Draws a **visual-only** opaque blackout rectangle (plus optional label) in
     * `AppendMode.APPEND`. Does NOT remove underlying content-stream text, images,
     * annotations, or metadata — not suitable for irreversible/security redaction.
     */
    private fun applyRedact(
        doc: PDDocument,
        stream: PDPageContentStream,
        edit: RedactEdit,
        fontCache: MutableMap<String, PDFont>,
    ) {
        val bounds = edit.bounds.normalized()
        stream.saveGraphicsState()
        setNonStrokingColorArgb(stream, edit.fillColorArgb)
        stream.addRect(bounds.left, bounds.bottom, bounds.width, bounds.height)
        stream.fill()

        val label = edit.label?.takeIf { it.isNotBlank() }
        if (label != null) {
            val descriptor = fontRegistry.descriptorById("NotoSans-Bold")
            val font = loadCachedFont(doc, descriptor, fontCache)
            val fontSize = (bounds.height * 0.55f).coerceIn(6f, 18f)
            stream.beginText()
            setNonStrokingColorArgb(stream, Color.WHITE)
            stream.setFont(font, fontSize)
            stream.setTextMatrix(
                Matrix.getTranslateInstance(
                    bounds.left + 4f,
                    bounds.bottom + (bounds.height - fontSize) * 0.5f + 1f,
                ),
            )
            drawTextSafely(stream, font, label)
            stream.endText()
        }
        stream.restoreGraphicsState()
    }

    private fun computeAlignedX(
        baseX: Float,
        boxWidth: Float,
        textWidthPt: Float,
        alignment: TextEditAlignment,
    ): Float = when (alignment) {
        TextEditAlignment.LEFT -> baseX
        TextEditAlignment.CENTER -> baseX + ((boxWidth - textWidthPt) * 0.5f).coerceAtLeast(0f)
        TextEditAlignment.RIGHT -> baseX + (boxWidth - textWidthPt).coerceAtLeast(0f)
    }

    private fun measureTextWidthPt(
        font: PDFont,
        text: String,
        fontSizePt: Float,
        horizontalScale: Float,
        letterSpacingPt: Float,
    ): Float {
        if (text.isEmpty()) return 0f
        val baseWidth = try {
            (font.getStringWidth(text) / 1000f) * fontSizePt
        } catch (_: Throwable) {
            0f
        }
        val extraSpacing = (text.length - 1).coerceAtLeast(0) * letterSpacingPt
        return ((baseWidth + extraSpacing) * horizontalScale).coerceAtLeast(0f)
    }

    private fun canEncodeWithFont(font: PDFont, text: String): Boolean = try {
        font.encode(text)
        true
    } catch (_: Throwable) {
        false
    }

    private fun drawTextSafely(
        stream: PDPageContentStream,
        font: PDFont,
        text: String,
    ) {
        try {
            stream.showText(text)
        } catch (_: Throwable) {
            val encodable = buildString(text.length) {
                var i = 0
                while (i < text.length) {
                    val cp = text.codePointAt(i)
                    val s = String(Character.toChars(cp))
                    if (canEncodeWithFont(font, s)) {
                        append(s)
                    }
                    i += Character.charCount(cp)
                }
            }
            if (encodable.isNotEmpty()) {
                stream.showText(encodable)
            }
        }
    }

    private fun setNonStrokingColorArgb(stream: PDPageContentStream, argb: Int) {
        stream.setNonStrokingColor(
            Color.red(argb) / 255f,
            Color.green(argb) / 255f,
            Color.blue(argb) / 255f,
        )
    }

    private fun setStrokingColorArgb(stream: PDPageContentStream, argb: Int) {
        stream.setStrokingColor(
            Color.red(argb) / 255f,
            Color.green(argb) / 255f,
            Color.blue(argb) / 255f,
        )
    }

    private companion object {
        const val MAX_IMAGE_DECODE_DIM_PX = 2400
        const val MAX_INPAINT_DECODE_DIM_PX = 2048
    }
}
