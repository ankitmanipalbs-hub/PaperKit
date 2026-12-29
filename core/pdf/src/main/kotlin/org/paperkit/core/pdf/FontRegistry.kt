package org.paperkit.core.pdf

import android.content.Context
import android.graphics.Typeface
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Loads Noto `.ttf` fonts from `assets/fonts/` when bundled, with graceful fallback
 * to Android system [Typeface] families and standard PDFBox Type1 fonts so editing
 * always succeeds cleanly even when optional font assets are absent.
 */
class FontRegistry(
    private val context: Context? = null,
) {
    private val typefaceCache = ConcurrentHashMap<String, Typeface>()
    private val assetAvailability = ConcurrentHashMap<String, Boolean>()

    fun match(query: FontMatchQuery): FontMatchResult = FontMatcherEngine.match(query)

    fun descriptorById(id: String): NotoFontDescriptor =
        FontMatcherEngine.findById(id) ?: FontMatcherEngine.catalog.first()

    /**
     * Resolves the font descriptor matching [fontMatchId]'s family/script while applying
     * explicit [isBold] and [isItalic] toggles.
     */
    fun resolveDescriptor(
        fontMatchId: String,
        isBold: Boolean,
        isItalic: Boolean,
    ): NotoFontDescriptor = FontMatcherEngine.resolveVariant(fontMatchId, isBold, isItalic)

    fun isBundledAssetPresent(descriptor: NotoFontDescriptor): Boolean {
        val ctx = context ?: return false
        return assetAvailability.getOrPut(descriptor.assetFileName) {
            try {
                ctx.assets.open("fonts/${descriptor.assetFileName}").use { true }
            } catch (_: IOException) {
                false
            }
        }
    }

    /**
     * Resolves an Android [Typeface] for HarfBuzz-backed [IndicTextShaper] or UI previews.
     */
    fun resolveTypeface(descriptor: NotoFontDescriptor): Typeface {
        return typefaceCache.getOrPut(descriptor.id) {
            val ctx = context
            if (ctx != null && isBundledAssetPresent(descriptor)) {
                try {
                    return@getOrPut Typeface.createFromAsset(ctx.assets, "fonts/${descriptor.assetFileName}")
                } catch (_: Throwable) {
                    // Fall through to system family
                }
            }
            val baseFamily = when (descriptor.category) {
                FontCategory.SERIF -> Typeface.SERIF
                FontCategory.MONOSPACE -> Typeface.MONOSPACE
                FontCategory.SANS_SERIF -> Typeface.SANS_SERIF
            }
            val style = when {
                descriptor.isBold && descriptor.isItalic -> Typeface.BOLD_ITALIC
                descriptor.isBold -> Typeface.BOLD
                descriptor.isItalic -> Typeface.ITALIC
                else -> Typeface.NORMAL
            }
            Typeface.create(baseFamily, style)
        }
    }

    fun resolveTypeface(fontMatchId: String): Typeface =
        resolveTypeface(descriptorById(fontMatchId))

    /**
     * Loads a [PDFont] into [document] for direct vector text rendering (Latin scripts).
     * Prefers bundled Noto TTF embedded via [PDType0Font.load]; falls back cleanly to
     * PDFBox standard Type1 Helvetica/Times/Courier equivalents when asset absent.
     */
    fun loadPdfFont(document: PDDocument, descriptor: NotoFontDescriptor): PDFont {
        val ctx = context
        if (ctx != null && isBundledAssetPresent(descriptor)) {
            try {
                ctx.assets.open("fonts/${descriptor.assetFileName}").use { input ->
                    return PDType0Font.load(document, input, true)
                }
            } catch (_: Throwable) {
                // Fall back to standard Type1 font
            }
        }
        return fallbackType1Font(descriptor)
    }

    fun loadPdfFont(document: PDDocument, fontMatchId: String): PDFont =
        loadPdfFont(document, descriptorById(fontMatchId))

    private fun fallbackType1Font(descriptor: NotoFontDescriptor): PDFont = when (descriptor.category) {
        FontCategory.SERIF -> when {
            descriptor.isBold && descriptor.isItalic -> PDType1Font.TIMES_BOLD_ITALIC
            descriptor.isBold -> PDType1Font.TIMES_BOLD
            descriptor.isItalic -> PDType1Font.TIMES_ITALIC
            else -> PDType1Font.TIMES_ROMAN
        }
        FontCategory.MONOSPACE -> when {
            descriptor.isBold && descriptor.isItalic -> PDType1Font.COURIER_BOLD_OBLIQUE
            descriptor.isBold -> PDType1Font.COURIER_BOLD
            descriptor.isItalic -> PDType1Font.COURIER_OBLIQUE
            else -> PDType1Font.COURIER
        }
        FontCategory.SANS_SERIF -> when {
            descriptor.isBold && descriptor.isItalic -> PDType1Font.HELVETICA_BOLD_OBLIQUE
            descriptor.isBold -> PDType1Font.HELVETICA_BOLD
            descriptor.isItalic -> PDType1Font.HELVETICA_OBLIQUE
            else -> PDType1Font.HELVETICA
        }
    }

    fun listCatalog(): List<NotoFontDescriptor> = FontMatcherEngine.catalog
}
