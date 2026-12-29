package org.paperkit.core.common

enum class TextScript(
    val displayName: String,
    val isoTag: String,
) {
    LATIN("Latin / English", "en"),
    DEVANAGARI("Devanagari", "hi"),
    BENGALI("Bengali", "bn"),
    TAMIL("Tamil", "ta"),
    TELUGU("Telugu", "te"),
    UNKNOWN("Unknown", "und"),
}

/**
 * Canonical Unicode script detector shared across :core:ocr and :core:pdf
 * without introducing circular dependencies.
 */
object ScriptDetector {
    fun detectChar(ch: Char): TextScript = detectCodePoint(ch.code)

    fun detectCodePoint(cp: Int): TextScript = when {
        // Basic Latin letters + Latin-1 Supplement / Extended letters (excluding × U+00D7 and ÷ U+00F7)
        cp in 0x0041..0x005A ||
            cp in 0x0061..0x007A ||
            (cp in 0x00C0..0x024F && cp != 0x00D7 && cp != 0x00F7) ||
            cp in 0x1E00..0x1EFF
        -> TextScript.LATIN

        // Devanagari (excluding Vedic/Inherited stress marks 0x0951..0x0954 and Common danda 0x0964..0x0965),
        // Devanagari Extended, Vedic Extensions, and Devanagari Extended-A
        (cp in 0x0900..0x097F && cp !in 0x0951..0x0954 && cp != 0x0964 && cp != 0x0965) ||
            cp in 0xA8E0..0xA8FF ||
            cp in 0x1CD0..0x1CFF ||
            cp in 0x11B00..0x11B5F
        -> TextScript.DEVANAGARI

        // Bengali
        cp in 0x0980..0x09FF -> TextScript.BENGALI

        // Tamil + Tamil Supplement
        cp in 0x0B80..0x0BFF || cp in 0x11FC0..0x11FFF -> TextScript.TAMIL

        // Telugu
        cp in 0x0C00..0x0C7F -> TextScript.TELUGU

        else -> TextScript.UNKNOWN
    }

    fun scriptCounts(text: String): Map<TextScript, Int> {
        val counts = linkedMapOf<TextScript, Int>()
        var index = 0
        while (index < text.length) {
            val cp = text.codePointAt(index)
            val script = detectCodePoint(cp)
            if (script != TextScript.UNKNOWN) {
                counts[script] = (counts[script] ?: 0) + 1
            }
            index += Character.charCount(cp)
        }
        return counts
    }

    fun detectDominant(text: String): TextScript {
        val counts = scriptCounts(text)
        if (counts.isEmpty()) return TextScript.UNKNOWN
        return counts.maxByOrNull { it.value }?.key ?: TextScript.UNKNOWN
    }

    fun detectAll(text: String): Set<TextScript> {
        return scriptCounts(text).keys
    }

    fun isIndic(script: TextScript): Boolean = when (script) {
        TextScript.DEVANAGARI,
        TextScript.BENGALI,
        TextScript.TAMIL,
        TextScript.TELUGU,
        -> true
        TextScript.LATIN,
        TextScript.UNKNOWN,
        -> false
    }

    fun containsIndic(text: String): Boolean {
        var index = 0
        while (index < text.length) {
            val cp = text.codePointAt(index)
            if (isIndic(detectCodePoint(cp))) return true
            index += Character.charCount(cp)
        }
        return false
    }
}
