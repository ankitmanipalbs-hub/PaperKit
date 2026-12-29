package org.paperkit.core.common

import org.junit.Assert.assertEquals
import org.junit.Test

class UnitConverterTest {

    @Test
    fun `mm to px and back at 300 dpi`() {
        val px = UnitConverter.mmToPx(25.4, 300)
        assertEquals(300, px)
        assertEquals(25.4, UnitConverter.pxToMm(300, 300), 0.01)
    }

    @Test
    fun `a4 dimensions at 300 dpi`() {
        assertEquals(2480, UnitConverter.mmToPx(210.0, 300))
        assertEquals(3508, UnitConverter.mmToPx(297.0, 300))
    }

    @Test
    fun `cm inches pt conversions`() {
        assertEquals(35.0, UnitConverter.cmToMm(3.5), 0.001)
        assertEquals(72.0, UnitConverter.mmToPt(25.4), 0.01)
        assertEquals(25.4, UnitConverter.ptToMm(72.0), 0.01)
        assertEquals(4.0, UnitConverter.convert(101.6, LengthUnit.MM, LengthUnit.IN, 300), 0.01)
        assertEquals(1800, UnitConverter.toPx(6.0, LengthUnit.IN, 300))
        assertEquals(6.0, UnitConverter.fromPx(1800, LengthUnit.IN, 300), 0.001)
    }

    @Test
    fun `formatBytes handles all magnitudes`() {
        assertEquals("0 B", UnitConverter.formatBytes(0))
        assertEquals("512 B", UnitConverter.formatBytes(512))
        assertEquals("2.0 KB", UnitConverter.formatBytes(2048))
        assertEquals("1.50 MB", UnitConverter.formatBytes((1.5 * 1024 * 1024).toLong()))
        assertEquals("1.00 GB", UnitConverter.formatBytes(1024L * 1024L * 1024L))
    }

    @Test
    fun `savingsPercent computes positive and negative delta`() {
        assertEquals(60, UnitConverter.savingsPercent(1000, 400))
        assertEquals(0, UnitConverter.savingsPercent(0, 100))
        assertEquals(-20, UnitConverter.savingsPercent(100, 120))
        assertEquals(100, UnitConverter.savingsPercent(1000, -500))
    }

    @Test
    fun `formatBytes avoids 1024 boundary and supports TB`() {
        assertEquals("1.00 MB", UnitConverter.formatBytes(1024L * 1024L - 10L))
        assertEquals("1.00 GB", UnitConverter.formatBytes(1024L * 1024L * 1024L - 1024L))
        assertEquals("1.00 TB", UnitConverter.formatBytes(1024L * 1024L * 1024L * 1024L))
    }

    @Test
    fun `non-finite conversions do not throw`() {
        assertEquals(0, UnitConverter.mmToPx(Double.NaN, 300))
        assertEquals(Int.MAX_VALUE, UnitConverter.mmToPx(Double.POSITIVE_INFINITY, 300))
        assertEquals(Int.MIN_VALUE, UnitConverter.toPx(Double.NEGATIVE_INFINITY, LengthUnit.PX, 300))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `convert validates dpi even when units match`() {
        UnitConverter.convert(10.0, LengthUnit.MM, LengthUnit.MM, dpi = 0)
    }
}
