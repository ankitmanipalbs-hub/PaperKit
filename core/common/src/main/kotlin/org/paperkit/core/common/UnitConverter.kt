package org.paperkit.core.common

import java.util.Locale
import kotlin.math.round
import kotlin.math.roundToInt

enum class LengthUnit(val label: String) {
    MM("mm"),
    CM("cm"),
    IN("in"),
    PT("pt"),
    PX("px"),
}

/**
 * Pure-JVM unit conversions between physical print units, PDF points, and raster pixels.
 */
object UnitConverter {
    private const val MM_PER_INCH = 25.4
    private const val PT_PER_INCH = 72.0
    private const val MM_PER_CM = 10.0

    fun mmToInches(mm: Double): Double = mm / MM_PER_INCH

    fun inchesToMm(inches: Double): Double = inches * MM_PER_INCH

    fun cmToMm(cm: Double): Double = cm * MM_PER_CM

    fun mmToCm(mm: Double): Double = mm / MM_PER_CM

    fun mmToPt(mm: Double): Double = (mm / MM_PER_INCH) * PT_PER_INCH

    fun ptToMm(pt: Double): Double = (pt / PT_PER_INCH) * MM_PER_INCH

    fun inchesToPx(inches: Double, dpi: Int): Int {
        require(dpi > 0) { "DPI must be positive, got $dpi" }
        return safeRoundToInt(inches * dpi)
    }

    fun pxToInches(px: Int, dpi: Int): Double {
        require(dpi > 0) { "DPI must be positive, got $dpi" }
        return px.toDouble() / dpi.toDouble()
    }

    fun mmToPx(mm: Double, dpi: Int): Int {
        require(dpi > 0) { "DPI must be positive, got $dpi" }
        return safeRoundToInt((mm / MM_PER_INCH) * dpi)
    }

    fun pxToMm(px: Int, dpi: Int): Double {
        require(dpi > 0) { "DPI must be positive, got $dpi" }
        return (px.toDouble() / dpi.toDouble()) * MM_PER_INCH
    }

    fun toPx(value: Double, unit: LengthUnit, dpi: Int): Int {
        require(dpi > 0) { "DPI must be positive, got $dpi" }
        return when (unit) {
            LengthUnit.MM -> mmToPx(value, dpi)
            LengthUnit.CM -> mmToPx(cmToMm(value), dpi)
            LengthUnit.IN -> inchesToPx(value, dpi)
            LengthUnit.PT -> mmToPx(ptToMm(value), dpi)
            LengthUnit.PX -> safeRoundToInt(value)
        }
    }

    fun fromPx(px: Int, unit: LengthUnit, dpi: Int): Double {
        require(dpi > 0) { "DPI must be positive, got $dpi" }
        return when (unit) {
            LengthUnit.MM -> pxToMm(px, dpi)
            LengthUnit.CM -> mmToCm(pxToMm(px, dpi))
            LengthUnit.IN -> pxToInches(px, dpi)
            LengthUnit.PT -> mmToPt(pxToMm(px, dpi))
            LengthUnit.PX -> px.toDouble()
        }
    }

    fun convert(value: Double, from: LengthUnit, to: LengthUnit, dpi: Int = 300): Double {
        require(dpi > 0) { "DPI must be positive, got $dpi" }
        if (from == to) return value
        val mm = when (from) {
            LengthUnit.MM -> value
            LengthUnit.CM -> cmToMm(value)
            LengthUnit.IN -> inchesToMm(value)
            LengthUnit.PT -> ptToMm(value)
            LengthUnit.PX -> pxToMm(safeRoundToInt(value), dpi)
        }
        return when (to) {
            LengthUnit.MM -> mm
            LengthUnit.CM -> mmToCm(mm)
            LengthUnit.IN -> mmToInches(mm)
            LengthUnit.PT -> mmToPt(mm)
            LengthUnit.PX -> mmToPx(mm, dpi).toDouble()
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 0L) return "0 B"
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (round(kb * 10.0) / 10.0 < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (round(mb * 100.0) / 100.0 < 1024.0) return String.format(Locale.US, "%.2f MB", mb)
        val gb = mb / 1024.0
        if (round(gb * 100.0) / 100.0 < 1024.0) return String.format(Locale.US, "%.2f GB", gb)
        val tb = gb / 1024.0
        return String.format(Locale.US, "%.2f TB", tb)
    }

    fun savingsPercent(originalBytes: Long, compressedBytes: Long): Int {
        if (originalBytes <= 0L) return 0
        val safeCompressed = compressedBytes.coerceAtLeast(0L)
        val ratio = (originalBytes.toDouble() - safeCompressed.toDouble()) / originalBytes.toDouble()
        val pct = ratio * 100.0
        if (!pct.isFinite()) return 0
        return pct.coerceIn(-(Int.MAX_VALUE.toDouble()), 100.0).roundToInt()
    }

    fun formatDimension(mm: Double, unit: LengthUnit = LengthUnit.MM, dpi: Int = 300): String {
        val value = convert(mm, LengthUnit.MM, unit, dpi)
        return when (unit) {
            LengthUnit.PX -> "${safeRoundToInt(value)} px"
            LengthUnit.MM -> String.format(Locale.US, "%.1f mm", value)
            LengthUnit.CM -> String.format(Locale.US, "%.2f cm", value)
            LengthUnit.IN -> String.format(Locale.US, "%.2f in", value)
            LengthUnit.PT -> String.format(Locale.US, "%.1f pt", value)
        }
    }

    private fun safeRoundToInt(value: Double): Int {
        if (value.isNaN()) return 0
        if (value >= Int.MAX_VALUE.toDouble()) return Int.MAX_VALUE
        if (value <= Int.MIN_VALUE.toDouble()) return Int.MIN_VALUE
        return value.roundToInt()
    }
}
