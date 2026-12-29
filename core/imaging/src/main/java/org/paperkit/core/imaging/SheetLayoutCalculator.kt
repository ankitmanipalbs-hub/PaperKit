package org.paperkit.core.imaging

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure-Kotlin passport/ID photo print sheet layout calculator.
 * Places multiple photo copies onto standard paper presets at configurable DPI,
 * margins, spacing, and orientation, returning exact coordinates in both mm and px
 * plus cut-guide lines.
 */
object SheetLayoutCalculator {

    private const val MM_PER_INCH = 25.4
    private const val FIT_EPSILON = 1e-9

    enum class PagePreset(
        val displayName: String,
        val widthMm: Double,
        val heightMm: Double,
    ) {
        SINGLE("Single Photo", 0.0, 0.0),
        FOUR_BY_SIX_IN("4 × 6 in", 4.0 * MM_PER_INCH, 6.0 * MM_PER_INCH),
        FIVE_BY_SEVEN_IN("5 × 7 in", 5.0 * MM_PER_INCH, 7.0 * MM_PER_INCH),
        A4("A4", 210.0, 297.0),
        A5("A5", 148.0, 210.0),
        LETTER("Letter", 8.5 * MM_PER_INCH, 11.0 * MM_PER_INCH),
        LEGAL("Legal", 8.5 * MM_PER_INCH, 14.0 * MM_PER_INCH),
        CUSTOM("Custom", 210.0, 297.0),
    }

    enum class PageOrientation {
        PORTRAIT,
        LANDSCAPE,
    }

    data class PhotoSizeMm(
        val name: String,
        val widthMm: Double,
        val heightMm: Double,
    ) {
        init {
            require(widthMm.isFinite() && heightMm.isFinite() && widthMm > 0.0 && heightMm > 0.0) {
                "Photo dimensions must be finite and positive"
            }
        }
    }

    /** Common international passport & ID photo standards. */
    object CommonPhotoSizes {
        val INDIA_PASSPORT = PhotoSizeMm("India Passport (35×45 mm)", 35.0, 45.0)
        val INDIA_VISA = PhotoSizeMm("India Visa (2×2 in / 50.8 mm)", 50.8, 50.8)
        val INDIA_OCI_VISA = PhotoSizeMm("India OCI / Visa (2×2 in / 50.8 mm)", 50.8, 50.8)
        val US_PASSPORT = PhotoSizeMm("US Passport (2×2 in)", 50.8, 50.8)
        val UK_EU_PASSPORT = PhotoSizeMm("UK / EU Passport (35×45 mm)", 35.0, 45.0)
        val CANADA_PASSPORT = PhotoSizeMm("Canada Passport (50×70 mm)", 50.0, 70.0)
        val JAPAN_PASSPORT = PhotoSizeMm("Japan Passport (35×45 mm)", 35.0, 45.0)
        val AUSTRALIA_PASSPORT = PhotoSizeMm("Australia Passport (35×45 mm)", 35.0, 45.0)
        val STAMP_SIZE = PhotoSizeMm("Stamp Size (25×30 mm)", 25.0, 30.0)
    }

    data class SheetLayoutRequest(
        val photoSize: PhotoSizeMm,
        val pagePreset: PagePreset = PagePreset.FOUR_BY_SIX_IN,
        val orientation: PageOrientation = PageOrientation.LANDSCAPE,
        val dpi: Int = 300,
        val marginMm: Double = 4.0,
        val spacingMm: Double = 3.0,
        val customPageWidthMm: Double? = null,
        val customPageHeightMm: Double? = null,
        val maxCopies: Int? = null,
        val centerGrid: Boolean = true,
    )

    data class SheetSlot(
        val index: Int,
        val row: Int,
        val col: Int,
        val rectMm: RectMm,
        val rectPx: RectPx,
    )

    data class SheetLayoutResult(
        val pagePreset: PagePreset,
        val orientation: PageOrientation,
        val pageWidthMm: Double,
        val pageHeightMm: Double,
        val pageWidthPx: Int,
        val pageHeightPx: Int,
        val dpi: Int,
        val rows: Int,
        val cols: Int,
        val maxPossibleCopies: Int,
        val copyCount: Int,
        val slots: List<SheetSlot>,
        val cutGuides: List<CutGuideLine>,
    )

    fun mmToPx(mm: Double, dpi: Int): Int = ((mm / MM_PER_INCH) * dpi).roundToInt()

    fun pxToMm(px: Int, dpi: Int): Double = (px.toDouble() / dpi) * MM_PER_INCH

    /**
     * Computes exact slot rectangles and cut guides for [request].
     */
    fun calculate(request: SheetLayoutRequest): SheetLayoutResult {
        require(request.dpi in 72..1200) { "DPI must be in 72..1200, got ${request.dpi}" }
        require(request.marginMm.isFinite() && request.marginMm >= 0.0) { "marginMm must be finite and >= 0" }
        require(request.spacingMm.isFinite() && request.spacingMm >= 0.0) { "spacingMm must be finite and >= 0" }

        if (request.pagePreset == PagePreset.SINGLE) {
            val wMm = request.photoSize.widthMm
            val hMm = request.photoSize.heightMm
            val wPx = max(1, mmToPx(wMm, request.dpi))
            val hPx = max(1, mmToPx(hMm, request.dpi))
            val slot = SheetSlot(
                index = 0,
                row = 0,
                col = 0,
                rectMm = RectMm(0.0, 0.0, wMm, hMm),
                rectPx = RectPx(0, 0, wPx, hPx),
            )
            return SheetLayoutResult(
                pagePreset = PagePreset.SINGLE,
                orientation = if (wMm >= hMm) PageOrientation.LANDSCAPE else PageOrientation.PORTRAIT,
                pageWidthMm = wMm,
                pageHeightMm = hMm,
                pageWidthPx = wPx,
                pageHeightPx = hPx,
                dpi = request.dpi,
                rows = 1,
                cols = 1,
                maxPossibleCopies = 1,
                copyCount = 1,
                slots = listOf(slot),
                cutGuides = emptyList(),
            )
        }

        val (baseW, baseH) = if (request.pagePreset == PagePreset.CUSTOM) {
            val cw = request.customPageWidthMm ?: request.pagePreset.widthMm
            val ch = request.customPageHeightMm ?: request.pagePreset.heightMm
            require(cw.isFinite() && ch.isFinite() && cw > 0.0 && ch > 0.0) {
                "Custom page dimensions must be finite and positive"
            }
            cw to ch
        } else {
            request.pagePreset.widthMm to request.pagePreset.heightMm
        }

        val shortSide = minOf(baseW, baseH)
        val longSide = maxOf(baseW, baseH)
        val (pageW, pageH) = when (request.orientation) {
            PageOrientation.PORTRAIT -> shortSide to longSide
            PageOrientation.LANDSCAPE -> longSide to shortSide
        }

        val usableW = (pageW - 2.0 * request.marginMm).coerceAtLeast(0.0)
        val usableH = (pageH - 2.0 * request.marginMm).coerceAtLeast(0.0)

        val photoW = request.photoSize.widthMm
        val photoH = request.photoSize.heightMm
        val gap = request.spacingMm

        val cols = max(
            0,
            if (usableW + FIT_EPSILON >= photoW) {
                floor((usableW + gap + FIT_EPSILON) / (photoW + gap)).toInt()
            } else {
                0
            },
        )
        val rows = max(
            0,
            if (usableH + FIT_EPSILON >= photoH) {
                floor((usableH + gap + FIT_EPSILON) / (photoH + gap)).toInt()
            } else {
                0
            },
        )

        val maxCopies = cols * rows
        val targetCopies = request.maxCopies?.coerceIn(0, maxCopies) ?: maxCopies

        val pageWPx = max(1, mmToPx(pageW, request.dpi))
        val pageHPx = max(1, mmToPx(pageH, request.dpi))

        if (maxCopies == 0 || targetCopies == 0) {
            return SheetLayoutResult(
                pagePreset = request.pagePreset,
                orientation = request.orientation,
                pageWidthMm = pageW,
                pageHeightMm = pageH,
                pageWidthPx = pageWPx,
                pageHeightPx = pageHPx,
                dpi = request.dpi,
                rows = rows,
                cols = cols,
                maxPossibleCopies = maxCopies,
                copyCount = 0,
                slots = emptyList(),
                cutGuides = emptyList(),
            )
        }

        val gridW = cols * photoW + (cols - 1) * gap
        val gridH = rows * photoH + (rows - 1) * gap

        val originX = if (request.centerGrid) (pageW - gridW) / 2.0 else request.marginMm
        val originY = if (request.centerGrid) (pageH - gridH) / 2.0 else request.marginMm

        val photoWPx = max(1, mmToPx(photoW, request.dpi))
        val photoHPx = max(1, mmToPx(photoH, request.dpi))

        val slots = ArrayList<SheetSlot>(targetCopies)
        var idx = 0
        outer@ for (r in 0 until rows) {
            for (c in 0 until cols) {
                if (idx >= targetCopies) break@outer
                val leftMm = originX + c * (photoW + gap)
                val topMm = originY + r * (photoH + gap)
                val leftPx = mmToPx(leftMm, request.dpi).coerceIn(0, (pageWPx - 1).coerceAtLeast(0))
                val topPx = mmToPx(topMm, request.dpi).coerceIn(0, (pageHPx - 1).coerceAtLeast(0))
                val clampedW = photoWPx.coerceIn(1, (pageWPx - leftPx).coerceAtLeast(1))
                val clampedH = photoHPx.coerceIn(1, (pageHPx - topPx).coerceAtLeast(1))
                slots.add(
                    SheetSlot(
                        index = idx,
                        row = r,
                        col = c,
                        rectMm = RectMm(leftMm, topMm, photoW, photoH),
                        rectPx = RectPx(
                            left = leftPx,
                            top = topPx,
                            width = clampedW,
                            height = clampedH,
                        ),
                    ),
                )
                idx++
            }
        }

        val cutGuides = buildCutGuides(
            slots = slots,
            originX = originX,
            originY = originY,
            cols = cols,
            rows = rows,
            photoW = photoW,
            photoH = photoH,
            gap = gap,
            pageW = pageW,
            pageH = pageH,
            pageWPx = pageWPx,
            pageHPx = pageHPx,
            dpi = request.dpi,
        )

        return SheetLayoutResult(
            pagePreset = request.pagePreset,
            orientation = request.orientation,
            pageWidthMm = pageW,
            pageHeightMm = pageH,
            pageWidthPx = pageWPx,
            pageHeightPx = pageHPx,
            dpi = request.dpi,
            rows = rows,
            cols = cols,
            maxPossibleCopies = maxCopies,
            copyCount = slots.size,
            slots = slots,
            cutGuides = cutGuides,
        )
    }

    /**
     * Generates cut-guide lines centered in gaps (or along exact edges when gap is 0)
     * plus outer perimeter trim lines, emitted **only** for populated [slots].
     */
    private fun buildCutGuides(
        slots: List<SheetSlot>,
        originX: Double,
        originY: Double,
        cols: Int,
        rows: Int,
        photoW: Double,
        photoH: Double,
        gap: Double,
        pageW: Double,
        pageH: Double,
        pageWPx: Int,
        pageHPx: Int,
        dpi: Int,
    ): List<CutGuideLine> {
        if (slots.isEmpty()) return emptyList()
        val guides = mutableListOf<CutGuideLine>()

        // Full grid: preserve full-span guides across the sheet.
        if (slots.size == cols * rows) {
            for (c in 0..cols) {
                val xMm = when (c) {
                    0 -> originX
                    cols -> originX + cols * photoW + (cols - 1) * gap
                    else -> originX + c * photoW + (c - 1) * gap + gap / 2.0
                }.coerceIn(0.0, pageW)
                val xPx = mmToPx(xMm, dpi).coerceIn(0, pageWPx)
                guides.add(
                    CutGuideLine(
                        startXMm = xMm,
                        startYMm = 0.0,
                        endXMm = xMm,
                        endYMm = pageH,
                        startXPx = xPx,
                        startYPx = 0,
                        endXPx = xPx,
                        endYPx = pageHPx,
                        isHorizontal = false,
                    ),
                )
            }
            for (r in 0..rows) {
                val yMm = when (r) {
                    0 -> originY
                    rows -> originY + rows * photoH + (rows - 1) * gap
                    else -> originY + r * photoH + (r - 1) * gap + gap / 2.0
                }.coerceIn(0.0, pageH)
                val yPx = mmToPx(yMm, dpi).coerceIn(0, pageHPx)
                guides.add(
                    CutGuideLine(
                        startXMm = 0.0,
                        startYMm = yMm,
                        endXMm = pageW,
                        endYMm = yMm,
                        startXPx = 0,
                        startYPx = yPx,
                        endXPx = pageWPx,
                        endYPx = yPx,
                        isHorizontal = true,
                    ),
                )
            }
            return guides
        }

        // Partial grid: emit guides only around populated slots.
        val populated = HashSet<Pair<Int, Int>>(slots.size)
        var maxRow = 0
        var maxCol = 0
        for (slot in slots) {
            populated.add(slot.row to slot.col)
            if (slot.row > maxRow) maxRow = slot.row
            if (slot.col > maxCol) maxCol = slot.col
        }
        val activeRows = maxRow + 1
        val activeCols = maxCol + 1

        fun verticalGuideX(c: Int): Double {
            val isRightmostOuter = c == activeCols
            return when {
                c == 0 -> originX
                isRightmostOuter -> originX + activeCols * photoW + (activeCols - 1) * gap
                else -> originX + c * photoW + (c - 1) * gap + gap / 2.0
            }.coerceIn(0.0, pageW)
        }

        fun horizontalGuideY(r: Int): Double {
            val isBottommostOuter = r == activeRows
            return when {
                r == 0 -> originY
                isBottommostOuter -> originY + activeRows * photoH + (activeRows - 1) * gap
                else -> originY + r * photoH + (r - 1) * gap + gap / 2.0
            }.coerceIn(0.0, pageH)
        }

        // Vertical cut guides touching at least one populated slot
        for (c in 0..activeCols) {
            var minTouchRow = Int.MAX_VALUE
            var maxTouchRow = -1
            for (r in 0 until activeRows) {
                if ((r to c) in populated || (r to (c - 1)) in populated) {
                    if (r < minTouchRow) minTouchRow = r
                    if (r > maxTouchRow) maxTouchRow = r
                }
            }
            if (maxTouchRow < 0) continue

            val xMm = verticalGuideX(c)
            val xPx = mmToPx(xMm, dpi).coerceIn(0, pageWPx)
            val startYMm = horizontalGuideY(minTouchRow)
            val endYMm = horizontalGuideY(maxTouchRow + 1)
            guides.add(
                CutGuideLine(
                    startXMm = xMm,
                    startYMm = startYMm,
                    endXMm = xMm,
                    endYMm = endYMm,
                    startXPx = xPx,
                    startYPx = mmToPx(startYMm, dpi).coerceIn(0, pageHPx),
                    endXPx = xPx,
                    endYPx = mmToPx(endYMm, dpi).coerceIn(0, pageHPx),
                    isHorizontal = false,
                ),
            )
        }

        // Horizontal cut guides touching at least one populated slot
        for (r in 0..activeRows) {
            var minTouchCol = Int.MAX_VALUE
            var maxTouchCol = -1
            for (c in 0 until activeCols) {
                if ((r to c) in populated || ((r - 1) to c) in populated) {
                    if (c < minTouchCol) minTouchCol = c
                    if (c > maxTouchCol) maxTouchCol = c
                }
            }
            if (maxTouchCol < 0) continue

            val yMm = horizontalGuideY(r)
            val yPx = mmToPx(yMm, dpi).coerceIn(0, pageHPx)
            val startXMm = verticalGuideX(minTouchCol)
            val endXMm = verticalGuideX(maxTouchCol + 1)
            guides.add(
                CutGuideLine(
                    startXMm = startXMm,
                    startYMm = yMm,
                    endXMm = endXMm,
                    endYMm = yMm,
                    startXPx = mmToPx(startXMm, dpi).coerceIn(0, pageWPx),
                    startYPx = yPx,
                    endXPx = mmToPx(endXMm, dpi).coerceIn(0, pageWPx),
                    endYPx = yPx,
                    isHorizontal = true,
                ),
            )
        }

        return guides
    }
}
