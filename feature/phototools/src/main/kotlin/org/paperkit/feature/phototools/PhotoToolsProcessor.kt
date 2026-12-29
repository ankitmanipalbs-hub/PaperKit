package org.paperkit.feature.phototools

import android.graphics.Bitmap
import android.graphics.Color
import org.paperkit.core.imaging.CompressionResult
import org.paperkit.core.imaging.ImageCompressor
import org.paperkit.core.imaging.ImageFormat
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure image processing helpers bridging UI transform/compression options
 * to `:core:imaging`'s [ImageCompressor].
 */
object PhotoToolsProcessor {

    /**
     * Computes a centered [NormalizedCropRect] matching [targetAspectRatio] (`width / height`)
     * within an image of dimensions [imageWidth] x [imageHeight].
     */
    fun computeAspectLockedRect(
        imageWidth: Int,
        imageHeight: Int,
        targetAspectRatio: Float?,
    ): NormalizedCropRect {
        if (targetAspectRatio == null || imageWidth <= 0 || imageHeight <= 0) {
            return NormalizedCropRect.FULL
        }
        val imageAspect = imageWidth.toFloat() / imageHeight.toFloat()
        return if (targetAspectRatio > imageAspect) {
            val cropHeight = (imageAspect / targetAspectRatio).coerceIn(0.08f, 1f)
            val top = (1f - cropHeight) / 2f
            NormalizedCropRect(0f, top, 1f, top + cropHeight)
        } else {
            val cropWidth = (targetAspectRatio / imageAspect).coerceIn(0.08f, 1f)
            val left = (1f - cropWidth) / 2f
            NormalizedCropRect(left, 0f, left + cropWidth, 1f)
        }
    }

    /**
     * Returns the oriented/rotated source bitmap with flip, rotate, straighten, and (optionally) crop applied.
     * Crop is ALWAYS applied in the transformed coordinate space to match the interactive crop overlay 1:1.
     */
    fun applyTransform(
        source: Bitmap,
        transform: PhotoTransformState,
        applyCrop: Boolean = true,
        backgroundColor: Int = Color.WHITE,
    ): Bitmap {
        val base = ImageCompressor.transform(
            bitmap = source,
            cropRect = null,
            rotationDegrees = transform.rotationDegrees,
            straightenDegrees = transform.straightenDegrees,
            flipHorizontal = transform.flipHorizontal,
            flipVertical = transform.flipVertical,
            backgroundColor = backgroundColor,
        )
        if (!applyCrop || transform.cropRect.isFullFrame) {
            return base
        }
        val r = transform.cropRect.clamped()
        val left = (r.left * base.width).roundToInt().coerceIn(0, (base.width - 1).coerceAtLeast(0))
        val top = (r.top * base.height).roundToInt().coerceIn(0, (base.height - 1).coerceAtLeast(0))
        val right = (r.right * base.width).roundToInt().coerceIn(left + 1, base.width)
        val bottom = (r.bottom * base.height).roundToInt().coerceIn(top + 1, base.height)
        val cropW = (right - left).coerceAtLeast(1)
        val cropH = (bottom - top).coerceAtLeast(1)
        return try {
            Bitmap.createBitmap(base, left, top, cropW, cropH)
        } finally {
            if (base !== source && !base.isRecycled) {
                base.recycle()
            }
        }
    }

    /**
     * Resizes a transformed bitmap according to [compress] settings.
     */
    fun applyResize(bitmap: Bitmap, compress: PhotoCompressState): Bitmap {
        if (bitmap.width <= 0 || bitmap.height <= 0) {
            return bitmap.copy(Bitmap.Config.ARGB_8888, false)
        }
        return when (compress.resizeMode) {
            ResizeMode.ORIGINAL -> bitmap.copy(Bitmap.Config.ARGB_8888, false)
            ResizeMode.PERCENTAGE -> {
                if (abs(compress.resizePercentage - 100f) < 0.5f) {
                    bitmap.copy(Bitmap.Config.ARGB_8888, false)
                } else {
                    ImageCompressor.resizeByPercentage(bitmap, compress.resizePercentage)
                }
            }
            ResizeMode.EXACT -> {
                val targetW = compress.exactWidthInput.toIntOrNull()?.coerceIn(16, 12000)
                val targetH = compress.exactHeightInput.toIntOrNull()?.coerceIn(16, 12000)
                when {
                    targetW != null && targetH != null -> {
                        if (compress.lockAspectRatio) {
                            ImageCompressor.resizeAspectLocked(
                                bitmap = bitmap,
                                maxWidth = targetW,
                                maxHeight = targetH,
                                allowUpscale = true,
                            )
                        } else {
                            ImageCompressor.resizeExact(bitmap, targetW, targetH)
                        }
                    }
                    targetW != null -> {
                        val ratio = bitmap.height.toFloat() / bitmap.width.toFloat()
                        ImageCompressor.resizeExact(bitmap, targetW, (targetW * ratio).roundToInt().coerceAtLeast(1))
                    }
                    targetH != null -> {
                        val ratio = bitmap.width.toFloat() / bitmap.height.toFloat()
                        ImageCompressor.resizeExact(bitmap, (targetH * ratio).roundToInt().coerceAtLeast(1), targetH)
                    }
                    else -> bitmap.copy(Bitmap.Config.ARGB_8888, false)
                }
            }
        }
    }

    /**
     * Full pipeline: transform → resize → encode/compress.
     */
    fun processBitmap(
        source: Bitmap,
        transform: PhotoTransformState,
        compress: PhotoCompressState,
    ): CompressionResult {
        val format = compress.format.imageFormat
        val bgColor = if (format == ImageFormat.JPEG) Color.WHITE else Color.TRANSPARENT
        val transformed = applyTransform(source, transform, applyCrop = true, backgroundColor = bgColor)
        val resized = applyResize(transformed, compress)
        if (transformed !== source && !transformed.isRecycled) transformed.recycle()
        return try {
            if (compress.mode == CompressMode.TARGET_SIZE) {
                val validation = compress.targetSizeValidation()
                val targetBytes = validation.bytes
                    ?: throw IllegalArgumentException(validation.errorMessage ?: "Enter a valid target size greater than 0.")
                ImageCompressor.compressToTargetSize(
                    bitmap = resized,
                    targetBytes = targetBytes,
                    format = format,
                    allowDownscale = compress.allowDownscaleForTarget,
                    stripExif = true,
                )
            } else {
                val baseForFormat = if (format == ImageFormat.JPEG && resized.hasAlpha()) {
                    ImageCompressor.flattenOntoBackground(resized, Color.WHITE)
                } else {
                    resized
                }
                try {
                    ImageCompressor.compressWithQuality(
                        bitmap = baseForFormat,
                        format = format,
                        quality = compress.quality,
                        stripExif = true,
                    )
                } finally {
                    if (baseForFormat !== resized && !baseForFormat.isRecycled) baseForFormat.recycle()
                }
            }
        } finally {
            if (resized !== source && !resized.isRecycled) resized.recycle()
        }
    }

    /**
     * Predicts output pixel dimensions before compression downscale.
     */
    fun estimateDimensions(
        sourceWidth: Int,
        sourceHeight: Int,
        transform: PhotoTransformState,
        compress: PhotoCompressState,
    ): Pair<Int, Int> {
        if (sourceWidth <= 0 || sourceHeight <= 0) return 0 to 0
        val isQuarterTurn = ((transform.rotationDegrees.roundToInt() % 180) + 180) % 180 == 90
        val rotW = if (isQuarterTurn) sourceHeight else sourceWidth
        val rotH = if (isQuarterTurn) sourceWidth else sourceHeight
        val cropW = (rotW * transform.cropRect.width).roundToInt().coerceAtLeast(1)
        val cropH = (rotH * transform.cropRect.height).roundToInt().coerceAtLeast(1)

        return when (compress.resizeMode) {
            ResizeMode.ORIGINAL -> cropW to cropH
            ResizeMode.PERCENTAGE -> {
                val s = compress.resizePercentage.coerceIn(1f, 500f) / 100f
                (cropW * s).roundToInt().coerceAtLeast(1) to (cropH * s).roundToInt().coerceAtLeast(1)
            }
            ResizeMode.EXACT -> {
                val tw = compress.exactWidthInput.toIntOrNull()?.coerceIn(16, 12000)
                val th = compress.exactHeightInput.toIntOrNull()?.coerceIn(16, 12000)
                when {
                    tw != null && th != null && !compress.lockAspectRatio -> tw to th
                    tw != null && th != null -> {
                        val scale = minOf(tw.toFloat() / cropW, th.toFloat() / cropH)
                        (cropW * scale).roundToInt().coerceAtLeast(1) to (cropH * scale).roundToInt().coerceAtLeast(1)
                    }
                    tw != null -> tw to (cropH * (tw.toFloat() / cropW)).roundToInt().coerceAtLeast(1)
                    th != null -> (cropW * (th.toFloat() / cropH)).roundToInt().coerceAtLeast(1) to th
                    else -> cropW to cropH
                }
            }
        }
    }
}
