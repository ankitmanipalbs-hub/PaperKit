package org.paperkit.core.pdf

import android.graphics.Color
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * End-to-end regression tests against the real multi-font Airtel bill PDF (read-only from
 * the local upload path; skipped gracefully in CI where the private PDF is absent).
 */
class BillRealPdfRegressionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val billFile = File("/home/antigravity/upload/4c084530-b429-47d0-8061-c26b48aee3e9/bill-5-am5n72.pdf")

    @Test
    fun `page 1 extracts clean labels and merged Rupee amount with proportional fonts`() {
        Assume.assumeTrue("Private test PDF not present at ${billFile.absolutePath}", billFile.exists())

        PDDocument.load(billFile).use { doc ->
            val page = doc.getPage(0)
            val allFonts = PdfEmbeddedFontSupport.collectPageFonts(page)
            val fontNames = allFonts.map { it.name }
            println("BILL_PAGE1_FONTS=$fontNames")

            assertTrue("Expected RonBscRg inside /Xf1 resources, got $fontNames", fontNames.any { it.contains("RonBscRg") })
            assertTrue("Expected RonBscBld inside /Xf1 resources, got $fontNames", fontNames.any { it.contains("RonBscBld") })
            assertTrue("Expected Tondo-Regular inside /Xf1 resources, got $fontNames", fontNames.any { it.contains("Tondo-Regular") })
            assertTrue("Expected Tondo-Bold inside /Xf1 resources, got $fontNames", fontNames.any { it.contains("Tondo-Bold") })

            val ronRg = PdfEmbeddedFontSupport.findEmbeddedFontByBaseName(page, "RonBscRg")
            val ronBld = PdfEmbeddedFontSupport.findEmbeddedFontByBaseName(page, "RonBscBld")
            val tondoReg = PdfEmbeddedFontSupport.findEmbeddedFontByBaseName(page, "Tondo-Regular")
            val tondoBold = PdfEmbeddedFontSupport.findEmbeddedFontByBaseName(page, "Tondo-Bold")
            assertNotNull(ronRg)
            assertNotNull(ronBld)
            assertNotNull(tondoReg)
            assertNotNull(tondoBold)

            assertTrue(PdfEmbeddedFontSupport.isLegacyRupeeFont(ronRg!!))
            assertTrue(PdfEmbeddedFontSupport.isLegacyRupeeFont(ronBld!!))
            assertFalse(PdfEmbeddedFontSupport.isLegacyRupeeFont(tondoReg!!))
            assertFalse(PdfEmbeddedFontSupport.isLegacyRupeeFont(tondoBold!!))

            assertTrue(PdfEmbeddedFontSupport.isFontBold(ronBld))
            assertFalse(PdfEmbeddedFontSupport.isFontBold(ronRg))
            assertTrue(PdfEmbeddedFontSupport.isFontBold(tondoBold))
            assertFalse(PdfEmbeddedFontSupport.isFontBold(tondoReg))

            assertEquals(false, PdfEmbeddedFontSupport.readTtfIsFixedPitch(ronRg))
            assertEquals(false, PdfEmbeddedFontSupport.readTtfIsFixedPitch(ronBld))
            assertEquals(false, PdfEmbeddedFontSupport.readTtfIsFixedPitch(tondoReg))
            assertEquals(false, PdfEmbeddedFontSupport.readTtfIsFixedPitch(tondoBold))

            val runs = PdfTextInspector.inspectPage(doc, 0)
            println("BILL_PAGE1_RUN_COUNT=${runs.size}")
            val keyKeywords = listOf("Total Amount", "Statement Period", "Statement Date", "1418.36", "Due Date")
            runs.filter { run -> keyKeywords.any { run.text.contains(it, ignoreCase = true) } || run.text.contains('₹') }
                .forEach { run ->
                    println(
                        "BILL_KEY_RUN text='${run.text}' font='${run.rawFontName}' " +
                            "size=${run.effectiveFontSizePt} fixed=${run.isFixedPitch} " +
                            "bold=${run.isBold} match='${run.fontMatch.matchedFont.id}' " +
                            "bounds=[${run.bounds.left},${run.bounds.bottom},${run.bounds.right},${run.bounds.top}]",
                    )
                }

            val texts = runs.map { it.text }
            assertFalse("No stray backtick should remain in $texts", texts.any { it.contains('`') })
            assertFalse("No interleaved '1e4nt1' text should appear in $texts", texts.any { it.contains("1e4nt1") })

            val totalPayable = runs.firstOrNull { it.text.contains("Total Amount Payable:") }
            val statementPeriod = runs.firstOrNull { it.text.contains("Statement Period:") }
            val statementDate = runs.firstOrNull { it.text.contains("Statement Date:") }
            val amountRun = runs.firstOrNull { it.text == "₹ 1418.36" }

            assertNotNull("Expected clean 'Total Amount Payable:' run in $texts", totalPayable)
            assertNotNull("Expected clean 'Statement Period:' run in $texts", statementPeriod)
            assertNotNull("Expected clean 'Statement Date:' run in $texts", statementDate)
            assertNotNull("Expected merged '₹ 1418.36' run in $texts", amountRun)

            for (run in listOf(totalPayable!!, statementPeriod!!, statementDate!!, amountRun!!)) {
                assertFalse("Run '${run.text}' must not be fixedPitch", run.isFixedPitch)
                assertFalse(
                    "Run '${run.text}' must not match NotoSansMono, got ${run.fontMatch.matchedFont.id}",
                    run.fontMatch.matchedFont.id.contains("NotoSansMono"),
                )
            }
            assertTrue("Amount run font should be Tondo-Bold, got ${amountRun.rawFontName}", amountRun.rawFontName.contains("Tondo-Bold"))
        }
    }

    @Test
    fun `replacing Rupee amount preserves exact embedded Tondo-Bold and RonBsc fonts`() = runTest {
        Assume.assumeTrue("Private test PDF not present at ${billFile.absolutePath}", billFile.exists())

        val (originalDirectFonts, amountRun) = PDDocument.load(billFile).use { doc ->
            val p0 = doc.getPage(0)
            val direct = p0.resources.fontNames.mapNotNull { p0.resources.getFont(it)?.name }
            val run = PdfTextInspector.inspectPage(doc, 0).first { it.text == "₹ 1418.36" }
            direct to run
        }

        val outFile = File(tempFolder.root, "bill_edited.pdf")
        val applier = PdfEditApplier(FontRegistry(context = null))
        applier.applyAndSave(
            sourcePdfFile = billFile,
            edits = listOf(
                ReplaceTextEdit(
                    pageIndex = 0,
                    bounds = amountRun.bounds,
                    originalText = amountRun.text,
                    newText = "₹ 2599.00",
                    fontMatchId = amountRun.fontMatch.matchedFont.id,
                    fontSizePt = amountRun.effectiveFontSizePt,
                    textColorArgb = amountRun.colorArgb,
                    backgroundColorArgb = Color.WHITE,
                    isBold = amountRun.isBold,
                    isItalic = amountRun.isItalic,
                    originalFontName = amountRun.rawFontName,
                    useOriginalPdfFont = true,
                ),
            ),
            outputFile = outFile,
        )

        assertTrue(outFile.exists() && outFile.length() > 0L)
        PDDocument.load(outFile).use { editedDoc ->
            val editedPage = editedDoc.getPage(0)
            val pageDirectFonts = editedPage.resources.fontNames.mapNotNull { editedPage.resources.getFont(it)?.name }
            val addedDirectFonts = pageDirectFonts - originalDirectFonts.toSet()
            println("BILL_ORIGINAL_PAGE_DIRECT_FONTS=$originalDirectFonts")
            println("BILL_EDITED_PAGE_DIRECT_FONTS=$pageDirectFonts")
            println("BILL_ADDED_PAGE_DIRECT_FONTS=$addedDirectFonts")

            assertTrue(
                "Expected Tondo-Bold reused directly on page resources, got $addedDirectFonts",
                addedDirectFonts.any { it.contains("Tondo-Bold") },
            )
            assertTrue(
                "Expected RonBsc* reused directly on page resources, got $addedDirectFonts",
                addedDirectFonts.any { it.contains("RonBsc") },
            )
            assertFalse(
                "Must NOT add fallback Helvetica to page resources, got $addedDirectFonts",
                addedDirectFonts.any { it.contains("Helvetica", ignoreCase = true) },
            )

            val editedRuns = PdfTextInspector.inspectPage(editedDoc, 0)
            val editedAmount = editedRuns.firstOrNull { it.text == "₹ 2599.00" }
            assertNotNull(
                "Expected clean '₹ 2599.00' after edit, got ${editedRuns.filter { it.text.contains("2599") || it.text.contains('₹') }.map { it.text }}",
                editedAmount,
            )
            assertTrue(
                "Edited amount should keep Tondo-Bold, got ${editedAmount!!.rawFontName}",
                editedAmount.rawFontName.contains("Tondo-Bold"),
            )
            assertFalse("Edited amount must not be fixedPitch", editedAmount.isFixedPitch)
            println(
                "BILL_EDITED_RUN text='${editedAmount.text}' font='${editedAmount.rawFontName}' " +
                    "size=${editedAmount.effectiveFontSizePt} fixed=${editedAmount.isFixedPitch} bold=${editedAmount.isBold}",
            )
        }
    }

    @Test
    fun `extractEmbeddedFontFile extracts valid TTF bytes for Tondo-Bold`() {
        Assume.assumeTrue("Private test PDF not present at ${billFile.absolutePath}", billFile.exists())

        val cacheDir = File(tempFolder.root, "font_cache")
        val ttfFile = PdfEmbeddedFontSupport.extractEmbeddedFontFile(
            pdfFile = billFile,
            pageIndex = 0,
            fontBaseName = "Tondo-Bold",
            outputDir = cacheDir,
        )
        assertNotNull("Expected extracted Tondo-Bold TTF file", ttfFile)
        assertTrue(ttfFile!!.exists() && ttfFile.extension == "ttf")
        val bytes = ttfFile.readBytes()
        assertTrue("Expected full Tondo-Bold TTF (>10KB), got ${bytes.size}", bytes.size > 10_000)
        // Verify TrueType sfnt header 0x00010000
        assertEquals(0x00.toByte(), bytes[0])
        assertEquals(0x01.toByte(), bytes[1])
        assertEquals(0x00.toByte(), bytes[2])
        assertEquals(0x00.toByte(), bytes[3])
        println("EXTRACTED_TTF=${ttfFile.name} size=${bytes.size}")
    }
}
