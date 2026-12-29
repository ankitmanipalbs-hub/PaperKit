package org.paperkit.core.pdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.text.PositionedGlyphs
import android.graphics.text.TextRunShaper
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.annotation.RequiresApi
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Output of HarfBuzz-backed Indic text shaping.
 *
 * [bitmap] contains crisp high-DPI (300–600 DPI) shaped conjuncts & matras rendered
 * by Android's HarfBuzz engine via [StaticLayout], while [widthPt] and [heightPt]
 * give the exact PDF user-space bounding box to pair with an invisible searchable
 * Unicode text layer (`RenderingMode.NEITHER`).
 */
data class ShapedTextPatch(
    val bitmap: Bitmap,
    val widthPt: Float,
    val heightPt: Float,
    val dpi: Int,
    /** Distance in PDF points from the top of [bitmap] to the first line's baseline. */
    val baselineOffsetPt: Float = 0f,
)

/**
 * Optional vector-outline hook returned on API 31+ (`TextRunShaper.shapeTextRun`).
 */
data class ShapedGlyphRunOutline(
    val glyphCount: Int,
    val advancePx: Float,
    val fontSizePx: Float,
)

/**
 * Shapes complex Indic scripts (Devanagari, Tamil, Telugu, Bengali) accurately using
 * Android's native HarfBuzz text shaper so conjuncts, half-forms, and reordering matras
 * render faithfully inside exported PDFs without relying on PDFBox's limited GSUB support.
 */
object IndicTextShaper {

    private const val MAX_PATCH_DIM_PX = 4096

    /**
     * Renders [text] into a crisp transparent or background-matched [Bitmap] at [dpi]
     * (default `300`, clamped to `150..600`, automatically scaled down if the layout
     * would exceed 4096px on either axis so text is never clipped).
     */
    fun shapeToBitmap(
        text: String,
        typeface: Typeface,
        fontSizePt: Float,
        textColorArgb: Int,
        backgroundColorArgb: Int = Color.TRANSPARENT,
        maxWidthPt: Float? = null,
        horizontalScale: Float = 1f,
        dpi: Int = 300,
    ): ShapedTextPatch {
        val requestedDpi = dpi.coerceIn(150, 600)
        var effectiveScale = requestedDpi / 72f

        fun buildLayout(scale: Float): Triple<StaticLayout, Int, Float> {
            val fontSizePx = (fontSizePt * scale).coerceAtLeast(1f)
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                this.typeface = typeface
                this.textSize = fontSizePx
                this.color = textColorArgb
                this.textScaleX = horizontalScale.coerceIn(0.65f, 1.45f)
            }
            val desiredWidthPx = if (maxWidthPt != null && maxWidthPt > 0f) {
                max(1, ceil(maxWidthPt * scale).toInt())
            } else {
                val measured = text.split('\n').maxOfOrNull { line -> paint.measureText(line) } ?: 0f
                max(1, ceil(measured + fontSizePx * 0.25f).toInt())
            }
            val layout = StaticLayout.Builder
                .obtain(text, 0, text.length, paint, desiredWidthPx)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setIncludePad(true)
                .setLineSpacing(0f, 1.0f)
                .build()
            val paddingPx = max(2, (fontSizePx * 0.08f).roundToInt())
            return Triple(layout, paddingPx, fontSizePx)
        }

        var (layout, paddingPx, _) = buildLayout(effectiveScale)
        val rawW = layout.width + paddingPx * 2
        val rawH = layout.height + paddingPx * 2
        val maxSide = max(rawW, rawH)
        if (maxSide > MAX_PATCH_DIM_PX) {
            val downscale = (MAX_PATCH_DIM_PX - 4f) / maxSide.toFloat()
            effectiveScale = (effectiveScale * downscale).coerceAtLeast(0.25f)
            val rebuilt = buildLayout(effectiveScale)
            layout = rebuilt.first
            paddingPx = rebuilt.second
        }

        val bmpW = (layout.width + paddingPx * 2).coerceIn(4, MAX_PATCH_DIM_PX)
        val bmpH = (layout.height + paddingPx * 2).coerceIn(4, MAX_PATCH_DIM_PX)

        val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        if (backgroundColorArgb != Color.TRANSPARENT) {
            bitmap.eraseColor(backgroundColorArgb)
        }
        val canvas = Canvas(bitmap)
        canvas.save()
        canvas.translate(paddingPx.toFloat(), paddingPx.toFloat())
        layout.draw(canvas)
        canvas.restore()

        val baselineOffsetPx = if (layout.lineCount > 0) {
            (layout.getLineBaseline(0) + paddingPx).toFloat()
        } else {
            bmpH * 0.8f
        }

        return ShapedTextPatch(
            bitmap = bitmap,
            widthPt = bmpW / effectiveScale,
            heightPt = bmpH / effectiveScale,
            dpi = (effectiveScale * 72f).roundToInt().coerceAtLeast(1),
            baselineOffsetPt = baselineOffsetPx / effectiveScale,
        )
    }

    /**
     * API 31+ optional vector-outline shaping hook using [TextRunShaper].
     * Callers can inspect glyph counts & advance metrics or extend this to emit
     * raw PDF vector path outlines.
     */
    @RequiresApi(Build.VERSION_CODES.S)
    fun inspectShapedRunApi31(
        text: String,
        typeface: Typeface,
        fontSizePt: Float,
        dpi: Int = 300,
    ): ShapedGlyphRunOutline {
        val fontSizePx = fontSizePt * (dpi.coerceIn(150, 600) / 72f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.typeface = typeface
            this.textSize = fontSizePx
        }
        val glyphs: PositionedGlyphs = TextRunShaper.shapeTextRun(
            text,
            0,
            text.length,
            0,
            text.length,
            0f,
            0f,
            false,
            paint,
        )
        return ShapedGlyphRunOutline(
            glyphCount = glyphs.glyphCount(),
            advancePx = glyphs.advance,
            fontSizePx = fontSizePx,
        )
    }
}
