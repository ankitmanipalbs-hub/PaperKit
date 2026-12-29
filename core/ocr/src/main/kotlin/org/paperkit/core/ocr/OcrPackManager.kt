package org.paperkit.core.ocr

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Result of validating and importing an offline OCR model or dictionary file.
 */
sealed interface PackImportResult {
    data class Success(val packInfo: OcrPackInfo) : PackImportResult
    data class Error(val message: String, val cause: Throwable? = null) : PackImportResult
}

/**
 * Manages offline OCR packs on device:
 * - PaddleOCR `PP-OCRv5` ONNX models + dictionaries under `filesDir/ocr_models/paddle/`
 * - Tesseract4Android `.traineddata` packs under `filesDir/tessdata/`
 *
 * Extracts bundled assets if present, validates and imports user-selected files via SAF,
 * lists installed packs and disk usage, and removes imported packs cleanly.
 */
class OcrPackManager(
    private val context: Context,
) {
    val paddleDir: File = File(context.filesDir, "ocr_models/paddle")
    val tessRootDir: File = context.filesDir
    val tessDataDir: File = File(context.filesDir, "tessdata")

    private val extractMutex = Mutex()

    /**
     * Copies any bundled model assets found in `assets/ocr_models/paddle/` or
     * `assets/tessdata/` into app internal storage (idempotent, Mutex-guarded, atomic).
     */
    suspend fun ensureBundledAssetsExtracted(): Int = withContext(Dispatchers.IO) {
        extractMutex.withLock {
            ensureDir(paddleDir)
            ensureDir(tessDataDir)
            var extracted = 0
            extracted += extractAssetFolder("ocr_models/paddle", paddleDir)
            extracted += extractAssetFolder("tessdata", tessDataDir)
            extracted
        }
    }

    private fun extractAssetFolder(assetPath: String, targetDir: File): Int {
        val list = try {
            context.assets.list(assetPath)?.toList().orEmpty()
        } catch (_: IOException) {
            return 0
        }
        var count = 0
        for (name in list) {
            if (!isSafeFileName(name)) continue
            val childAssetPath = "$assetPath/$name"
            val subEntries = try {
                context.assets.list(childAssetPath)?.toList().orEmpty()
            } catch (_: IOException) {
                emptyList()
            }
            if (subEntries.isNotEmpty()) {
                val subTarget = resolveSafeChild(targetDir, name) ?: continue
                ensureDir(subTarget)
                count += extractAssetFolder(childAssetPath, subTarget)
                continue
            }

            val dest = resolveSafeChild(targetDir, name) ?: continue
            if (dest.isFile && dest.length() > 0L) continue

            val tempFile = File(targetDir, "$name.${UUID.randomUUID()}.tmp")
            try {
                ensureDir(targetDir)
                context.assets.open(childAssetPath).use { input ->
                    tempFile.outputStream().use { output ->
                        copyWithLimit(input, output, MAX_PACK_BYTES)
                    }
                }
                if (tempFile.length() == 0L) {
                    tempFile.delete()
                    continue
                }
                atomicMove(tempFile, dest)
                count++
            } catch (e: CancellationException) {
                tempFile.delete()
                throw e
            } catch (_: IOException) {
                tempFile.delete()
            }
        }
        return count
    }

    fun getPaddleDetModelFile(): File = File(paddleDir, OcrRouter.PADDLE_DET_MODEL_FILE)

    fun getPaddleRecModelFile(script: OcrScript): File =
        File(paddleDir, OcrRouter.paddleRecModelFiles(script).first)

    fun getPaddleDictFile(script: OcrScript): File =
        File(paddleDir, OcrRouter.paddleRecModelFiles(script).second)

    fun getTesseractDataFile(langCode: String): File {
        require(isSafeLangCode(langCode)) {
            "Invalid Tesseract language code: '$langCode'"
        }
        return resolveSafeChild(tessDataDir, "$langCode.traineddata")
            ?: throw IllegalArgumentException("Invalid Tesseract language code path: '$langCode'")
    }

    fun isPaddleDetInstalled(): Boolean {
        val f = getPaddleDetModelFile()
        return f.isFile && f.length() >= MIN_ONNX_BYTES
    }

    fun isPaddleScriptInstalled(script: OcrScript): Boolean {
        val model = getPaddleRecModelFile(script)
        val dict = getPaddleDictFile(script)
        return isPaddleDetInstalled() &&
            model.isFile && model.length() >= MIN_ONNX_BYTES &&
            dict.isFile && dict.length() >= MIN_DICT_BYTES
    }

    fun isTesseractLangInstalled(langCode: String): Boolean {
        if (!isSafeLangCode(langCode)) return false
        val f = resolveSafeChild(tessDataDir, "$langCode.traineddata") ?: return false
        return f.isFile && f.length() >= MIN_TRAINEDDATA_BYTES
    }

    fun isTesseractScriptInstalled(script: OcrScript): Boolean =
        isTesseractLangInstalled(OcrRouter.tesseractLangCode(script))

    /**
     * Lists all built-in pack slots (installed or missing) plus any extra user-imported
     * `.traineddata` packs discovered in `tessdata/`.
     */
    fun listPacks(): List<OcrPackInfo> {
        val packs = mutableListOf<OcrPackInfo>()

        // Shared Paddle DBNet detector
        val detFile = getPaddleDetModelFile()
        packs.add(
            OcrPackInfo(
                id = "paddle_det_v5",
                displayName = "PP-OCRv5 Text Detector (Required for ONNX)",
                engineType = OcrEngineType.PADDLE_ONNX,
                script = null,
                languageCode = "det",
                sizeBytes = if (detFile.isFile) detFile.length() else 0L,
                isInstalled = isPaddleDetInstalled(),
                filePath = detFile.absolutePath.takeIf { detFile.isFile },
                description = "Shared DBNet mobile detector (${OcrRouter.PADDLE_DET_MODEL_FILE})",
            ),
        )

        // Paddle recognition packs
        for (script in listOf(OcrScript.LATIN, OcrScript.DEVANAGARI, OcrScript.TAMIL, OcrScript.TELUGU)) {
            val (modelName, dictName) = OcrRouter.paddleRecModelFiles(script)
            val modelFile = File(paddleDir, modelName)
            val dictFile = File(paddleDir, dictName)
            val totalSize = (if (modelFile.isFile) modelFile.length() else 0L) +
                (if (dictFile.isFile) dictFile.length() else 0L)
            packs.add(
                OcrPackInfo(
                    id = "paddle_${script.isoCode}",
                    displayName = "PaddleOCR PP-OCRv5 — ${script.displayName}",
                    engineType = OcrEngineType.PADDLE_ONNX,
                    script = script,
                    languageCode = script.isoCode,
                    sizeBytes = totalSize,
                    isInstalled = modelFile.isFile && modelFile.length() >= MIN_ONNX_BYTES &&
                        dictFile.isFile && dictFile.length() >= MIN_DICT_BYTES,
                    filePath = modelFile.absolutePath.takeIf { modelFile.isFile },
                    description = "$modelName + $dictName",
                ),
            )
        }

        // Standard Bengali Tesseract pack
        val benFile = getTesseractDataFile("ben")
        packs.add(
            OcrPackInfo(
                id = "tess_ben",
                displayName = "Tesseract — Bengali (ben)",
                engineType = OcrEngineType.TESSERACT,
                script = OcrScript.BENGALI,
                languageCode = "ben",
                sizeBytes = if (benFile.isFile) benFile.length() else 0L,
                isInstalled = isTesseractLangInstalled("ben"),
                filePath = benFile.absolutePath.takeIf { benFile.isFile },
                description = "ben.traineddata (Apache 2.0)",
            ),
        )

        // Additional user-imported Tesseract languages
        val extraTessFiles = tessDataDir.listFiles { file ->
            file.isFile &&
                file.name.endsWith(".traineddata", ignoreCase = true) &&
                !file.name.equals("ben.traineddata", ignoreCase = true)
        }.orEmpty().sortedBy { it.name }

        for (file in extraTessFiles) {
            val langCode = file.name.substring(0, file.name.length - ".traineddata".length)
            val scriptMatch = OcrScript.entries.firstOrNull { OcrRouter.tesseractLangCode(it) == langCode }
            packs.add(
                OcrPackInfo(
                    id = "tess_$langCode",
                    displayName = "Tesseract — $langCode",
                    engineType = OcrEngineType.TESSERACT,
                    script = scriptMatch,
                    languageCode = langCode,
                    sizeBytes = file.length(),
                    isInstalled = file.length() >= MIN_TRAINEDDATA_BYTES,
                    filePath = file.absolutePath,
                    description = file.name,
                ),
            )
        }

        return packs
    }

    /**
     * Imports a `.onnx` model, `_dict.txt` dictionary, or `.traineddata` pack from a SAF [Uri].
     * Automatically infers the destination folder based on filename extension.
     */
    suspend fun importPackFromUri(
        uri: Uri,
        overrideFileName: String? = null,
    ): PackImportResult = withContext(Dispatchers.IO) {
        val rawName = overrideFileName ?: queryDisplayName(uri)
            ?: return@withContext PackImportResult.Error("Could not determine filename for selected pack.")

        if (!isSafeFileName(rawName)) {
            return@withContext PackImportResult.Error(
                "Invalid pack filename '$rawName'. Filenames must use only letters, digits, dots, underscores, or hyphens.",
            )
        }

        val (targetDir, engineType, minBytes, normalizedExt) = when {
            rawName.endsWith(".onnx", ignoreCase = true) ->
                PackSpec(paddleDir, OcrEngineType.PADDLE_ONNX, MIN_ONNX_BYTES, ".onnx")
            rawName.endsWith(".txt", ignoreCase = true) ->
                PackSpec(paddleDir, OcrEngineType.PADDLE_ONNX, MIN_DICT_BYTES, ".txt")
            rawName.endsWith(".traineddata", ignoreCase = true) ->
                PackSpec(tessDataDir, OcrEngineType.TESSERACT, MIN_TRAINEDDATA_BYTES, ".traineddata")
            else -> return@withContext PackImportResult.Error(
                "Unsupported file '$rawName'. Select a .onnx model, .txt dictionary, or .traineddata file.",
            )
        }

        val stem = rawName.substring(0, rawName.length - normalizedExt.length)
        if (stem.isBlank() || stem.startsWith('.')) {
            return@withContext PackImportResult.Error("Invalid pack filename '$rawName'.")
        }
        val safeName = "$stem$normalizedExt"
        if (normalizedExt == ".traineddata" && !isSafeLangCode(stem)) {
            return@withContext PackImportResult.Error(
                "Invalid Tesseract language filename '$safeName'.",
            )
        }

        ensureDir(targetDir)
        val finalFile = resolveSafeChild(targetDir, safeName)
            ?: return@withContext PackImportResult.Error("Rejected unsafe destination path for '$safeName'.")
        val tempFile = resolveSafeChild(targetDir, "$safeName.${UUID.randomUUID()}.tmp")
            ?: return@withContext PackImportResult.Error("Rejected unsafe temporary path for '$safeName'.")

        return@withContext try {
            val stream = context.contentResolver.openInputStream(uri)
                ?: return@withContext PackImportResult.Error("Unable to open input stream for '$safeName'.")
            stream.use { input ->
                tempFile.outputStream().use { output ->
                    copyWithLimit(input, output, MAX_PACK_BYTES)
                }
            }

            val writtenBytes = tempFile.length()
            if (writtenBytes < minBytes) {
                tempFile.delete()
                return@withContext PackImportResult.Error(
                    "File '$safeName' is too small ($writtenBytes bytes) to be a valid OCR pack.",
                )
            }

            val headerError = validatePackContent(tempFile, normalizedExt)
            if (headerError != null) {
                tempFile.delete()
                return@withContext PackImportResult.Error("File '$safeName' rejected: $headerError")
            }

            atomicMove(tempFile, finalFile)

            val langCode = if (safeName.equals(OcrRouter.PADDLE_DET_MODEL_FILE, ignoreCase = true)) {
                "det"
            } else {
                safeName.substringBefore('.').substringBefore('_')
            }
            PackImportResult.Success(
                OcrPackInfo(
                    id = "${engineType.name.lowercase()}_$safeName",
                    displayName = safeName,
                    engineType = engineType,
                    script = inferScriptFromFileName(safeName),
                    languageCode = langCode,
                    sizeBytes = finalFile.length(),
                    isInstalled = true,
                    filePath = finalFile.absolutePath,
                    description = "Imported offline pack ($safeName)",
                ),
            )
        } catch (e: CancellationException) {
            tempFile.delete()
            throw e
        } catch (t: Throwable) {
            tempFile.delete()
            PackImportResult.Error("Failed to import '$safeName': ${t.message}", t)
        }
    }

    /**
     * Deletes an installed pack file by [packId] (or underlying model+dict pair).
     */
    suspend fun deletePack(packId: String): Boolean = withContext(Dispatchers.IO) {
        when {
            packId == "paddle_det_v5" -> getPaddleDetModelFile().delete()
            packId.startsWith("paddle_") -> {
                val iso = packId.removePrefix("paddle_")
                val script = OcrScript.entries.firstOrNull { it.isoCode == iso } ?: return@withContext false
                val (modelName, dictName) = OcrRouter.paddleRecModelFiles(script)
                val deletedModel = resolveSafeChild(paddleDir, modelName)?.delete() ?: false
                val deletedDict = resolveSafeChild(paddleDir, dictName)?.delete() ?: false
                deletedModel || deletedDict
            }
            packId.startsWith("tess_") -> {
                val lang = packId.removePrefix("tess_")
                if (!isSafeLangCode(lang)) return@withContext false
                resolveSafeChild(tessDataDir, "$lang.traineddata")?.delete() ?: false
            }
            else -> false
        }
    }

    /**
     * Lists all extra installed Tesseract language codes (e.g., `["ben", "eng", "hin"]`).
     */
    fun listInstalledTesseractLanguages(): List<String> =
        tessDataDir.listFiles { f -> f.isFile && f.name.endsWith(".traineddata", ignoreCase = true) }
            .orEmpty()
            .filter { it.length() >= MIN_TRAINEDDATA_BYTES }
            .map { it.name.substring(0, it.name.length - ".traineddata".length) }
            .sorted()

    private fun inferScriptFromFileName(name: String): OcrScript? {
        val lower = name.lowercase()
        return when {
            lower.startsWith("en_") || lower.startsWith("eng.") -> OcrScript.LATIN
            lower.startsWith("devanagari") || lower.startsWith("hi_") || lower.startsWith("hin.") || lower.startsWith("mar.") -> OcrScript.DEVANAGARI
            lower.startsWith("ta_") || lower.startsWith("tam.") -> OcrScript.TAMIL
            lower.startsWith("te_") || lower.startsWith("tel.") -> OcrScript.TELUGU
            lower.startsWith("bn_") || lower.startsWith("ben.") -> OcrScript.BENGALI
            else -> null
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        val raw = try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) cursor.getString(idx) else null
                    } else null
                }
        } catch (_: Throwable) {
            null
        }
        if (raw != null) return raw
        return uri.lastPathSegment
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.substringAfterLast(':')
    }

    private fun ensureDir(dir: File) {
        if (!dir.exists()) {
            dir.mkdirs()
        }
    }

    private fun resolveSafeChild(dir: File, fileName: String): File? {
        if (!isSafeFileName(fileName)) return null
        return try {
            val dirCanonical = dir.canonicalFile
            val targetCanonical = File(dirCanonical, fileName).canonicalFile
            if (targetCanonical.parentFile == dirCanonical) targetCanonical else null
        } catch (_: IOException) {
            null
        }
    }

    private fun copyWithLimit(input: InputStream, output: OutputStream, maxBytes: Long): Long {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            total += read
            if (total > maxBytes) {
                throw IOException("File exceeds maximum allowed OCR pack size (${maxBytes / (1024 * 1024)} MB).")
            }
            output.write(buffer, 0, read)
        }
        output.flush()
        return total
    }

    private fun atomicMove(tempFile: File, finalFile: File) {
        val src = tempFile.toPath()
        val dst = finalFile.toPath()
        try {
            Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun validatePackContent(file: File, normalizedExt: String): String? {
        val header = ByteArray(64)
        val readCount = file.inputStream().use { input -> input.read(header) }
        if (readCount <= 0) return "File is empty."
        val sample = if (readCount == header.size) header else header.copyOf(readCount)

        if (startsWithMagic(sample, PNG_MAGIC)) return "File appears to be a PNG image."
        if (startsWithMagic(sample, JPEG_MAGIC)) return "File appears to be a JPEG image."
        if (startsWithMagic(sample, PDF_MAGIC)) return "File appears to be a PDF document."
        if (startsWithMagic(sample, ZIP_MAGIC_LOCAL) || startsWithMagic(sample, ZIP_MAGIC_EMPTY)) {
            return "File appears to be a ZIP archive rather than an unpacked model."
        }

        val asciiPrefix = sample.toString(Charsets.ISO_8859_1).trimStart().lowercase()
        if (asciiPrefix.startsWith("<!doctype") ||
            asciiPrefix.startsWith("<html") ||
            asciiPrefix.startsWith("<head") ||
            asciiPrefix.startsWith("<body") ||
            asciiPrefix.startsWith("<script")
        ) {
            return "File appears to be an HTML error page instead of an OCR pack."
        }

        return when (normalizedExt) {
            ".txt" -> {
                if (sample.any { it == 0.toByte() }) return "Dictionary file contains binary NUL bytes."
                val decoder = Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                try {
                    val bytes = file.readBytes()
                    if (bytes.any { it == 0.toByte() }) return "Dictionary file contains binary NUL bytes."
                    decoder.decode(ByteBuffer.wrap(bytes))
                    null
                } catch (_: Exception) {
                    "Dictionary file is not valid UTF-8 text."
                }
            }
            ".onnx", ".traineddata" -> {
                if (sample.all { it == 0.toByte() }) "Model file header contains only zero bytes." else null
            }
            else -> null
        }
    }

    private fun startsWithMagic(data: ByteArray, magic: ByteArray): Boolean {
        if (data.size < magic.size) return false
        for (i in magic.indices) {
            if (data[i] != magic[i]) return false
        }
        return true
    }

    private data class PackSpec(
        val targetDir: File,
        val engineType: OcrEngineType,
        val minBytes: Long,
        val normalizedExt: String,
    )

    companion object {
        internal const val MIN_ONNX_BYTES = 1024L
        internal const val MIN_TRAINEDDATA_BYTES = 1024L
        internal const val MIN_DICT_BYTES = 16L
        internal const val MAX_PACK_BYTES = 200L * 1024L * 1024L

        private val SAFE_NAME_REGEX = Regex("^[A-Za-z0-9._-]+$")
        private val SAFE_LANG_REGEX = Regex("^[A-Za-z0-9_-]+$")

        private val PNG_MAGIC = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
        private val JPEG_MAGIC = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
        private val PDF_MAGIC = byteArrayOf(0x25, 0x50, 0x44, 0x46) // %PDF
        private val ZIP_MAGIC_LOCAL = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
        private val ZIP_MAGIC_EMPTY = byteArrayOf(0x50, 0x4B, 0x05, 0x06)

        internal fun isSafeFileName(name: String): Boolean =
            name.isNotBlank() &&
                !name.startsWith('.') &&
                !name.contains('\u0000') &&
                !name.contains('/') &&
                !name.contains('\\') &&
                !name.contains("..") &&
                SAFE_NAME_REGEX.matches(name)

        internal fun isSafeLangCode(langCode: String): Boolean =
            langCode.isNotBlank() &&
                !langCode.startsWith('.') &&
                !langCode.contains('\u0000') &&
                !langCode.contains('/') &&
                !langCode.contains('\\') &&
                !langCode.contains("..") &&
                SAFE_LANG_REGEX.matches(langCode)
    }
}
