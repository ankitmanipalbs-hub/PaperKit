package org.paperkit.core.imaging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SheetLayoutCalculatorTest {

    @Test
    fun indiaPassportOn4x6LandscapeFits8Copies() {
        val result = SheetLayoutCalculator.calculate(
            SheetLayoutCalculator.SheetLayoutRequest(
                photoSize = SheetLayoutCalculator.CommonPhotoSizes.INDIA_PASSPORT, // 35x45 mm
                pagePreset = SheetLayoutCalculator.PagePreset.FOUR_BY_SIX_IN, // 152.4 x 101.6 mm
                orientation = SheetLayoutCalculator.PageOrientation.LANDSCAPE,
                dpi = 300,
                marginMm = 3.0,
                spacingMm = 2.0,
            ),
        )

        assertEquals(4, result.cols)
        assertEquals(2, result.rows)
        assertEquals(8, result.maxPossibleCopies)
        assertEquals(8, result.copyCount)
        assertEquals(8, result.slots.size)
        // 4x6 in @ 300 DPI = 1800 x 1200 px
        assertEquals(1800, result.pageWidthPx)
        assertEquals(1200, result.pageHeightPx)
        // Cut guides: (cols + 1) vertical + (rows + 1) horizontal
        assertEquals(5 + 3, result.cutGuides.size)

        // All slots stay strictly within sheet bounds.
        for (slot in result.slots) {
            assertTrue(slot.rectMm.left >= 0.0)
            assertTrue(slot.rectMm.top >= 0.0)
            assertTrue(slot.rectMm.right <= result.pageWidthMm + 0.01)
            assertTrue(slot.rectMm.bottom <= result.pageHeightMm + 0.01)
            assertTrue(slot.rectPx.right <= result.pageWidthPx + 1)
            assertTrue(slot.rectPx.bottom <= result.pageHeightPx + 1)
        }
    }

    @Test
    fun usPassportOnA4PortraitHasExpectedDimensionsAndHonorsMaxCopies() {
        val result = SheetLayoutCalculator.calculate(
            SheetLayoutCalculator.SheetLayoutRequest(
                photoSize = SheetLayoutCalculator.CommonPhotoSizes.US_PASSPORT, // 50.8 x 50.8 mm (2x2 in)
                pagePreset = SheetLayoutCalculator.PagePreset.A4,
                orientation = SheetLayoutCalculator.PageOrientation.PORTRAIT,
                dpi = 300,
                marginMm = 5.0,
                spacingMm = 4.0,
                maxCopies = 6,
            ),
        )

        assertTrue(result.maxPossibleCopies >= 12)
        assertEquals(6, result.copyCount)
        assertEquals(6, result.slots.size)
        assertEquals(600, result.slots.first().rectPx.width)
        assertEquals(600, result.slots.first().rectPx.height)
    }

    @Test
    fun singlePresetReturnsExactPhotoDimensions() {
        val result = SheetLayoutCalculator.calculate(
            SheetLayoutCalculator.SheetLayoutRequest(
                photoSize = SheetLayoutCalculator.CommonPhotoSizes.INDIA_PASSPORT,
                pagePreset = SheetLayoutCalculator.PagePreset.SINGLE,
                dpi = 300,
            ),
        )

        assertEquals(1, result.copyCount)
        assertEquals(1, result.rows)
        assertEquals(1, result.cols)
        assertTrue(result.cutGuides.isEmpty())
        assertEquals(413, result.pageWidthPx) // 35mm @ 300dpi ~= 413px
        assertEquals(531, result.pageHeightPx) // 45mm @ 300dpi ~= 531px
    }

    @Test
    fun customSheetLargerThanPhotoFitsCorrectly() {
        val result = SheetLayoutCalculator.calculate(
            SheetLayoutCalculator.SheetLayoutRequest(
                photoSize = SheetLayoutCalculator.PhotoSizeMm("Custom ID", 40.0, 50.0),
                pagePreset = SheetLayoutCalculator.PagePreset.CUSTOM,
                orientation = SheetLayoutCalculator.PageOrientation.PORTRAIT,
                customPageWidthMm = 100.0,
                customPageHeightMm = 120.0,
                dpi = 300,
                marginMm = 5.0,
                spacingMm = 5.0,
            ),
        )

        assertEquals(2, result.cols)
        assertEquals(2, result.rows)
        assertEquals(4, result.copyCount)
    }

    @Test
    fun partialCopyEmitsCutGuidesOnlyForPopulatedSlots() {
        val result = SheetLayoutCalculator.calculate(
            SheetLayoutCalculator.SheetLayoutRequest(
                photoSize = SheetLayoutCalculator.CommonPhotoSizes.INDIA_PASSPORT,
                pagePreset = SheetLayoutCalculator.PagePreset.A4,
                orientation = SheetLayoutCalculator.PageOrientation.PORTRAIT,
                dpi = 300,
                marginMm = 5.0,
                spacingMm = 3.0,
                maxCopies = 2,
            ),
        )

        assertEquals(2, result.copyCount)
        assertTrue(result.maxPossibleCopies > 2)
        val vertical = result.cutGuides.filter { !it.isHorizontal }
        val horizontal = result.cutGuides.filter { it.isHorizontal }
        // Only 1 row × 2 cols populated -> 3 vertical + 2 horizontal guides (no phantom grid lines).
        assertEquals(3, vertical.size)
        assertEquals(2, horizontal.size)
        for (guide in result.cutGuides) {
            assertTrue(guide.startXPx in 0..result.pageWidthPx)
            assertTrue(guide.endXPx in 0..result.pageWidthPx)
            assertTrue(guide.startYPx in 0..result.pageHeightPx)
            assertTrue(guide.endYPx in 0..result.pageHeightPx)
        }
    }

    @Test
    fun partialSecondRowClipsVerticalGuidesToPopulatedHeight() {
        val result = SheetLayoutCalculator.calculate(
            SheetLayoutCalculator.SheetLayoutRequest(
                photoSize = SheetLayoutCalculator.CommonPhotoSizes.INDIA_PASSPORT,
                pagePreset = SheetLayoutCalculator.PagePreset.FOUR_BY_SIX_IN,
                orientation = SheetLayoutCalculator.PageOrientation.LANDSCAPE,
                dpi = 300,
                marginMm = 3.0,
                spacingMm = 2.0,
                maxCopies = 6, // 4 in row 0, 2 in row 1
            ),
        )

        assertEquals(6, result.copyCount)
        val vertical = result.cutGuides.filter { !it.isHorizontal }.sortedBy { it.startXMm }
        val horizontal = result.cutGuides.filter { it.isHorizontal }.sortedBy { it.startYMm }
        assertEquals(5, vertical.size)
        assertEquals(3, horizontal.size)
        // Rightmost vertical guide (col 4) should only span row 0, shorter than col 0 (rows 0..1).
        assertTrue(vertical.last().endYMm < vertical.first().endYMm)
        // Bottom horizontal guide (row 2) should only span cols 0..1, shorter than row 0 (cols 0..3).
        assertTrue(horizontal.last().endXMm < horizontal.first().endXMm)
    }

    @Test
    fun exactFitWithFloatingPointPrecisionIncludesBorderlineRowAndCol() {
        // 3 photos of 10.1mm + 2 gaps of 0.3mm = 30.9mm exactly (classic IEEE-754 rounding case).
        val result = SheetLayoutCalculator.calculate(
            SheetLayoutCalculator.SheetLayoutRequest(
                photoSize = SheetLayoutCalculator.PhotoSizeMm("Test", 10.1, 10.1),
                pagePreset = SheetLayoutCalculator.PagePreset.CUSTOM,
                customPageWidthMm = 30.9,
                customPageHeightMm = 30.9,
                marginMm = 0.0,
                spacingMm = 0.3,
                dpi = 300,
            ),
        )
        assertEquals(3, result.cols)
        assertEquals(3, result.rows)
        for (slot in result.slots) {
            assertTrue(slot.rectPx.right <= result.pageWidthPx)
            assertTrue(slot.rectPx.bottom <= result.pageHeightPx)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun infiniteCustomPageDimensionThrows() {
        SheetLayoutCalculator.calculate(
            SheetLayoutCalculator.SheetLayoutRequest(
                photoSize = SheetLayoutCalculator.CommonPhotoSizes.US_PASSPORT,
                pagePreset = SheetLayoutCalculator.PagePreset.CUSTOM,
                customPageWidthMm = Double.POSITIVE_INFINITY,
                customPageHeightMm = 200.0,
            ),
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun infiniteSpacingThrows() {
        SheetLayoutCalculator.calculate(
            SheetLayoutCalculator.SheetLayoutRequest(
                photoSize = SheetLayoutCalculator.CommonPhotoSizes.US_PASSPORT,
                spacingMm = Double.POSITIVE_INFINITY,
            ),
        )
    }

    @Test
    fun indiaVisaAndOciVisaMatchTwoInchStandard() {
        assertEquals(50.8, SheetLayoutCalculator.CommonPhotoSizes.INDIA_VISA.widthMm, 1e-6)
        assertEquals(50.8, SheetLayoutCalculator.CommonPhotoSizes.INDIA_VISA.heightMm, 1e-6)
        assertEquals(50.8, SheetLayoutCalculator.CommonPhotoSizes.INDIA_OCI_VISA.widthMm, 1e-6)
        assertEquals(50.8, SheetLayoutCalculator.CommonPhotoSizes.INDIA_OCI_VISA.heightMm, 1e-6)
    }
}
