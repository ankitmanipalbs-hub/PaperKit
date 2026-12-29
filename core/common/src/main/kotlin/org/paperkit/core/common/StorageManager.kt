package org.paperkit.core.common

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.UUID

/**
 * Centralized local storage, MediaStore export, FileProvider sharing, and safe
 * EXIF-aware bitmap decoding for PaperKit. Strictly offline.
 */
class StorageManager(
    private val context: Context,
    private val dispatchers: AppDispatchers = DefaultAppDispatchers(),
) {
    val workspaceCacheDir: File
        get() = File(context.cacheDir, "paperkit_work").apply { mkdirs() }

    val documentsDir: File
        get() = File(context.filesDir, "paperkit_docs").apply { mkdirs() }

    val tessdataDir: File
        get() = File(context.filesDir, "tessdata").apply { mkdirs() }

    val ocrModelsDir: File
        get() = File(context.filesDir, "ocr_models").apply { mkdirs() }

    fun createTempFile(prefix: String, extension: String, subDir: String = "work"): File {
        val safeSubDir = sanitizeSegment(subDir, fallback = "work", maxLength = 48)
        val dir = File(workspaceCacheDir, safeSubDir).apply { mkdirs() }
        assertContainedIn(dir, workspaceCacheDir)
        val safePrefix = sanitizeSegment(prefix, fallback = "tmp_", maxLength = 48)
        val cleanExt = sanitizeExtension(extension, fallback = "bin")
        val target = File(dir, "${safePrefix}${UUID.randomUUID().toString().replace("-", "").take(16)}.$cleanExt")
        assertContainedIn(target, workspaceCacheDir)
        return target
    }

    fun createOutputFile(displayName: String, extension: String): File {
        val cleanExt = sanitizeExtension(extension, fallback = "pdf")
        val maxBaseLength = (MAX_FILENAME_LENGTH - cleanExt.length - 12).coerceAtLeast(16)
        val safeName = sanitizeFileName(displayName, maxLength = maxBaseLength)
        val base = if (safeName.endsWith(".$cleanExt", ignoreCase = true)) {
            safeName.dropLast(cleanExt.length + 1).ifBlank { "paperkit_output" }
        } else {
            safeName
        }
        val docsRoot = documentsDir
        var candidate = File(docsRoot, "$base.$cleanExt")
        assertContainedIn(candidate, docsRoot)
        var counter = 1
        while (true) {
            val created = runCatching { candidate.createNewFile() }.getOrDefault(false)
            if (created) {
                return candidate
            }
            if (!candidate.exists()) {
                throw IllegalStateException("Failed to create output file: ${candidate.name}")
            }
            candidate = File(docsRoot, "${base}_$counter.$cleanExt")
            assertContainedIn(candidate, docsRoot)
            counter++
        }
    }

    fun getUriForFile(file: File): Uri {
        val authority = "${context.packageName}.fileprovider"
        return FileProvider.getUriForFile(context, authority, file)
    }

    suspend fun copyUriToFile(
        uri: Uri,
        target: File? = null,
    ): File = withContext(dispatchers.io) {
        val resolvedTarget = target ?: createTempFile("import_", guessExtension(uri))
        resolvedTarget.parentFile?.mkdirs()
        var succeeded = false
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Unable to open input stream for URI: $uri")
            input.use { src ->
                FileOutputStream(resolvedTarget).use { dst ->
                    copyWithLimit(src, dst, MAX_IMPORT_BYTES)
                }
            }
            succeeded = true
            resolvedTarget
        } finally {
            if (!succeeded && resolvedTarget.exists()) {
                runCatching { resolvedTarget.delete() }
            }
        }
    }

    suspend fun decodeBitmapSafely(
        uri: Uri,
        maxDimensionPx: Int = 2048,
    ): Bitmap = withContext(dispatchers.io) {
        val safeMaxDim = maxDimensionPx.coerceIn(1, MAX_DECODE_DIMENSION_PX)
        val tempFile = createTempFile("decode_", "bin", subDir = "decode")
        try {
            openInputStream(uri).use { src ->
                FileOutputStream(tempFile).use { dst ->
                    copyWithLimit(src, dst, MAX_IMAGE_IMPORT_BYTES)
                }
            }
            decodeBitmapFromFile(tempFile, safeMaxDim)
        } finally {
            runCatching { tempFile.delete() }
        }
    }

    suspend fun decodeBitmapSafely(
        file: File,
        maxDimensionPx: Int = 2048,
    ): Bitmap = withContext(dispatchers.io) {
        val safeMaxDim = maxDimensionPx.coerceIn(1, MAX_DECODE_DIMENSION_PX)
        decodeBitmapFromFile(file, safeMaxDim)
    }

    private fun decodeBitmapFromFile(file: File, maxDimensionPx: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalStateException("Failed to read image dimensions from file: ${file.name}")
        }
        val orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        var sampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxDimensionPx)
        var lastError: OutOfMemoryError? = null
        repeat(MAX_OOM_RETRIES) {
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            var raw: Bitmap? = null
            try {
                raw = BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
                    ?: throw IllegalStateException("Failed to decode bitmap from file: ${file.absolutePath}")
                return applyExifOrientation(raw, orientation)
            } catch (oom: OutOfMemoryError) {
                raw?.let { if (!it.isRecycled) it.recycle() }
                lastError = oom
                if (sampleSize > Int.MAX_VALUE / 2) throw oom
                sampleSize *= 2
            }
        }
        throw lastError ?: IllegalStateException("Failed to decode bitmap from file: ${file.absolutePath}")
    }

    suspend fun saveBitmapToMediaStore(
        bitmap: Bitmap,
        displayName: String,
        mimeType: String = "image/jpeg",
        quality: Int = 92,
        relativeSubdir: String = "PaperKit",
    ): Uri = withContext(dispatchers.io) {
        val compressFormat = when (mimeType.lowercase(Locale.ROOT)) {
            "image/png" -> Bitmap.CompressFormat.PNG
            "image/webp" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            else -> Bitmap.CompressFormat.JPEG
        }
        val safeName = sanitizeFileName(displayName)
        val safeSubdir = sanitizeSegment(relativeSubdir, fallback = "PaperKit", maxLength = 64)
        val resolver = context.contentResolver

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return@withContext saveLegacyMediaStoreFile(
                isImage = true,
                safeSubdir = safeSubdir,
                safeName = safeName,
                mimeType = mimeType,
            ) { out ->
                val ok = bitmap.compress(compressFormat, quality.coerceIn(1, 100), out)
                if (!ok) throw IllegalStateException("Bitmap compression failed for $safeName")
            }
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$safeSubdir")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val uri = resolver.insert(collection, values)
            ?: throw IllegalStateException("Failed to create MediaStore image entry for $safeName")

        try {
            resolver.openOutputStream(uri)?.use { out ->
                val ok = bitmap.compress(compressFormat, quality.coerceIn(1, 100), out)
                if (!ok) throw IllegalStateException("Bitmap compression failed for $safeName")
            } ?: throw IllegalStateException("Failed to open output stream for $uri")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            val updated = resolver.update(uri, values, null, null)
            if (updated <= 0) {
                throw IllegalStateException("Failed to finalize MediaStore entry for $safeName")
            }
            uri
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }

    suspend fun saveFileToMediaStore(
        source: File,
        displayName: String,
        mimeType: String,
        relativeSubdir: String = "PaperKit",
    ): Uri = withContext(dispatchers.io) {
        val safeName = sanitizeFileName(displayName)
        val safeSubdir = sanitizeSegment(relativeSubdir, fallback = "PaperKit", maxLength = 64)
        val isImage = mimeType.startsWith("image/", ignoreCase = true)
        val resolver = context.contentResolver

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return@withContext saveLegacyMediaStoreFile(
                isImage = isImage,
                safeSubdir = safeSubdir,
                safeName = safeName,
                mimeType = mimeType,
            ) { out ->
                source.inputStream().use { src ->
                    src.copyTo(out, bufferSize = DEFAULT_BUFFER_SIZE)
                }
            }
        }

        val baseDir = if (isImage) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_DOWNLOADS
        val collection = if (isImage) {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Downloads.EXTERNAL_CONTENT_URI
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$baseDir/$safeSubdir")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values)
            ?: throw IllegalStateException("Failed to create MediaStore entry for $safeName")

        try {
            source.inputStream().use { src ->
                resolver.openOutputStream(uri)?.use { dst ->
                    src.copyTo(dst, bufferSize = DEFAULT_BUFFER_SIZE)
                } ?: throw IllegalStateException("Failed to open output stream for $uri")
            }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            val updated = resolver.update(uri, values, null, null)
            if (updated <= 0) {
                throw IllegalStateException("Failed to finalize MediaStore entry for $safeName")
            }
            uri
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }

    @Suppress("DEPRECATION")
    private fun saveLegacyMediaStoreFile(
        isImage: Boolean,
        safeSubdir: String,
        safeName: String,
        mimeType: String,
        writer: (java.io.OutputStream) -> Unit,
    ): Uri {
        val publicRoot = Environment.getExternalStoragePublicDirectory(
            if (isImage) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_DOWNLOADS,
        )
        val targetDir = File(publicRoot, safeSubdir)
        assertContainedIn(targetDir, publicRoot)
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            throw IllegalStateException("Cannot create export folder: ${targetDir.absolutePath}")
        }
        val ext = safeName.substringAfterLast('.', "")
        val base = if (ext.isNotEmpty() && ext != safeName) safeName.dropLast(ext.length + 1) else safeName
        var dest = File(targetDir, safeName)
        var counter = 1
        while (dest.exists()) {
            dest = if (ext.isNotEmpty() && ext != safeName) {
                File(targetDir, "${base}_$counter.$ext")
            } else {
                File(targetDir, "${base}_$counter")
            }
            counter++
        }
        assertContainedIn(dest, targetDir)

        var succeeded = false
        try {
            FileOutputStream(dest).use(writer)
            succeeded = true
        } finally {
            if (!succeeded && dest.exists()) {
                runCatching { dest.delete() }
            }
        }

        val collection = if (isImage) {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Files.getContentUri("external")
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, dest.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.DATA, dest.absolutePath)
            put(MediaStore.MediaColumns.SIZE, dest.length())
        }
        val inserted = runCatching { context.contentResolver.insert(collection, values) }.getOrNull()
        return inserted ?: Uri.fromFile(dest)
    }

    fun getCacheSizeBytes(): Long = directorySize(workspaceCacheDir)

    suspend fun clearWorkspaceCache(): Long = withContext(dispatchers.io) {
        val root = workspaceCacheDir
        val before = directorySize(root)
        val rootCanonical = runCatching { root.canonicalPath }.getOrNull()
        root.listFiles()?.forEach { child ->
            runCatching {
                val childCanonical = child.canonicalPath
                if (rootCanonical == null || childCanonical.startsWith(rootCanonical + File.separator)) {
                    child.deleteRecursively()
                }
            }
        }
        before
    }

    fun queryDisplayName(uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
    }

    fun guessExtension(uri: Uri): String {
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        if (!mime.isNullOrBlank()) {
            MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)?.let { ext ->
                val sanitized = ext.lowercase(Locale.ROOT).filter { it in 'a'..'z' || it in '0'..'9' }
                if (sanitized.length in 1..10) return sanitized
            }
        }
        val name = queryDisplayName(uri) ?: uri.lastPathSegment ?: return "bin"
        val rawExt = name.substringAfterLast('.', "")
        return sanitizeExtension(rawExt, fallback = "bin")
    }

    fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (ext) {
            "pdf" -> "application/pdf"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }
    }

    private fun openInputStream(uri: Uri): InputStream =
        context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Cannot open stream for URI: $uri")

    private fun copyWithLimit(src: InputStream, dst: java.io.OutputStream, maxBytes: Long): Long {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val read = src.read(buffer)
            if (read == -1) break
            total += read
            if (total > maxBytes) {
                throw IllegalStateException("File exceeds maximum allowed size (${maxBytes / (1024L * 1024L)} MB)")
            }
            dst.write(buffer, 0, read)
        }
        return total
    }

    private fun directorySize(dir: File): Long {
        if (!dir.exists()) return 0L
        return runCatching {
            dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }.getOrDefault(0L)
    }

    private fun sanitizeExtension(extension: String, fallback: String): String {
        val cleaned = extension.trim().trimStart('.').lowercase(Locale.ROOT)
        return if (EXTENSION_REGEX.matches(cleaned)) cleaned else fallback
    }

    private fun sanitizeSegment(raw: String, fallback: String, maxLength: Int): String {
        val cleaned = raw.trim()
            .replace(Regex("[/\\\\\\u0000]"), "_")
            .replace("..", "_")
            .replace(Regex("[^a-zA-Z0-9._\\-]"), "_")
            .take(maxLength)
            .trim()
        return if (cleaned.isBlank() || cleaned == "." || cleaned == "..") fallback else cleaned
    }

    private fun sanitizeFileName(name: String, maxLength: Int = MAX_FILENAME_LENGTH): String {
        val cleaned = name.trim()
            .replace(Regex("[/\\\\\\u0000]"), "_")
            .replace("..", "_")
            .replace(Regex("[^a-zA-Z0-9._\\- ]"), "_")
            .trim()
            .take(maxLength)
            .trim()
        return if (cleaned.isBlank() || cleaned == "." || cleaned == "..") "paperkit_output" else cleaned
    }

    private fun assertContainedIn(candidate: File, root: File) {
        val rootPath = root.canonicalPath
        val candidatePath = candidate.canonicalPath
        if (candidatePath != rootPath && !candidatePath.startsWith(rootPath + File.separator)) {
            throw SecurityException("Path escapes allowed directory: ${candidate.name}")
        }
    }

    private fun calculateInSampleSize(width: Int, height: Int, maxDimensionPx: Int): Int {
        var inSampleSize = 1L
        if (width <= 0 || height <= 0 || maxDimensionPx <= 0) return 1
        val maxSide = maxOf(width, height).toLong()
        val limit = maxDimensionPx.toLong()
        while (maxSide / inSampleSize > limit && inSampleSize < Int.MAX_VALUE / 2) {
            inSampleSize *= 2L
        }
        return inSampleSize.toInt()
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                // Main-diagonal reflection (x, y) -> (y, x): flip X then rotate 270° CW
                matrix.preScale(-1f, 1f)
                matrix.postRotate(270f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                // Anti-diagonal reflection (x, y) -> (-y, -x): flip X then rotate 90° CW
                matrix.preScale(-1f, 1f)
                matrix.postRotate(90f)
            }
            else -> return bitmap
        }
        val rotated = try {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        } catch (t: Throwable) {
            if (!bitmap.isRecycled) bitmap.recycle()
            throw t
        }
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    companion object {
        const val MAX_IMPORT_BYTES: Long = 512L * 1024L * 1024L
        private const val MAX_IMAGE_IMPORT_BYTES: Long = 128L * 1024L * 1024L
        private const val MAX_DECODE_DIMENSION_PX: Int = 8192
        private const val MAX_OOM_RETRIES: Int = 5
        private const val MAX_FILENAME_LENGTH: Int = 180
        private val EXTENSION_REGEX = Regex("^[a-z0-9]{1,10}$")
    }
}
