package org.paperkit.core.common

enum class ToolOrigin(
    val label: String,
    val route: String,
) {
    SCANNER("Doc Scanner", "scanner"),
    PASSPORT("Passport Studio", "passport"),
    PDF_COMPRESS("PDF Compressor", "pdfcompress"),
    PDF_EDITOR("PDF Editor", "pdfeditor"),
    PHOTO_TOOLS("Photo Tools", "phototools"),
}

data class RecentFile(
    val id: Long = 0L,
    val title: String,
    val path: String,
    val mimeType: String,
    val sizeBytes: Long,
    val originalSizeBytes: Long? = null,
    val toolOrigin: ToolOrigin,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val pageCount: Int = 1,
)
