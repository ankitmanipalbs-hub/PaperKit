package org.paperkit.core.imaging

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc

/**
 * Visual typography traits estimated directly from a cropped scanned text line.
 * Used by `:core:pdf`'s font matcher to reproduce scanned ink color, size, weight,
 * slant, and serif style seamlessly.
 */
data class TextAppearance(
    val inkColorArgb: Int,
    val backgroundColorArgb: Int,
    val capHeightPx: Float,
    val strokeWidthPx: Float,
    val strokeWeightRatio: Float,
    val isBoldEstimate: Boolean,
    val italicSlantDegrees: Float,
    val isItalicEstimate: Boolean,
    val serifScore: Float,
    val isSerifEstimate: Boolean,
    val foregroundRatio: Float,
)

/**
 * Estimates ink color, cap height, stroke weight (regular vs bold), italic slant,
 * and serifness from a scanned text region using offline pixel statistics and OpenCV
 * `distanceTransform` when available.
 */
object TextAppearanceEstimator {

    fun estimate(source: Bitmap, region: Rect? = null): TextAppearance {
        require(!source.isRecycled) { "Bitmap is recycled" }
        if (source.width <= 0 || source.height <= 0) {
            return emptyForegroundAppearance(h = 12, bgColor = Color.WHITE)
        }

        val safeSrc = ensureSoftwareArgb8888(source)
        try {
            val left = (region?.left ?: 0).coerceIn(0, safeSrc.width - 1)
            val top = (region?.top ?: 0).coerceIn(0, safeSrc.height - 1)
            val right = (region?.right ?: safeSrc.width).coerceIn(left + 1, safeSrc.width)
            val bottom = (region?.bottom ?: safeSrc.height).coerceIn(top + 1, safeSrc.height)
            val w = right - left
            val h = bottom - top

            val bg = ImageInpainter.estimateBorderBackground(safeSrc, Rect(left, top, right, bottom), borderPx = 2)
            val bgColor = bg.colorArgb
            val bgLum = luminance(bgColor)

            val pixels = IntArray(w * h)
            safeSrc.getPixels(pixels, 0, w, left, top, w, h)

            // Separate foreground ink from background using 1D 2-means / Otsu on luminance,
            // anchored against the sampled border background so light-on-dark text works too.
            val lum = FloatArray(pixels.size)
            var minLum = 255f
            var maxLum = 0f
            for (i in pixels.indices) {
                val l = luminance(pixels[i])
                lum[i] = l
                if (l < minLum) minLum = l
                if (l > maxLum) maxLum = l
            }

            // Guard flat/uniform patches (including pure black or bright white) BEFORE clamping threshold.
            if (maxLum - minLum < 18f) {
                return emptyForegroundAppearance(h = h, bgColor = bgColor)
            }

            // Determine polarity (dark ink on light paper vs light ink on dark badge).
            val darkInk = abs(bgLum - minLum) >= abs(maxLum - bgLum)
            val threshold = computeOtsuOrSplitThreshold(lum, bgLum, darkInk)

            val fgMask = BooleanArray(w * h)
            val fgPixels = ArrayList<Int>()
            val fgLums = ArrayList<Float>()
            val rowCounts = IntArray(h)

            for (y in 0 until h) {
                val rowOffset = y * w
                var rowFg = 0
                for (x in 0 until w) {
                    val idx = rowOffset + x
                    val isFg = if (darkInk) lum[idx] < threshold else lum[idx] > threshold
                    if (isFg) {
                        fgMask[idx] = true
                        fgPixels.add(pixels[idx])
                        fgLums.add(lum[idx])
                        rowFg++
                    }
                }
                rowCounts[y] = rowFg
            }

            val fgRatio = fgPixels.size.toFloat() / (w * h).toFloat()
            if (fgPixels.isEmpty()) {
                return emptyForegroundAppearance(h = h, bgColor = bgColor)
            }

            // Pick actual pixel at the core-ink luminance percentile (avoids fabricated per-channel colors).
            val inkColor = estimateCoreInkColor(fgPixels, fgLums, darkInk)

            // Cap-height from active vertical projection rows.
            val activeThreshold = max(1, (rowCounts.maxOrNull() ?: 1) / 14)
            val firstRow = rowCounts.indexOfFirst { it >= activeThreshold }.takeIf { it >= 0 } ?: 0
            val lastRow = rowCounts.indexOfLast { it >= activeThreshold }.takeIf { it >= 0 } ?: (h - 1)
            val capHeightPx = (lastRow - firstRow + 1).toFloat().coerceAtLeast(1f)

            // Stroke width via OpenCV distanceTransform (fallback: horizontal/vertical run median).
            val strokeWidthPx = estimateStrokeWidthPx(fgMask, w, h)
            val strokeWeightRatio = (strokeWidthPx / capHeightPx).coerceIn(0.02f, 0.5f)
            val isBold = strokeWeightRatio >= 0.155f

            // Slant/italic angle heuristic via horizontal row-shear correlation.
            val slantDeg = estimateItalicSlantDegrees(fgMask, w, h, firstRow, lastRow)
            val isItalic = slantDeg >= 6.5f

            // Serifness heuristic: compare horizontal ink density at cap/baseline bands vs mid-stem band.
            val serifScore = estimateSerifScore(fgMask, w, h, firstRow, lastRow)
            val isSerif = serifScore >= 0.24f

            return TextAppearance(
                inkColorArgb = inkColor,
                backgroundColorArgb = bgColor,
                capHeightPx = capHeightPx,
                strokeWidthPx = strokeWidthPx,
                strokeWeightRatio = strokeWeightRatio,
                isBoldEstimate = isBold,
                italicSlantDegrees = slantDeg,
                isItalicEstimate = isItalic,
                serifScore = serifScore,
                isSerifEstimate = isSerif,
                foregroundRatio = fgRatio,
            )
        } finally {
            if (safeSrc !== source && !safeSrc.isRecycled) safeSrc.recycle()
        }
    }

    private fun emptyForegroundAppearance(h: Int, bgColor: Int): TextAppearance = TextAppearance(
        inkColorArgb = if (luminance(bgColor) < 128f) Color.WHITE else Color.BLACK,
        backgroundColorArgb = bgColor,
        capHeightPx = (h * 0.72f).coerceAtLeast(6f),
        strokeWidthPx = max(1f, h * 0.08f),
        strokeWeightRatio = 0.11f,
        isBoldEstimate = false,
        italicSlantDegrees = 0f,
        isItalicEstimate = false,
        serifScore = 0f,
        isSerifEstimate = false,
        foregroundRatio = 0f,
    )

    private fun estimateCoreInkColor(
        fgPixels: ArrayList<Int>,
        fgLums: ArrayList<Float>,
        darkInk: Boolean,
    ): Int {
        val sortedLums = fgLums.toFloatArray()
        sortedLums.sort()
        val pickIndex = if (darkInk) {
            (sortedLums.size * 0.25).toInt()
        } else {
            (sortedLums.size * 0.75).toInt()
        }.coerceIn(0, sortedLums.lastIndex)
        val targetLum = sortedLums[pickIndex]

        var bestPixel = fgPixels[0]
        var bestDiff = abs(fgLums[0] - targetLum)
        for (i in 1 until fgPixels.size) {
            val d = abs(fgLums[i] - targetLum)
            if (d < bestDiff) {
                bestDiff = d
                bestPixel = fgPixels[i]
            }
        }
        return Color.rgb(Color.red(bestPixel), Color.green(bestPixel), Color.blue(bestPixel))
    }

    private fun computeOtsuOrSplitThreshold(lum: FloatArray, bgLum: Float, darkInk: Boolean): Float {
        val hist = IntArray(256)
        for (l in lum) {
            hist[l.roundToInt().coerceIn(0, 255)]++
        }
        val total = lum.size.toDouble()
        var sumTotal = 0.0
        for (i in 0..255) sumTotal += i * hist[i].toDouble()

        var sumBg = 0.0
        var weightBg = 0.0
        var bestVar = -1.0
        var bestT = if (darkInk) bgLum - 40f else bgLum + 40f

        for (t in 0..255) {
            weightBg += hist[t]
            if (weightBg == 0.0) continue
            val weightFg = total - weightBg
            if (weightFg == 0.0) break

            sumBg += t * hist[t]
            val meanBg = sumBg / weightBg
            val meanFg = (sumTotal - sumBg) / weightFg
            val diff = meanBg - meanFg
            val betweenVar = weightBg * weightFg * diff * diff
            if (betweenVar > bestVar) {
                bestVar = betweenVar
                bestT = t.toFloat()
            }
        }

        // Keep threshold separated from background luminance without inverting flat extremes.
        return if (darkInk) {
            min(bestT, bgLum - 18f).coerceIn(0f, 255f)
        } else {
            max(bestT, bgLum + 18f).coerceIn(0f, 255f)
        }
    }

    private fun estimateStrokeWidthPx(fgMask: BooleanArray, w: Int, h: Int): Float {
        if (OpenCvInitializer.ensureInitialized()) {
            var mat: Mat? = null
            var dist: Mat? = null
            try {
                mat = Mat(h, w, CvType.CV_8UC1)
                dist = Mat()
                val bytes = ByteArray(fgMask.size) { i -> if (fgMask[i]) 255.toByte() else 0 }
                mat.put(0, 0, bytes)
                Imgproc.distanceTransform(mat, dist, Imgproc.DIST_L2, 3)

                // Collect local maxima / high ridge distances (approx half stroke width).
                val floatBuf = FloatArray(w * h)
                dist.get(0, 0, floatBuf)
                val ridgeValues = ArrayList<Float>()
                for (y in 1 until h - 1) {
                    val row = y * w
                    for (x in 1 until w - 1) {
                        val v = floatBuf[row + x]
                        if (v <= 0.4f) continue
                        val isLocalPeak =
                            (v >= floatBuf[row + x - 1] && v >= floatBuf[row + x + 1]) ||
                                (v >= floatBuf[row - w + x] && v >= floatBuf[row + w + x])
                        if (isLocalPeak) {
                            ridgeValues.add(v * 2f)
                        }
                    }
                }
                if (ridgeValues.isNotEmpty()) {
                    ridgeValues.sort()
                    return ridgeValues[ridgeValues.size / 2].coerceAtLeast(1f)
                }
                val maxVal = Core.minMaxLoc(dist).maxVal
                if (maxVal > 0.4) return (maxVal * 2.0).toFloat()
            } catch (_: Throwable) {
                // Fall through to pure-Kotlin run-length estimate.
            } finally {
                dist?.release()
                mat?.release()
            }
        }

        // Fallback: median horizontal foreground run length (ignoring wide bars).
        val runs = ArrayList<Int>()
        for (y in 0 until h) {
            val row = y * w
            var run = 0
            for (x in 0 until w) {
                if (fgMask[row + x]) {
                    run++
                } else if (run > 0) {
                    if (run < max(4, h / 2)) runs.add(run)
                    run = 0
                }
            }
            if (run > 0 && run < max(4, h / 2)) runs.add(run)
        }
        return if (runs.isEmpty()) {
            max(1f, h * 0.08f)
        } else {
            runs.sort()
            runs[runs.size / 2].toFloat()
        }
    }

    /**
     * Tests horizontal shear offsets (corresponding to forward slant angles `0°..20°`)
     * and returns the angle maximizing vertical column ink concentration.
     */
    private fun estimateItalicSlantDegrees(
        fgMask: BooleanArray,
        w: Int,
        h: Int,
        firstRow: Int,
        lastRow: Int,
    ): Float {
        val textH = lastRow - firstRow + 1
        if (textH < 8 || w < 12) return 0f

        var bestAngle = 0f
        var bestEnergy = -1.0
        val centerY = (firstRow + lastRow) * 0.5

        for (angle in 0..20 step 2) {
            val shear = kotlin.math.tan(Math.toRadians(angle.toDouble()))
            val colProj = IntArray(w + textH)
            val offset = textH / 2
            for (y in firstRow..lastRow) {
                val shift = ((y - centerY) * shear).roundToInt()
                val row = y * w
                for (x in 0 until w) {
                    if (fgMask[row + x]) {
                        val tx = x + shift + offset
                        if (tx in colProj.indices) colProj[tx]++
                    }
                }
            }
            var energy = 0.0
            for (c in colProj) energy += c.toDouble() * c.toDouble()
            if (energy > bestEnergy) {
                bestEnergy = energy
                bestAngle = angle.toFloat()
            }
        }
        return bestAngle
    }

    /**
     * Heuristic serif score comparing stroke-end horizontal expansion near baseline and cap-line
     * against vertical stem thickness in the middle band.
     */
    private fun estimateSerifScore(
        fgMask: BooleanArray,
        w: Int,
        h: Int,
        firstRow: Int,
        lastRow: Int,
    ): Float {
        val textH = lastRow - firstRow + 1
        if (textH < 10) return 0f

        val capEnd = (firstRow + max(1, (textH * 0.16f).roundToInt())).coerceAtMost(lastRow)
        val baseStart = (lastRow - max(1, (textH * 0.16f).roundToInt())).coerceAtLeast(firstRow)
        val midStart = (firstRow + (textH * 0.35f).roundToInt()).coerceAtMost(lastRow)
        val midEnd = (firstRow + (textH * 0.65f).roundToInt()).coerceAtLeast(midStart)

        val edgeTransitions = avgRowTransitions(fgMask, w, firstRow, capEnd) +
            avgRowTransitions(fgMask, w, baseStart, lastRow)
        val midDensity = avgRowDensity(fgMask, w, midStart, midEnd)
        val endDensity = 0.5f * (
            avgRowDensity(fgMask, w, firstRow, capEnd) +
                avgRowDensity(fgMask, w, baseStart, lastRow)
            )

        val expansionRatio = if (midDensity > 0.02f) endDensity / midDensity else 1f
        // Serif fonts tend to have wider horizontal ink feet/caps relative to stems.
        val densityComponent = ((expansionRatio - 0.95f) / 0.55f).coerceIn(0f, 1f)
        val transitionComponent = (edgeTransitions / max(8f, w * 0.18f)).coerceIn(0f, 1f)
        return (densityComponent * 0.7f + transitionComponent * 0.3f).coerceIn(0f, 1f)
    }

    private fun avgRowDensity(fgMask: BooleanArray, w: Int, startRow: Int, endRow: Int): Float {
        var count = 0
        var rows = 0
        for (y in startRow..endRow) {
            val row = y * w
            for (x in 0 until w) {
                if (fgMask[row + x]) count++
            }
            rows++
        }
        return if (rows == 0) 0f else count.toFloat() / (rows * w).toFloat()
    }

    private fun avgRowTransitions(fgMask: BooleanArray, w: Int, startRow: Int, endRow: Int): Float {
        var transitions = 0
        var rows = 0
        for (y in startRow..endRow) {
            val row = y * w
            var prev = false
            for (x in 0 until w) {
                val cur = fgMask[row + x]
                if (cur != prev) transitions++
                prev = cur
            }
            rows++
        }
        return if (rows == 0) 0f else transitions.toFloat() / rows.toFloat()
    }

    private fun luminance(color: Int): Float =
        0.299f * Color.red(color) + 0.587f * Color.green(color) + 0.114f * Color.blue(color)
}
