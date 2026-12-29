package org.paperkit.core.ocr

import android.graphics.Bitmap
import android.os.SystemClock

/**
 * Composite offline OCR engine that routes requests via [OcrRouter]:
 * - Latin / Devanagari / Tamil / Telugu → [PaddleOnnxOcrEngine] (`PP-OCRv5` Mobile ONNX)
 * - Bengali (and extra languages) → [TesseractFallbackEngine] (`Tesseract4Android`)
 *
 * Gracefully falls back when a pack is missing on the preferred engine and preserves
 * actionable [MissingModelPackException] details when no engine has the requested pack.
 */
class CompositeOcrEngine(
    private val paddleEngine: OcrEngine,
    private val tesseractEngine: OcrEngine,
) : OcrEngine {

    override val name: String = "PaperKit Offline OCR (PP-OCRv5 + Tesseract)"
    override val engineType: OcrEngineType = OcrEngineType.PADDLE_ONNX

    override fun isScriptAvailable(script: OcrScript): Boolean =
        paddleEngine.isScriptAvailable(script) || tesseractEngine.isScriptAvailable(script)

    override suspend fun recognize(bitmap: Bitmap, scripts: Set<OcrScript>): OcrPage {
        val started = SystemClock.elapsedRealtime()
        val plan = OcrRouter.plan(
            requestedScripts = scripts,
            paddleAvailable = paddleEngine::isScriptAvailable,
            tesseractAvailable = tesseractEngine::isScriptAvailable,
        )

        val collectedLines = mutableListOf<OcrLine>()
        val scriptsUsed = linkedSetOf<OcrScript>()
        val enginesUsed = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        var firstMissing: MissingModelPackException? = null

        if (plan.paddleScripts.isNotEmpty()) {
            try {
                val page = paddleEngine.recognize(bitmap, plan.paddleScripts)
                collectedLines.addAll(page.lines)
                scriptsUsed.addAll(page.scriptsUsed)
                enginesUsed.add(page.engineName)
                warnings.addAll(page.warnings)
            } catch (e: MissingModelPackException) {
                if (firstMissing == null) firstMissing = e
                warnings.add(e.message.orEmpty())
            }
        }

        if (plan.tesseractScripts.isNotEmpty()) {
            try {
                val page = tesseractEngine.recognize(bitmap, plan.tesseractScripts)
                collectedLines.addAll(page.lines)
                scriptsUsed.addAll(page.scriptsUsed)
                enginesUsed.add(page.engineName)
                warnings.addAll(page.warnings)
            } catch (e: MissingModelPackException) {
                if (firstMissing == null) firstMissing = e
                warnings.add(e.message.orEmpty())
            }
        }

        if (collectedLines.isEmpty() && firstMissing != null) {
            throw firstMissing
        }

        val deduped = deduplicateOcrLines(collectedLines)
        val sorted = ReadingOrderSorter.sort(deduped, pageWidth = bitmap.width)
        val elapsed = SystemClock.elapsedRealtime() - started
        return OcrPage(
            width = bitmap.width,
            height = bitmap.height,
            lines = sorted,
            engineName = enginesUsed.ifEmpty { listOf(name) }.joinToString(" + "),
            scriptsUsed = scriptsUsed.ifEmpty { scripts },
            elapsedMs = elapsed,
            warnings = warnings,
        )
    }
}
