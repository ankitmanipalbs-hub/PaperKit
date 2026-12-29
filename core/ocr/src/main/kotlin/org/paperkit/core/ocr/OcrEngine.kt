package org.paperkit.core.ocr

import android.graphics.Bitmap

/**
 * Unified interface for on-device OCR engines.
 *
 * Implementations run completely offline with zero network access.
 */
interface OcrEngine {
    val name: String
    val engineType: OcrEngineType

    /**
     * Checks whether the required offline model/language pack is available locally
     * for [script] without throwing.
     */
    fun isScriptAvailable(script: OcrScript): Boolean

    /**
     * Recognizes text inside [bitmap] constrained or prioritized to [scripts].
     *
     * @throws MissingModelPackException when required local model files are absent.
     */
    suspend fun recognize(bitmap: Bitmap, scripts: Set<OcrScript>): OcrPage
}

/**
 * Pure-Kotlin routing policy decoupled from Android Bitmaps so routing rules
 * can be unit-tested on the JVM.
 */
object OcrRouter {

    data class RoutingPlan(
        val paddleScripts: Set<OcrScript>,
        val tesseractScripts: Set<OcrScript>,
    ) {
        val isEmpty: Boolean get() = paddleScripts.isEmpty() && tesseractScripts.isEmpty()
    }

    /**
     * Routes English/Latin, Devanagari, Tamil, and Telugu to PaddleOCR PP-OCRv5 (ONNX),
     * and Bengali (plus any extra script preferring Tesseract) to Tesseract4Android.
     *
     * When Paddle does not have a pack installed for a requested script but Tesseract
     * does, falls back cleanly to Tesseract for that script so OCR can still succeed.
     */
    fun plan(
        requestedScripts: Set<OcrScript>,
        paddleAvailable: (OcrScript) -> Boolean,
        tesseractAvailable: (OcrScript) -> Boolean,
    ): RoutingPlan {
        val effective = requestedScripts.ifEmpty { setOf(OcrScript.LATIN) }
        val paddle = linkedSetOf<OcrScript>()
        val tesseract = linkedSetOf<OcrScript>()

        for (script in effective) {
            when (script.preferredEngine) {
                OcrEngineType.PADDLE_ONNX -> when {
                    paddleAvailable(script) -> paddle.add(script)
                    tesseractAvailable(script) -> tesseract.add(script)
                    else -> paddle.add(script) // surface actionable Paddle missing-pack error
                }
                OcrEngineType.TESSERACT -> when {
                    tesseractAvailable(script) -> tesseract.add(script)
                    paddleAvailable(script) -> paddle.add(script)
                    else -> tesseract.add(script) // surface actionable Tesseract missing-pack error
                }
            }
        }
        return RoutingPlan(
            paddleScripts = paddle,
            tesseractScripts = tesseract,
        )
    }

    /**
     * Maps [OcrScript] to the Tesseract `.traineddata` ISO 639-3 language code.
     */
    fun tesseractLangCode(script: OcrScript): String = when (script) {
        OcrScript.LATIN -> "eng"
        OcrScript.DEVANAGARI -> "hin"
        OcrScript.TAMIL -> "tam"
        OcrScript.TELUGU -> "tel"
        OcrScript.BENGALI -> "ben"
    }

    /**
     * Expected PaddleOCR PP-OCRv5 recognition model & dictionary filenames.
     */
    fun paddleRecModelFiles(script: OcrScript): Pair<String, String> = when (script) {
        OcrScript.LATIN -> "en_PP-OCRv5_mobile_rec.onnx" to "en_dict.txt"
        OcrScript.DEVANAGARI -> "devanagari_PP-OCRv5_mobile_rec.onnx" to "devanagari_dict.txt"
        OcrScript.TAMIL -> "ta_PP-OCRv5_mobile_rec.onnx" to "ta_dict.txt"
        OcrScript.TELUGU -> "te_PP-OCRv5_mobile_rec.onnx" to "te_dict.txt"
        OcrScript.BENGALI -> "bn_PP-OCRv5_mobile_rec.onnx" to "bn_dict.txt"
    }

    const val PADDLE_DET_MODEL_FILE = "PP-OCRv5_mobile_det.onnx"
}
