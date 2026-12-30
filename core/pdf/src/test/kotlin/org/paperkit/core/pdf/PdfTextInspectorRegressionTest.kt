package org.paperkit.core.pdf

import android.graphics.Color
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PdfTextInspectorRegressionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `interleaved different-size runs on same Y band stay completely unscrambled`() {
        val doc = PDDocument()
        try {
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)

            val amount = "1418.36"
            val period = "Statement Period: 26 Nov 2026-25 Dec 2026"
            val font = PDType1Font.HELVETICA

            PDPageContentStream(doc, page).use { cs ->
                // Interleave glyphs character-by-character across the two runs in content-stream order
                // with overlapping horizontal spans and close Y baselines (14pt vs 9pt), mirroring bill-4.pdf.
                var xAmt = 100f
                var xPer = 95f
                val maxLen = maxOf(amount.length, period.length)
                for (i in 0 until maxLen) {
                    if (i < amount.length) {
                        val ch = amount[i].toString()
                        cs.beginText()
                        cs.setFont(font, 14f)
                        cs.newLineAtOffset(xAmt, 700f)
                        cs.showText(ch)
                        cs.endText()
                        xAmt += (font.getStringWidth(ch) / 1000f) * 14f
                    }
                    if (i < period.length) {
                        val ch = period[i].toString()
                        cs.beginText()
                        cs.setFont(font, 9f)
                        cs.newLineAtOffset(xPer, 702f)
                        cs.showText(ch)
                        cs.endText()
                        xPer += (font.getStringWidth(ch) / 1000f) * 9f
                    }
                }
            }

            val runs = PdfTextInspector.inspectPage(doc, 0)
            assertEquals("Expected 2 clean separate runs, got: ${runs.map { it.text }}", 2, runs.size)

            val amtRun = runs.firstOrNull { it.text == amount }
            val perRun = runs.firstOrNull { it.text == period }
            assertNotNull("Missing clean amount run '$amount' in ${runs.map { it.text }}", amtRun)
            assertNotNull("Missing clean period run '$period' in ${runs.map { it.text }}", perRun)

            // Tight bounding boxes (amount width is ~50pt, must NOT stretch to period's ~220pt right edge!)
            val expectedAmtWidth = (font.getStringWidth(amount) / 1000f) * 14f
            assertTrue(
                "Amount box width (${amtRun!!.bounds.width}) should be tight (~$expectedAmtWidth)",
                amtRun.bounds.width < expectedAmtWidth + 8f,
            )
            assertEquals(14f, amtRun.effectiveFontSizePt, 0.5f)
            assertEquals(9f, perRun!!.effectiveFontSizePt, 0.5f)
        } finally {
            doc.close()
        }
    }

    @Test
    fun `overlapping runs with identical font size color and baseline do not interleave`() {
        val doc = PDDocument()
        try {
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)

            val font = PDType1Font.HELVETICA
            val amount = "1418.36"
            val period = "Statement Period: 26 Nov 2026-25 Dec 2026"

            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(font, 12f)
                cs.newLineAtOffset(100f, 650f)
                cs.showText(amount)
                cs.endText()

                cs.beginText()
                cs.setFont(font, 12f)
                cs.newLineAtOffset(90f, 650f)
                cs.showText(period)
                cs.endText()
            }

            val runs = PdfTextInspector.inspectPage(doc, 0)
            assertEquals("Expected 2 unmerged overlapping runs, got: ${runs.map { it.text }}", 2, runs.size)
            assertTrue(runs.any { it.text == amount })
            assertTrue(runs.any { it.text == period })
        } finally {
            doc.close()
        }
    }

    @Test
    fun `out-of-order columns split on table gap and suppress whitespace invisible and duplicate boxes`() {
        val doc = PDDocument()
        try {
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)

            val font = PDType1Font.HELVETICA

            PDPageContentStream(doc, page).use { cs ->
                // Column 2 emitted BEFORE Column 1 on the exact same baseline
                cs.beginText()
                cs.setFont(font, 12f)
                cs.newLineAtOffset(260f, 700f)
                cs.showText("06 Jan 2027")
                cs.endText()

                cs.beginText()
                cs.setFont(font, 12f)
                cs.newLineAtOffset(60f, 700f)
                cs.showText("1418.36")
                cs.endText()

                // Single showText with large spaces simulating a table column gap
                cs.beginText()
                cs.setFont(font, 11f)
                cs.newLineAtOffset(60f, 660f)
                cs.showText("Total              Payable")
                cs.endText()

                // Whitespace-only text above the label (must NOT produce an empty blue box)
                cs.beginText()
                cs.setFont(font, 10f)
                cs.newLineAtOffset(60f, 725f)
                cs.showText("          ")
                cs.endText()

                // Invisible OCR layer text (RenderingMode.NEITHER) must be skipped
                cs.saveGraphicsState()
                cs.beginText()
                cs.setRenderingMode(RenderingMode.NEITHER)
                cs.setFont(font, 12f)
                cs.newLineAtOffset(60f, 620f)
                cs.showText("HIDDEN OCR TEXT")
                cs.endText()
                cs.restoreGraphicsState()

                // Fully transparent text (alpha = 0) must be skipped
                cs.saveGraphicsState()
                cs.setGraphicsStateParameters(PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = 0f })
                cs.beginText()
                cs.setFont(font, 12f)
                cs.newLineAtOffset(60f, 600f)
                cs.showText("TRANSPARENT TEXT")
                cs.endText()
                cs.restoreGraphicsState()

                // Fake-bold duplicate text drawn 0.2pt apart must collapse to one run
                cs.beginText()
                cs.setFont(font, 12f)
                cs.newLineAtOffset(60f, 560f)
                cs.showText("Pay via")
                cs.endText()
                cs.beginText()
                cs.setFont(font, 12f)
                cs.newLineAtOffset(60.2f, 560f)
                cs.showText("Pay via")
                cs.endText()

                // Adjacent words emitted out-of-order within normal word gap merge cleanly
                cs.beginText()
                cs.setFont(font, 12f)
                cs.newLineAtOffset(95f, 530f)
                cs.showText("World")
                cs.endText()
                cs.beginText()
                cs.setFont(font, 12f)
                cs.newLineAtOffset(60f, 530f)
                cs.showText("Hello")
                cs.endText()
            }

            val runs = PdfTextInspector.inspectPage(doc, 0)
            val texts = runs.map { it.text }

            // No empty/whitespace/hidden/transparent runs
            assertTrue("Unexpected blank run in $texts", runs.none { it.text.isBlank() })
            assertFalse("Hidden OCR run leaked: $texts", texts.any { it.contains("HIDDEN") })
            assertFalse("Transparent run leaked: $texts", texts.any { it.contains("TRANSPARENT") })

            // Row 1: out-of-order columns split and ordered left-to-right
            val row1 = runs.filter { it.baselineY in 695f..705f }
            assertEquals(listOf("1418.36", "06 Jan 2027"), row1.map { it.text })
            assertTrue(row1[0].bounds.right < row1[1].bounds.left)

            // Row 2: large space gap splits into two separate cell runs
            val row2 = runs.filter { it.baselineY in 655f..665f }
            assertEquals(listOf("Total", "Payable"), row2.map { it.text })

            // Fake-bold dedup
            val payVia = runs.filter { it.baselineY in 555f..565f }
            assertEquals(listOf("Pay via"), payVia.map { it.text })

            // Reverse-emitted adjacent words merge cleanly
            val helloWorld = runs.filter { it.baselineY in 525f..535f }
            assertEquals(listOf("Hello World"), helloWorld.map { it.text })
        } finally {
            doc.close()
        }
    }

    @Test
    fun `proportional font with bogus fixedPitch flag matches Sans instead of Mono`() {
        // Direct FontMatcherEngine unit check mirroring screenshot 2 ('RonBscRg' with fixedPitch=true)
        val result = FontMatcherEngine.match(
            FontMatchQuery(
                rawFontName = "ABCDEF+RonBscRg",
                textSample = "1418.36",
                isFixedPitchFlag = true,
                measuredIsFixedPitch = false,
                observedWidthPt = 50f,
                fontSizePt = 14f,
            ),
        )
        assertEquals("NotoSans-Regular", result.matchedFont.id)
        assertEquals(FontCategory.SANS_SERIF, result.category)
        assertTrue(result.reason.contains("fixedPitch overridden"))
        assertTrue(
            "Expected reasonable horizontalScale near 1.0, got ${result.horizontalScale}",
            result.horizontalScale in 0.90f..1.15f,
        )

        // Empirical width distribution classifier checks
        assertEquals(
            false,
            PdfTextInspector.classifyWidthDistribution(mapOf('.' to 0.25f, '1' to 0.45f, '8' to 0.56f, 'M' to 0.85f)),
        )
        assertEquals(
            true,
            PdfTextInspector.classifyWidthDistribution(
                mapOf('i' to 0.60f, '.' to 0.60f, 'a' to 0.60f, '0' to 0.60f, 'M' to 0.60f),
            ),
        )
        assertNull(PdfTextInspector.classifyWidthDistribution(mapOf('1' to 0.55f)))
    }

    @Test
    fun `inspectPage overrides bogus fixedPitch flag on proportional PDF font and preserves true Courier mono`() {
        val doc = PDDocument()
        try {
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)

            // Simulate a subsetted proportional font (Helvetica metrics) whose FontDescriptor wrongly sets FixedPitch
            val fakeMonoFont = PDType1Font.HELVETICA
            val trueMonoFont = PDType1Font.COURIER

            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(fakeMonoFont, 14f)
                cs.newLineAtOffset(72f, 720f)
                cs.showText("Pay 1418.36")
                cs.endText()

                cs.beginText()
                cs.setFont(trueMonoFont, 12f)
                cs.newLineAtOffset(72f, 680f)
                cs.showText("code.value = 8M")
                cs.endText()
            }

            // Flip FixedPitch flag bit (bit 1) on Helvetica's descriptor to simulate commercial subset font bug
            val origFixed = fakeMonoFont.fontDescriptor?.isFixedPitch ?: false
            fakeMonoFont.fontDescriptor?.isFixedPitch = true
            try {
                val runs = PdfTextInspector.inspectPage(doc, 0)
                val propRun = runs.first { it.text == "Pay 1418.36" }
                assertEquals(FontCategory.SANS_SERIF, propRun.fontMatch.category)
                assertFalse("Proportional font must not be flagged fixedPitch", propRun.isFixedPitch)

                val monoRun = runs.first { it.text == "code.value = 8M" }
                assertEquals(FontCategory.MONOSPACE, monoRun.fontMatch.category)
                assertTrue("True Courier font should stay fixedPitch", monoRun.isFixedPitch)
            } finally {
                fakeMonoFont.fontDescriptor?.isFixedPitch = origFixed
            }
        } finally {
            doc.close()
        }
    }

    @Test
    fun `PdfEditApplier replaces exact cell text preserving digits dates and neighboring columns`() = runTest {
        val src = tempFolder.newFile("invoice.pdf")
        val out = File(tempFolder.root, "invoice_edited.pdf")

        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 14f)
                cs.newLineAtOffset(72f, 700f)
                cs.showText("1418.36")
                cs.endText()

                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 14f)
                cs.newLineAtOffset(260f, 700f)
                cs.showText("06 Jan 2027")
                cs.endText()
            }
            doc.save(src)
        }

        val initialRuns = PDDocument.load(src).use { PdfTextInspector.inspectPage(it, 0) }
        val amountRun = initialRuns.first { it.text == "1418.36" }
        val dateRun = initialRuns.first { it.text == "06 Jan 2027" }

        val applier = PdfEditApplier(FontRegistry(context = null))
        val edits = listOf(
            ReplaceTextEdit(
                pageIndex = 0,
                bounds = amountRun.bounds,
                originalText = amountRun.text,
                newText = "2599.50",
                fontMatchId = amountRun.fontMatch.matchedFont.id,
                fontSizePt = amountRun.effectiveFontSizePt,
                textColorArgb = Color.BLACK,
                backgroundColorArgb = Color.WHITE,
            ),
            ReplaceTextEdit(
                pageIndex = 0,
                bounds = dateRun.bounds,
                originalText = dateRun.text,
                newText = "26 Nov 2026-25 Dec 2026",
                fontMatchId = dateRun.fontMatch.matchedFont.id,
                fontSizePt = dateRun.effectiveFontSizePt,
                textColorArgb = Color.BLACK,
                backgroundColorArgb = Color.WHITE,
            ),
        )
        applier.applyAndSave(src, edits, out)

        val editedRuns = PDDocument.load(out).use { PdfTextInspector.inspectPage(it, 0) }
        val editedTexts = editedRuns.map { it.text }
        assertTrue("Expected exact '2599.50' in $editedTexts", "2599.50" in editedTexts)
        assertTrue(
            "Expected exact '26 Nov 2026-25 Dec 2026' in $editedTexts",
            "26 Nov 2026-25 Dec 2026" in editedTexts,
        )

        // Also confirm editing with ₹ (U+20B9) succeeds cleanly on headless JVM without crashing
        // and preserves the exact numeric digits in order (on Android, HarfBuzz draws ₹ visually too).
        val rupeeOut = File(tempFolder.root, "invoice_rupee.pdf")
        applier.applyAndSave(
            src,
            listOf(
                ReplaceTextEdit(
                    pageIndex = 0,
                    bounds = amountRun.bounds,
                    originalText = amountRun.text,
                    newText = "₹ 1418.36",
                    fontMatchId = amountRun.fontMatch.matchedFont.id,
                    fontSizePt = amountRun.effectiveFontSizePt,
                    textColorArgb = Color.BLACK,
                    backgroundColorArgb = Color.WHITE,
                ),
            ),
            rupeeOut,
        )
        assertTrue(rupeeOut.exists() && rupeeOut.length() > 0L)
        val rupeeTexts = PDDocument.load(rupeeOut).use { PdfTextInspector.inspectPage(it, 0).map { r -> r.text } }
        assertTrue("Expected digits '1418.36' preserved in $rupeeTexts", rupeeTexts.any { it.contains("1418.36") })
    }
}
