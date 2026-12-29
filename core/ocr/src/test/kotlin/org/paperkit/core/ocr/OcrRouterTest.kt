package org.paperkit.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Test

class OcrRouterTest {

    @Test
    fun `routes Indic Paddle scripts to Paddle and Bengali to Tesseract`() {
        val plan = OcrRouter.plan(
            requestedScripts = setOf(
                OcrScript.LATIN,
                OcrScript.DEVANAGARI,
                OcrScript.TAMIL,
                OcrScript.TELUGU,
                OcrScript.BENGALI,
            ),
            paddleAvailable = { it != OcrScript.BENGALI },
            tesseractAvailable = { it == OcrScript.BENGALI },
        )

        assertEquals(
            setOf(OcrScript.LATIN, OcrScript.DEVANAGARI, OcrScript.TAMIL, OcrScript.TELUGU),
            plan.paddleScripts,
        )
        assertEquals(setOf(OcrScript.BENGALI), plan.tesseractScripts)
    }

    @Test
    fun `falls back to Tesseract when Paddle pack missing for Tamil`() {
        val plan = OcrRouter.plan(
            requestedScripts = setOf(OcrScript.TAMIL),
            paddleAvailable = { false },
            tesseractAvailable = { it == OcrScript.TAMIL },
        )

        assertEquals(emptySet<OcrScript>(), plan.paddleScripts)
        assertEquals(setOf(OcrScript.TAMIL), plan.tesseractScripts)
    }

    @Test
    fun `keeps preferred engine when neither pack is installed so error is actionable`() {
        val plan = OcrRouter.plan(
            requestedScripts = setOf(OcrScript.DEVANAGARI, OcrScript.BENGALI),
            paddleAvailable = { false },
            tesseractAvailable = { false },
        )

        assertEquals(setOf(OcrScript.DEVANAGARI), plan.paddleScripts)
        assertEquals(setOf(OcrScript.BENGALI), plan.tesseractScripts)
    }

    @Test
    fun `maps script to expected Tesseract and Paddle model filenames`() {
        assertEquals("ben", OcrRouter.tesseractLangCode(OcrScript.BENGALI))
        assertEquals("eng", OcrRouter.tesseractLangCode(OcrScript.LATIN))
        assertEquals("en_PP-OCRv5_mobile_rec.onnx", OcrRouter.paddleRecModelFiles(OcrScript.LATIN).first)
        assertEquals("devanagari_PP-OCRv5_mobile_rec.onnx", OcrRouter.paddleRecModelFiles(OcrScript.DEVANAGARI).first)
        assertEquals("ta_PP-OCRv5_mobile_rec.onnx", OcrRouter.paddleRecModelFiles(OcrScript.TAMIL).first)
        assertEquals("te_PP-OCRv5_mobile_rec.onnx", OcrRouter.paddleRecModelFiles(OcrScript.TELUGU).first)
    }

    @Test
    fun `defaults empty script request to LATIN`() {
        val plan = OcrRouter.plan(
            requestedScripts = emptySet(),
            paddleAvailable = { it == OcrScript.LATIN },
            tesseractAvailable = { false },
        )
        assertEquals(setOf(OcrScript.LATIN), plan.paddleScripts)
        assertEquals(emptySet<OcrScript>(), plan.tesseractScripts)
    }

    @Test
    fun `MissingModelPackException formats actionable error message`() {
        val ex = MissingModelPackException(
            script = OcrScript.BENGALI,
            engineType = OcrEngineType.TESSERACT,
            expectedFiles = listOf("ben.traineddata"),
        )
        val msg = ex.message.orEmpty()
        assertEquals(OcrScript.BENGALI, ex.script)
        assertEquals(OcrEngineType.TESSERACT, ex.engineType)
        org.junit.Assert.assertTrue(msg.contains("Tesseract"))
        org.junit.Assert.assertTrue(msg.contains("ben.traineddata"))
    }

    @Test
    fun `OcrPackManager rejects unsafe filenames and language codes`() {
        org.junit.Assert.assertTrue(OcrPackManager.isSafeFileName("en_PP-OCRv5_mobile_rec.onnx"))
        org.junit.Assert.assertTrue(OcrPackManager.isSafeLangCode("hin"))
        org.junit.Assert.assertTrue(OcrPackManager.isSafeLangCode("chi_sim"))

        org.junit.Assert.assertFalse(OcrPackManager.isSafeFileName(""))
        org.junit.Assert.assertFalse(OcrPackManager.isSafeFileName(".onnx"))
        org.junit.Assert.assertFalse(OcrPackManager.isSafeFileName("../evil.onnx"))
        org.junit.Assert.assertFalse(OcrPackManager.isSafeFileName("a/b.onnx"))
        org.junit.Assert.assertFalse(OcrPackManager.isSafeFileName("a\\b.onnx"))
        org.junit.Assert.assertFalse(OcrPackManager.isSafeFileName("bad\u0000.onnx"))
        org.junit.Assert.assertFalse(OcrPackManager.isSafeLangCode(".."))
        org.junit.Assert.assertFalse(OcrPackManager.isSafeLangCode("eng/ben"))
        org.junit.Assert.assertFalse(OcrPackManager.isSafeLangCode("hin.traineddata"))
    }

    @Test
    fun `OcrRect skips NaN points and rects`() {
        val rect = OcrRect.fromPolygon(
            listOf(
                OcrPoint(Float.NaN, 10f),
                OcrPoint(10f, 20f),
                OcrPoint(50f, 40f),
            ),
        )
        assertEquals(OcrRect(10f, 20f, 50f, 40f), rect)
        assertEquals(OcrRect.EMPTY, OcrRect.fromPolygon(listOf(OcrPoint(Float.NaN, Float.NaN))))
        assertEquals(
            OcrRect(10f, 20f, 50f, 40f),
            OcrRect.union(listOf(OcrRect(Float.NaN, 0f, 10f, 10f), rect)),
        )
    }

    @Test
    fun `deduplicateOcrLines keeps higher-confidence overlapping box and preserves disjoint lines`() {
        val box = OcrRect(10f, 10f, 110f, 40f)
        val lines = listOf(
            OcrLine(text = "garbage", boundingBox = box, confidence = 0.40f, script = OcrScript.LATIN),
            OcrLine(text = "नमस्ते", boundingBox = box, confidence = 0.92f, script = OcrScript.DEVANAGARI),
            OcrLine(text = "Hello", boundingBox = OcrRect(10f, 60f, 110f, 90f), confidence = 0.88f, script = OcrScript.LATIN),
        )

        val deduped = deduplicateOcrLines(lines, iouThreshold = 0.55f)
        assertEquals(2, deduped.size)
        assertEquals(setOf("नमस्ते", "Hello"), deduped.map { it.text }.toSet())
    }
}
