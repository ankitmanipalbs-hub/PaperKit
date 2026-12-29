package org.paperkit.core.pdf

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PdfBoxSyntheticTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createBlankPdf(name: String, pageCount: Int): File {
        val file = tempFolder.newFile(name)
        PDDocument().use { doc ->
            repeat(pageCount) {
                doc.addPage(PDPage(PDRectangle.A4))
            }
            doc.save(file)
        }
        return file
    }

    @Test
    fun `parsePageRange handles singles ranges duplicates and bounds`() {
        assertEquals(
            listOf(0, 1, 2, 4, 6, 7),
            PdfPageOperations.parsePageRange("1-3, 5, 7-8, 3, 99", totalPages = 8),
        )
        assertEquals(emptyList<Int>(), PdfPageOperations.parsePageRange("abc", totalPages = 5))
    }

    @Test
    fun `extract rotate duplicate insert and delete synthetic PDF pages`() = runTest {
        val source = createBlankPdf("src.pdf", pageCount = 3)
        val extra = createBlankPdf("extra.pdf", pageCount = 1)

        val rotated = File(tempFolder.root, "rotated.pdf")
        PdfPageOperations.rotatePages(source, 90, rotated, pageIndices = setOf(1))
        PDDocument.load(rotated).use { doc ->
            assertEquals(3, doc.numberOfPages)
            assertEquals(0, doc.getPage(0).rotation)
            assertEquals(90, doc.getPage(1).rotation)
            assertEquals(0, doc.getPage(2).rotation)
        }

        val duped = File(tempFolder.root, "duped.pdf")
        PdfPageOperations.duplicatePage(rotated, pageIndex = 1, outputFile = duped)
        PDDocument.load(duped).use { doc ->
            assertEquals(4, doc.numberOfPages)
            assertEquals(90, doc.getPage(1).rotation)
            assertEquals(90, doc.getPage(2).rotation)
        }

        val inserted = File(tempFolder.root, "inserted.pdf")
        PdfPageOperations.insertPdfPages(duped, extra, insertAtIndex = 0, outputFile = inserted)
        PDDocument.load(inserted).use { doc ->
            assertEquals(5, doc.numberOfPages)
        }

        val deleted = File(tempFolder.root, "deleted.pdf")
        PdfPageOperations.deletePages(inserted, pageIndicesToDelete = setOf(0, 4), outputFile = deleted)
        PDDocument.load(deleted).use { doc ->
            assertEquals(3, doc.numberOfPages)
            assertTrue(deleted.length() > 0L)
        }
    }

    @Test
    fun `parsePageRange strictly rejects malformed tokens and returns sorted indices`() {
        assertEquals(emptyList<Int>(), PdfPageOperations.parsePageRange("3-1", totalPages = 5))
        assertEquals(emptyList<Int>(), PdfPageOperations.parsePageRange("0", totalPages = 5))
        assertEquals(emptyList<Int>(), PdfPageOperations.parsePageRange("0-2", totalPages = 5))
        assertEquals(emptyList<Int>(), PdfPageOperations.parsePageRange("1-abc", totalPages = 5))
        assertEquals(emptyList<Int>(), PdfPageOperations.parsePageRange("1-2-5", totalPages = 5))
        assertEquals(emptyList<Int>(), PdfPageOperations.parsePageRange("1-", totalPages = 5))
        assertEquals(emptyList<Int>(), PdfPageOperations.parsePageRange("-3", totalPages = 5))
        assertEquals(emptyList<Int>(), PdfPageOperations.parsePageRange("1-99", totalPages = 5))
        assertEquals(
            listOf(0, 1, 4),
            PdfPageOperations.parsePageRange("5, 1-2, 3-1, 0, 1-abc", totalPages = 5),
        )
    }

    @Test
    fun `reorderPages validates permutation and rotatePages validates delta and bounds`() = runTest {
        val source = createBlankPdf("perm.pdf", pageCount = 3)
        val reordered = File(tempFolder.root, "reordered.pdf")

        PdfPageOperations.reorderPages(source, listOf(2, 0, 1), reordered)
        PDDocument.load(reordered).use { doc ->
            assertEquals(3, doc.numberOfPages)
        }

        val badOrders = listOf(
            listOf(0, 0, 1), // duplicate
            listOf(0, 1),    // missing
            listOf(0, 1, 3), // out of bounds
        )
        for (bad in badOrders) {
            val threw = try {
                PdfPageOperations.reorderPages(source, bad, reordered)
                false
            } catch (_: IllegalArgumentException) {
                true
            }
            assertTrue("Expected IllegalArgumentException for order $bad", threw)
        }

        val badDelta = try {
            PdfPageOperations.rotatePages(source, 45, reordered)
            false
        } catch (_: IllegalArgumentException) {
            true
        }
        assertTrue("Expected IllegalArgumentException for non-90 multiple", badDelta)

        val badIdx = try {
            PdfPageOperations.rotatePages(source, 90, reordered, pageIndices = setOf(9))
            false
        } catch (_: IllegalArgumentException) {
            true
        }
        assertTrue("Expected IllegalArgumentException for out-of-bounds index", badIdx)

        // Same-file atomic overwrite must not corrupt input
        PdfPageOperations.rotatePages(source, 90, source, pageIndices = setOf(0))
        PDDocument.load(source).use { doc ->
            assertEquals(3, doc.numberOfPages)
            assertEquals(90, doc.getPage(0).rotation)
        }

        // mergePdfs with temp-file memory setting
        val extra = createBlankPdf("merge_extra.pdf", pageCount = 2)
        val merged = File(tempFolder.root, "merged.pdf")
        PdfPageOperations.mergePdfs(listOf(source, extra), merged)
        PDDocument.load(merged).use { doc ->
            assertEquals(5, doc.numberOfPages)
        }
    }

    @Test
    fun `PdfPageGeometry maps rotated and offset CropBox display corners into raw space`() {
        val crop = PDRectangle(10f, 20f, 200f, 100f) // llx=10, lly=20, urx=210, ury=120 (w=200, h=100)

        fun apply(m: com.tom_roush.pdfbox.util.Matrix, x: Float, y: Float): Pair<Float, Float> {
            val rx = m.scaleX * x + m.shearX * y + m.translateX
            val ry = m.shearY * x + m.scaleY * y + m.translateY
            return rx to ry
        }

        // 0°: (0,0)->(llx,lly), (200,100)->(urx,ury)
        assertEquals(200f to 100f, PdfPageGeometry.displaySize(crop, 0))
        val m0 = PdfPageGeometry.displayToRawMatrix(crop, 0)
        assertEquals(10f, apply(m0, 0f, 0f).first, 0.01f)
        assertEquals(20f, apply(m0, 0f, 0f).second, 0.01f)
        assertEquals(210f, apply(m0, 200f, 100f).first, 0.01f)
        assertEquals(120f, apply(m0, 200f, 100f).second, 0.01f)

        // 90° CW: displaySize=(100,200), (0,0)->(urx,lly)=(210,20), (100,0)->(210,120), (0,200)->(10,20)
        assertEquals(100f to 200f, PdfPageGeometry.displaySize(crop, 90))
        val m90 = PdfPageGeometry.displayToRawMatrix(crop, 90)
        assertEquals(210f, apply(m90, 0f, 0f).first, 0.01f)
        assertEquals(20f, apply(m90, 0f, 0f).second, 0.01f)
        assertEquals(210f, apply(m90, 100f, 0f).first, 0.01f)
        assertEquals(120f, apply(m90, 100f, 0f).second, 0.01f)
        assertEquals(10f, apply(m90, 0f, 200f).first, 0.01f)
        assertEquals(20f, apply(m90, 0f, 200f).second, 0.01f)

        // 180°: (0,0)->(urx,ury)=(210,120), (200,100)->(10,20)
        assertEquals(200f to 100f, PdfPageGeometry.displaySize(crop, 180))
        val m180 = PdfPageGeometry.displayToRawMatrix(crop, 180)
        assertEquals(210f, apply(m180, 0f, 0f).first, 0.01f)
        assertEquals(120f, apply(m180, 0f, 0f).second, 0.01f)
        assertEquals(10f, apply(m180, 200f, 100f).first, 0.01f)
        assertEquals(20f, apply(m180, 200f, 100f).second, 0.01f)

        // 270° CW: displaySize=(100,200), (0,0)->(llx,ury)=(10,120), (100,0)->(10,20), (0,200)->(210,120)
        assertEquals(100f to 200f, PdfPageGeometry.displaySize(crop, 270))
        val m270 = PdfPageGeometry.displayToRawMatrix(crop, 270)
        assertEquals(10f, apply(m270, 0f, 0f).first, 0.01f)
        assertEquals(120f, apply(m270, 0f, 0f).second, 0.01f)
        assertEquals(10f, apply(m270, 100f, 0f).first, 0.01f)
        assertEquals(20f, apply(m270, 100f, 0f).second, 0.01f)
        assertEquals(210f, apply(m270, 0f, 200f).first, 0.01f)
        assertEquals(120f, apply(m270, 0f, 200f).second, 0.01f)
    }

    @Test
    fun `PdfRendererPool computeCappedDimensions preserves aspect ratio`() {
        val (w, h) = PdfRendererPool.computeCappedDimensions(8192f, 4096f, maxDimensionPx = 4096)
        assertEquals(4096, w)
        assertEquals(2048, h)

        val (w2, h2) = PdfRendererPool.computeCappedDimensions(1000f, 6000f, maxDimensionPx = 4096)
        assertEquals(683, w2)
        assertEquals(4096, h2)
    }
}
