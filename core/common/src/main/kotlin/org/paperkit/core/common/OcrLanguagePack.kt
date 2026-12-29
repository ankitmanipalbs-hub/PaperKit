package org.paperkit.core.common

enum class OcrBackend {
    PADDLE_ONNX,
    TESSERACT,
}

data class OcrLanguagePack(
    val id: String,
    val displayName: String,
    val script: TextScript,
    val backend: OcrBackend,
    val fileHint: String,
    val approxSizeMb: Float,
    val isInstalled: Boolean = false,
    val installedPath: String? = null,
    val isBundled: Boolean = false,
)

object DefaultOcrPacks {
    val catalog: List<OcrLanguagePack> = listOf(
        OcrLanguagePack(
            id = "en_ppocrv5",
            displayName = "English (PP-OCRv5 Mobile)",
            script = TextScript.LATIN,
            backend = OcrBackend.PADDLE_ONNX,
            fileHint = "en_PP-OCRv5_mobile_rec.onnx + en_dict.txt",
            approxSizeMb = 8.2f,
        ),
        OcrLanguagePack(
            id = "devanagari_ppocrv5",
            displayName = "Hindi / Marathi / Sanskrit (Devanagari PP-OCRv5)",
            script = TextScript.DEVANAGARI,
            backend = OcrBackend.PADDLE_ONNX,
            fileHint = "devanagari_PP-OCRv5_mobile_rec.onnx + devanagari_dict.txt",
            approxSizeMb = 8.6f,
        ),
        OcrLanguagePack(
            id = "ta_ppocrv5",
            displayName = "Tamil (PP-OCRv5 Mobile)",
            script = TextScript.TAMIL,
            backend = OcrBackend.PADDLE_ONNX,
            fileHint = "ta_PP-OCRv5_mobile_rec.onnx + ta_dict.txt",
            approxSizeMb = 8.5f,
        ),
        OcrLanguagePack(
            id = "te_ppocrv5",
            displayName = "Telugu (PP-OCRv5 Mobile)",
            script = TextScript.TELUGU,
            backend = OcrBackend.PADDLE_ONNX,
            fileHint = "te_PP-OCRv5_mobile_rec.onnx + te_dict.txt",
            approxSizeMb = 8.5f,
        ),
        OcrLanguagePack(
            id = "ben_tess",
            displayName = "Bengali (Tesseract 4 traineddata)",
            script = TextScript.BENGALI,
            backend = OcrBackend.TESSERACT,
            fileHint = "ben.traineddata",
            approxSizeMb = 4.1f,
        ),
    )
}
