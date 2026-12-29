package org.paperkit.core.ocr

/**
 * Supported OCR scripts in PaperKit.
 *
 * - [LATIN], [DEVANAGARI], [TAMIL], and [TELUGU] are routed primarily to
 *   PaddleOCR PP-OCRv5 Mobile via ONNX Runtime Android.
 * - [BENGALI] (and any extra Tesseract language pack) is routed to
 *   Tesseract4Android using local `.traineddata` packs.
 */
enum class OcrScript(
    val displayName: String,
    val isoCode: String,
    val preferredEngine: OcrEngineType,
) {
    LATIN("English / Latin", "en", OcrEngineType.PADDLE_ONNX),
    DEVANAGARI("Devanagari (Hindi / Marathi)", "hi", OcrEngineType.PADDLE_ONNX),
    TAMIL("Tamil", "ta", OcrEngineType.PADDLE_ONNX),
    TELUGU("Telugu", "te", OcrEngineType.PADDLE_ONNX),
    BENGALI("Bengali", "ben", OcrEngineType.TESSERACT),
}

enum class OcrEngineType {
    PADDLE_ONNX,
    TESSERACT,
}

data class OcrPoint(
    val x: Float,
    val y: Float,
)

data class OcrRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
    val area: Float get() = width * height

    companion object {
        val EMPTY = OcrRect(0f, 0f, 0f, 0f)

        fun fromPolygon(points: List<OcrPoint>): OcrRect {
            if (points.isEmpty()) return EMPTY
            var minX = Float.POSITIVE_INFINITY
            var minY = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY
            var maxY = Float.NEGATIVE_INFINITY
            var foundFinite = false
            for (p in points) {
                if (!p.x.isFinite() || !p.y.isFinite()) continue
                foundFinite = true
                if (p.x < minX) minX = p.x
                if (p.y < minY) minY = p.y
                if (p.x > maxX) maxX = p.x
                if (p.y > maxY) maxY = p.y
            }
            return if (foundFinite) OcrRect(minX, minY, maxX, maxY) else EMPTY
        }

        fun union(rects: List<OcrRect>): OcrRect {
            if (rects.isEmpty()) return EMPTY
            var minX = Float.POSITIVE_INFINITY
            var minY = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY
            var maxY = Float.NEGATIVE_INFINITY
            var foundFinite = false
            for (r in rects) {
                if (!r.left.isFinite() || !r.top.isFinite() || !r.right.isFinite() || !r.bottom.isFinite()) continue
                foundFinite = true
                if (r.left < minX) minX = r.left
                if (r.top < minY) minY = r.top
                if (r.right > maxX) maxX = r.right
                if (r.bottom > maxY) maxY = r.bottom
            }
            return if (foundFinite) OcrRect(minX, minY, maxX, maxY) else EMPTY
        }
    }
}

data class OcrWord(
    val text: String,
    val boundingBox: OcrRect,
    val polygon: List<OcrPoint> = emptyList(),
    val confidence: Float,
    val script: OcrScript = OcrScript.LATIN,
)

data class OcrLine(
    val text: String,
    val boundingBox: OcrRect,
    val polygon: List<OcrPoint> = emptyList(),
    val confidence: Float,
    val words: List<OcrWord> = emptyList(),
    val script: OcrScript = OcrScript.LATIN,
)

data class OcrPage(
    val width: Int,
    val height: Int,
    val lines: List<OcrLine>,
    val engineName: String,
    val scriptsUsed: Set<OcrScript>,
    val elapsedMs: Long = 0L,
    val warnings: List<String> = emptyList(),
) {
    val fullText: String
        get() = lines.joinToString("\n") { it.text }

    val averageConfidence: Float
        get() {
            if (lines.isEmpty()) return 0f
            val finite = lines.map { it.confidence }.filter { it.isFinite() }
            return if (finite.isEmpty()) 0f else finite.average().toFloat().coerceIn(0f, 1f)
        }
}

data class OcrPackInfo(
    val id: String,
    val displayName: String,
    val engineType: OcrEngineType,
    val script: OcrScript?,
    val languageCode: String,
    val sizeBytes: Long,
    val isInstalled: Boolean,
    val filePath: String? = null,
    val description: String = "",
)

open class OcrException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Thrown when an offline OCR model pack required for the requested script
 * is not bundled in assets or imported by the user yet.
 */
class MissingModelPackException(
    val script: OcrScript,
    val engineType: OcrEngineType,
    val expectedFiles: List<String>,
    message: String = buildDefaultMessage(script, engineType, expectedFiles),
) : OcrException(message) {
    companion object {
        private fun buildDefaultMessage(
            script: OcrScript,
            engineType: OcrEngineType,
            expectedFiles: List<String>,
        ): String {
            val engineLabel = when (engineType) {
                OcrEngineType.PADDLE_ONNX -> "PaddleOCR PP-OCRv5 (ONNX)"
                OcrEngineType.TESSERACT -> "Tesseract"
            }
            val files = expectedFiles.joinToString(", ")
            return "Offline $engineLabel pack for ${script.displayName} is not installed. " +
                "Import ($files) in Settings → Offline OCR Language Packs."
        }
    }
}

internal fun computeIoU(a: OcrRect, b: OcrRect): Float {
    if (!a.left.isFinite() || !a.top.isFinite() || !a.right.isFinite() || !a.bottom.isFinite() ||
        !b.left.isFinite() || !b.top.isFinite() || !b.right.isFinite() || !b.bottom.isFinite()
    ) {
        return 0f
    }
    val interLeft = maxOf(a.left, b.left)
    val interTop = maxOf(a.top, b.top)
    val interRight = minOf(a.right, b.right)
    val interBottom = minOf(a.bottom, b.bottom)
    val interW = (interRight - interLeft).coerceAtLeast(0f)
    val interH = (interBottom - interTop).coerceAtLeast(0f)
    val interArea = interW * interH
    if (interArea <= 0f) return 0f
    val unionArea = a.area + b.area - interArea
    if (unionArea <= 0f || !unionArea.isFinite()) return 0f
    return (interArea / unionArea).coerceIn(0f, 1f)
}

internal fun deduplicateOcrLines(
    lines: List<OcrLine>,
    iouThreshold: Float = 0.55f,
): List<OcrLine> {
    if (lines.size <= 1) return lines
    val ranked = lines.sortedWith(
        compareByDescending<OcrLine> { if (it.confidence.isFinite()) it.confidence else -1f }
            .thenByDescending { it.text.length },
    )
    val kept = mutableListOf<OcrLine>()
    for (candidate in ranked) {
        val overlaps = kept.any { existing ->
            computeIoU(existing.boundingBox, candidate.boundingBox) >= iouThreshold
        }
        if (!overlaps) {
            kept.add(candidate)
        }
    }
    return kept
}
