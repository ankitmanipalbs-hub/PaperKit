package org.paperkit.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Test

class ReadingOrderSorterTest {

    private fun line(text: String, left: Float, top: Float, right: Float, bottom: Float): OcrLine =
        OcrLine(
            text = text,
            boundingBox = OcrRect(left, top, right, bottom),
            confidence = 0.95f,
        )

    @Test
    fun `sorts single column lines top to bottom and same-row tokens left to right`() {
        val lines = listOf(
            line("Bottom", 50f, 300f, 250f, 330f),
            line("RightTop", 300f, 54f, 450f, 84f),
            line("LeftTop", 50f, 50f, 200f, 80f),
            line("Middle", 50f, 170f, 260f, 200f),
        )

        val sorted = ReadingOrderSorter.sort(lines, pageWidth = 600)
        assertEquals(
            listOf("LeftTop", "RightTop", "Middle", "Bottom"),
            sorted.map { it.text },
        )
    }

    @Test
    fun `sorts two-column layout with full-width header and footer`() {
        val lines = listOf(
            line("C2-L2", 520f, 220f, 880f, 250f),
            line("Footer", 80f, 920f, 880f, 955f),
            line("C1-L1", 80f, 160f, 440f, 190f),
            line("Header", 80f, 40f, 880f, 90f),
            line("C2-L1", 520f, 160f, 880f, 190f),
            line("C1-L2", 80f, 220f, 440f, 250f),
            line("C1-L3", 80f, 280f, 440f, 310f),
            line("C2-L3", 520f, 280f, 880f, 310f),
        )

        val sorted = ReadingOrderSorter.sort(lines, pageWidth = 960)
        assertEquals(
            listOf("Header", "C1-L1", "C1-L2", "C1-L3", "C2-L1", "C2-L2", "C2-L3", "Footer"),
            sorted.map { it.text },
        )
    }

    @Test
    fun `empty and single-line lists remain unchanged`() {
        assertEquals(emptyList<OcrLine>(), ReadingOrderSorter.sort(emptyList()))
        val single = listOf(line("Only", 10f, 10f, 100f, 30f))
        assertEquals(single, ReadingOrderSorter.sort(single, pageWidth = 500))
    }

    @Test
    fun `retains column lines whose centerY falls inside a mid-page spanning banner`() {
        // Tall mid-page banner spans y=[200..400] (centerY=300)
        // Column lines sit strictly inside [200..400) — previously silently deleted!
        val lines = listOf(
            line("Header", 80f, 20f, 880f, 60f),
            line("C1-Top", 80f, 100f, 440f, 140f),
            line("C2-Top", 520f, 100f, 880f, 140f),
            line("C1-InSpanUpper", 80f, 220f, 440f, 260f), // centerY = 240 (< 300)
            line("C2-InSpanUpper", 520f, 220f, 880f, 260f), // centerY = 240 (< 300)
            line("MidBanner", 80f, 200f, 880f, 400f), // centerY = 300
            line("C1-InSpanLower", 80f, 320f, 440f, 360f), // centerY = 340 (>= 300)
            line("C2-InSpanLower", 520f, 320f, 880f, 360f), // centerY = 340 (>= 300)
            line("C1-Bottom", 80f, 450f, 440f, 490f),
            line("C2-Bottom", 520f, 450f, 880f, 490f),
            line("Footer", 80f, 600f, 880f, 640f),
        )

        val sorted = ReadingOrderSorter.sort(lines, pageWidth = 960)
        assertEquals("No line may be dropped", lines.size, sorted.size)
        assertEquals(lines.map { it.text }.toSet(), sorted.map { it.text }.toSet())
        assertEquals(
            listOf(
                "Header",
                "C1-Top",
                "C1-InSpanUpper",
                "C2-Top",
                "C2-InSpanUpper",
                "MidBanner",
                "C1-InSpanLower",
                "C1-Bottom",
                "C2-InSpanLower",
                "C2-Bottom",
                "Footer",
            ),
            sorted.map { it.text },
        )
    }

    @Test
    fun `handles NaN and infinite bounding boxes without crashing`() {
        val lines = listOf(
            line("Valid1", 50f, 100f, 200f, 130f),
            line("NaNLine", Float.NaN, Float.NaN, Float.NaN, Float.NaN),
            line("InfLine", Float.POSITIVE_INFINITY, 50f, 200f, Float.NEGATIVE_INFINITY),
            line("Valid2", 50f, 10f, 200f, 40f),
        )

        val sorted = ReadingOrderSorter.sort(lines, pageWidth = 500)
        assertEquals(lines.size, sorted.size)
        assertEquals(lines.map { it.text }.toSet(), sorted.map { it.text }.toSet())
    }
}
