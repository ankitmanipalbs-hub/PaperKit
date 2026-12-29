package org.paperkit.core.ocr

import android.graphics.Bitmap
import android.os.SystemClock
import com.googlecode.tesseract.android.ResultIterator
import com.googlecode.tesseract.android.TessBaseAPI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Offline fallback OCR engine backed by Tesseract4Android (Apache 2.0).
 *
 * Reads `.traineddata` packs from `filesDir/tessdata/` for Bengali (`ben`) and
 * any of 100+ extra Tesseract languages imported locally by the user.
 */
class TesseractFallbackEngine(
    private val packManager: OcrPackManager,
) : OcrEngine {

    override val name: String = "Tesseract4Android (Offline)"
    override val engineType: OcrEngineType = OcrEngineType.TESSERACT

    private val mutex = Mutex()

    override fun isScriptAvailable(script: OcrScript): Boolean =
        packManager.isTesseractScriptInstalled(script)

    fun isLanguageAvailable(langCode: String): Boolean =
        packManager.isTesseractLangInstalled(langCode)

    override suspend fun recognize(bitmap: Bitmap, scripts: Set<OcrScript>): OcrPage =
        withContext(Dispatchers.Default) {
            val effective = scripts.ifEmpty { setOf(OcrScript.BENGALI) }
            val installed = effective.filter { packManager.isTesseractLangInstalled(OcrRouter.tesseractLangCode(it)) }
            val missing = effective - installed.toSet()

            if (installed.isEmpty()) {
                val primary = effective.first()
                val code = OcrRouter.tesseractLangCode(primary)
                throw MissingModelPackException(
                    script = primary,
                    engineType = OcrEngineType.TESSERACT,
                    expectedFiles = listOf("$code.traineddata"),
                )
            }

            val joinedLangs = installed
                .map { OcrRouter.tesseractLangCode(it) }
                .distinct()
                .joinToString("+")
            val page = recognizeWithLanguages(bitmap, joinedLangs, installed.toSet())
            if (missing.isEmpty()) {
                page
            } else {
                val extraWarning = "Tesseract skipped unavailable script(s): " +
                    missing.joinToString { "${it.displayName} (${OcrRouter.tesseractLangCode(it)}.traineddata)" }
                page.copy(warnings = page.warnings + extraWarning)
            }
        }

    /**
     * Recognizes text using explicit Tesseract ISO 639-3 language code(s),
     * e.g., `"ben"`, `"eng+ben"`, `"guj"`, `"kan"`, `"mal"`.
     */
    suspend fun recognizeWithLanguages(
        bitmap: Bitmap,
        languages: String,
        scriptHint: Set<OcrScript> = setOf(OcrScript.BENGALI),
    ): OcrPage = withContext(Dispatchers.Default) {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            throw OcrException("Invalid bitmap for Tesseract OCR (${bitmap.width}x${bitmap.height}, recycled=${bitmap.isRecycled}).")
        }

        val langTokens = parseAndValidateLanguages(languages)
        val missingFiles = langTokens
            .filterNot { packManager.isTesseractLangInstalled(it) }
            .map { "$it.traineddata" }
        if (missingFiles.isNotEmpty()) {
            val primaryScript = scriptHint.firstOrNull() ?: OcrScript.BENGALI
            throw MissingModelPackException(
                script = primaryScript,
                engineType = OcrEngineType.TESSERACT,
                expectedFiles = missingFiles,
            )
        }

        val sanitizedLanguages = langTokens.joinToString("+")
        val started = SystemClock.elapsedRealtime()
        mutex.withLock {
            val argbBitmap: Bitmap
            val recycleCopy: Boolean
            if (bitmap.config == Bitmap.Config.ARGB_8888) {
                argbBitmap = bitmap
                recycleCopy = false
            } else {
                argbBitmap = bitmap.copy(Bitmap.Config.ARGB_8888, false)
                    ?: throw OcrException("Failed to convert bitmap (${bitmap.config}) to ARGB_8888 for Tesseract.")
                recycleCopy = true
            }

            val api = TessBaseAPI()
            try {
                val ok = api.init(
                    packManager.tessRootDir.absolutePath,
                    sanitizedLanguages,
                    TessBaseAPI.OEM_LSTM_ONLY,
                )
                if (!ok) {
                    throw OcrException(
                        "Tesseract failed to initialize for language pack(s) '$sanitizedLanguages' in ${packManager.tessDataDir.absolutePath}.",
                    )
                }
                api.pageSegMode = TessBaseAPI.PageSegMode.PSM_AUTO
                api.setImage(argbBitmap)
                // Trigger recognition before iterating bounding boxes
                api.utF8Text

                val lines = extractLines(api, scriptHint.firstOrNull() ?: OcrScript.BENGALI)
                val sorted = ReadingOrderSorter.sort(lines, pageWidth = argbBitmap.width)

                OcrPage(
                    width = argbBitmap.width,
                    height = argbBitmap.height,
                    lines = sorted,
                    engineName = "$name [$sanitizedLanguages]",
                    scriptsUsed = scriptHint,
                    elapsedMs = SystemClock.elapsedRealtime() - started,
                )
            } finally {
                try {
                    api.recycle()
                } catch (_: Throwable) {
                    // Best-effort cleanup
                }
                if (recycleCopy && !argbBitmap.isRecycled) {
                    argbBitmap.recycle()
                }
            }
        }
    }

    private fun parseAndValidateLanguages(languages: String): List<String> {
        val trimmed = languages.trim()
        if (trimmed.isEmpty() || trimmed.contains('\u0000') || trimmed.contains("..") ||
            trimmed.contains('/') || trimmed.contains('\\')
        ) {
            throw IllegalArgumentException("Invalid Tesseract language specification: '$languages'")
        }
        val tokens = trimmed.split('+')
        if (tokens.any { it.isEmpty() || !SAFE_LANG_TOKEN_REGEX.matches(it) }) {
            throw IllegalArgumentException("Invalid Tesseract language token in '$languages'")
        }
        return tokens.distinct()
    }

    private fun extractLines(api: TessBaseAPI, defaultScript: OcrScript): List<OcrLine> {
        val iterator: ResultIterator = api.resultIterator ?: return emptyList()
        return try {
            val lines = mutableListOf<OcrLine>()
            iterator.begin()
            do {
                val lineText = iterator.getUTF8Text(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE)
                    ?.trim()
                    .orEmpty()
                if (lineText.isEmpty()) continue

                val rawConf = iterator.confidence(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE) / 100f
                val conf = if (rawConf.isFinite()) rawConf.coerceIn(0f, 1f) else 0f
                val boxArr = iterator.getBoundingBox(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE)
                val rect = if (boxArr != null && boxArr.size == 4) {
                    OcrRect(
                        left = boxArr[0].toFloat(),
                        top = boxArr[1].toFloat(),
                        right = boxArr[2].toFloat(),
                        bottom = boxArr[3].toFloat(),
                    )
                } else {
                    OcrRect.EMPTY
                }

                val polygon = listOf(
                    OcrPoint(rect.left, rect.top),
                    OcrPoint(rect.right, rect.top),
                    OcrPoint(rect.right, rect.bottom),
                    OcrPoint(rect.left, rect.bottom),
                )
                lines.add(
                    OcrLine(
                        text = lineText,
                        boundingBox = rect,
                        polygon = polygon,
                        confidence = conf,
                        script = defaultScript,
                    ),
                )
            } while (iterator.next(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE))
            lines
        } finally {
            try {
                iterator.delete()
            } catch (_: Throwable) {
                // Best-effort cleanup
            }
        }
    }

    companion object {
        private val SAFE_LANG_TOKEN_REGEX = Regex("^[A-Za-z0-9_-]+$")
    }
}
