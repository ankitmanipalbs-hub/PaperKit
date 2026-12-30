package org.paperkit.core.pdf

import org.paperkit.core.common.ScriptDetector
import org.paperkit.core.common.TextScript
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.abs

/**
 * Script family used by the font matcher to enforce hard script compatibility.
 */
enum class PdfScript(
    val displayName: String,
    val requiresComplexShaping: Boolean,
) {
    LATIN("Latin", requiresComplexShaping = false),
    DEVANAGARI("Devanagari", requiresComplexShaping = true),
    TAMIL("Tamil", requiresComplexShaping = true),
    TELUGU("Telugu", requiresComplexShaping = true),
    BENGALI("Bengali", requiresComplexShaping = true),
}

enum class FontCategory {
    SANS_SERIF,
    SERIF,
    MONOSPACE,
}

/**
 * Descriptor for a supported Noto font face bundled in `assets/fonts/`
 * (or mapped cleanly to Android system / standard PDFBox fallback).
 */
data class NotoFontDescriptor(
    val id: String,
    val familyName: String,
    val displayName: String,
    val assetFileName: String,
    val category: FontCategory,
    val supportedScripts: Set<PdfScript>,
    val isBold: Boolean,
    val isItalic: Boolean,
    val approximateAvgWidthFactor: Float = 0.52f,
)

/**
 * Extracted metadata from a PDF font (`PDFont` + `PDFontDescriptor`)
 * and/or scanned stroke appearance metrics.
 */
data class FontMatchQuery(
    val rawFontName: String? = null,
    val textSample: String = "",
    val script: PdfScript? = null,
    val isSerifFlag: Boolean? = null,
    val isFixedPitchFlag: Boolean? = null,
    val isItalicFlag: Boolean? = null,
    val isBoldFlag: Boolean? = null,
    val fontWeight: Float? = null, // 100..900, typically 400 regular, 700 bold
    /** Optional scanned stroke thickness / cap-height ratio (> 0.135 suggests bold). */
    val scannedStrokeRatio: Float? = null,
    /** Optional scanned serif score in 0..1 (> 0.55 suggests serif). */
    val scannedSerifScore: Float? = null,
    /** Optional scanned slant angle in degrees (> 6 deg suggests italic). */
    val scannedSlantDeg: Float? = null,
    /** Optional measured width of [textSample] in pt for horizontal scale calibration. */
    val observedWidthPt: Float? = null,
    /** Optional effective font size in pt used with [observedWidthPt]. */
    val fontSizePt: Float? = null,
    /**
     * Optional empirical monospace check measured from actual glyph advance widths
     * (`false` means widths vary and overrides bogus PDF `fixedPitch` descriptor flags).
     */
    val measuredIsFixedPitch: Boolean? = null,
)

data class FontMatchResult(
    val matchedFont: NotoFontDescriptor,
    val script: PdfScript,
    val category: FontCategory,
    val isBold: Boolean,
    val isItalic: Boolean,
    val horizontalScale: Float,
    val confidence: Float,
    val reason: String,
)

/**
 * Pure-Kotlin catalog & heuristic matcher mapping arbitrary PDF font names,
 * font descriptor flags, and scanned glyph metrics to Noto font descriptors.
 */
object FontMatcherEngine {

    val catalog: List<NotoFontDescriptor> = listOf(
        // Latin Sans
        NotoFontDescriptor("NotoSans-Regular", "Noto Sans", "Noto Sans Regular", "NotoSans-Regular.ttf", FontCategory.SANS_SERIF, setOf(PdfScript.LATIN), false, false, 0.51f),
        NotoFontDescriptor("NotoSans-Bold", "Noto Sans", "Noto Sans Bold", "NotoSans-Bold.ttf", FontCategory.SANS_SERIF, setOf(PdfScript.LATIN), true, false, 0.54f),
        NotoFontDescriptor("NotoSans-Italic", "Noto Sans", "Noto Sans Italic", "NotoSans-Italic.ttf", FontCategory.SANS_SERIF, setOf(PdfScript.LATIN), false, true, 0.50f),
        NotoFontDescriptor("NotoSans-BoldItalic", "Noto Sans", "Noto Sans Bold Italic", "NotoSans-BoldItalic.ttf", FontCategory.SANS_SERIF, setOf(PdfScript.LATIN), true, true, 0.53f),
        // Latin Serif
        NotoFontDescriptor("NotoSerif-Regular", "Noto Serif", "Noto Serif Regular", "NotoSerif-Regular.ttf", FontCategory.SERIF, setOf(PdfScript.LATIN), false, false, 0.49f),
        NotoFontDescriptor("NotoSerif-Bold", "Noto Serif", "Noto Serif Bold", "NotoSerif-Bold.ttf", FontCategory.SERIF, setOf(PdfScript.LATIN), true, false, 0.52f),
        NotoFontDescriptor("NotoSerif-Italic", "Noto Serif", "Noto Serif Italic", "NotoSerif-Italic.ttf", FontCategory.SERIF, setOf(PdfScript.LATIN), false, true, 0.48f),
        NotoFontDescriptor("NotoSerif-BoldItalic", "Noto Serif", "Noto Serif Bold Italic", "NotoSerif-BoldItalic.ttf", FontCategory.SERIF, setOf(PdfScript.LATIN), true, true, 0.51f),
        // Latin Mono
        NotoFontDescriptor("NotoSansMono-Regular", "Noto Sans Mono", "Noto Sans Mono Regular", "NotoSansMono-Regular.ttf", FontCategory.MONOSPACE, setOf(PdfScript.LATIN), false, false, 0.60f),
        NotoFontDescriptor("NotoSansMono-Bold", "Noto Sans Mono", "Noto Sans Mono Bold", "NotoSansMono-Bold.ttf", FontCategory.MONOSPACE, setOf(PdfScript.LATIN), true, false, 0.60f),
        // Devanagari Sans
        NotoFontDescriptor("NotoSansDevanagari-Regular", "Noto Sans Devanagari", "Noto Sans Devanagari Regular", "NotoSansDevanagari-Regular.ttf", FontCategory.SANS_SERIF, setOf(PdfScript.DEVANAGARI), false, false, 0.56f),
        NotoFontDescriptor("NotoSansDevanagari-Bold", "Noto Sans Devanagari", "Noto Sans Devanagari Bold", "NotoSansDevanagari-Bold.ttf", FontCategory.SANS_SERIF, setOf(PdfScript.DEVANAGARI), true, false, 0.59f),
        // Devanagari Serif
        NotoFontDescriptor("NotoSerifDevanagari-Regular", "Noto Serif Devanagari", "Noto Serif Devanagari Regular", "NotoSerifDevanagari-Regular.ttf", FontCategory.SERIF, setOf(PdfScript.DEVANAGARI), false, false, 0.55f),
        NotoFontDescriptor("NotoSerifDevanagari-Bold", "Noto Serif Devanagari", "Noto Serif Devanagari Bold", "NotoSerifDevanagari-Bold.ttf", FontCategory.SERIF, setOf(PdfScript.DEVANAGARI), true, false, 0.58f),
        // Tamil
        NotoFontDescriptor("NotoSansTamil-Regular", "Noto Sans Tamil", "Noto Sans Tamil Regular", "NotoSansTamil-Regular.ttf", FontCategory.SANS_SERIF, setOf(PdfScript.TAMIL), false, false, 0.62f),
        NotoFontDescriptor("NotoSansTamil-Bold", "Noto Sans Tamil", "Noto Sans Tamil Bold", "NotoSansTamil-Bold.ttf", FontCategory.SANS_SERIF, setOf(PdfScript.TAMIL), true, false, 0.65f),
        // Telugu
        NotoFontDescriptor("NotoSansTelugu-Regular", "Noto Sans Telugu", "Noto Sans Telugu Regular", "NotoSansTelugu-Regular.ttf", FontCategory.SANS_SERIF, setOf(PdfScript.TELUGU), false, false, 0.60f),
        NotoFontDescriptor("NotoSansTelugu-Bold", "Noto Sans Telugu", "Noto Sans Telugu Bold", "NotoSansTelugu-Bold.ttf", FontCategory.SANS_SERIF, setOf(PdfScript.TELUGU), true, false, 0.63f),
        // Bengali
        NotoFontDescriptor("NotoSansBengali-Regular", "Noto Sans Bengali", "Noto Sans Bengali Regular", "NotoSansBengali-Regular.ttf", FontCategory.SANS_SERIF, setOf(PdfScript.BENGALI), false, false, 0.56f),
        NotoFontDescriptor("NotoSansBengali-Bold", "Noto Sans Bengali", "Noto Sans Bengali Bold", "NotoSansBengali-Bold.ttf", FontCategory.SANS_SERIF, setOf(PdfScript.BENGALI), true, false, 0.59f),
    )

    private val byId = catalog.associateBy { it.id }

    private val sansAliases = listOf(
        "helvetica", "arial", "calibri", "roboto", "segoe", "verdana", "tahoma",
        "opensans", "liberationsans", "dejavusans", "freesans", "notosans",
        "nirmala", "hind", "poppins", "mukta", "kohinoor", "latha", "gautami", "vrinda",
        "mangal", "aparajita", "utsaah", "vani", "lohit",
    )

    private val serifAliases = listOf(
        "times", "timesnewroman", "georgia", "garamond", "cambria", "palatino",
        "liberationserif", "dejavuserif", "freeserif", "notoserif", "bookman",
        "baskerville", "merriweather", "kokila", "shonar", "solaiman", "serif",
        "roman", "minion", "caslon", "century",
    )

    private val monoAliases = listOf(
        "courier", "couriernew", "consolas", "monaco", "menlo", "liberationmono",
        "dejavusansmono", "freemono", "robotomono", "firacode", "jetbrainsmono",
        "notosansmono", "sourcecode", "lucida console", "lucidaconsole", "fixed",
    )

    // Word-boundary regexes prevent substring false positives ("Printer" vs "inter", "Monotype" vs "mono", "Lohit" vs "it").
    private val interWordRegex = Regex("""(^|[^a-z])inter([^a-z]|$)""")
    private val monoWordRegex = Regex("""(^|[^a-z])mono([^a-z]|$)""")
    private val italicShortTokenRegex = Regex("""(^|[^a-z])it([^a-z]|$)""")

    fun findById(id: String): NotoFontDescriptor? = byId[id]

    /**
     * Resolves a font descriptor matching [baseId]'s script and category while honoring
     * explicit [isBold] / [isItalic] toggles.
     */
    fun resolveVariant(baseId: String, isBold: Boolean, isItalic: Boolean): NotoFontDescriptor {
        val base = findById(baseId) ?: catalog.first()
        if (base.isBold == isBold && base.isItalic == isItalic) return base
        val scriptCompatible = catalog.filter { d ->
            d.supportedScripts.any { it in base.supportedScripts }
        }
        return pickBestDescriptor(
            candidates = scriptCompatible,
            preferredCategory = base.category,
            wantBold = isBold,
            wantItalic = isItalic,
        )
    }

    fun match(query: FontMatchQuery): FontMatchResult {
        val cleanedName = stripSubsetPrefix(query.rawFontName.orEmpty())
        val loweredCleaned = cleanedName.lowercase(Locale.ROOT)
        val normalizedName = loweredCleaned.replace(Regex("[^a-z0-9]"), "")

        val reasons = mutableListOf<String>()
        var confidence = 0.55f

        // 1. Hard script detection (never allow incompatible script font!)
        val detectedScript = query.script ?: detectScript(query.textSample, normalizedName)
        if (query.textSample.isNotBlank() && query.script == null) {
            reasons.add("script=${detectedScript.displayName}")
        }

        // 2. Category classification (Mono > Serif > Sans)
        val (category, categoryConfidence, categoryReason) = classifyCategory(
            loweredCleaned = loweredCleaned,
            normalizedName = normalizedName,
            query = query,
        )
        confidence += categoryConfidence
        reasons.add(categoryReason)

        // 3. Bold & Italic inference from name, descriptor flags, weight, and scanned metrics
        val isBold = inferBold(normalizedName, query, reasons)
        val isItalic = inferItalic(loweredCleaned, normalizedName, query, reasons)

        // 4. Hard script compatibility filter on catalog
        val scriptCompatible = catalog.filter { detectedScript in it.supportedScripts }
        val chosen = pickBestDescriptor(
            candidates = scriptCompatible,
            preferredCategory = category,
            wantBold = isBold,
            wantItalic = isItalic,
        )

        if (chosen.category == category) {
            confidence += 0.08f
        } else {
            // e.g. Tamil/Telugu/Bengali currently ship Sans Noto faces
            reasons.add("mapped ${category.name.lowercase(Locale.ROOT)} to ${chosen.familyName} for ${detectedScript.displayName} glyph coverage")
        }

        if (cleanedName.isNotBlank() && confidence < 0.90f && hasExplicitAlias(loweredCleaned, normalizedName)) {
            confidence += 0.14f
        }

        // 5. Horizontal width scale calibration (grapheme-cluster aware for Indic matras/virama)
        val horizontalScale = calibrateHorizontalScale(
            descriptor = chosen,
            textSample = query.textSample,
            observedWidthPt = query.observedWidthPt,
            fontSizePt = query.fontSizePt,
        )
        if (abs(horizontalScale - 1f) > 0.03f) {
            reasons.add("widthScale=%.2f".format(Locale.US, horizontalScale))
        }

        val finalConfidence = confidence.coerceIn(0.30f, 0.98f)
        val sourceLabel = if (cleanedName.isNotBlank()) "'$cleanedName'" else "visual metrics"
        val explanation = "Matched $sourceLabel → ${chosen.displayName} " +
            "(${reasons.joinToString(", ")}; ${(finalConfidence * 100).toInt()}%)"

        return FontMatchResult(
            matchedFont = chosen,
            script = detectedScript,
            category = chosen.category,
            isBold = chosen.isBold,
            isItalic = chosen.isItalic,
            horizontalScale = horizontalScale,
            confidence = finalConfidence,
            reason = explanation,
        )
    }

    /**
     * Strips PDF font subset prefix like `ABCDEF+Helvetica-Bold` → `Helvetica-Bold`.
     */
    fun stripSubsetPrefix(rawName: String): String {
        val trimmed = rawName.trim().removePrefix("/")
        val plusIdx = trimmed.indexOf('+')
        return if (plusIdx == 6 && trimmed.substring(0, 6).all { it in 'A'..'Z' }) {
            trimmed.substring(plusIdx + 1)
        } else {
            trimmed
        }
    }

    /**
     * Detects dominant script from text sample, falling back to font name hints.
     *
     * Avoids forcing an Indic-only font descriptor for mostly-Latin text containing
     * a single stray Indic glyph (e.g., OCR noise): when Latin letters are present,
     * Indic is chosen only when it dominates or accounts for at least ~1/3 of letters
     * with ≥ 2 characters.
     */
    fun detectScript(text: String, normalizedFontName: String = ""): PdfScript {
        val counts = ScriptDetector.scriptCounts(text)
        val indicBest = counts.entries
            .filter { ScriptDetector.isIndic(it.key) }
            .maxByOrNull { it.value }
        val latinCount = counts[TextScript.LATIN] ?: 0
        val totalLetters = counts.values.sum()

        if (indicBest != null && indicBest.value > 0) {
            val indicCount = indicBest.value
            val useIndic = latinCount == 0 ||
                indicCount > latinCount ||
                (indicCount >= 2 && indicCount * 3 >= totalLetters)
            if (useIndic) {
                return when (indicBest.key) {
                    TextScript.DEVANAGARI -> PdfScript.DEVANAGARI
                    TextScript.TAMIL -> PdfScript.TAMIL
                    TextScript.TELUGU -> PdfScript.TELUGU
                    TextScript.BENGALI -> PdfScript.BENGALI
                    else -> PdfScript.LATIN
                }
            }
        }
        if (latinCount > 0) return PdfScript.LATIN

        // Fallback hint from font name when text sample is empty/punctuation-only
        return when {
            normalizedFontName.contains("devanagari") || normalizedFontName.contains("mangal") ||
                normalizedFontName.contains("kokila") || normalizedFontName.contains("aparajita") ||
                normalizedFontName.contains("krutidev") -> PdfScript.DEVANAGARI
            normalizedFontName.contains("tamil") || normalizedFontName.contains("latha") ||
                normalizedFontName.contains("vijaya") -> PdfScript.TAMIL
            normalizedFontName.contains("telugu") || normalizedFontName.contains("gautami") ||
                normalizedFontName.contains("vani") -> PdfScript.TELUGU
            normalizedFontName.contains("bengali") || normalizedFontName.contains("vrinda") ||
                normalizedFontName.contains("shonar") || normalizedFontName.contains("kalpurush") ||
                normalizedFontName.contains("solaiman") -> PdfScript.BENGALI
            else -> PdfScript.LATIN
        }
    }

    /**
     * Counts visible Unicode grapheme clusters (extended grapheme boundaries via [BreakIterator])
     * so Indic combining matras, nuktas, and viramas don't inflate character counts.
     */
    internal fun countGraphemeClusters(text: String): Int {
        if (text.isEmpty()) return 0
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(text)
        var count = 0
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            if (end > start) count++
            start = end
            end = iterator.next()
        }
        return count
    }

    private fun classifyCategory(
        loweredCleaned: String,
        normalizedName: String,
        query: FontMatchQuery,
    ): Triple<FontCategory, Float, String> {
        if (query.isFixedPitchFlag == true && query.measuredIsFixedPitch != false) {
            return Triple(FontCategory.MONOSPACE, 0.25f, "fixedPitch flag")
        }
        val overriddenSuffix = if (query.isFixedPitchFlag == true && query.measuredIsFixedPitch == false) {
            ", fixedPitch overridden (proportional widths)"
        } else {
            ""
        }
        val monoHit = monoAliases.firstOrNull { normalizedName.contains(it) }
            ?: if (monoWordRegex.containsMatchIn(loweredCleaned)) "mono" else null
        if (monoHit != null) {
            return Triple(FontCategory.MONOSPACE, 0.24f, "mono alias '$monoHit'")
        }
        // Check sans-serif before generic "serif" check because "sansserif" contains "serif"
        val sansHit = sansAliases.firstOrNull { normalizedName.contains(it) }
            ?: if (interWordRegex.containsMatchIn(loweredCleaned)) "inter" else null
        val isExplicitSans = normalizedName.contains("sans") || sansHit != null
        if (!isExplicitSans) {
            val serifHit = serifAliases.firstOrNull { normalizedName.contains(it) }
            if (serifHit != null) {
                return Triple(FontCategory.SERIF, 0.24f, "serif alias '$serifHit'$overriddenSuffix")
            }
        }
        if (query.isSerifFlag == true) {
            return Triple(FontCategory.SERIF, 0.18f, "serif descriptor flag$overriddenSuffix")
        }
        if (query.scannedSerifScore != null && query.scannedSerifScore >= 0.55f) {
            return Triple(FontCategory.SERIF, 0.12f, "scanned serif strokes$overriddenSuffix")
        }
        if (sansHit != null) {
            return Triple(FontCategory.SANS_SERIF, 0.24f, "sans alias '$sansHit'$overriddenSuffix")
        }
        if (query.isSerifFlag == false) {
            return Triple(FontCategory.SANS_SERIF, 0.15f, "sans descriptor flag$overriddenSuffix")
        }
        return Triple(FontCategory.SANS_SERIF, 0.0f, "default sans fallback$overriddenSuffix")
    }

    private fun inferBold(
        normalizedName: String,
        query: FontMatchQuery,
        reasons: MutableList<String>,
    ): Boolean {
        val nameBold = normalizedName.contains("bold") ||
            normalizedName.contains("semibold") ||
            normalizedName.contains("demi") ||
            normalizedName.contains("heavy") ||
            normalizedName.contains("black") ||
            normalizedName.contains("extrabold")
        return when {
            nameBold -> {
                reasons.add("bold name token")
                true
            }
            query.isBoldFlag == true -> {
                reasons.add("bold flag")
                true
            }
            query.fontWeight != null && query.fontWeight >= 600f -> {
                reasons.add("weight=${query.fontWeight.toInt()}")
                true
            }
            query.scannedStrokeRatio != null && query.scannedStrokeRatio >= 0.135f -> {
                reasons.add("heavy scanned stroke")
                true
            }
            else -> false
        }
    }

    private fun inferItalic(
        loweredCleaned: String,
        normalizedName: String,
        query: FontMatchQuery,
        reasons: MutableList<String>,
    ): Boolean {
        val nameItalic = normalizedName.contains("italic") ||
            normalizedName.contains("oblique") ||
            normalizedName.contains("slant") ||
            italicShortTokenRegex.containsMatchIn(loweredCleaned)
        return when {
            nameItalic -> {
                reasons.add("italic name token")
                true
            }
            query.isItalicFlag == true -> {
                reasons.add("italic flag")
                true
            }
            query.scannedSlantDeg != null && abs(query.scannedSlantDeg) >= 6f -> {
                reasons.add("scanned slant ${query.scannedSlantDeg.toInt()}°")
                true
            }
            else -> false
        }
    }

    private fun hasExplicitAlias(loweredCleaned: String, normalizedName: String): Boolean {
        return sansAliases.any { normalizedName.contains(it) } ||
            interWordRegex.containsMatchIn(loweredCleaned) ||
            serifAliases.any { normalizedName.contains(it) } ||
            monoAliases.any { normalizedName.contains(it) } ||
            monoWordRegex.containsMatchIn(loweredCleaned)
    }

    private fun pickBestDescriptor(
        candidates: List<NotoFontDescriptor>,
        preferredCategory: FontCategory,
        wantBold: Boolean,
        wantItalic: Boolean,
    ): NotoFontDescriptor {
        require(candidates.isNotEmpty()) { "No compatible font descriptors found for script" }
        return candidates.maxByOrNull { d ->
            var score = 0
            if (d.category == preferredCategory) score += 10
            else if (preferredCategory == FontCategory.MONOSPACE && d.category == FontCategory.SANS_SERIF) score += 4
            else if (d.category == FontCategory.SANS_SERIF) score += 2
            if (d.isBold == wantBold) score += 5
            if (d.isItalic == wantItalic) score += 3
            score
        } ?: candidates.first()
    }

    private fun calibrateHorizontalScale(
        descriptor: NotoFontDescriptor,
        textSample: String,
        observedWidthPt: Float?,
        fontSizePt: Float?,
    ): Float {
        if (observedWidthPt == null || fontSizePt == null || fontSizePt <= 0f || observedWidthPt <= 0f) {
            return 1f
        }
        if (!observedWidthPt.isFinite() || !fontSizePt.isFinite()) return 1f
        val graphemeCount = countGraphemeClusters(textSample)
        if (graphemeCount == 0) return 1f
        val expectedWidthPt = graphemeCount * fontSizePt * descriptor.approximateAvgWidthFactor
        if (expectedWidthPt <= 0f) return 1f
        return (observedWidthPt / expectedWidthPt).coerceIn(0.65f, 1.45f)
    }
}
