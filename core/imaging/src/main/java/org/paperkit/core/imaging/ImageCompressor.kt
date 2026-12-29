package org.paperkit.core.imaging

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Supported offline image output formats.
 */
enum class ImageFormat(
    val extension: String,
    val mimeType: String,
    val supportsLossyQuality: Boolean,
) {
    JPEG("jpg", "image/jpeg", true),
    PNG("png", "image/png", false),
    WEBP_LOSSY("webp", "image/webp", true),
    WEBP_LOSSLESS("webp", "image/webp", false),
}

/**
 * Encoded image bytes plus metadata about how the result was achieved.
 */
data class CompressionResult(
    val bytes: ByteArray,
    val format: ImageFormat,
    val width: Int,
    val height: Int,
    val quality: Int,
    val scale: Float,
    val targetMet: Boolean,
    val exifStripped: Boolean,
) {
    val sizeBytes: Long get() = bytes.size.toLong()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CompressionResult) return false
        return bytes.contentEquals(other.bytes) &&
            format == other.format &&
            width == other.width &&
            height == other.height &&
            quality == other.quality &&
            scale == other.scale &&
            targetMet == other.targetMet &&
            exifStripped == other.exifStripped
    }

    override fun hashCode(): Int {
        var result = bytes.contentHashCode()
        result = 31 * result + format.hashCode()
        result = 31 * result + width
        result = 31 * result + height
        result = 31 * result + quality
        result = 31 * result + scale.hashCode()
        result = 31 * result + targetMet.hashCode()
        result = 31 * result + exifStripped.hashCode()
        return result
    }
}

/**
 * Offline image compression, resizing, and geometric transformation engine.
 * Supports exact target-byte compression via [BinaryQualitySearch] + progressive 0.9x downscaling.
 */
object ImageCompressor {

    /**
     * Compresses [bitmap] with an explicit [quality] in `1..100`.
     *
     * Note: Android's [Bitmap.compress] encodes pure pixel data with no EXIF tags,
     * so EXIF stripping is inherently performed when encoding from a `Bitmap`.
     */
    fun compressWithQuality(
        bitmap: Bitmap,
        format: ImageFormat,
        quality: Int = 85,
        stripExif: Boolean = true,
    ): CompressionResult {
        val safeQuality = quality.coerceIn(1, 100)
        val safeSrc = ensureSoftwareArgb8888(bitmap)
        val prepared = if (format == ImageFormat.JPEG && safeSrc.hasAlpha()) {
            flattenOntoBackground(safeSrc, Color.WHITE)
        } else {
            safeSrc
        }
        return try {
            val encoded = encodeBitmap(prepared, format, safeQuality)
            CompressionResult(
                bytes = encoded,
                format = format,
                width = prepared.width,
                height = prepared.height,
                quality = if (format.supportsLossyQuality) safeQuality else 100,
                scale = 1.0f,
                targetMet = true,
                exifStripped = true,
            )
        } finally {
            if (prepared !== safeSrc && !prepared.isRecycled) prepared.recycle()
            if (safeSrc !== bitmap && !safeSrc.isRecycled) safeSrc.recycle()
        }
    }

    /**
     * Compresses [bitmap] to fit at or below [targetBytes].
     *
     * For lossy formats (`JPEG`, `WEBP_LOSSY`), uses binary search across quality `10..98`
     * and optionally applies progressive `0.9x` spatial downscaling if even quality `10`
     * exceeds [targetBytes].
     *
     * For lossless formats (`PNG`, `WEBP_LOSSLESS`), performs progressive `0.9x` downscaling
     * when [allowDownscale] is `true`.
     */
    fun compressToTargetSize(
        bitmap: Bitmap,
        targetBytes: Long,
        format: ImageFormat = ImageFormat.JPEG,
        allowDownscale: Boolean = true,
        stripExif: Boolean = true,
        minQuality: Int = 10,
        maxQuality: Int = 98,
        scaleStep: Float = 0.9f,
        minDimensionPx: Int = 128,
    ): CompressionResult {
        require(targetBytes > 0L) { "targetBytes must be > 0, got $targetBytes" }

        val safeSrc = ensureSoftwareArgb8888(bitmap)
        val prepared = if (format == ImageFormat.JPEG && safeSrc.hasAlpha()) {
            flattenOntoBackground(safeSrc, Color.WHITE)
        } else {
            safeSrc
        }

        try {
            var currentScaleDims: Pair<Int, Int>? = null
            var currentScaleBitmap: Bitmap? = null
            val currentScaleEncoded = HashMap<Triple<Int, Int, Int>, ByteArray>()
            var bestOverallKey: Triple<Int, Int, Int>? = null
            var bestOverallBytes: ByteArray? = null

            fun getScaled(w: Int, h: Int): Bitmap {
                if (w == prepared.width && h == prepared.height) return prepared
                val dims = w to h
                val existing = currentScaleBitmap
                if (currentScaleDims == dims && existing != null && !existing.isRecycled) {
                    return existing
                }
                if (existing != null && existing !== prepared && !existing.isRecycled) {
                    existing.recycle()
                }
                currentScaleEncoded.clear()
                return Bitmap.createScaledBitmap(prepared, w, h, true).also {
                    currentScaleDims = dims
                    currentScaleBitmap = it
                }
            }

            fun measure(w: Int, h: Int, q: Int): ByteArray {
                val key = Triple(w, h, q)
                currentScaleEncoded[key]?.let { return it }
                val bytes = encodeBitmap(getScaled(w, h), format, q)
                currentScaleEncoded[key] = bytes
                val prevBest = bestOverallBytes
                if (prevBest == null || bytes.size < prevBest.size) {
                    bestOverallKey = key
                    bestOverallBytes = bytes
                }
                return bytes
            }

            return try {
                val effectiveMinQ = if (format.supportsLossyQuality) minQuality.coerceIn(1, 100) else 100
                val effectiveMaxQ = if (format.supportsLossyQuality) maxQuality.coerceIn(effectiveMinQ, 100) else 100

                val searchResult = BinaryQualitySearch.searchQualityWithDownscale(
                    initialWidth = prepared.width,
                    initialHeight = prepared.height,
                    targetBytes = targetBytes,
                    minQuality = effectiveMinQ,
                    maxQuality = effectiveMaxQ,
                    allowDownscale = allowDownscale,
                    scaleStep = scaleStep,
                    minDimensionPx = minDimensionPx,
                ) { w, h, q ->
                    measure(w, h, q).size.toLong()
                }

                val finalW = max(1, kotlin.math.ceil(prepared.width * searchResult.scale).toInt())
                val finalH = max(1, kotlin.math.ceil(prepared.height * searchResult.scale).toInt())
                val key = Triple(finalW, finalH, searchResult.quality)
                val finalBytes = currentScaleEncoded[key]
                    ?: bestOverallBytes.takeIf { bestOverallKey == key }
                    ?: measure(finalW, finalH, searchResult.quality)

                CompressionResult(
                    bytes = finalBytes,
                    format = format,
                    width = finalW,
                    height = finalH,
                    quality = searchResult.quality,
                    scale = searchResult.scale,
                    targetMet = finalBytes.size.toLong() <= targetBytes,
                    exifStripped = true,
                )
            } finally {
                val leftover = currentScaleBitmap
                if (leftover != null && leftover !== prepared && !leftover.isRecycled) {
                    leftover.recycle()
                }
            }
        } finally {
            if (prepared !== safeSrc && !prepared.isRecycled) prepared.recycle()
            if (safeSrc !== bitmap && !safeSrc.isRecycled) safeSrc.recycle()
        }
    }

    /**
     * Resizes [bitmap] to exact pixel dimensions `[targetWidth] × [targetHeight]`.
     */
    fun resizeExact(bitmap: Bitmap, targetWidth: Int, targetHeight: Int): Bitmap {
        val w = targetWidth.coerceAtLeast(1)
        val h = targetHeight.coerceAtLeast(1)
        val safeSrc = ensureSoftwareArgb8888(bitmap)
        return try {
            if (w == safeSrc.width && h == safeSrc.height) {
                if (safeSrc !== bitmap) {
                    safeSrc
                } else {
                    checkNotNull(safeSrc.copy(Bitmap.Config.ARGB_8888, false)) {
                        "Failed to copy bitmap"
                    }
                }
            } else {
                Bitmap.createScaledBitmap(safeSrc, w, h, true).also {
                    if (safeSrc !== bitmap && !safeSrc.isRecycled) safeSrc.recycle()
                }
            }
        } catch (t: Throwable) {
            if (safeSrc !== bitmap && !safeSrc.isRecycled) safeSrc.recycle()
            throw t
        }
    }

    /**
     * Resizes [bitmap] preserving aspect ratio so it fits within `[maxWidth] × [maxHeight]`.
     * Set [allowUpscale] to `false` (default) to avoid enlarging smaller images.
     */
    fun resizeAspectLocked(
        bitmap: Bitmap,
        maxWidth: Int,
        maxHeight: Int,
        allowUpscale: Boolean = false,
    ): Bitmap {
        require(!bitmap.isRecycled && bitmap.width > 0 && bitmap.height > 0) {
            "Bitmap must be non-recycled with positive dimensions"
        }
        val safeMaxW = maxWidth.coerceAtLeast(1)
        val safeMaxH = maxHeight.coerceAtLeast(1)
        val scaleW = safeMaxW.toFloat() / bitmap.width.toFloat()
        val scaleH = safeMaxH.toFloat() / bitmap.height.toFloat()
        val rawScale = min(scaleW, scaleH)
        val scale = if (allowUpscale) rawScale else min(1f, rawScale)
        val safeScale = if (scale.isFinite() && scale > 0f) scale else 1f
        val w = (bitmap.width * safeScale).roundToInt().coerceAtLeast(1)
        val h = (bitmap.height * safeScale).roundToInt().coerceAtLeast(1)
        return resizeExact(bitmap, w, h)
    }

    /**
     * Resizes [bitmap] by a percentage (`1f..500f`, where `100f` preserves original size).
     */
    fun resizeByPercentage(bitmap: Bitmap, percent: Float): Bitmap {
        require(!bitmap.isRecycled && bitmap.width > 0 && bitmap.height > 0) {
            "Bitmap must be non-recycled with positive dimensions"
        }
        val safePercent = if (percent.isFinite()) percent.coerceIn(1f, 500f) else 100f
        val scale = safePercent / 100f
        val w = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val h = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        return resizeExact(bitmap, w, h)
    }

    /**
     * Applies 90-degree rotation, arbitrary straighten angle, screen-space horizontal/vertical flips,
     * and then optional [cropRect] expressed in the **transformed** bitmap's pixel coordinates.
     *
     * Pass [Color.TRANSPARENT] for [backgroundColor] when transparent corners should be preserved
     * (e.g., PNG/WebP output). Alpha inputs always preserve transparency.
     */
    fun transform(
        bitmap: Bitmap,
        cropRect: Rect? = null,
        rotationDegrees: Float = 0f,
        straightenDegrees: Float = 0f,
        flipHorizontal: Boolean = false,
        flipVertical: Boolean = false,
        backgroundColor: Int = Color.WHITE,
    ): Bitmap {
        require(!bitmap.isRecycled && bitmap.width > 0 && bitmap.height > 0) {
            "Bitmap must be non-recycled with positive dimensions"
        }

        val safeRot = if (rotationDegrees.isFinite()) rotationDegrees else 0f
        val safeStraighten = if (straightenDegrees.isFinite()) straightenDegrees else 0f
        val totalAngle = safeRot + safeStraighten
        val hasRotation = totalAngle.isFinite() && abs(totalAngle % 360f) > 0.01f

        val safeSrc = ensureSoftwareArgb8888(bitmap)
        var transformed: Bitmap? = null
        try {
            transformed = if (!hasRotation && !flipHorizontal && !flipVertical) {
                if (safeSrc !== bitmap) {
                    safeSrc
                } else {
                    checkNotNull(safeSrc.copy(Bitmap.Config.ARGB_8888, false)) {
                        "Failed to copy bitmap"
                    }
                }
            } else {
                // Rotate/straighten first, then apply Flip H/V in screen space.
                val matrix = Matrix().apply {
                    postTranslate(-safeSrc.width / 2f, -safeSrc.height / 2f)
                    if (hasRotation) {
                        postRotate(totalAngle)
                    }
                    if (flipHorizontal || flipVertical) {
                        postScale(if (flipHorizontal) -1f else 1f, if (flipVertical) -1f else 1f)
                    }
                }

                val corners = floatArrayOf(
                    0f, 0f,
                    safeSrc.width.toFloat(), 0f,
                    safeSrc.width.toFloat(), safeSrc.height.toFloat(),
                    0f, safeSrc.height.toFloat(),
                )
                matrix.mapPoints(corners)

                val minX = min(min(corners[0], corners[2]), min(corners[4], corners[6]))
                val maxX = max(max(corners[0], corners[2]), max(corners[4], corners[6]))
                val minY = min(min(corners[1], corners[3]), min(corners[5], corners[7]))
                val maxY = max(max(corners[1], corners[3]), max(corners[5], corners[7]))

                val rawW = maxX - minX
                val rawH = maxY - minY
                val outW = if (rawW.isFinite()) max(1, rawW.roundToInt()) else safeSrc.width
                val outH = if (rawH.isFinite()) max(1, rawH.roundToInt()) else safeSrc.height

                matrix.postTranslate(outW / 2f, outH / 2f)

                val output = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(output)
                val preserveAlpha = safeSrc.hasAlpha() || backgroundColor == Color.TRANSPARENT
                if (hasRotation && !preserveAlpha) {
                    canvas.drawColor(backgroundColor)
                }
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                canvas.drawBitmap(safeSrc, matrix, paint)
                output.setHasAlpha(preserveAlpha && (safeSrc.hasAlpha() || hasRotation))
                output
            }

            if (transformed !== safeSrc && safeSrc !== bitmap && !safeSrc.isRecycled) {
                safeSrc.recycle()
            }

            if (cropRect == null) {
                return transformed
            }

            val l = cropRect.left.coerceIn(0, transformed.width - 1)
            val t = cropRect.top.coerceIn(0, transformed.height - 1)
            val r = cropRect.right.coerceIn(l + 1, transformed.width)
            val b = cropRect.bottom.coerceIn(t + 1, transformed.height)
            if (l == 0 && t == 0 && r == transformed.width && b == transformed.height) {
                return transformed
            }
            val cropped = Bitmap.createBitmap(transformed, l, t, r - l, b - t)
            if (cropped !== transformed && !transformed.isRecycled) {
                transformed.recycle()
            }
            return cropped
        } catch (t: Throwable) {
            if (transformed != null && transformed !== safeSrc && transformed !== bitmap && !transformed.isRecycled) {
                transformed.recycle()
            }
            if (safeSrc !== bitmap && !safeSrc.isRecycled) {
                safeSrc.recycle()
            }
            throw t
        }
    }

    /**
     * Composites a bitmap with transparency onto an opaque [backgroundColor].
     */
    fun flattenOntoBackground(bitmap: Bitmap, backgroundColor: Int = Color.WHITE): Bitmap {
        val safeSrc = ensureSoftwareArgb8888(bitmap)
        return try {
            val output = Bitmap.createBitmap(safeSrc.width, safeSrc.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(output)
            canvas.drawColor(backgroundColor)
            canvas.drawBitmap(safeSrc, 0f, 0f, null)
            output
        } finally {
            if (safeSrc !== bitmap && !safeSrc.isRecycled) safeSrc.recycle()
        }
    }

    private fun encodeBitmap(bitmap: Bitmap, format: ImageFormat, quality: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val compressFormat = when (format) {
            ImageFormat.JPEG -> Bitmap.CompressFormat.JPEG
            ImageFormat.PNG -> Bitmap.CompressFormat.PNG
            ImageFormat.WEBP_LOSSY -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
            }
            ImageFormat.WEBP_LOSSLESS -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSLESS
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
            }
        }
        val encodeQuality = when (format) {
            ImageFormat.PNG, ImageFormat.WEBP_LOSSLESS -> 100
            ImageFormat.JPEG, ImageFormat.WEBP_LOSSY -> quality.coerceIn(1, 100)
        }
        check(bitmap.compress(compressFormat, encodeQuality, out)) {
            "Bitmap.compress failed for format=$format quality=$encodeQuality"
        }
        return out.toByteArray()
    }
}
