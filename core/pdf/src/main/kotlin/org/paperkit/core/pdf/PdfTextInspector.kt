package org.paperkit.core.pdf

import android.graphics.Color
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceGray
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.IdentityHashMap
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Extracted per-line PDF text run containing full typography, geometry, color,
 * and automatic [FontMatchResult] metadata for faithful in-place editing.
 */
data class PdfTextRun(
    val pageIndex: Int,
    val text: String,
    /** Bounding box in displayed rotated-`CropBox` PDF points (origin at displayed bottom-left). */
    val bounds: PdfRect,
    val baselineY: Float,
    val rotationDegrees: Float,
    val rawFontName: String,
    val isSerif: Boolean,
    val isFixedPitch: Boolean,
    val isItalic: Boolean,
    val isBold: Boolean,
    val fontWeight: Float?,
    val effectiveFontSizePt: Float,
    val colorArgb: Int,
    val script: PdfScript,
    val fontMatch: FontMatchResult,
)

/**
 * Inspects a PDF page via PDFBox [PDFTextStripper] (which extends `PDFStreamEngine`)
 * to extract editable line-level text runs with effective `Tm * CTM` font size,
 * font descriptor traits, non-stroking color (`RGB` / `Gray` / `CMYK` → ARGB),
 * baseline Y, rotation, and matched Noto font metadata.
 */
object PdfTextInspector {

    suspend fun inspectPage(
        pdfFile: File,
        pageIndex: Int,
    ): List<PdfTextRun> = withContext(Dispatchers.IO) {
        PDDocument.load(pdfFile).use { doc ->
            inspectPage(doc, pageIndex)
        }
    }

    fun inspectPage(
        document: PDDocument,
        pageIndex: Int,
    ): List<PdfTextRun> {
        if (pageIndex !in 0 until document.numberOfPages) return emptyList()
        val page = document.getPage(pageIndex)
        val cropBox = PdfPageGeometry.effectiveCropBox(page)
        val (_, pageHeight) = PdfPageGeometry.displaySize(cropBox, page.rotation)

        val runs = mutableListOf<PdfTextRun>()
        val positionColors = IdentityHashMap<TextPosition, Int>()

        val stripper = object : PDFTextStripper() {
            init {
                startPage = pageIndex + 1
                endPage = pageIndex + 1
                sortByPosition = true
            }

            override fun processTextPosition(text: TextPosition) {
                // Capture graphics-state non-stroking color at the exact time this glyph is drawn
                val color = try {
                    pdColorToArgb(graphicsState?.nonStrokingColor)
                } catch (_: Throwable) {
                    Color.BLACK
                }
                positionColors[text] = color
                super.processTextPosition(text)
            }

            override fun writeString(text: String?, textPositions: MutableList<TextPosition>?) {
                val content = text?.trim().orEmpty()
                val positions = textPositions?.filterNotNull().orEmpty()
                if (content.isEmpty() || positions.isEmpty()) return

                val first = positions.first()
                val font = first.font
                val descriptor = font?.fontDescriptor
                val rawFontName = font?.name.orEmpty()

                val minX = positions.minOf { it.xDirAdj }
                val maxX = positions.maxOf { it.xDirAdj + it.widthDirAdj }
                // TextPosition YDirAdj is top-down relative to rotated CropBox top; convert to display bottom-left Y
                val maxTopDown = positions.maxOf { it.yDirAdj }
                val minTopDown = positions.minOf {
                    val rawPt = safeFinite(it.fontSizeInPt, 12f)
                    val hDir = safeFinite(it.heightDir, 0f)
                    it.yDirAdj - max(hDir, rawPt * 0.72f)
                }

                val pdfTop = safeFinite(pageHeight - minTopDown, pageHeight).coerceIn(0f, pageHeight)
                val pdfBottom = safeFinite(pageHeight - maxTopDown, 0f).coerceIn(0f, pageHeight)
                val baselineY = safeFinite(pageHeight - first.yDirAdj, pdfBottom).coerceIn(0f, pageHeight)

                // Compute effective vertical pt size from text matrix (Tm * CTM) so horizontal scaling doesn't skew pt size
                val tm = first.textMatrix
                val fallbackPt = safeFinite(first.fontSizeInPt, 12f).takeIf { it > 0.5f } ?: 12f
                val effectiveSize = if (tm != null) {
                    val scaleY = safeFinite(hypot(tm.shearY.toDouble(), tm.scaleY.toDouble()).toFloat(), 0f)
                    val scaleX = safeFinite(hypot(tm.scaleX.toDouble(), tm.shearX.toDouble()).toFloat(), 0f)
                    when {
                        scaleY > 0.5f -> scaleY
                        scaleX > 0.5f -> scaleX
                        else -> fallbackPt
                    }
                } else {
                    fallbackPt
                }

                val rotationDeg = if (tm != null) {
                    safeFinite(Math.toDegrees(atan2(tm.shearY.toDouble(), tm.scaleX.toDouble())).toFloat(), 0f)
                } else {
                    0f
                }

                val isSerif = descriptor?.isSerif == true
                val isFixedPitch = descriptor?.isFixedPitch == true
                val isItalic = descriptor?.isItalic == true
                val isBold = descriptor?.isForceBold == true ||
                    (descriptor?.fontWeight != null && descriptor.fontWeight.isFinite() && descriptor.fontWeight >= 600f)
                val weight = descriptor?.fontWeight?.takeIf { it.isFinite() && it > 0f }

                val colorArgb = positionColors[first]
                    ?: pdColorToArgb(graphicsState?.nonStrokingColor)

                val script = FontMatcherEngine.detectScript(
                    text = content,
                    normalizedFontName = FontMatcherEngine.stripSubsetPrefix(rawFontName).lowercase(),
                )
                val match = FontMatcherEngine.match(
                    FontMatchQuery(
                        rawFontName = rawFontName,
                        textSample = content,
                        script = script,
                        isSerifFlag = descriptor?.isSerif,
                        isFixedPitchFlag = descriptor?.isFixedPitch,
                        isItalicFlag = descriptor?.isItalic,
                        isBoldFlag = descriptor?.isForceBold,
                        fontWeight = weight,
                        observedWidthPt = safeFinite(maxX - minX, 0f).coerceAtLeast(0f),
                        fontSizePt = effectiveSize,
                    ),
                )

                val safeMinX = safeFinite(minX, 0f)
                val safeMaxX = safeFinite(maxX, safeMinX + 1f)
                runs.add(
                    PdfTextRun(
                        pageIndex = pageIndex,
                        text = content,
                        bounds = PdfRect(
                            left = safeMinX,
                            bottom = min(pdfBottom, pdfTop),
                            right = max(safeMaxX, safeMinX + 1f),
                            top = max(pdfTop, pdfBottom),
                        ),
                        baselineY = baselineY,
                        rotationDegrees = rotationDeg,
                        rawFontName = rawFontName,
                        isSerif = isSerif || match.category == FontCategory.SERIF,
                        isFixedPitch = isFixedPitch || match.category == FontCategory.MONOSPACE,
                        isItalic = isItalic || match.isItalic,
                        isBold = isBold || match.isBold,
                        fontWeight = weight,
                        effectiveFontSizePt = safeFinite(effectiveSize, 12f).coerceIn(4f, 144f),
                        colorArgb = colorArgb,
                        script = script,
                        fontMatch = match,
                    ),
                )
            }
        }

        // Discard textual output buffer; we collect structured runs in writeString()
        stripper.getText(document)
        return runs
    }

    /**
     * Converts a PDFBox [PDColor] (`DeviceRGB`, `DeviceGray`, or `DeviceCMYK`)
     * into an opaque Android ARGB integer, safely guarding against `NaN`/`Infinite` components.
     */
    fun pdColorToArgb(color: PDColor?): Int {
        if (color == null) return Color.BLACK
        val components = color.components ?: return Color.BLACK
        val cs = color.colorSpace
        return when {
            cs is PDDeviceRGB -> {
                if (components.size >= 3) {
                    Color.rgb(
                        safeByte(components[0]),
                        safeByte(components[1]),
                        safeByte(components[2]),
                    )
                } else {
                    Color.BLACK
                }
            }
            cs is PDDeviceGray -> {
                val g = safeByte(components.getOrElse(0) { 0f })
                Color.rgb(g, g, g)
            }
            cs?.name == "DeviceCMYK" -> {
                if (components.size >= 4) {
                    val c = safeUnit(components[0])
                    val m = safeUnit(components[1])
                    val y = safeUnit(components[2])
                    val k = safeUnit(components[3])
                    val r = safeByte((1f - c) * (1f - k))
                    val g = safeByte((1f - m) * (1f - k))
                    val b = safeByte((1f - y) * (1f - k))
                    Color.rgb(r, g, b)
                } else {
                    Color.BLACK
                }
            }
            else -> {
                try {
                    val rgb = color.toRGB()
                    rgb or (0xFF shl 24)
                } catch (_: Throwable) {
                    Color.BLACK
                }
            }
        }
    }

    private fun safeFinite(value: Float, fallback: Float): Float =
        if (value.isFinite()) value else fallback

    private fun safeUnit(value: Float): Float =
        if (value.isFinite()) value.coerceIn(0f, 1f) else 0f

    private fun safeByte(value: Float): Int =
        (safeUnit(value) * 255f).roundToInt().coerceIn(0, 255)
}
