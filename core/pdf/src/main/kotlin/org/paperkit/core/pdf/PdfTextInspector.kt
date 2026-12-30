package org.paperkit.core.pdf

import android.graphics.Color
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceGray
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.Writer
import java.util.Locale
import kotlin.math.abs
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
 * Inspects a PDF page via PDFBox [PDFTextStripper] (used solely as a geometry-normalizing
 * `PDFStreamEngine` via [processTextPosition]) and clusters glyphs into clean, cell-level
 * text runs without letting `PDFTextStripper.writeString` interleave overlapping columns.
 */
object PdfTextInspector {

    private val nullWriter = object : Writer() {
        override fun write(cbuf: CharArray, off: Int, len: Int) = Unit
        override fun flush() = Unit
        override fun close() = Unit
    }

    private const val NARROW_SAMPLE_CHARS = "ilI.,:;!|jtrf1"
    private const val WIDE_SAMPLE_CHARS = "mwMWOQGD08NHA"
    private const val PROBE_SAMPLE_CHARS = "ilI.,:;!|1treaon08MWm"
    private const val MAX_OPEN_SEGMENTS_SCAN = 64

    private data class CapturedGlyph(
        val unicode: String,
        val x: Float,
        val endX: Float,
        val baselineY: Float,
        val height: Float,
        val widthOfSpace: Float,
        val fontSizePt: Float,
        val rotationDeg: Float,
        val rotationBucket: Int,
        val font: PDFont?,
        val rawFontName: String,
        val strippedFontKey: String,
        val colorArgb: Int,
        val drawOrder: Int,
        val isLegacyRupee: Boolean = false,
        var hasTrailingSpace: Boolean = false,
    ) {
        val width: Float get() = (endX - x).coerceAtLeast(0f)
    }

    private data class GlyphSegment(
        val glyphs: MutableList<CapturedGlyph>,
        var minX: Float,
        var maxX: Float,
        var baselineSum: Float,
        var fontSizeSum: Float,
    ) {
        val avgBaselineY: Float get() = baselineSum / glyphs.size
        val avgFontSizePt: Float get() = fontSizeSum / glyphs.size
        val rotationBucket: Int get() = glyphs.first().rotationBucket
        val strippedFontKey: String get() = glyphs.first().strippedFontKey
        val colorArgb: Int get() = glyphs.first().colorArgb

        fun add(g: CapturedGlyph) {
            glyphs.add(g)
            minX = min(minX, g.x)
            maxX = max(maxX, g.endX)
            baselineSum += g.baselineY
            fontSizeSum += g.fontSizePt
        }

        fun merge(other: GlyphSegment) {
            glyphs.addAll(other.glyphs)
            minX = min(minX, other.minX)
            maxX = max(maxX, other.maxX)
            baselineSum += other.baselineSum
            fontSizeSum += other.fontSizeSum
        }
    }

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

        val captured = mutableListOf<CapturedGlyph>()
        val isLegacyRupeeByFont = HashMap<String, Boolean>()
        var drawCounter = 0

        val stripper = object : PDFTextStripper() {
            init {
                startPage = pageIndex + 1
                endPage = pageIndex + 1
                sortByPosition = false
            }

            override fun processTextPosition(text: TextPosition) {
                val gs = graphicsState
                // Skip invisible OCR/clip text layers (RenderingMode.NEITHER) and transparent fills
                val renderingMode = try {
                    gs?.textState?.renderingMode
                } catch (_: Throwable) {
                    null
                }
                if (renderingMode == RenderingMode.NEITHER) return

                val alpha = try {
                    gs?.nonStrokeAlphaConstant ?: 1.0
                } catch (_: Throwable) {
                    1.0
                }
                if (!alpha.isFinite() || alpha <= 0.05) return

                val rawUnicode = text.unicode ?: return
                if (rawUnicode.isEmpty()) return

                val x = safeFinite(text.xDirAdj, Float.NaN)
                val y = safeFinite(text.yDirAdj, Float.NaN)
                if (!x.isFinite() || !y.isFinite()) return

                val tm = text.textMatrix
                val fallbackPt = safeFinite(text.fontSizeInPt, 12f).takeIf { it > 0.5f } ?: 12f
                val effectiveSize = if (tm != null) {
                    // PDFBox row-vector matrix: Y basis is (shearX, scaleY), X basis is (scaleX, shearY)
                    val scaleY = safeFinite(hypot(tm.shearX.toDouble(), tm.scaleY.toDouble()).toFloat(), 0f)
                    val scaleX = safeFinite(hypot(tm.scaleX.toDouble(), tm.shearY.toDouble()).toFloat(), 0f)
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
                val rotBucket = (rotationDeg / 5f).roundToInt()

                // Track explicit whitespace positions only as space hints on the immediately preceding glyph
                if (rawUnicode.all { isSkippableWhitespace(it) }) {
                    val last = captured.lastOrNull()
                    if (last != null &&
                        last.rotationBucket == rotBucket &&
                        abs(y - last.baselineY) <= baselineTolerance(last.fontSizePt, effectiveSize) &&
                        x >= last.endX - effectiveSize * 0.25f &&
                        x - last.endX <= effectiveSize * 1.5f
                    ) {
                        last.hasTrailingSpace = true
                    }
                    return
                }

                val font = text.font
                val rawFontName = font?.name.orEmpty()
                val strippedFontKey = FontMatcherEngine.stripSubsetPrefix(rawFontName).lowercase(Locale.ROOT)
                val isLegacyRupee = font != null && isLegacyRupeeByFont.getOrPut(strippedFontKey) {
                    PdfEmbeddedFontSupport.isLegacyRupeeFont(font)
                }

                val cleanedRaw = stripControlChars(rawUnicode)
                if (cleanedRaw.isEmpty()) return
                val cleanedUnicode = if (isLegacyRupee) {
                    cleanedRaw.replace(PdfEmbeddedFontSupport.LEGACY_RUPEE_CHAR, PdfEmbeddedFontSupport.RUPEE_CHAR)
                } else {
                    cleanedRaw
                }

                val rawWidth = safeFinite(text.widthDirAdj, 0f).coerceAtLeast(0f)
                val endX = x + rawWidth
                if (!endX.isFinite()) return

                val hDir = safeFinite(text.heightDir, 0f)
                val height = max(hDir, effectiveSize * 0.72f)
                val widthOfSpace = safeFinite(text.widthOfSpace, effectiveSize * 0.28f)
                val colorArgb = try {
                    pdColorToArgb(gs?.nonStrokingColor)
                } catch (_: Throwable) {
                    Color.BLACK
                }

                captured.add(
                    CapturedGlyph(
                        unicode = cleanedUnicode,
                        x = x,
                        endX = endX,
                        baselineY = y,
                        height = height,
                        widthOfSpace = widthOfSpace,
                        fontSizePt = effectiveSize,
                        rotationDeg = rotationDeg,
                        rotationBucket = rotBucket,
                        font = font,
                        rawFontName = rawFontName,
                        strippedFontKey = strippedFontKey,
                        colorArgb = colorArgb,
                        drawOrder = drawCounter++,
                        isLegacyRupee = isLegacyRupee,
                    ),
                )
            }

            override fun writeString(text: String?, textPositions: MutableList<TextPosition>?) = Unit
        }

        // Drive PDFStreamEngine glyph coordinate extraction without invoking PDFTextStripper line merging
        stripper.writeText(document, nullWriter)

        if (captured.isEmpty()) return emptyList()

        val deduped = deduplicateGlyphs(captured)
        val measuredFixedPitchByFont = computeMeasuredFixedPitchByFont(deduped, isLegacyRupeeByFont)
        val segments = clusterIntoSegments(deduped)
        val mergedSegments = mergeLeadingRupeeSegments(mergeAdjacentCompatibleSegments(segments))

        val rawRuns = mergedSegments.mapNotNull { seg ->
            buildTextRun(
                segment = seg,
                pageIndex = pageIndex,
                pageHeight = pageHeight,
                measuredFixedPitchByFont = measuredFixedPitchByFont,
            )
        }

        val uniqueRuns = suppressDuplicateRuns(rawRuns)
        return uniqueRuns.sortedWith(
            compareByDescending<PdfTextRun> { (it.baselineY / 3f).roundToInt() }
                .thenBy { it.bounds.left },
        )
    }

    /**
     * Removes exact shadow/fake-bold duplicate glyphs drawn within sub-point offsets of each other.
     */
    private fun deduplicateGlyphs(glyphs: List<CapturedGlyph>): List<CapturedGlyph> {
        val buckets = HashMap<Long, MutableList<CapturedGlyph>>()
        val result = ArrayList<CapturedGlyph>(glyphs.size)

        for (g in glyphs) {
            val yBin = g.baselineY.roundToInt()
            val xBin = g.x.roundToInt()
            var isDup = false
            val tol = min(0.8f, g.fontSizePt * 0.08f)

            outer@ for (dy in -1..1) {
                for (dx in -1..1) {
                    val key = ((yBin + dy).toLong() shl 32) or ((xBin + dx).toLong() and 0xFFFFFFFFL)
                    val list = buckets[key] ?: continue
                    for (existing in list) {
                        if (existing.rotationBucket == g.rotationBucket &&
                            existing.unicode == g.unicode &&
                            abs(existing.x - g.x) <= tol &&
                            abs(existing.baselineY - g.baselineY) <= tol &&
                            sizeRatio(existing.fontSizePt, g.fontSizePt) <= 1.15f
                        ) {
                            if (g.hasTrailingSpace) existing.hasTrailingSpace = true
                            isDup = true
                            break@outer
                        }
                    }
                }
            }
            if (!isDup) {
                result.add(g)
                val key = (yBin.toLong() shl 32) or (xBin.toLong() and 0xFFFFFFFFL)
                buckets.getOrPut(key) { mutableListOf() }.add(g)
            }
        }
        return result
    }

    /**
     * Measures actual glyph advance-width uniformity per font across the page (plus direct
     * `PDFont` width probing) so proportional subset fonts with bogus `fixedPitch` descriptor
     * flags are not misclassified as monospace.
     */
    private fun computeMeasuredFixedPitchByFont(
        glyphs: List<CapturedGlyph>,
        isLegacyRupeeByFont: Map<String, Boolean>,
    ): Map<String, Boolean> {
        val result = mutableMapOf<String, Boolean>()
        val byFont = glyphs.groupBy { it.strippedFontKey }
        for ((fontKey, fontGlyphs) in byFont) {
            if (isLegacyRupeeByFont[fontKey] == true) {
                result[fontKey] = false
                continue
            }
            val representativeFont = fontGlyphs.firstOrNull { it.font != null }?.font
            val ttfFixedPitch = representativeFont?.let { PdfEmbeddedFontSupport.readTtfIsFixedPitch(it) }
            if (ttfFixedPitch != null) {
                result[fontKey] = ttfFixedPitch
                continue
            }
            val measured = measureIsFixedPitch(representativeFont, fontGlyphs)
            if (measured != null) {
                result[fontKey] = measured
            }
        }
        return result
    }

    private fun measureIsFixedPitch(font: PDFont?, pageGlyphs: List<CapturedGlyph>): Boolean? {
        // 1. Empirical normalized advance widths from actual visible glyphs on this page
        val perCharWidths = mutableMapOf<Char, MutableList<Float>>()
        for (g in pageGlyphs) {
            if (g.unicode.length != 1) continue
            val ch = g.unicode[0]
            if (ch !in '!'..'~') continue
            if (g.fontSizePt <= 0.5f || g.width <= 0.01f) continue
            val normW = g.width / g.fontSizePt
            if (normW.isFinite() && normW > 0.05f && normW < 2.5f) {
                perCharWidths.getOrPut(ch) { mutableListOf() }.add(normW)
            }
        }
        val medianByChar = perCharWidths.mapValues { (_, ws) -> median(ws) }
        classifyWidthDistribution(medianByChar)?.let { return it }

        // 2. Supplement by probing PDFont glyph widths directly when page sample is sparse
        if (font != null) {
            val probed = mutableMapOf<Char, Float>()
            for (ch in PROBE_SAMPLE_CHARS) {
                val w = try {
                    val bytes = font.encode(ch.toString())
                    if (bytes.isNotEmpty()) {
                        var total = 0f
                        for (b in bytes) {
                            total += font.getWidth(b.toInt() and 0xFF)
                        }
                        if (bytes.size == 2) {
                            val cid = ((bytes[0].toInt() and 0xFF) shl 8) or (bytes[1].toInt() and 0xFF)
                            val cidW = runCatching { font.getWidth(cid) }.getOrDefault(0f)
                            if (cidW > 0f) cidW else total
                        } else {
                            total
                        }
                    } else {
                        0f
                    }
                } catch (_: Throwable) {
                    0f
                }
                if (w.isFinite() && w > 50f && w < 2500f) {
                    probed[ch] = w
                }
            }
            classifyWidthDistribution(probed)?.let { return it }
        }

        return null
    }

    /**
     * Returns `false` if measured character advance widths clearly vary (proportional),
     * `true` if narrow and wide sample glyphs match within 6% (true monospace), or `null`
     * if there are not enough distinct characters to decide confidently.
     */
    internal fun classifyWidthDistribution(widthsByChar: Map<Char, Float>): Boolean? {
        if (widthsByChar.size < 2) return null
        val values = widthsByChar.values.filter { it.isFinite() && it > 0f }
        if (values.size < 2) return null
        val minW = values.minOrNull() ?: return null
        val maxW = values.maxOrNull() ?: return null
        val ratio = maxW / minW
        if (ratio > 1.12f) return false

        val hasNarrow = widthsByChar.keys.any { it in NARROW_SAMPLE_CHARS }
        val hasWide = widthsByChar.keys.any { it in WIDE_SAMPLE_CHARS }
        if (widthsByChar.size >= 5 && hasNarrow && hasWide && ratio <= 1.06f) {
            return true
        }
        return null
    }

    /**
     * Groups glyphs in PDF content-stream order into monotonic, style-uniform segments.
     * Prevents overlapping/interleaved multi-column runs from merging into scrambled strings
     * even when two runs share the same vertical band, font, size, and color.
     */
    private fun clusterIntoSegments(glyphs: List<CapturedGlyph>): List<GlyphSegment> {
        val open = mutableListOf<GlyphSegment>()

        for (g in glyphs) {
            var bestIdx = -1
            var bestGap = Float.MAX_VALUE
            var bestBaselineDiff = Float.MAX_VALUE
            val scanStart = (open.size - MAX_OPEN_SEGMENTS_SCAN).coerceAtLeast(0)

            for (i in open.lastIndex downTo scanStart) {
                val seg = open[i]
                val last = seg.glyphs.last()
                if (!isStyleCompatible(last, g)) continue
                val baselineDiff = abs(g.baselineY - seg.avgBaselineY)
                if (baselineDiff > baselineTolerance(seg.avgFontSizePt, g.fontSizePt)) continue

                val gap = g.x - last.endX
                val minSize = min(last.fontSizePt, g.fontSizePt)
                val minGlyphW = min(last.width, g.width).coerceAtLeast(0f)
                val maxKerningOverlap = max(minGlyphW * 0.45f, 0.5f)
                val colGap = columnGapThreshold(last, g)

                if (g.x < last.x - minSize * 0.12f) continue
                if (gap < -maxKerningOverlap || gap > colGap) continue

                val absGap = abs(gap)
                if (absGap < bestGap - 0.1f ||
                    (abs(absGap - bestGap) <= 0.1f && baselineDiff < bestBaselineDiff)
                ) {
                    bestIdx = i
                    bestGap = absGap
                    bestBaselineDiff = baselineDiff
                }
            }

            if (bestIdx >= 0) {
                open[bestIdx].add(g)
            } else {
                open.add(
                    GlyphSegment(
                        glyphs = mutableListOf(g),
                        minX = g.x,
                        maxX = g.endX,
                        baselineSum = g.baselineY,
                        fontSizeSum = g.fontSizePt,
                    ),
                )
            }
        }
        return open
    }

    /**
     * Merges segments that were emitted out of horizontal order in the content stream ONLY
     * when they are style/baseline-compatible, do NOT horizontally overlap, and sit within
     * normal word spacing (never across table column gaps or overlapping rows).
     */
    private fun mergeAdjacentCompatibleSegments(segments: List<GlyphSegment>): List<GlyphSegment> {
        if (segments.size <= 1) return segments
        val sorted = segments.sortedWith(
            compareBy<GlyphSegment> { it.rotationBucket }
                .thenBy { (it.avgBaselineY / 1.5f).roundToInt() }
                .thenBy { it.minX },
        )

        val merged = mutableListOf<GlyphSegment>()
        for (seg in sorted) {
            var target: GlyphSegment? = null
            for (i in merged.lastIndex downTo (merged.size - 16).coerceAtLeast(0)) {
                val prev = merged[i]
                if (!isStyleCompatible(prev.glyphs.last(), seg.glyphs.first())) continue
                if (abs(seg.avgBaselineY - prev.avgBaselineY) >
                    baselineTolerance(prev.avgFontSizePt, seg.avgFontSizePt)
                ) {
                    continue
                }
                val minSize = min(prev.avgFontSizePt, seg.avgFontSizePt)
                val gap = seg.minX - prev.maxX
                val colGap = columnGapThreshold(prev.glyphs.last(), seg.glyphs.first())
                // Strictly forbid merging horizontally overlapping segments!
                if (gap >= -minSize * 0.25f && gap <= colGap) {
                    target = prev
                    break
                }
            }
            if (target != null) {
                target.merge(seg)
            } else {
                merged.add(seg)
            }
        }
        return merged
    }

    /**
     * Merges a standalone leading Rupee symbol (`₹`) segment (often emitted in a separate
     * legacy Rupee-Foradian font like `RonBscRg`) with its immediately following amount/text
     * segment on the same baseline, matching size ratio (<= 1.25), matching color, and small
     * horizontal gap (< 1.0 * size). The amount font remains the primary font of the run.
     */
    private fun mergeLeadingRupeeSegments(segments: List<GlyphSegment>): List<GlyphSegment> {
        if (segments.size <= 1) return segments
        val sorted = segments.sortedWith(
            compareBy<GlyphSegment> { it.rotationBucket }
                .thenBy { (it.avgBaselineY / 1.5f).roundToInt() }
                .thenBy { it.minX },
        )

        val consumed = BooleanArray(sorted.size)
        for (i in sorted.indices) {
            if (consumed[i]) continue
            val rupeeSeg = sorted[i]
            val rupeeText = assembleText(rupeeSeg.glyphs).trim()
            if (rupeeText != PdfEmbeddedFontSupport.RUPEE_CHAR.toString()) continue

            var bestIdx = -1
            var bestGap = Float.MAX_VALUE
            for (j in sorted.indices) {
                if (i == j || consumed[j]) continue
                val target = sorted[j]
                if (target.rotationBucket != rupeeSeg.rotationBucket) continue
                val minSize = min(rupeeSeg.avgFontSizePt, target.avgFontSizePt)
                if (abs(target.avgBaselineY - rupeeSeg.avgBaselineY) > minSize * 0.25f) continue
                if (sizeRatio(rupeeSeg.avgFontSizePt, target.avgFontSizePt) > 1.25f) continue
                if (!colorsSimilar(rupeeSeg.colorArgb, target.colorArgb)) continue

                val gap = target.minX - rupeeSeg.maxX
                if (gap < -minSize * 0.25f || gap >= minSize * 1.0f) continue

                val targetText = assembleText(target.glyphs).trim()
                if (targetText.isEmpty() || targetText.startsWith(PdfEmbeddedFontSupport.RUPEE_CHAR)) continue

                if (gap < bestGap) {
                    bestGap = gap
                    bestIdx = j
                }
            }

            if (bestIdx >= 0) {
                val target = sorted[bestIdx]
                // Prepend the ₹ glyph(s) before the amount so reading order is "₹ 1418.36"
                target.glyphs.addAll(0, rupeeSeg.glyphs)
                target.minX = min(target.minX, rupeeSeg.minX)
                target.maxX = max(target.maxX, rupeeSeg.maxX)
                target.baselineSum += rupeeSeg.baselineSum
                target.fontSizeSum += rupeeSeg.fontSizeSum
                consumed[i] = true
            }
        }

        return sorted.filterIndexed { idx, _ -> !consumed[idx] }
    }

    private fun buildTextRun(
        segment: GlyphSegment,
        pageIndex: Int,
        pageHeight: Float,
        measuredFixedPitchByFont: Map<String, Boolean>,
    ): PdfTextRun? {
        val glyphs = segment.glyphs
        if (glyphs.isEmpty()) return null

        val content = assembleText(glyphs).trim()
        if (content.isEmpty()) return null
        if (isPurePrivateUse(content)) return null

        val minX = safeFinite(glyphs.minOf { it.x }, 0f)
        val maxX = safeFinite(glyphs.maxOf { it.endX }, minX)
        if (maxX - minX <= 0.1f) return null

        val maxTopDown = glyphs.maxOf { it.baselineY }
        val minTopDown = glyphs.minOf { it.baselineY - it.height }
        if (maxTopDown - minTopDown <= 0.5f) return null

        val pdfTop = safeFinite(pageHeight - minTopDown, pageHeight).coerceIn(0f, pageHeight)
        val pdfBottom = safeFinite(pageHeight - maxTopDown, 0f).coerceIn(0f, pageHeight)
        val nonRupeeGlyphs = glyphs.filter { !it.isLegacyRupee }
        val metricGlyphs = nonRupeeGlyphs.ifEmpty { glyphs }
        val avgMetricBaseline = metricGlyphs.sumOf { it.baselineY.toDouble() }.toFloat() / metricGlyphs.size
        val avgMetricSize = metricGlyphs.sumOf { it.fontSizePt.toDouble() }.toFloat() / metricGlyphs.size
        val baselineY = safeFinite(pageHeight - avgMetricBaseline, pdfBottom).coerceIn(0f, pageHeight)

        // Prefer the amount/content font (e.g. Tondo-Bold) over a prepended legacy Rupee font (e.g. RonBscRg)
        val primary = metricGlyphs.firstOrNull { it.font != null }
            ?: glyphs.firstOrNull { it.font != null }
            ?: glyphs.first()
        val font = primary.font
        val descriptor = font?.fontDescriptor
        val rawFontName = primary.rawFontName
        val effectiveSize = safeFinite(avgMetricSize, 12f).coerceIn(4f, 144f)
        val rotationDeg = primary.rotationDeg

        val isSerif = descriptor?.isSerif == true
        val descriptorFixedPitch = descriptor?.isFixedPitch
        val measuredFixedPitch = measuredFixedPitchByFont[primary.strippedFontKey]
        val effectiveFixedPitch = measuredFixedPitch ?: (descriptorFixedPitch == true)
        val isItalic = descriptor?.isItalic == true
        val isBold = descriptor?.isForceBold == true ||
            (descriptor?.fontWeight != null && descriptor.fontWeight.isFinite() && descriptor.fontWeight >= 600f)
        val weight = descriptor?.fontWeight?.takeIf { it.isFinite() && it > 0f }

        val colorArgb = metricGlyphs.groupingBy { it.colorArgb }.eachCount().maxByOrNull { it.value }?.key
            ?: Color.BLACK

        val script = FontMatcherEngine.detectScript(
            text = content,
            normalizedFontName = primary.strippedFontKey,
        )
        val match = FontMatcherEngine.match(
            FontMatchQuery(
                rawFontName = rawFontName,
                textSample = content,
                script = script,
                isSerifFlag = descriptor?.isSerif,
                isFixedPitchFlag = descriptorFixedPitch,
                isItalicFlag = descriptor?.isItalic,
                isBoldFlag = descriptor?.isForceBold,
                fontWeight = weight,
                observedWidthPt = safeFinite(maxX - minX, 0f).coerceAtLeast(0f),
                fontSizePt = effectiveSize,
                measuredIsFixedPitch = measuredFixedPitch,
            ),
        )

        return PdfTextRun(
            pageIndex = pageIndex,
            text = content,
            bounds = PdfRect(
                left = minX,
                bottom = min(pdfBottom, pdfTop),
                right = max(maxX, minX + 1f),
                top = max(pdfTop, pdfBottom),
            ),
            baselineY = baselineY,
            rotationDegrees = rotationDeg,
            rawFontName = rawFontName,
            isSerif = isSerif || match.category == FontCategory.SERIF,
            isFixedPitch = effectiveFixedPitch || match.category == FontCategory.MONOSPACE,
            isItalic = isItalic || match.isItalic,
            isBold = isBold || match.isBold,
            fontWeight = weight,
            effectiveFontSizePt = effectiveSize,
            colorArgb = colorArgb,
            script = script,
            fontMatch = match,
        )
    }

    private fun assembleText(glyphs: List<CapturedGlyph>): String {
        val sb = StringBuilder(glyphs.size + 4)
        for (i in glyphs.indices) {
            val g = glyphs[i]
            if (i > 0) {
                val prev = glyphs[i - 1]
                val minSize = min(prev.fontSizePt, g.fontSizePt)
                val safeSpaceW = safeSpaceWidth(prev, g)
                val wordGap = max(safeSpaceW * 0.55f, minSize * 0.16f)
                val gap = g.x - prev.endX
                val shouldInsertSpace = (prev.hasTrailingSpace && gap >= -0.2f) || gap >= wordGap
                if (shouldInsertSpace && sb.isNotEmpty() && sb[sb.length - 1] != ' ') {
                    sb.append(' ')
                }
            }
            sb.append(g.unicode)
        }
        return sb.toString()
    }

    private fun suppressDuplicateRuns(runs: List<PdfTextRun>): List<PdfTextRun> {
        val kept = mutableListOf<PdfTextRun>()
        for (run in runs) {
            val duplicate = kept.any { existing ->
                existing.text == run.text && overlapRatio(existing.bounds, run.bounds) > 0.75f
            }
            if (!duplicate) kept.add(run)
        }
        return kept
    }

    private fun overlapRatio(a: PdfRect, b: PdfRect): Float {
        val interL = max(a.left, b.left)
        val interB = max(a.bottom, b.bottom)
        val interR = min(a.right, b.right)
        val interT = min(a.top, b.top)
        if (interR <= interL || interT <= interB) return 0f
        val interArea = (interR - interL) * (interT - interB)
        val minArea = min(a.width * a.height, b.width * b.height)
        return if (minArea > 0f) interArea / minArea else 0f
    }

    private fun isStyleCompatible(a: CapturedGlyph, b: CapturedGlyph): Boolean {
        if (a.rotationBucket != b.rotationBucket) return false
        if (a.strippedFontKey != b.strippedFontKey) return false
        if (sizeRatio(a.fontSizePt, b.fontSizePt) > 1.20f) return false
        if (!colorsSimilar(a.colorArgb, b.colorArgb)) return false
        return true
    }

    private fun colorsSimilar(c1: Int, c2: Int): Boolean {
        if (c1 == c2) return true
        val dr = abs(Color.red(c1) - Color.red(c2))
        val dg = abs(Color.green(c1) - Color.green(c2))
        val db = abs(Color.blue(c1) - Color.blue(c2))
        return dr <= 12 && dg <= 12 && db <= 12 && (dr + dg + db) <= 24
    }

    private fun sizeRatio(a: Float, b: Float): Float {
        val lo = min(a, b)
        val hi = max(a, b)
        return if (lo > 0f) hi / lo else Float.MAX_VALUE
    }

    private fun baselineTolerance(sizeA: Float, sizeB: Float): Float {
        val minSize = min(sizeA, sizeB).coerceIn(4f, 24f)
        return (minSize * 0.22f).coerceIn(1.5f, 4.5f)
    }

    private fun safeSpaceWidth(a: CapturedGlyph, b: CapturedGlyph): Float {
        val minSize = min(a.fontSizePt, b.fontSizePt).coerceIn(4f, 144f)
        val raw = when {
            a.widthOfSpace.isFinite() && a.widthOfSpace > 0f && b.widthOfSpace.isFinite() && b.widthOfSpace > 0f ->
                min(a.widthOfSpace, b.widthOfSpace)
            a.widthOfSpace.isFinite() && a.widthOfSpace > 0f -> a.widthOfSpace
            b.widthOfSpace.isFinite() && b.widthOfSpace > 0f -> b.widthOfSpace
            else -> minSize * 0.28f
        }
        return raw.coerceIn(minSize * 0.18f, minSize * 0.45f)
    }

    private fun columnGapThreshold(a: CapturedGlyph, b: CapturedGlyph): Float {
        val minSize = min(a.fontSizePt, b.fontSizePt).coerceIn(4f, 144f)
        val spaceW = safeSpaceWidth(a, b)
        return max(spaceW * 2.6f, minSize * 1.15f)
    }

    private fun isSkippableWhitespace(ch: Char): Boolean =
        ch.isWhitespace() || ch == '\u00A0' || ch == '\u200B' || ch == '\uFEFF' || ch == '\u00AD'

    private fun stripControlChars(s: String): String {
        var needsClean = false
        for (ch in s) {
            if (isUnwantedControl(ch)) {
                needsClean = true
                break
            }
        }
        if (!needsClean) return s
        return buildString(s.length) {
            for (ch in s) {
                if (!isUnwantedControl(ch)) append(ch)
            }
        }
    }

    private fun isUnwantedControl(ch: Char): Boolean =
        (ch.code < 0x20 && !ch.isWhitespace()) ||
            ch.code == 0x7F ||
            ch == '\uFFFD' ||
            ch == '\u200B' ||
            ch == '\uFEFF' ||
            ch == '\u00AD'

    private fun isPurePrivateUse(text: String): Boolean =
        text.all { it.code in 0xE000..0xF8FF || it.isWhitespace() }

    private fun median(values: List<Float>): Float {
        if (values.isEmpty()) return 0f
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) * 0.5f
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
