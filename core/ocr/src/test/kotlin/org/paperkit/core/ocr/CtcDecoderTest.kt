package org.paperkit.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CtcDecoderTest {

    @Test
    fun `collapses repeated tokens and removes blanks while preserving repeat across blank`() {
        // dict: 1 -> H, 2 -> E, 3 -> L, 4 -> O (0 is blank)
        val dict = listOf("H", "E", "L", "O")
        val indices = intArrayOf(0, 1, 1, 0, 2, 3, 3, 0, 3, 4, 0)
        val confs = FloatArray(indices.size) { 0.9f }

        val result = CtcDecoder.decodeIndices(
            indices = indices,
            confidences = confs,
            dictionary = dict,
            numClasses = dict.size + 1,
            blankIndex = 0,
        )

        assertEquals("HELLO", result.text)
        assertEquals(0.9f, result.confidence, 0.001f)
        assertEquals(5, result.tokenTimesteps.size)
    }

    @Test
    fun `decodes softmax from raw logits accurately`() {
        // 3 timesteps, 3 classes: 0 = blank, 1 = A, 2 = B
        val dict = listOf("A", "B")
        val logits = floatArrayOf(
            // t=0 -> strong A
            0.0f, 10.0f, 0.0f,
            // t=1 -> blank
            10.0f, 0.0f, 0.0f,
            // t=2 -> strong B
            0.0f, 0.0f, 10.0f,
        )

        val result = CtcDecoder.decode(
            output = logits,
            timeSteps = 3,
            numClasses = 3,
            dictionary = dict,
            blankIndex = 0,
            isProbabilities = false,
        )

        assertEquals("AB", result.text)
        assertTrue("Expected high softmax confidence, got ${result.confidence}", result.confidence > 0.99f)
    }

    @Test
    fun `preserves Devanagari combining marks and matras without dropping`() {
        // "हिंदी" = ह (U+0939) + ि (U+093F) + ं (U+0902) + द (U+0926) + ी (U+0940)
        val dict = listOf("ह", "\u093F", "\u0902", "द", "\u0940", " ")
        // Introduce an accidental space before matra ि to verify combining-mark attachment safety
        val indices = intArrayOf(1, 6, 2, 0, 3, 4, 4, 5)
        val confs = FloatArray(indices.size) { 0.85f }

        val result = CtcDecoder.decodeIndices(
            indices = indices,
            confidences = confs,
            dictionary = dict,
            numClasses = dict.size + 1,
            blankIndex = 0,
            normalizeIndic = true,
        )

        assertEquals("हि\u0902दी", result.text)
        assertEquals(0.85f, result.confidence, 0.001f)
    }

    @Test
    fun `all blanks returns empty string and zero confidence`() {
        val dict = listOf("A", "B")
        val indices = intArrayOf(0, 0, 0)
        val confs = floatArrayOf(0.99f, 0.98f, 0.97f)

        val result = CtcDecoder.decodeIndices(indices, confs, dict)
        assertEquals("", result.text)
        assertEquals(0f, result.confidence, 0.0001f)
    }

    @Test
    fun `parseDictionary trims carriage returns and appends space token once`() {
        val parsed = CtcDecoder.parseDictionary(listOf("a\r", "b\r", ""), appendSpaceToken = true)
        assertEquals(listOf("a", "b", " "), parsed)
        val reparsed = CtcDecoder.parseDictionary(parsed, appendSpaceToken = true)
        assertEquals(listOf("a", "b", " "), reparsed)
    }

    @Test
    fun `parseDictionary strips leading UTF-8 BOM`() {
        val parsed = CtcDecoder.parseDictionary(listOf("\uFEFFa", "b"), appendSpaceToken = false)
        assertEquals(listOf("a", "b"), parsed)
    }

    @Test
    fun `handles NaN and Inf logits without corrupting decoding or confidence`() {
        val dict = listOf("A", "B")
        val logits = floatArrayOf(
            // t=0: NaN at class 0 must NOT lock argmax onto blank
            Float.NaN, 12.0f, 0.0f,
            // t=1: all non-finite -> blank with 0 confidence
            Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
            // t=2: Inf alongside finite -> finite B selected cleanly
            Float.NEGATIVE_INFINITY, 0.0f, 12.0f,
        )

        val result = CtcDecoder.decode(
            output = logits,
            timeSteps = 3,
            numClasses = 3,
            dictionary = dict,
            blankIndex = 0,
            isProbabilities = false,
        )

        assertEquals("AB", result.text)
        assertTrue("Confidence must be finite in 0..1, got ${result.confidence}", result.confidence.isFinite() && result.confidence in 0.99f..1f)
    }

    @Test
    fun `handles NaN probabilities safely`() {
        val dict = listOf("A")
        val probs = floatArrayOf(0.1f, Float.NaN)
        val result = CtcDecoder.decode(
            output = probs,
            timeSteps = 1,
            numClasses = 2,
            dictionary = dict,
            blankIndex = 0,
            isProbabilities = true,
        )
        assertEquals("", result.text)
        assertEquals(0f, result.confidence, 0.0001f)
    }

    @Test
    fun `strips multiple accidental spaces before Indic combining marks`() {
        // "ह" + " " + " " + "ि" -> "हि"
        val dict = listOf("ह", "\u093F", " ")
        val indices = intArrayOf(1, 3, 0, 3, 2)
        val confs = FloatArray(indices.size) { 0.9f }

        val result = CtcDecoder.decodeIndices(
            indices = indices,
            confidences = confs,
            dictionary = dict,
            numClasses = dict.size + 1,
            blankIndex = 0,
            normalizeIndic = true,
        )

        assertEquals("हि", result.text)
        assertEquals(0.9f, result.confidence, 0.001f)
    }

    @Test
    fun `low confidence leading frame does not suppress high confidence frame in same run`() {
        val dict = listOf("A")
        val indices = intArrayOf(1, 1, 1)
        val confs = floatArrayOf(0.1f, 0.92f, 0.2f)

        val result = CtcDecoder.decodeIndices(
            indices = indices,
            confidences = confs,
            dictionary = dict,
            numClasses = dict.size + 1,
            blankIndex = 0,
            minConfidence = 0.5f,
        )

        assertEquals("A", result.text)
        assertEquals(0.92f, result.confidence, 0.001f)
        assertEquals(0, result.tokenTimesteps[0].startStep)
        assertEquals(2, result.tokenTimesteps[0].endStep)
    }

    @Test
    fun `excludes trimmed leading and trailing spaces from confidence`() {
        val dict = listOf("A", " ")
        val onlySpaces = CtcDecoder.decodeIndices(
            indices = intArrayOf(2, 0, 2),
            confidences = floatArrayOf(0.99f, 0.5f, 0.99f),
            dictionary = dict,
            numClasses = dict.size + 1,
        )
        assertEquals("", onlySpaces.text)
        assertEquals(0f, onlySpaces.confidence, 0.0001f)
        assertTrue(onlySpaces.tokenTimesteps.isEmpty())

        val padded = CtcDecoder.decodeIndices(
            indices = intArrayOf(2, 0, 1, 0, 2),
            confidences = floatArrayOf(0.10f, 0.5f, 0.90f, 0.5f, 0.10f),
            dictionary = dict,
            numClasses = dict.size + 1,
        )
        assertEquals("A", padded.text)
        assertEquals(0.90f, padded.confidence, 0.001f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects jagged 2D matrix`() {
        val matrix = arrayOf(
            floatArrayOf(0.1f, 0.9f),
            floatArrayOf(0.5f),
        )
        CtcDecoder.decode(matrix, listOf("A"), isProbabilities = true)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `guards Long overflow on timeSteps times numClasses`() {
        CtcDecoder.decode(
            output = FloatArray(4),
            timeSteps = 100_000,
            numClasses = 100_000,
            dictionary = listOf("A"),
        )
    }
}
