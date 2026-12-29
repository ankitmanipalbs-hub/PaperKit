package org.paperkit.core.pdf

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PdfCompressorConfigTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createBlankPdf(name: String): File {
        val file = tempFolder.newFile(name)
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            doc.save(file)
        }
        return file
    }

    @Test
    fun `presets step down DPI and quality monotonically`() {
        val low = PdfCompressionConfig.fromPreset(CompressionPreset.LOW)
        val rec = PdfCompressionConfig.fromPreset(CompressionPreset.RECOMMENDED)
        val ext = PdfCompressionConfig.fromPreset(CompressionPreset.EXTREME)

        assertTrue(low.targetDpi > rec.targetDpi)
        assertTrue(rec.targetDpi > ext.targetDpi)
        assertTrue(low.jpegQuality > rec.jpegQuality)
        assertTrue(rec.jpegQuality > ext.jpegQuality)
        assertEquals(false, low.allowRasterFlatten)
        assertEquals(false, rec.allowRasterFlatten)
        assertEquals(false, ext.allowRasterFlatten)
    }

    @Test
    fun `computeTargetDimensions downsamples oversized image and never upscales small image`() {
        // Rendered at 144pt x 144pt (= 2in x 2in). At 150 DPI -> target 300x300
        val (w1, h1) = PdfCompressionPlanner.computeTargetDimensions(
            imageWidthPx = 1200,
            imageHeightPx = 1200,
            renderedWidthPt = 144f,
            renderedHeightPt = 144f,
            targetDpi = 150,
        )
        assertEquals(300, w1)
        assertEquals(300, h1)

        // Small image already below target DPI -> untouched
        val (w2, h2) = PdfCompressionPlanner.computeTargetDimensions(
            imageWidthPx = 180,
            imageHeightPx = 120,
            renderedWidthPt = 144f,
            renderedHeightPt = 96f,
            targetDpi = 150,
        )
        assertEquals(180, w2)
        assertEquals(120, h2)
    }

    @Test
    fun `binarySearchQuality converges to highest quality under target size`() {
        // Monotonic synthetic size function: size = quality * 10_000 bytes
        val (bestQ, bestSize) = PdfCompressionPlanner.binarySearchQuality(
            targetBytes = 550_000L,
            minQuality = 15,
            maxQuality = 90,
            evaluateSizeBytes = { q -> q * 10_000L },
        )
        assertEquals(55, bestQ)
        assertEquals(550_000L, bestSize)
    }

    @Test
    fun `target size ladder respects maxSearchIterations and honors lower requested DPI`() {
        val ladder = PdfCompressionPlanner.buildTargetSizeLadder(
            PdfCompressionConfig(targetDpi = 180, maxSearchIterations = 4),
        )
        assertEquals(4, ladder.size)
        assertTrue(ladder.first().dpi >= ladder.last().dpi)

        val lowDpiLadder = PdfCompressionPlanner.buildTargetSizeLadder(
            PdfCompressionConfig(targetDpi = 100, jpegQuality = 50, maxSearchIterations = 7),
        )
        assertEquals(100, lowDpiLadder.first().dpi)
        assertEquals(50, lowDpiLadder.first().jpegQuality)
        assertTrue(lowDpiLadder.all { it.dpi <= 100 })
        assertTrue(lowDpiLadder.last().grayscale)
    }

    @Test
    fun `PdfCompressor never bloats output beyond original in preset or target-size mode`() = runTest {
        val input = createBlankPdf("tiny.pdf")
        val inputSize = input.length()
        val compressor = PdfCompressor(tempDir = tempFolder.root)

        // 1. Preset mode on an already-minimal blank PDF
        val presetOut = File(tempFolder.root, "preset_out.pdf")
        val presetRes = compressor.compress(
            inputFile = input,
            outputFile = presetOut,
            config = PdfCompressionConfig.fromPreset(CompressionPreset.RECOMMENDED),
        )
        assertTrue(presetOut.length() <= inputSize)
        assertEquals(presetOut.length(), presetRes.compressedSizeBytes)
        if (presetOut.length() == inputSize) {
            assertFalse(presetRes.wasShrunk)
            assertNotNull(presetRes.warningMessage)
        }

        // 2. Target-size mode with generous target larger than input -> keeps original untouched
        val generousOut = File(tempFolder.root, "generous_out.pdf")
        val generousRes = compressor.compress(
            inputFile = input,
            outputFile = generousOut,
            config = PdfCompressionConfig(targetSizeBytes = inputSize * 10L),
        )
        assertEquals(inputSize, generousOut.length())
        assertTrue(generousRes.reachedTargetSize)
        assertFalse(generousRes.wasShrunk)
        assertNotNull(generousRes.warningMessage)

        // 3. Target-size mode with impossibly small target -> never bloats above original
        val tinyOut = File(tempFolder.root, "tiny_out.pdf")
        val tinyRes = compressor.compress(
            inputFile = input,
            outputFile = tinyOut,
            config = PdfCompressionConfig(targetSizeBytes = 10L, maxSearchIterations = 7),
        )
        assertTrue(tinyOut.length() <= inputSize)
        assertFalse(tinyRes.reachedTargetSize)
        assertNotNull(tinyRes.warningMessage)
    }
}
