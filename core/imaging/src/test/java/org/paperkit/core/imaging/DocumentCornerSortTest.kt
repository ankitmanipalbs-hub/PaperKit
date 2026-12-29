package org.paperkit.core.imaging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentCornerSortTest {

    @Test
    fun ordersShuffledRectangleDeterministically() {
        val tl = Point2D(50f, 40f)
        val tr = Point2D(450f, 45f)
        val br = Point2D(460f, 640f)
        val bl = Point2D(40f, 635f)

        val permutations = listOf(
            listOf(br, tl, bl, tr),
            listOf(tr, bl, tl, br),
            listOf(bl, br, tr, tl),
            listOf(tl, tr, br, bl),
        )

        for (perm in permutations) {
            val ordered = DocumentCornerSorter.orderCorners(perm)
            assertEquals(tl, ordered.topLeft)
            assertEquals(tr, ordered.topRight)
            assertEquals(br, ordered.bottomRight)
            assertEquals(bl, ordered.bottomLeft)
            assertTrue(ordered.isConvex())
        }
    }

    @Test
    fun ordersDiamondRotated45Degrees() {
        val top = Point2D(200f, 50f)
        val right = Point2D(350f, 200f)
        val bottom = Point2D(200f, 350f)
        val left = Point2D(50f, 200f)

        val ordered = DocumentCornerSorter.orderCorners(listOf(bottom, right, left, top))
        assertTrue(ordered.isConvex())
        // Top-most and left-most pair should appear before bottom-right.
        assertEquals(top.y, ordered.topLeft.y, 160f)
        assertTrue(ordered.area() > 40_000f)
    }

    @Test
    fun rejectsConcaveOrTinyQuad() {
        val concave = DocumentQuad(
            topLeft = Point2D(10f, 10f),
            topRight = Point2D(200f, 10f),
            bottomRight = Point2D(100f, 80f), // pulled inward -> concave
            bottomLeft = Point2D(10f, 200f),
        )
        assertFalse(concave.isConvex())
        assertFalse(DocumentCornerSorter.isValidDocumentQuad(concave, 500f, 500f))

        val tiny = DocumentQuad(
            topLeft = Point2D(10f, 10f),
            topRight = Point2D(60f, 10f),
            bottomRight = Point2D(60f, 60f),
            bottomLeft = Point2D(10f, 60f),
        )
        assertTrue(tiny.isConvex())
        assertFalse(DocumentCornerSorter.isValidDocumentQuad(tiny, 500f, 500f, minAreaRatio = 0.15f))
    }

    @Test
    fun acceptsValidDocumentQuadAndComputesWarpTargetSize() {
        val quad = DocumentQuad(
            topLeft = Point2D(100f, 100f),
            topRight = Point2D(700f, 120f),
            bottomRight = Point2D(740f, 920f),
            bottomLeft = Point2D(80f, 900f),
        )
        assertTrue(DocumentCornerSorter.isValidDocumentQuad(quad, 1000f, 1200f))
        val (w, h) = DocumentCornerSorter.computeWarpTargetSize(quad, maxDimension = 2000)
        assertTrue("Expected width > 600, got $w", w > 600)
        assertTrue("Expected height > 800, got $h", h > 800)

        val (cw, ch) = DocumentCornerSorter.computeWarpTargetSize(quad, maxDimension = 400)
        assertTrue("Expected clamped dimensions <= 400, got ${cw}x$ch", cw <= 400 && ch <= 400)
    }

    @Test
    fun emaSmootherReducesJitterAndSnapsOnLargeMove() {
        val smoother = DocumentCornerSorter.QuadEmaSmoother(alpha = 0.5f, snapDistanceFraction = 0.25f)
        val initial = DocumentQuad.fullFrameInset(1000f, 1000f, 0.1f)
        assertEquals(initial, smoother.update(initial, 1000f, 1000f))

        val smallShift = DocumentQuad(
            topLeft = Point2D(120f, 120f),
            topRight = Point2D(900f, 100f),
            bottomRight = Point2D(900f, 900f),
            bottomLeft = Point2D(100f, 900f),
        )
        val smoothed = smoother.update(smallShift, 1000f, 1000f)
        assertEquals(110f, smoothed.topLeft.x, 0.5f)
        assertEquals(110f, smoothed.topLeft.y, 0.5f)

        val bigJump = DocumentQuad.fullFrameInset(1000f, 1000f, 0.24f)
        // Corner jump > 25% diagonal triggers immediate snap
        val farJump = DocumentQuad(
            topLeft = Point2D(500f, 500f),
            topRight = Point2D(900f, 500f),
            bottomRight = Point2D(900f, 900f),
            bottomLeft = Point2D(500f, 900f),
        )
        val snapped = smoother.update(farJump, 1000f, 1000f)
        assertEquals(farJump, snapped)
        assertTrue(bigJump.isConvex())
    }

    @Test(expected = IllegalArgumentException::class)
    fun orderCornersRejectsNaN() {
        DocumentCornerSorter.orderCorners(
            listOf(
                Point2D(Float.NaN, 0f),
                Point2D(100f, 0f),
                Point2D(100f, 100f),
                Point2D(0f, 100f),
            ),
        )
    }

    @Test
    fun isValidDocumentQuadRejectsNaNAndNegativeFrameDims() {
        val valid = DocumentQuad.fullFrameInset(500f, 500f, 0.1f)
        assertFalse(DocumentCornerSorter.isValidDocumentQuad(valid, Float.NaN, 500f))
        assertFalse(DocumentCornerSorter.isValidDocumentQuad(valid, 500f, Float.POSITIVE_INFINITY))
        assertFalse(DocumentCornerSorter.isValidDocumentQuad(valid, -500f, -500f))
        assertFalse(DocumentCornerSorter.isValidDocumentQuad(valid, 0f, 500f))

        val nanQuad = valid.copy(topLeft = Point2D(Float.NaN, 50f))
        assertFalse(nanQuad.isConvex())
        assertFalse(DocumentCornerSorter.isValidDocumentQuad(nanQuad, 500f, 500f))
    }

    @Test
    fun computeWarpTargetSizeHandlesNonFiniteAndSmallMaxDimension() {
        val nanQuad = DocumentQuad(
            topLeft = Point2D(Float.NaN, 0f),
            topRight = Point2D(100f, 0f),
            bottomRight = Point2D(100f, 100f),
            bottomLeft = Point2D(0f, 100f),
        )
        assertEquals(32 to 32, DocumentCornerSorter.computeWarpTargetSize(nanQuad, maxDimension = 1000, minDimension = 32))

        val infQuad = DocumentQuad(
            topLeft = Point2D(0f, 0f),
            topRight = Point2D(Float.POSITIVE_INFINITY, 0f),
            bottomRight = Point2D(100f, 100f),
            bottomLeft = Point2D(0f, 100f),
        )
        assertEquals(32 to 32, DocumentCornerSorter.computeWarpTargetSize(infQuad, maxDimension = 1000, minDimension = 32))

        val normal = DocumentQuad.fullFrameInset(500f, 500f, 0.1f)
        val (w, h) = DocumentCornerSorter.computeWarpTargetSize(normal, maxDimension = 16, minDimension = 32)
        assertTrue("Expected dimensions <= maxDimension (16), got ${w}x$h", w <= 16 && h <= 16)
    }

    @Test
    fun emaSmootherIgnoresNaNCandidateWithoutCorruptingState() {
        val smoother = DocumentCornerSorter.QuadEmaSmoother(alpha = 0.5f)
        val initial = DocumentQuad.fullFrameInset(1000f, 1000f, 0.1f)
        assertEquals(initial, smoother.update(initial, 1000f, 1000f))

        val nanQuad = initial.copy(topRight = Point2D(Float.NaN, 100f))
        assertEquals(initial, smoother.update(nanQuad, 1000f, 1000f))
        assertEquals(initial, smoother.lastQuad())
    }

    @Test(expected = IllegalArgumentException::class)
    fun emaSmootherRejectsNaNSnapDistance() {
        DocumentCornerSorter.QuadEmaSmoother(snapDistanceFraction = Float.NaN)
    }

    @Test
    fun contrastMappingIsStrictlyMonotonicAcrossFullRange() {
        val neg100 = DocumentEnhancer.mapContrastAlpha(-100f)
        val neg80 = DocumentEnhancer.mapContrastAlpha(-80f)
        val neg60 = DocumentEnhancer.mapContrastAlpha(-60f)
        val zero = DocumentEnhancer.mapContrastAlpha(0f)
        val pos100 = DocumentEnhancer.mapContrastAlpha(100f)

        assertEquals(0.4, neg100, 1e-6)
        assertEquals(1.0, zero, 1e-6)
        assertEquals(2.0, pos100, 1e-6)
        assertTrue("Expected no dead zone: -100=$neg100 < -80=$neg80 < -60=$neg60", neg100 < neg80 && neg80 < neg60)
        assertEquals(1.0, DocumentEnhancer.mapContrastAlpha(Float.NaN), 1e-6)
    }
}
