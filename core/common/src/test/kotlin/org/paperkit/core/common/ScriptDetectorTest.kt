package org.paperkit.core.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptDetectorTest {

    @Test
    fun `detects latin dominant text`() {
        assertEquals(TextScript.LATIN, ScriptDetector.detectDominant("Hello PaperKit 2026!"))
        assertFalse(ScriptDetector.containsIndic("Offline PDF tools 123"))
    }

    @Test
    fun `detects devanagari text`() {
        val hindi = "नमस्ते भारत दस्तावेज़"
        assertEquals(TextScript.DEVANAGARI, ScriptDetector.detectDominant(hindi))
        assertTrue(ScriptDetector.containsIndic(hindi))
        assertTrue(ScriptDetector.isIndic(TextScript.DEVANAGARI))
    }

    @Test
    fun `detects bengali tamil and telugu`() {
        assertEquals(TextScript.BENGALI, ScriptDetector.detectDominant("বাংলা নথি স্ক্যান"))
        assertEquals(TextScript.TAMIL, ScriptDetector.detectDominant("தமிழ் ஆவணம்"))
        assertEquals(TextScript.TELUGU, ScriptDetector.detectDominant("తెలుగు పత్రం"))
    }

    @Test
    fun `detects mixed scripts accurately`() {
        val mixed = "Invoice नं 123 தமிழ்"
        val scripts = ScriptDetector.detectAll(mixed)
        assertTrue(scripts.contains(TextScript.LATIN))
        assertTrue(scripts.contains(TextScript.DEVANAGARI))
        assertTrue(scripts.contains(TextScript.TAMIL))
        assertEquals(TextScript.LATIN, ScriptDetector.detectDominant(mixed))
    }

    @Test
    fun `punctuation only returns unknown`() {
        assertEquals(TextScript.UNKNOWN, ScriptDetector.detectDominant("12345 --- !?."))
    }

    @Test
    fun `danda and math symbols are excluded from script detection`() {
        assertEquals(TextScript.UNKNOWN, ScriptDetector.detectDominant("। ॥"))
        assertEquals(setOf(TextScript.BENGALI), ScriptDetector.detectAll("বাংলা।"))
        assertEquals(TextScript.UNKNOWN, ScriptDetector.detectDominant("10 × 20 ÷ 2"))
        assertEquals(TextScript.UNKNOWN, ScriptDetector.detectCodePoint(0x0951))
    }

    @Test
    fun `extended indic blocks are recognized`() {
        assertEquals(TextScript.DEVANAGARI, ScriptDetector.detectCodePoint(0x1CD0))
        assertEquals(TextScript.DEVANAGARI, ScriptDetector.detectCodePoint(0x11B00))
        assertEquals(TextScript.TAMIL, ScriptDetector.detectCodePoint(0x11FC0))
    }
}
