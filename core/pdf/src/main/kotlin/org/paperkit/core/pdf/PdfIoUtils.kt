package org.paperkit.core.pdf

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix as AndroidMatrix
import android.media.ExifInterface
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.util.Matrix
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.max

/**
 * Shared atomic file save, bounded EXIF-aware bitmap decode, and PDF page geometry helpers.
 */
internal object PdfIoUtils {

    /**
     * Writes output to a unique temp file in [outputFile]'s parent directory and atomically
     * replaces [outputFile] only after [writeTo] succeeds with a non-empty file.
     * Safe when `inputFile == outputFile`.
     */
    fun saveAtomically(outputFile: File, writeTo: (File) -> Unit) {
        val parent = outputFile.absoluteFile.parentFile ?: File(".")
        parent.mkdirs()
        val tmp = File.createTempFile(".pk_tmp_", ".pdf", parent)
        try {
            writeTo(tmp)
            check(tmp.exists() && tmp.length() > 0L) {
                "Failed to produce non-empty PDF output: ${outputFile.name}"
            }
            moveAtomically(tmp, outputFile)
        } finally {
            if (tmp.exists()) {
                tmp.delete()
            }
        }
    }

    /**
     * Moves [source] onto [target], preferring [StandardCopyOption.ATOMIC_MOVE] and falling
     * back cleanly across filesystems.
     */
    fun moveAtomically(source: File, target: File) {
        val parent = target.absoluteFile.parentFile ?: File(".")
        parent.mkdirs()
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: IOException) {
            // Cross-device rename fallback: copy to sibling temp file in target dir, then replace.
            val sibling = File.createTempFile(".pk_mv_", ".pdf", parent)
            try {
                source.copyTo(sibling, overwrite = true)
                Files.move(
                    sibling.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
                source.delete()
            } finally {
                if (sibling.exists()) sibling.delete()
            }
        }
    }

    /**
     * Creates a unique temporary PDF file in [preferredDir] (falling back to [fallbackDir] or
     * system temp dir).
     */
    fun createTempPdfFile(prefix: String, preferredDir: File?, fallbackDir: File?): File {
        val dir = (preferredDir ?: fallbackDir ?: File(System.getProperty("java.io.tmpdir") ?: "."))
            .also { it.mkdirs() }
        return File.createTempFile(prefix, ".pdf", dir)
    }

    /**
     * Computes a power-of-two `inSampleSize` so the decoded bitmap's largest side does not
     * exceed [maxDimensionPx] (at most slight overshoot only if non-power-of-two exact fit).
     */
    fun calculateInSampleSize(width: Int, height: Int, maxDimensionPx: Int): Int {
        var inSampleSize = 1
        if (width <= 0 || height <= 0 || maxDimensionPx <= 0) return inSampleSize
        while (max(width / inSampleSize, height / inSampleSize) > maxDimensionPx) {
            inSampleSize *= 2
        }
        return inSampleSize
    }

    /**
     * Decodes [file] with bounded `inSampleSize` and optional EXIF orientation correction.
     * Avoids unbounded OOM decoding on large camera photos.
     */
    fun decodeBitmapBounded(
        file: File,
        maxDimensionPx: Int = 3200,
        applyExifOrientation: Boolean = true,
    ): Bitmap? {
        if (!file.exists() || file.length() <= 0L) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) return null

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = calculateInSampleSize(rawW, rawH, maxDimensionPx)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null
        if (!applyExifOrientation) return decoded

        val orientation = try {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        } catch (_: Throwable) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val matrix = exifMatrix(orientation) ?: return decoded
        return try {
            val transformed = Bitmap.createBitmap(
                decoded,
                0,
                0,
                decoded.width,
                decoded.height,
                matrix,
                true,
            )
            if (transformed !== decoded) {
                decoded.recycle()
            }
            transformed
        } catch (_: Throwable) {
            decoded
        }
    }

    private fun exifMatrix(orientation: Int): AndroidMatrix? = when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> AndroidMatrix().apply { postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_180 -> AndroidMatrix().apply { postRotate(180f) }
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> AndroidMatrix().apply { postScale(1f, -1f) }
        ExifInterface.ORIENTATION_TRANSPOSE -> AndroidMatrix().apply {
            postRotate(90f)
            postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_90 -> AndroidMatrix().apply { postRotate(90f) }
        ExifInterface.ORIENTATION_TRANSVERSE -> AndroidMatrix().apply {
            postRotate(-90f)
            postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_270 -> AndroidMatrix().apply { postRotate(270f) }
        else -> null
    }
}

/**
 * Converts between displayed rotated-`CropBox` PDF points (origin at displayed bottom-left,
 * matching `PdfRenderer` and `PdfTextInspector`) and raw unrotated PDF page user space.
 */
object PdfPageGeometry {

    /** Normalizes any integer degree angle to `0`, `90`, `180`, or `270` (quarter-turn CW). */
    fun normalizedRotation(rotationDegrees: Int): Int {
        val mod = ((rotationDegrees % 360) + 360) % 360
        return when {
            mod in 45..134 -> 90
            mod in 135..224 -> 180
            mod in 225..314 -> 270
            else -> 0
        }
    }

    /** Returns the effective `CropBox` (falling back to `MediaBox`). */
    fun effectiveCropBox(page: PDPage): PDRectangle = page.cropBox ?: page.mediaBox

    /** Returns `(displayWidthPt, displayHeightPt)` after applying [rotationDegrees] to [cropBox]. */
    fun displaySize(cropBox: PDRectangle, rotationDegrees: Int): Pair<Float, Float> {
        return when (normalizedRotation(rotationDegrees)) {
            90, 270 -> cropBox.height to cropBox.width
            else -> cropBox.width to cropBox.height
        }
    }

    /**
     * Returns the PDFBox transformation [Matrix] that maps display-space coordinates
     * `(dx, dy)` (origin at displayed bottom-left of rotated [cropBox]) into raw unrotated
     * PDF user-space coordinates `(x, y)`.
     */
    fun displayToRawMatrix(cropBox: PDRectangle, rotationDegrees: Int): Matrix {
        val llx = cropBox.lowerLeftX
        val lly = cropBox.lowerLeftY
        val urx = cropBox.upperRightX
        val ury = cropBox.upperRightY
        return when (normalizedRotation(rotationDegrees)) {
            90 -> Matrix(0f, 1f, -1f, 0f, urx, lly)
            180 -> Matrix(-1f, 0f, 0f, -1f, urx, ury)
            270 -> Matrix(0f, -1f, 1f, 0f, llx, ury)
            else -> Matrix(1f, 0f, 0f, 1f, llx, lly)
        }
    }
}
