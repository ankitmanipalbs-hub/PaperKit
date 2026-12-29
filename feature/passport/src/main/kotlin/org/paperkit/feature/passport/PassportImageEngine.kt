package org.paperkit.feature.passport

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import org.paperkit.core.common.UnitConverter
import org.paperkit.core.imaging.ImageCompressor
import org.paperkit.core.imaging.ImageFormat
import org.paperkit.core.imaging.PassportBackgroundRemover
import org.paperkit.core.imaging.SheetLayoutCalculator
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * High-precision offline image and print-sheet rendering engine for `:feature:passport`.
 * Uses `android.graphics.pdf.PdfDocument` directly for exact physical page sizes in points.
 */
object PassportImageEngine {

    /**
     * Rotates [source] by [rotationDegrees] (multiples of 90°).
     */
    fun rotateBitmap(source: Bitmap, rotationDegrees: Float): Bitmap {
        val norm = ((rotationDegrees.roundToInt() % 360) + 360) % 360
        if (norm == 0) return source
        val matrix = Matrix().apply { postRotate(norm.toFloat()) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    /**
     * Extracts an aspect-locked crop from [source] matching [targetAspect] (`width / height`),
     * honoring normalized [crop] zoom/pan values.
     */
    fun cropAspectLocked(
        source: Bitmap,
        targetAspect: Float,
        crop: PassportCropTransform,
        outputWidthPx: Int? = null,
    ): Bitmap {
        val rotated = rotateBitmap(source, crop.rotationDegrees)
        try {
            val srcW = rotated.width.toFloat()
            val srcH = rotated.height.toFloat()
            val srcAspect = srcW / srcH
            val safeTargetAspect = targetAspect.coerceIn(0.25f, 4f)

            val baseCropW: Float
            val baseCropH: Float
            if (srcAspect > safeTargetAspect) {
                baseCropH = srcH
                baseCropW = srcH * safeTargetAspect
            } else {
                baseCropW = srcW
                baseCropH = srcW / safeTargetAspect
            }

            val zoom = crop.zoom.coerceIn(1f, 4f)
            val cropW = (baseCropW / zoom).coerceIn(16f, srcW)
            val cropH = (baseCropH / zoom).coerceIn(16f, srcH)

            val maxOffsetX = (srcW - cropW) / 2f
            val maxOffsetY = (srcH - cropH) / 2f
            val centerX = srcW / 2f - crop.panX.coerceIn(-1f, 1f) * maxOffsetX
            val centerY = srcH / 2f - crop.panY.coerceIn(-1f, 1f) * maxOffsetY

            val left = (centerX - cropW / 2f).roundToInt().coerceIn(0, max(0, rotated.width - 1))
            val top = (centerY - cropH / 2f).roundToInt().coerceIn(0, max(0, rotated.height - 1))
            val width = cropW.roundToInt().coerceIn(1, rotated.width - left)
            val height = cropH.roundToInt().coerceIn(1, rotated.height - top)

            val cropped = Bitmap.createBitmap(rotated, left, top, width, height)
            if (outputWidthPx != null && outputWidthPx > 0 && cropped.width != outputWidthPx) {
                val outH = (outputWidthPx / safeTargetAspect).roundToInt().coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(cropped, outputWidthPx, outH, true)
                if (scaled !== cropped && cropped !== rotated && cropped !== source && !cropped.isRecycled) {
                    cropped.recycle()
                }
                return scaled
            }
            return cropped
        } finally {
            if (rotated !== source && !rotated.isRecycled) rotated.recycle()
        }
    }

    /**
     * Applies exposure/brightness, contrast, and warmth color adjustments via [ColorMatrix].
     */
    fun applyColorAdjustments(
        source: Bitmap,
        exposure: Float,
        contrast: Float,
        warmth: Float,
    ): Bitmap {
        val noChange = abs(exposure) < 0.01f && abs(contrast - 1f) < 0.01f && abs(warmth) < 0.01f
        if (noChange) return source.copy(Bitmap.Config.ARGB_8888, false)

        val c = contrast.coerceIn(0.5f, 1.8f)
        val b = exposure.coerceIn(-1f, 1f) * 60f
        val translate = (-0.5f * c + 0.5f) * 255f + b
        val w = warmth.coerceIn(-1f, 1f) * 22f

        val cm = ColorMatrix(
            floatArrayOf(
                c, 0f, 0f, 0f, translate + w,
                0f, c, 0f, 0f, translate + w * 0.25f,
                0f, 0f, c, 0f, translate - w,
                0f, 0f, 0f, 1f, 0f,
            ),
        )

        val output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(cm)
        }
        canvas.drawBitmap(source, 0f, 0f, paint)
        return output
    }

    /**
     * Composes the final passport photo from either a transparent cutout (when bg removal enabled)
     * or the cropped source, applies color adjustments, background color, and optional thin cut border.
     */
    fun composePassportPhoto(
        croppedSource: Bitmap,
        cutoutBitmap: Bitmap?,
        adjustments: PassportAdjustments,
        borderWidthPxOverride: Float? = null,
    ): Bitmap {
        val useCutout = adjustments.bgRemovalEnabled && cutoutBitmap != null
        val fgRaw = if (useCutout) cutoutBitmap!! else croppedSource
        val adjustedFg = applyColorAdjustments(
            source = fgRaw,
            exposure = adjustments.exposure,
            contrast = adjustments.contrast,
            warmth = adjustments.warmth,
        )
        try {
            val borderW = borderWidthPxOverride ?: adjustments.cutBorderWidthPx
            return if (useCutout) {
                PassportBackgroundRemover.compositeOntoColor(
                    cutout = adjustedFg,
                    backgroundColorArgb = adjustments.activeBgColorArgb,
                    borderColorArgb = if (adjustments.cutBorderEnabled) Color.rgb(148, 163, 184) else null,
                    borderWidthPx = if (adjustments.cutBorderEnabled) borderW else 0f,
                )
            } else {
                val out = Bitmap.createBitmap(adjustedFg.width, adjustedFg.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(out)
                canvas.drawColor(Color.WHITE)
                canvas.drawBitmap(adjustedFg, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                if (adjustments.cutBorderEnabled && borderW > 0f) {
                    val half = borderW / 2f
                    val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.rgb(148, 163, 184)
                        style = Paint.Style.STROKE
                        strokeWidth = borderW
                    }
                    canvas.drawRect(half, half, out.width - half, out.height - half, stroke)
                }
                out
            }
        } finally {
            if (!adjustedFg.isRecycled) adjustedFg.recycle()
        }
    }

    /**
     * Renders a print-ready PDF at the EXACT physical page size in PostScript points (`1 in = 72 pt`).
     */
    fun exportPrintSheetPdf(
        photo: Bitmap,
        layout: SheetLayoutCalculator.SheetLayoutResult,
        showCutGuides: Boolean,
        outputFile: File,
    ) {
        val pageWidthPt = max(1, UnitConverter.mmToPt(layout.pageWidthMm).roundToInt())
        val pageHeightPt = max(1, UnitConverter.mmToPt(layout.pageHeightMm).roundToInt())

        val doc = PdfDocument()
        try {
            val pageInfo = PdfDocument.PageInfo.Builder(pageWidthPt, pageHeightPt, 1).create()
            val page = doc.startPage(pageInfo)
            val canvas = page.canvas
            canvas.drawColor(Color.WHITE)

            val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val srcRect = Rect(0, 0, photo.width, photo.height)

            for (slot in layout.slots) {
                val left = UnitConverter.mmToPt(slot.rectMm.left).toFloat()
                val top = UnitConverter.mmToPt(slot.rectMm.top).toFloat()
                val right = UnitConverter.mmToPt(slot.rectMm.right).toFloat()
                val bottom = UnitConverter.mmToPt(slot.rectMm.bottom).toFloat()
                canvas.drawBitmap(photo, srcRect, RectF(left, top, right, bottom), bitmapPaint)
            }

            if (showCutGuides && layout.cutGuides.isNotEmpty()) {
                val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(170, 100, 116, 139)
                    strokeWidth = 0.55f
                    style = Paint.Style.STROKE
                    pathEffect = DashPathEffect(floatArrayOf(3f, 3f), 0f)
                }
                for (g in layout.cutGuides) {
                    canvas.drawLine(
                        UnitConverter.mmToPt(g.startXMm).toFloat(),
                        UnitConverter.mmToPt(g.startYMm).toFloat(),
                        UnitConverter.mmToPt(g.endXMm).toFloat(),
                        UnitConverter.mmToPt(g.endYMm).toFloat(),
                        guidePaint,
                    )
                }
            }

            doc.finishPage(page)
            FileOutputStream(outputFile).use { fos ->
                doc.writeTo(fos)
            }
        } finally {
            doc.close()
        }
    }

    /**
     * Renders a print-ready raster sheet (PNG/JPEG), capping extreme memory allocations
     * on older/low-RAM devices while preserving exact aspect ratio.
     */
    fun renderSheetBitmap(
        photo: Bitmap,
        layout: SheetLayoutCalculator.SheetLayoutResult,
        showCutGuides: Boolean,
        maxSidePx: Int = 5200,
    ): Bitmap {
        val rawW = max(1, layout.pageWidthPx)
        val rawH = max(1, layout.pageHeightPx)
        val longest = max(rawW, rawH)
        val scale = if (longest > maxSidePx) maxSidePx.toFloat() / longest.toFloat() else 1f
        val outW = max(1, (rawW * scale).roundToInt())
        val outH = max(1, (rawH * scale).roundToInt())

        val output = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        canvas.drawColor(Color.WHITE)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val srcRect = Rect(0, 0, photo.width, photo.height)

        for (slot in layout.slots) {
            val l = slot.rectPx.left * scale
            val t = slot.rectPx.top * scale
            val r = slot.rectPx.right * scale
            val b = slot.rectPx.bottom * scale
            canvas.drawBitmap(photo, srcRect, RectF(l, t, r, b), paint)
        }

        if (showCutGuides && layout.cutGuides.isNotEmpty()) {
            val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(180, 100, 116, 139)
                strokeWidth = max(1f, min(3f, outW / 900f))
                style = Paint.Style.STROKE
                pathEffect = DashPathEffect(floatArrayOf(12f * scale, 10f * scale), 0f)
            }
            for (g in layout.cutGuides) {
                canvas.drawLine(
                    g.startXPx * scale,
                    g.startYPx * scale,
                    g.endXPx * scale,
                    g.endYPx * scale,
                    guidePaint,
                )
            }
        }
        return output
    }

    /**
     * Saves a raster sheet or single photo to [outputFile] as PNG or JPEG, with optional target-KB compression.
     */
    fun exportRaster(
        bitmap: Bitmap,
        format: PassportExportFormat,
        outputFile: File,
        targetKb: Int? = null,
    ): org.paperkit.core.imaging.CompressionResult {
        val imgFormat = if (format == PassportExportFormat.PNG) ImageFormat.PNG else ImageFormat.JPEG
        val result = if (targetKb != null && targetKb > 0) {
            ImageCompressor.compressToTargetSize(
                bitmap = bitmap,
                targetBytes = targetKb.toLong() * 1024L,
                format = imgFormat,
                allowDownscale = true,
                stripExif = true,
            )
        } else {
            ImageCompressor.compressWithQuality(
                bitmap = bitmap,
                format = imgFormat,
                quality = 95,
                stripExif = true,
            )
        }
        outputFile.writeBytes(result.bytes)
        return result
    }
}
