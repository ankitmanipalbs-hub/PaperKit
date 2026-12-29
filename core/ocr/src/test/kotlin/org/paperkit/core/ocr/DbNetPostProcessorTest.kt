package org.paperkit.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DbNetPostProcessorTest {

    @Test
    fun `orderQuad preserves all 4 distinct corners for 45-degree diamond`() {
        val diamond = listOf(
            OcrPoint(0f, 50f),
            OcrPoint(50f, 0f),
            OcrPoint(100f, 50f),
            OcrPoint(50f, 100f),
        )

        val ordered = DbNetPostProcessor.orderQuad(diamond)
        assertEquals(4, ordered.toSet().size)
        assertEquals(
            listOf(
                OcrPoint(50f, 0f),
                OcrPoint(100f, 50f),
                OcrPoint(50f, 100f),
                OcrPoint(0f, 50f),
            ),
            ordered,
        )
    }

    @Test
    fun `orderQuad returns TL TR BR BL for shuffled rectangle`() {
        val shuffled = listOf(
            OcrPoint(100f, 60f),
            OcrPoint(10f, 20f),
            OcrPoint(10f, 60f),
            OcrPoint(100f, 20f),
        )

        val ordered = DbNetPostProcessor.orderQuad(shuffled)
        assertEquals(
            listOf(
                OcrPoint(10f, 20f),
                OcrPoint(100f, 20f),
                OcrPoint(100f, 60f),
                OcrPoint(10f, 60f),
            ),
            ordered,
        )
    }

    @Test
    fun `unclipQuad expands wide rectangle outward along edge normals uniformly`() {
        // Wide text line: 200x20 -> area = 4000, perimeter = 440
        // unclipRatio = 1.5 -> distance = 6000 / 440 = 13.636 px on ALL four sides
        val rect = listOf(
            OcrPoint(100f, 100f),
            OcrPoint(300f, 100f),
            OcrPoint(300f, 120f),
            OcrPoint(100f, 120f),
        )
        val expectedDist = (4000f * 1.5f) / 440f

        val expanded = DbNetPostProcessor.unclipQuad(rect, 1.5f)
        assertEquals(100f - expectedDist, expanded[0].x, 0.05f)
        assertEquals(100f - expectedDist, expanded[0].y, 0.05f)
        assertEquals(300f + expectedDist, expanded[1].x, 0.05f)
        assertEquals(100f - expectedDist, expanded[1].y, 0.05f)
        assertEquals(300f + expectedDist, expanded[2].x, 0.05f)
        assertEquals(120f + expectedDist, expanded[2].y, 0.05f)
        assertEquals(100f - expectedDist, expanded[3].x, 0.05f)
        assertEquals(120f + expectedDist, expanded[3].y, 0.05f)
    }

    @Test
    fun `unclipQuad handles CCW quad and non-finite ratios safely`() {
        val ccw = listOf(
            OcrPoint(100f, 100f),
            OcrPoint(100f, 120f),
            OcrPoint(300f, 120f),
            OcrPoint(300f, 100f),
        )
        val expanded = DbNetPostProcessor.unclipQuad(ccw, 1.5f)
        assertTrue(expanded[0].x < ccw[0].x && expanded[0].y < ccw[0].y)
        assertTrue(expanded[2].x > ccw[2].x && expanded[2].y > ccw[2].y)

        assertEquals(ccw, DbNetPostProcessor.unclipQuad(ccw, Float.NaN))
        assertEquals(ccw, DbNetPostProcessor.unclipQuad(ccw, Float.POSITIVE_INFINITY))
        assertEquals(ccw, DbNetPostProcessor.unclipQuad(ccw, 0.5f))
    }

    @Test
    fun `extractBoxes rejects invalid dimensions and overflow without calling OpenCV`() {
        assertEquals(emptyList<DetectedTextBox>(), DbNetPostProcessor.extractBoxes(FloatArray(16), 0, 4, 100, 100))
        assertEquals(emptyList<DetectedTextBox>(), DbNetPostProcessor.extractBoxes(FloatArray(16), 4, 4, 0, 100))
        assertEquals(emptyList<DetectedTextBox>(), DbNetPostProcessor.extractBoxes(FloatArray(16), 4, 4, 100, -1))
        assertEquals(
            emptyList<DetectedTextBox>(),
            DbNetPostProcessor.extractBoxes(FloatArray(16), 100_000, 100_000, 100, 100),
        )
    }
}
