package org.paperkit.core.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Thread-safe [PdfRenderer] pool with a memory-bounded LRU bitmap cache.
 *
 * `android.graphics.pdf.PdfRenderer` is strictly single-threaded per document;
 * every open/render/cache/close operation is serialized by a coroutine [Mutex].
 */
class PdfRendererPool(
    maxCacheKilobytes: Int = (Runtime.getRuntime().maxMemory() / 1024L / 8L)
        .toInt()
        .coerceIn(8 * 1024, 64 * 1024),
) : Closeable {

    private val mutex = Mutex()
    @Volatile
    private var closed = false
    private var openPath: String? = null
    private var openLastModified: Long = -1L
    private var openLength: Long = -1L
    private var descriptor: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null

    private val bitmapCache = object : LruCache<String, Bitmap>(maxCacheKilobytes) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.byteCount / 1024).coerceAtLeast(1)
    }

    /**
     * Returns the number of pages in [pdfFile].
     */
    suspend fun getPageCount(pdfFile: File): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            check(!closed) { "PdfRendererPool is closed." }
            ensureOpenedLocked(pdfFile).pageCount
        }
    }

    /**
     * Returns the page dimensions in PDF points (1 pt = 1/72 in) for [pageIndex].
     */
    suspend fun getPageSizePt(pdfFile: File, pageIndex: Int): Pair<Float, Float> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                check(!closed) { "PdfRendererPool is closed." }
                val r = ensureOpenedLocked(pdfFile)
                require(pageIndex in 0 until r.pageCount) {
                    "Page index $pageIndex out of bounds (count=${r.pageCount})"
                }
                r.openPage(pageIndex).use { page ->
                    page.width.toFloat() to page.height.toFloat()
                }
            }
        }

    /**
     * Renders [pageIndex] of [pdfFile] at [dpi] (relative to 72pt PDF units).
     * Results are cached when [useCache] is true and rendered dimensions are ≤ 2048 px.
     */
    suspend fun renderPage(
        pdfFile: File,
        pageIndex: Int,
        dpi: Int = 150,
        backgroundColor: Int = Color.WHITE,
        useCache: Boolean = true,
        forPrint: Boolean = false,
    ): Bitmap = withContext(Dispatchers.IO) {
        val canonical = canonicalPathOf(pdfFile)
        val stamp = pdfFile.lastModified()
        val length = pdfFile.length()
        val key = "$canonical:$stamp:$length:$pageIndex:$dpi:$backgroundColor:$forPrint"

        mutex.withLock {
            check(!closed) { "PdfRendererPool is closed." }
            if (useCache) {
                bitmapCache.get(key)?.let { cached ->
                    if (!cached.isRecycled) return@withLock cached
                }
            }

            val r = ensureOpenedLocked(pdfFile, canonical, stamp, length)
            require(pageIndex in 0 until r.pageCount) {
                "Page index $pageIndex out of bounds (count=${r.pageCount})"
            }
            val rendered = r.openPage(pageIndex).use { page ->
                val scale = (dpi / 72f).coerceIn(0.2f, 8.0f)
                val (targetW, targetH) = computeCappedDimensions(
                    rawWidth = page.width * scale,
                    rawHeight = page.height * scale,
                    maxDimensionPx = MAX_RENDER_DIM_PX,
                    minDimensionPx = 1,
                )
                val bitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(backgroundColor)
                val renderMode = if (forPrint) {
                    PdfRenderer.Page.RENDER_MODE_FOR_PRINT
                } else {
                    PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY
                }
                page.render(bitmap, null, null, renderMode)
                bitmap
            }

            if (useCache && rendered.width <= 2048 && rendered.height <= 2048) {
                bitmapCache.put(key, rendered)
            }
            rendered
        }
    }

    /**
     * Renders a crisp high-DPI page crop suitable for the PDF editor or OCR inspection.
     */
    suspend fun renderPageAtWidth(
        pdfFile: File,
        pageIndex: Int,
        targetWidthPx: Int,
        backgroundColor: Int = Color.WHITE,
    ): Bitmap = withContext(Dispatchers.IO) {
        mutex.withLock {
            check(!closed) { "PdfRendererPool is closed." }
            val r = ensureOpenedLocked(pdfFile)
            require(pageIndex in 0 until r.pageCount) {
                "Page index $pageIndex out of bounds (count=${r.pageCount})"
            }
            r.openPage(pageIndex).use { page ->
                val aspect = page.height.toFloat() / page.width.coerceAtLeast(1)
                val rawW = targetWidthPx.coerceAtLeast(1).toFloat()
                val rawH = rawW * aspect
                val (w, h) = computeCappedDimensions(
                    rawWidth = rawW,
                    rawHeight = rawH,
                    maxDimensionPx = MAX_RENDER_DIM_PX,
                    minDimensionPx = 1,
                )
                val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(backgroundColor)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bitmap
            }
        }
    }

    suspend fun evictFile(pdfFile: File) {
        val canonical = canonicalPathOf(pdfFile)
        mutex.withLock {
            if (openPath == canonical) {
                closeLocked()
            }
            val prefix = "$canonical:"
            val snapshot = bitmapCache.snapshot()
            for (k in snapshot.keys) {
                if (k.startsWith(prefix)) {
                    bitmapCache.remove(k)
                }
            }
        }
    }

    suspend fun clearCache() {
        mutex.withLock {
            bitmapCache.evictAll()
        }
    }

    suspend fun closeAsync() {
        closed = true
        mutex.withLock {
            closeLocked()
            bitmapCache.evictAll()
        }
    }

    private fun canonicalPathOf(file: File): String = try {
        file.canonicalPath
    } catch (_: IOException) {
        file.absolutePath
    }

    private fun ensureOpenedLocked(
        pdfFile: File,
        canonical: String = canonicalPathOf(pdfFile),
        stamp: Long = pdfFile.lastModified(),
        length: Long = pdfFile.length(),
    ): PdfRenderer {
        val current = renderer
        if (current != null &&
            openPath == canonical &&
            openLastModified == stamp &&
            openLength == length
        ) {
            return current
        }
        closeLocked()
        val pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
        return try {
            val newRenderer = PdfRenderer(pfd)
            descriptor = pfd
            renderer = newRenderer
            openPath = canonical
            openLastModified = stamp
            openLength = length
            newRenderer
        } catch (t: Throwable) {
            pfd.close()
            throw t
        }
    }

    private fun closeLocked() {
        try {
            renderer?.close()
        } catch (_: Throwable) {
            // ignore
        }
        try {
            descriptor?.close()
        } catch (_: Throwable) {
            // ignore
        }
        renderer = null
        descriptor = null
        openPath = null
        openLastModified = -1L
        openLength = -1L
    }

    override fun close() {
        closed = true
        runBlocking {
            mutex.withLock {
                closeLocked()
                bitmapCache.evictAll()
            }
        }
    }

    companion object {
        const val MAX_RENDER_DIM_PX = 4096

        /**
         * Scales `(rawWidth, rawHeight)` down proportionally if either side exceeds
         * [maxDimensionPx], preserving aspect ratio.
         */
        internal fun computeCappedDimensions(
            rawWidth: Float,
            rawHeight: Float,
            maxDimensionPx: Int = MAX_RENDER_DIM_PX,
            minDimensionPx: Int = 1,
        ): Pair<Int, Int> {
            val safeW = rawWidth.takeIf { it.isFinite() && it > 0f } ?: minDimensionPx.toFloat()
            val safeH = rawHeight.takeIf { it.isFinite() && it > 0f } ?: minDimensionPx.toFloat()
            val maxSide = max(safeW, safeH)
            val scale = if (maxSide > maxDimensionPx) maxDimensionPx / maxSide else 1f
            val w = (safeW * scale).roundToInt().coerceIn(minDimensionPx, maxDimensionPx)
            val h = (safeH * scale).roundToInt().coerceIn(minDimensionPx, maxDimensionPx)
            return w to h
        }
    }
}
