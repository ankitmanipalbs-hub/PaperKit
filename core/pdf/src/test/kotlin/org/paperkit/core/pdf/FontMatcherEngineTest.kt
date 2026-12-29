package org.paperkit.core.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FontMatcherEngineTest {

    @Test
    fun `strips subset prefix and matches Helvetica bold alias`() {
        val result = FontMatcherEngine.match(
            FontMatchQuery(
                rawFontName = "ABCDEF+Helvetica-Bold",
                textSample = "Quarterly Report",
            ),
        )
        assertEquals("NotoSans-Bold", result.matchedFont.id)
        assertEquals(PdfScript.LATIN, result.script)
        assertTrue(result.isBold)
        assertFalse(result.isItalic)
        assertTrue(result.confidence >= 0.7f)
        assertTrue(result.reason.contains("Helvetica-Bold"))
    }

    @Test
    fun `matches TimesNewRoman italic to NotoSerif Italic`() {
        val result = FontMatcherEngine.match(
            FontMatchQuery(
                rawFontName = "TimesNewRomanPS-ItalicMT",
                textSample = "Terms and Conditions",
                isSerifFlag = true,
                isItalicFlag = true,
            ),
        )
        assertEquals("NotoSerif-Italic", result.matchedFont.id)
        assertEquals(FontCategory.SERIF, result.category)
        assertTrue(result.isItalic)
    }

    @Test
    fun `matches Consolas monospace font`() {
        val result = FontMatcherEngine.match(
            FontMatchQuery(
                rawFontName = "Consolas",
                textSample = "val x = 42",
                isFixedPitchFlag = true,
            ),
        )
        assertEquals("NotoSansMono-Regular", result.matchedFont.id)
        assertEquals(FontCategory.MONOSPACE, result.category)
    }

    @Test
    fun `enforces hard script compatibility filter even if PDF font name is Latin`() {
        val devanagari = FontMatcherEngine.match(
            FontMatchQuery(
                rawFontName = "Helvetica-Bold",
                textSample = "नमस्ते भारत",
            ),
        )
        assertEquals(PdfScript.DEVANAGARI, devanagari.script)
        assertTrue(PdfScript.DEVANAGARI in devanagari.matchedFont.supportedScripts)
        assertEquals("NotoSansDevanagari-Bold", devanagari.matchedFont.id)

        val tamil = FontMatcherEngine.match(
            FontMatchQuery(rawFontName = "Arial", textSample = "வணக்கம்"),
        )
        assertEquals(PdfScript.TAMIL, tamil.script)
        assertTrue(PdfScript.TAMIL in tamil.matchedFont.supportedScripts)

        val telugu = FontMatcherEngine.match(
            FontMatchQuery(rawFontName = "Times", textSample = "నమస్కారం"),
        )
        assertEquals(PdfScript.TELUGU, telugu.script)
        assertTrue(PdfScript.TELUGU in telugu.matchedFont.supportedScripts)

        val bengali = FontMatcherEngine.match(
            FontMatchQuery(rawFontName = "Calibri", textSample = "নমস্কার"),
        )
        assertEquals(PdfScript.BENGALI, bengali.script)
        assertTrue(PdfScript.BENGALI in bengali.matchedFont.supportedScripts)
    }

    @Test
    fun `maps Kokila Devanagari serif alias to NotoSerifDevanagari`() {
        val result = FontMatcherEngine.match(
            FontMatchQuery(
                rawFontName = "Kokila-Bold",
                textSample = "हिंदी साहित्य",
            ),
        )
        assertEquals("NotoSerifDevanagari-Bold", result.matchedFont.id)
    }

    @Test
    fun `calibrates horizontal scale clamped to safe bounds`() {
        val wide = FontMatcherEngine.match(
            FontMatchQuery(
                rawFontName = "Helvetica",
                textSample = "Hello",
                fontSizePt = 10f,
                observedWidthPt = 40f, // expected ~25.5 -> ~1.57 clamped to 1.45
            ),
        )
        assertEquals(1.45f, wide.horizontalScale, 0.01f)

        val narrow = FontMatcherEngine.match(
            FontMatchQuery(
                rawFontName = "Helvetica",
                textSample = "Hello",
                fontSizePt = 10f,
                observedWidthPt = 5f, // clamped to 0.65
            ),
        )
        assertEquals(0.65f, narrow.horizontalScale, 0.01f)
    }

    @Test
    fun `does not falsely mark Lohit Orbit or Unit as italic but matches explicit It token`() {
        for (name in listOf("Lohit-Devanagari", "Orbit-Regular", "Unit-Medium")) {
            val result = FontMatcherEngine.match(
                FontMatchQuery(rawFontName = name, textSample = "Sample"),
            )
            assertFalse("Expected $name not to be italic", result.isItalic)
        }
        val explicitIt = FontMatcherEngine.match(
            FontMatchQuery(rawFontName = "Helvetica-It", textSample = "Sample"),
        )
        assertTrue(explicitIt.isItalic)
        assertEquals("NotoSans-Italic", explicitIt.matchedFont.id)
    }

    @Test
    fun `applies word boundary checks for inter and mono aliases`() {
        val printer = FontMatcherEngine.match(
            FontMatchQuery(rawFontName = "PrinterSerif", textSample = "Invoice"),
        )
        assertEquals(FontCategory.SERIF, printer.category)

        val monotype = FontMatcherEngine.match(
            FontMatchQuery(rawFontName = "MonotypeCorsiva", textSample = "Heading"),
        )
        assertEquals(FontCategory.SANS_SERIF, monotype.category)

        val robotoMono = FontMatcherEngine.match(
            FontMatchQuery(rawFontName = "RobotoMono-Regular", textSample = "code()"),
        )
        assertEquals(FontCategory.MONOSPACE, robotoMono.category)
    }

    @Test
    fun `uses grapheme clusters instead of UTF-16 length for Indic width calibration`() {
        // "हिन्दी" has 6 UTF-16 code units but 2 visible grapheme clusters ("हि", "न्दी").
        val sample = "हिन्दी"
        assertEquals(6, sample.length)
        assertTrue(FontMatcherEngine.countGraphemeClusters(sample) <= 3)

        val result = FontMatcherEngine.match(
            FontMatchQuery(
                rawFontName = "NotoSansDevanagari-Regular",
                textSample = sample,
                fontSizePt = 10f,
                // ~2.5 grapheme width (~14pt); raw UTF-16 length 6 would expect ~33.6pt and squash to 0.65f.
                observedWidthPt = 16.8f,
            ),
        )
        assertTrue(
            "Expected horizontalScale > 0.85f with grapheme calibration, got ${result.horizontalScale}",
            result.horizontalScale > 0.85f,
        )
    }

    @Test
    fun `single stray Indic char in mostly Latin text stays Latin`() {
        val script = FontMatcherEngine.detectScript("Quarterly Financial Report क")
        assertEquals(PdfScript.LATIN, script)
        assertEquals(PdfScript.DEVANAGARI, FontMatcherEngine.detectScript("क"))
    }

    @Test
    fun `resolveVariant applies bold and italic within compatible script`() {
        val boldItalic = FontMatcherEngine.resolveVariant("NotoSans-Regular", isBold = true, isItalic = true)
        assertEquals("NotoSans-BoldItalic", boldItalic.id)

        val devBold = FontMatcherEngine.resolveVariant("NotoSansDevanagari-Regular", isBold = true, isItalic = true)
        assertEquals("NotoSansDevanagari-Bold", devBold.id)
        assertTrue(PdfScript.DEVANAGARI in devBold.supportedScripts)
    }
}
