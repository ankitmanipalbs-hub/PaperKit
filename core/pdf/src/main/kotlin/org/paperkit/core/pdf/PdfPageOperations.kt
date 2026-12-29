package org.paperkit.core.pdf

import android.graphics.Bitmap
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.min

/**
 * Optional invisible OCR text line embedded over an image page in [PdfPageOperations.imagesToPdf]
 * so scanned PDFs remain searchable and text-selectable offline.
 */
data class SearchableTextLine(
    val text: String,
    /** Bounding box in source image pixel coordinates (`left`, `top`, `right`, `bottom`). */
    val leftPx: Float,
    val topPx: Float,
    val rightPx: Float,
    val bottomPx: Float,
)

/**
 * Page input for building a multi-page PDF from scanned images.
 */
data class ImagePageInput(
    val imageFile: File? = null,
    val bitmap: Bitmap? = null,
    val rotationDegrees: Int = 0,
    val ocrLines: List<SearchableTextLine> = emptyList(),
)

/**
 * Offline PDF structural operations powered by PdfBox-Android (Apache 2.0).
 */
object PdfPageOperations {

    private const val MAX_IMAGE_DECODE_DIM_PX = 3200

    private fun requireValidPdfFile(file: File, label: String = "Input PDF") {
        require(file.exists()) { "$label does not exist: ${file.absolutePath}" }
        require(file.length() > 0L) { "$label is empty: ${file.absolutePath}" }
    }

    /**
     * Merges multiple PDF files sequentially into [outputFile].
     */
    suspend fun mergePdfs(
        inputFiles: List<File>,
        outputFile: File,
    ): File = withContext(Dispatchers.IO) {
        require(inputFiles.isNotEmpty()) { "At least one input PDF is required to merge." }
        outputFile.parentFile?.mkdirs()

        val merger = PDFMergerUtility()
        inputFiles.forEach { file ->
            requireValidPdfFile(file)
            merger.addSource(file)
        }
        PdfIoUtils.saveAtomically(outputFile) { tmp ->
            merger.destinationFileName = tmp.absolutePath
            merger.mergeDocuments(MemoryUsageSetting.setupTempFileOnly())
        }
        outputFile
    }

    /**
     * Splits [inputFile] by 1-based page range specs such as `["1-3", "4-5", "6"]`.
     * Writes each range into [outputDir] and returns the created PDF files.
     */
    suspend fun splitByRanges(
        inputFile: File,
        ranges: List<String>,
        outputDir: File,
        baseName: String = inputFile.nameWithoutExtension,
    ): List<File> = withContext(Dispatchers.IO) {
        requireValidPdfFile(inputFile)
        outputDir.mkdirs()
        PDDocument.load(inputFile, MemoryUsageSetting.setupTempFileOnly()).use { source ->
            val totalPages = source.numberOfPages
            val outputs = mutableListOf<File>()
            ranges.forEachIndexed { idx, spec ->
                currentCoroutineContext().ensureActive()
                val pageIndices = parsePageRange(spec, totalPages)
                if (pageIndices.isEmpty()) return@forEachIndexed
                val outFile = File(outputDir, "${baseName}_part${idx + 1}.pdf")
                PdfIoUtils.saveAtomically(outFile) { tmp ->
                    PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { target ->
                        for (pIdx in pageIndices) {
                            target.importPage(source.getPage(pIdx))
                        }
                        target.save(tmp)
                    }
                }
                outputs.add(outFile)
            }
            outputs
        }
    }

    /**
     * Extracts 0-based [pageIndices] in the supplied order into [outputFile].
     */
    suspend fun extractPages(
        inputFile: File,
        pageIndices: List<Int>,
        outputFile: File,
    ): File = withContext(Dispatchers.IO) {
        requireValidPdfFile(inputFile)
        require(pageIndices.isNotEmpty()) { "Select at least one page to extract." }
        outputFile.parentFile?.mkdirs()
        PdfIoUtils.saveAtomically(outputFile) { tmp ->
            PDDocument.load(inputFile, MemoryUsageSetting.setupTempFileOnly()).use { source ->
                PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { target ->
                    for (index in pageIndices) {
                        require(index in 0 until source.numberOfPages) {
                            "Page index $index out of range (0..${source.numberOfPages - 1})"
                        }
                        target.importPage(source.getPage(index))
                    }
                    target.save(tmp)
                }
            }
        }
        outputFile
    }

    /**
     * Reorders pages according to the 0-based permutation [newOrder] into [outputFile].
     */
    suspend fun reorderPages(
        inputFile: File,
        newOrder: List<Int>,
        outputFile: File,
    ): File = withContext(Dispatchers.IO) {
        requireValidPdfFile(inputFile)
        require(newOrder.isNotEmpty()) { "Page order must not be empty." }
        outputFile.parentFile?.mkdirs()
        PdfIoUtils.saveAtomically(outputFile) { tmp ->
            PDDocument.load(inputFile, MemoryUsageSetting.setupTempFileOnly()).use { source ->
                val pageCount = source.numberOfPages
                val expected = (0 until pageCount).toSet()
                require(newOrder.size == pageCount && newOrder.toSet() == expected) {
                    "newOrder must be a valid permutation of 0..${pageCount - 1}, got $newOrder"
                }
                PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { target ->
                    for (index in newOrder) {
                        target.importPage(source.getPage(index))
                    }
                    target.save(tmp)
                }
            }
        }
        outputFile
    }

    /**
     * Rotates the selected 0-based pages (or all pages if [pageIndices] is empty)
     * by [degreesDelta] (must be a multiple of 90, e.g., 90, 180, or 270 clockwise).
     */
    suspend fun rotatePages(
        inputFile: File,
        degreesDelta: Int,
        outputFile: File,
        pageIndices: Set<Int> = emptySet(),
    ): File = withContext(Dispatchers.IO) {
        requireValidPdfFile(inputFile)
        require(degreesDelta % 90 == 0) {
            "degreesDelta must be a multiple of 90, got $degreesDelta"
        }
        outputFile.parentFile?.mkdirs()
        PdfIoUtils.saveAtomically(outputFile) { tmp ->
            PDDocument.load(inputFile, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                val targets = if (pageIndices.isEmpty()) 0 until doc.numberOfPages else pageIndices
                for (index in targets) {
                    require(index in 0 until doc.numberOfPages) {
                        "Page index $index out of range (0..${doc.numberOfPages - 1})"
                    }
                    val page = doc.getPage(index)
                    val normalized = ((page.rotation + degreesDelta) % 360 + 360) % 360
                    page.rotation = normalized
                }
                doc.save(tmp)
            }
        }
        outputFile
    }

    /**
     * Deletes the specified 0-based [pageIndicesToDelete] and writes the result to [outputFile].
     */
    suspend fun deletePages(
        inputFile: File,
        pageIndicesToDelete: Set<Int>,
        outputFile: File,
    ): File = withContext(Dispatchers.IO) {
        requireValidPdfFile(inputFile)
        outputFile.parentFile?.mkdirs()
        PdfIoUtils.saveAtomically(outputFile) { tmp ->
            PDDocument.load(inputFile, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                val remaining = (0 until doc.numberOfPages).filterNot { it in pageIndicesToDelete }
                require(remaining.isNotEmpty()) { "Cannot delete every page from a PDF." }
                PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { target ->
                    for (index in remaining) {
                        target.importPage(doc.getPage(index))
                    }
                    target.save(tmp)
                }
            }
        }
        outputFile
    }

    /**
     * Duplicates the 0-based [pageIndex] immediately after itself and saves to [outputFile].
     */
    suspend fun duplicatePage(
        inputFile: File,
        pageIndex: Int,
        outputFile: File,
    ): File = withContext(Dispatchers.IO) {
        requireValidPdfFile(inputFile)
        outputFile.parentFile?.mkdirs()
        PdfIoUtils.saveAtomically(outputFile) { tmp ->
            PDDocument.load(inputFile, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                require(pageIndex in 0 until doc.numberOfPages) {
                    "Page index $pageIndex out of range (0..${doc.numberOfPages - 1})"
                }
                PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { target ->
                    for (i in 0 until doc.numberOfPages) {
                        target.importPage(doc.getPage(i))
                        if (i == pageIndex) {
                            target.importPage(doc.getPage(i))
                        }
                    }
                    target.save(tmp)
                }
            }
        }
        outputFile
    }

    /**
     * Inserts all pages from [insertPdfFile] into [inputFile] at 0-based position
     * [insertAtIndex] (appending if beyond end) and saves to [outputFile].
     */
    suspend fun insertPdfPages(
        inputFile: File,
        insertPdfFile: File,
        insertAtIndex: Int,
        outputFile: File,
    ): File = withContext(Dispatchers.IO) {
        requireValidPdfFile(inputFile)
        requireValidPdfFile(insertPdfFile, "Insert PDF")
        outputFile.parentFile?.mkdirs()
        PdfIoUtils.saveAtomically(outputFile) { tmp ->
            PDDocument.load(inputFile, MemoryUsageSetting.setupTempFileOnly()).use { base ->
                PDDocument.load(insertPdfFile, MemoryUsageSetting.setupTempFileOnly()).use { extra ->
                    PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { target ->
                        val clampedPos = insertAtIndex.coerceIn(0, base.numberOfPages)
                        for (i in 0 until clampedPos) {
                            target.importPage(base.getPage(i))
                        }
                        for (j in 0 until extra.numberOfPages) {
                            target.importPage(extra.getPage(j))
                        }
                        for (i in clampedPos until base.numberOfPages) {
                            target.importPage(base.getPage(i))
                        }
                        target.save(tmp)
                    }
                }
            }
        }
        outputFile
    }

    /**
     * Converts one or more scanned images into a multi-page PDF at [outputFile].
     *
     * Supports optional invisible searchable OCR text layers (`RenderingMode.NEITHER`)
     * so exported scans can be searched and selected offline.
     */
    suspend fun imagesToPdf(
        pages: List<ImagePageInput>,
        outputFile: File,
        pageSize: PDRectangle = PDRectangle.A4,
        marginPt: Float = 0f,
        jpegQuality: Float = 0.85f,
        fitImageToPage: Boolean = true,
        fontRegistry: FontRegistry? = null,
    ): File = withContext(Dispatchers.IO) {
        require(pages.isNotEmpty()) { "At least one image page is required." }
        outputFile.parentFile?.mkdirs()

        val ctx = currentCoroutineContext()
        PdfIoUtils.saveAtomically(outputFile) { tmp ->
            PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                val fontCache = mutableMapOf<String, PDFont>()
                var addedPages = 0

                for (input in pages) {
                    ctx.ensureActive()
                    val ownedBitmap: Bitmap?
                    val bitmap = when {
                        input.bitmap != null -> {
                            ownedBitmap = null
                            input.bitmap
                        }
                        input.imageFile != null -> {
                            val decoded = PdfIoUtils.decodeBitmapBounded(
                                file = input.imageFile,
                                maxDimensionPx = MAX_IMAGE_DECODE_DIM_PX,
                                applyExifOrientation = true,
                            ) ?: continue
                            ownedBitmap = decoded
                            decoded
                        }
                        else -> continue
                    }

                    try {
                        val imgW = bitmap.width.toFloat().coerceAtLeast(1f)
                        val imgH = bitmap.height.toFloat().coerceAtLeast(1f)

                        // Match orientation cleanly when fitting to standard page sizes
                        val isLandscapeImage = imgW > imgH
                        val rect = if (fitImageToPage) {
                            val isLandscapePage = pageSize.width > pageSize.height
                            if (isLandscapeImage != isLandscapePage) {
                                PDRectangle(pageSize.height, pageSize.width)
                            } else {
                                pageSize
                            }
                        } else {
                            PDRectangle(imgW * 72f / 150f, imgH * 72f / 150f)
                        }

                        val page = PDPage(rect)
                        if (input.rotationDegrees != 0) {
                            page.rotation = ((input.rotationDegrees % 360) + 360) % 360
                        }
                        doc.addPage(page)
                        addedPages++

                        val maxSafeMargin = ((min(rect.width, rect.height) - 1f) * 0.5f).coerceAtLeast(0f)
                        val safeMargin = marginPt.coerceIn(0f, maxSafeMargin)
                        val availW = (rect.width - safeMargin * 2f).coerceAtLeast(1f)
                        val availH = (rect.height - safeMargin * 2f).coerceAtLeast(1f)
                        val scale = min(availW / imgW, availH / imgH)
                        val drawW = imgW * scale
                        val drawH = imgH * scale
                        val drawX = safeMargin + (availW - drawW) * 0.5f
                        val drawY = safeMargin + (availH - drawH) * 0.5f

                        val pdImage = if (bitmap.hasAlpha()) {
                            LosslessFactory.createFromImage(doc, bitmap)
                        } else {
                            JPEGFactory.createFromImage(doc, bitmap, jpegQuality.coerceIn(0.2f, 0.98f))
                        }

                        PDPageContentStream(doc, page).use { stream ->
                            stream.drawImage(pdImage, drawX, drawY, drawW, drawH)

                            // Optional invisible searchable OCR text layer
                            if (input.ocrLines.isNotEmpty()) {
                                writeInvisibleSearchLayer(
                                    doc = doc,
                                    stream = stream,
                                    ocrLines = input.ocrLines,
                                    drawX = drawX,
                                    drawY = drawY,
                                    drawW = drawW,
                                    drawH = drawH,
                                    imgW = imgW,
                                    imgH = imgH,
                                    fontRegistry = fontRegistry,
                                    fontCache = fontCache,
                                )
                            }
                        }
                    } finally {
                        ownedBitmap?.recycle()
                    }
                }
                check(addedPages > 0) {
                    "No valid image pages could be decoded to create the PDF."
                }
                doc.save(tmp)
            }
        }
        outputFile
    }

    private fun writeInvisibleSearchLayer(
        doc: PDDocument,
        stream: PDPageContentStream,
        ocrLines: List<SearchableTextLine>,
        drawX: Float,
        drawY: Float,
        drawW: Float,
        drawH: Float,
        imgW: Float,
        imgH: Float,
        fontRegistry: FontRegistry?,
        fontCache: MutableMap<String, PDFont>,
    ) {
        val sx = drawW / imgW
        val sy = drawH / imgH
        val baseFont: PDFont = PDType1Font.HELVETICA

        stream.beginText()
        stream.setRenderingMode(RenderingMode.NEITHER)

        for (line in ocrLines) {
            val rawText = line.text.replace('\n', ' ').trim()
            if (rawText.isEmpty()) continue

            // Detect script & select Unicode font BEFORE stripping unsupported Type1 characters
            val script = FontMatcherEngine.detectScript(rawText)
            val pdfFont: PDFont = if (script != PdfScript.LATIN && fontRegistry != null) {
                val match = fontRegistry.match(FontMatchQuery(textSample = rawText, script = script))
                fontCache.getOrPut(match.matchedFont.id) {
                    fontRegistry.loadPdfFont(doc, match.matchedFont)
                }
            } else {
                baseFont
            }

            val targetText = if (pdfFont is PDType1Font) {
                stripUnsupportedType1Chars(rawText)
            } else {
                rawText
            }
            if (targetText.isBlank()) continue

            val boxH = ((line.bottomPx - line.topPx) * sy).coerceAtLeast(4f)
            val boxW = ((line.rightPx - line.leftPx) * sx).coerceAtLeast(4f)
            val pdfX = drawX + line.leftPx * sx
            // Image Y grows downward; PDF Y grows upward
            val pdfY = drawY + drawH - line.bottomPx * sy + boxH * 0.15f
            val fontSize = (boxH * 0.85f).coerceIn(4f, 72f)

            try {
                stream.setFont(pdfFont, fontSize)
                val textWidth = try {
                    (pdfFont.getStringWidth(targetText) / 1000f) * fontSize
                } catch (_: Throwable) {
                    boxW
                }
                val hScale = if (textWidth > 1f) ((boxW / textWidth) * 100f).coerceIn(30f, 250f) else 100f
                stream.setHorizontalScaling(hScale)
                // Use absolute text matrix so an exception on one line never shifts subsequent lines
                stream.setTextMatrix(Matrix.getTranslateInstance(pdfX, pdfY))
                stream.showText(targetText)
            } catch (_: Throwable) {
                // Skip unencodable glyph sequence without corrupting PDF export
            }
        }
        stream.setHorizontalScaling(100f)
        stream.endText()
    }

    /**
     * Parses 1-based range strings such as `"1-3, 5, 7-9"` into 0-based sorted distinct indices.
     * Malformed tokens (such as `"3-1"`, `"0"`, `"1-abc"`, `"1-2-5"`, or out-of-range values)
     * are strictly rejected and ignored.
     */
    fun parsePageRange(spec: String, totalPages: Int): List<Int> {
        if (totalPages <= 0) return emptyList()
        val result = sortedSetOf<Int>()
        for (token in spec.split(',', ';')) {
            val part = token.trim()
            if (part.isEmpty()) continue
            if (part.contains('-')) {
                val bounds = part.split('-')
                if (bounds.size != 2) continue
                val startStr = bounds[0].trim()
                val endStr = bounds[1].trim()
                if (startStr.isEmpty() || endStr.isEmpty()) continue
                val start = startStr.toIntOrNull() ?: continue
                val end = endStr.toIntOrNull() ?: continue
                if (start < 1 || end < start || end > totalPages) continue
                for (p in start..end) {
                    result.add(p - 1)
                }
            } else {
                val page = part.toIntOrNull() ?: continue
                if (page in 1..totalPages) result.add(page - 1)
            }
        }
        return result.toList()
    }

    private fun stripUnsupportedType1Chars(text: String): String =
        buildString(text.length) {
            for (ch in text) {
                if (ch.code in 0x20..0x7E) append(ch)
                else if (ch.isWhitespace()) append(' ')
            }
        }.trim()
}
