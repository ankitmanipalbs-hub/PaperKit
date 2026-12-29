package org.paperkit.core.ocr

import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin reading order sorter for OCR lines.
 *
 * Supports:
 * - Slightly skewed single-column pages (groups lines sharing vertical overlap into rows).
 * - Multi-column pages (detects clean vertical whitespace gutters among non-spanning lines,
 *   separating full-width headers/footers from column blocks so column 1 reads completely
 *   top-to-bottom before column 2 begins).
 */
object ReadingOrderSorter {

    private const val ROW_OVERLAP_THRESHOLD = 0.42f
    private const val FULL_WIDTH_SPAN_RATIO = 0.62f
    private const val MIN_GUTTER_WIDTH_RATIO = 0.03f
    private const val MIN_LINES_PER_COLUMN = 2

    private fun safeFloat(value: Float, fallback: Float = 0f): Float =
        if (value.isFinite()) value else fallback

    private fun safeAvg(values: List<Float>): Double {
        val finite = values.filter { it.isFinite() }
        return if (finite.isEmpty()) 0.0 else finite.average()
    }

    fun sort(lines: List<OcrLine>, pageWidth: Int = 0): List<OcrLine> {
        if (lines.size <= 1) return lines

        val finiteRights = lines.map { it.boundingBox.right }.filter { it.isFinite() }
        val finiteLefts = lines.map { it.boundingBox.left }.filter { it.isFinite() }
        if (finiteLefts.isEmpty() || finiteRights.isEmpty()) {
            return sortRows(lines)
        }

        val minLeft = finiteLefts.min()
        val maxRight = finiteRights.max()
        val effectiveWidth = if (pageWidth > 0) {
            pageWidth.toFloat()
        } else {
            maxRight.coerceAtLeast(1f)
        }
        val contentSpan = (maxRight - minLeft).coerceAtLeast(1f)

        // Separate likely full-width banners (title headers / footers) from body lines
        val spanningLines = mutableListOf<OcrLine>()
        val bodyLines = mutableListOf<OcrLine>()
        for (line in lines) {
            val width = safeFloat(line.boundingBox.width)
            if (width >= max(effectiveWidth, contentSpan) * FULL_WIDTH_SPAN_RATIO) {
                spanningLines.add(line)
            } else {
                bodyLines.add(line)
            }
        }

        // Detect vertical whitespace gutters inside body lines
        val gutters = findColumnGutters(
            lines = bodyLines,
            minX = minLeft,
            maxX = maxRight,
            minGutterWidth = effectiveWidth * MIN_GUTTER_WIDTH_RATIO,
        )

        if (gutters.isEmpty()) {
            return sortRows(lines)
        }

        // Partition into columns using gutter midpoints
        val splits = gutters.map { (it.first + it.second) * 0.5f }
        val columnCount = splits.size + 1
        val columns = Array(columnCount) { mutableListOf<OcrLine>() }
        val nonColumnFallbacks = mutableListOf<OcrLine>()

        for (line in bodyLines) {
            val left = safeFloat(line.boundingBox.left)
            val right = safeFloat(line.boundingBox.right)
            val centerX = safeFloat(line.boundingBox.centerX)
            val spansGutter = splits.any { split -> left < split && right > split }
            if (spansGutter) {
                nonColumnFallbacks.add(line)
            } else {
                val colIdx = splits.indexOfFirst { centerX < it }
                    .let { if (it == -1) columnCount - 1 else it }
                columns[colIdx].add(line)
            }
        }

        // Require at least 2 populated columns with sufficient lines to treat as multi-column
        val populatedColumns = columns.count { it.size >= MIN_LINES_PER_COLUMN }
        if (populatedColumns < 2) {
            return sortRows(lines)
        }

        val allSpanning = spanningLines + nonColumnFallbacks
        val bodyTop = columns.filter { it.isNotEmpty() }.minOf { col -> col.minOf { safeFloat(it.boundingBox.top) } }
        val bodyBottom = columns.filter { it.isNotEmpty() }.maxOf { col -> col.maxOf { safeFloat(it.boundingBox.bottom) } }

        val headers = mutableListOf<OcrLine>()
        val midSpans = mutableListOf<OcrLine>()
        val footers = mutableListOf<OcrLine>()

        for (span in allSpanning) {
            val h = safeFloat(span.boundingBox.height)
            when {
                safeFloat(span.boundingBox.bottom) <= bodyTop + h * 0.5f -> headers.add(span)
                safeFloat(span.boundingBox.top) >= bodyBottom - h * 0.5f -> footers.add(span)
                else -> midSpans.add(span)
            }
        }

        // If there are mid-page spanning bands, sort bands independently top-to-bottom
        if (midSpans.isNotEmpty()) {
            return sortBandedWithSpans(headers, midSpans, footers, columns, splits)
        }

        val ordered = mutableListOf<OcrLine>()
        ordered.addAll(sortRows(headers))
        for (col in columns) {
            ordered.addAll(sortRows(col))
        }
        ordered.addAll(sortRows(footers))
        return ordered
    }

    /**
     * Groups lines into horizontal rows based on vertical overlap and sorts each row left-to-right.
     */
    fun sortRows(lines: List<OcrLine>): List<OcrLine> {
        if (lines.size <= 1) return lines

        val byTop = lines.sortedWith(
            compareBy<OcrLine> { safeFloat(it.boundingBox.centerY) }
                .thenBy { safeFloat(it.boundingBox.left) },
        )

        val rows = mutableListOf<MutableList<OcrLine>>()
        for (line in byTop) {
            val matchingRow = rows.firstOrNull { row ->
                row.any { existing -> sharesHorizontalRow(existing.boundingBox, line.boundingBox) }
            }
            if (matchingRow != null) {
                matchingRow.add(line)
            } else {
                rows.add(mutableListOf(line))
            }
        }

        rows.sortBy { row -> safeAvg(row.map { it.boundingBox.centerY }) }
        return rows.flatMap { row ->
            row.sortedBy { safeFloat(it.boundingBox.left) }
        }
    }

    private fun sortBandedWithSpans(
        headers: List<OcrLine>,
        midSpans: List<OcrLine>,
        footers: List<OcrLine>,
        columns: Array<MutableList<OcrLine>>,
        splits: List<Float>,
    ): List<OcrLine> {
        val sortedMidSpans = sortRows(midSpans)
        val allColLines = columns.flatMap { it }
        val result = mutableListOf<OcrLine>()
        result.addAll(sortRows(headers))

        // Partition strictly by each span's centerY so every column line with
        // span.top <= centerY < span.bottom is retained in exactly one band.
        var previousY = Float.NEGATIVE_INFINITY
        for (span in sortedMidSpans) {
            val splitY = safeFloat(span.boundingBox.centerY)
            val bandLines = allColLines.filter {
                val cy = safeFloat(it.boundingBox.centerY)
                cy >= previousY && cy < splitY
            }
            result.addAll(sortBandColumns(bandLines, splits))
            result.add(span)
            previousY = splitY
        }
        val tailLines = allColLines.filter { safeFloat(it.boundingBox.centerY) >= previousY }
        result.addAll(sortBandColumns(tailLines, splits))
        result.addAll(sortRows(footers))
        return result
    }

    private fun sortBandColumns(lines: List<OcrLine>, splits: List<Float>): List<OcrLine> {
        if (lines.isEmpty()) return emptyList()
        val columnCount = splits.size + 1
        val cols = Array(columnCount) { mutableListOf<OcrLine>() }
        for (line in lines) {
            val centerX = safeFloat(line.boundingBox.centerX)
            val colIdx = splits.indexOfFirst { centerX < it }
                .let { if (it == -1) columnCount - 1 else it }
            cols[colIdx].add(line)
        }
        return cols.flatMap { sortRows(it) }
    }

    private fun sharesHorizontalRow(a: OcrRect, b: OcrRect): Boolean {
        val aTop = safeFloat(a.top)
        val aBottom = safeFloat(a.bottom)
        val bTop = safeFloat(b.top)
        val bBottom = safeFloat(b.bottom)
        val overlap = min(aBottom, bBottom) - max(aTop, bTop)
        val minHeight = min(safeFloat(a.height), safeFloat(b.height)).coerceAtLeast(1f)
        val ratio = overlap / minHeight
        return ratio.isFinite() && ratio >= ROW_OVERLAP_THRESHOLD
    }

    private fun findColumnGutters(
        lines: List<OcrLine>,
        minX: Float,
        maxX: Float,
        minGutterWidth: Float,
    ): List<Pair<Float, Float>> {
        if (lines.size < MIN_LINES_PER_COLUMN * 2) return emptyList()

        val intervals = lines
            .filter { it.boundingBox.left.isFinite() && it.boundingBox.right.isFinite() }
            .map { it.boundingBox.left to it.boundingBox.right }
            .sortedBy { it.first }
        if (intervals.isEmpty()) return emptyList()

        // Merge overlapping horizontal intervals to expose empty vertical whitespace gaps
        val merged = mutableListOf<Pair<Float, Float>>()
        var curStart = intervals[0].first
        var curEnd = intervals[0].second
        for (i in 1 until intervals.size) {
            val (s, e) = intervals[i]
            if (s <= curEnd) {
                curEnd = max(curEnd, e)
            } else {
                merged.add(curStart to curEnd)
                curStart = s
                curEnd = e
            }
        }
        merged.add(curStart to curEnd)

        val gutters = mutableListOf<Pair<Float, Float>>()
        for (i in 0 until merged.size - 1) {
            val gapStart = merged[i].second
            val gapEnd = merged[i + 1].first
            if (gapEnd - gapStart >= minGutterWidth && gapStart > minX && gapEnd < maxX) {
                gutters.add(gapStart to gapEnd)
            }
        }
        return gutters
    }
}
