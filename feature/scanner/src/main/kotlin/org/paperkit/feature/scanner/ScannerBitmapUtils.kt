package org.paperkit.feature.scanner

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.camera.core.ImageProxy
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Utility helpers for safe offline bitmap rotation, scaling, persistence, and
 * CameraX [ImageProxy] conversion without risking OOMs.
 */
internal object ScannerBitmapUtils {

    fun rotateBitmap(source: Bitmap, degrees: Int): Bitmap {
        val normalized = ((degrees % 360) + 360) % 360
        if (normalized == 0) return source
        val matrix = Matrix().apply { postRotate(normalized.toFloat()) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    fun scaleDownIfNeeded(source: Bitmap, maxDimensionPx: Int): Bitmap {
        val longest = max(source.width, source.height)
        if (longest <= maxDimensionPx || maxDimensionPx <= 0) return source
        val scale = maxDimensionPx.toFloat() / longest.toFloat()
        val targetW = (source.width * scale).roundToInt().coerceAtLeast(1)
        val targetH = (source.height * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, targetW, targetH, true)
    }

    fun saveBitmap(
        bitmap: Bitmap,
        destination: File,
        format: Bitmap.CompressFormat = Bitmap.CompressFormat.JPEG,
        quality: Int = 94,
    ): File {
        destination.parentFile?.mkdirs()
        FileOutputStream(destination).use { out ->
            bitmap.compress(format, quality.coerceIn(10, 100), out)
        }
        return destination
    }

    fun decodeThumbnail(path: String, maxDimensionPx: Int = 420): Bitmap? {
        val file = File(path)
        if (!file.exists()) return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val sampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxDimensionPx)
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val raw = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
            val scaled = scaleDownIfNeeded(raw, maxDimensionPx)
            if (scaled !== raw) raw.recycle()
            scaled
        }.getOrNull()
    }

    fun imageProxyToUprightBitmap(imageProxy: ImageProxy, maxDimensionPx: Int = 480): Bitmap? {
        return runCatching {
            val raw = imageProxy.toBitmap()
            val rotation = imageProxy.imageInfo.rotationDegrees
            val upright = if (rotation != 0) {
                val r = rotateBitmap(raw, rotation)
                if (r !== raw) raw.recycle()
                r
            } else {
                raw
            }
            val scaled = scaleDownIfNeeded(upright, maxDimensionPx)
            if (scaled !== upright) upright.recycle()
            scaled
        }.getOrNull()
    }

    private fun calculateInSampleSize(width: Int, height: Int, maxDim: Int): Int {
        var sample = 1
        if (width <= 0 || height <= 0 || maxDim <= 0) return sample
        val longest = max(width, height)
        while (longest / sample > maxDim * 2) {
            sample *= 2
        }
        return sample
    }
}
