package org.paperkit.core.pdf

import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDTrueTypeFont
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale
import java.util.zip.CRC32

/**
 * Helpers for discovering, inspecting, reusing, and extracting embedded PDF fonts —
 * including fonts declared inside nested [PDFormXObject] resource dictionaries and
 * legacy Rupee-Foradian fonts (e.g. `RonBscRg`, `RonBscBld`) where byte `0x60` (`` ` ``)
 * encodes `₹` (`U+20B9`).
 */
object PdfEmbeddedFontSupport {

    const val RUPEE_CHAR: Char = '\u20B9'
    const val LEGACY_RUPEE_CHAR: Char = '`'
    const val LEGACY_RUPEE_BYTE: Byte = 0x60.toByte()

    private val legacyRupeeNameTokens = listOf(
        "ronbsc",
        "rupee",
        "rupay",
        "indianrupee",
    )

    private val boldTokenRegex = Regex("""(^|[^a-z])(bold|bld|semibold|demibold|demi|heavy|black|extrabold)([^a-z]|$)""")
    private val boldSuffixRegex = Regex("""(bold|bld|semibold|demi|heavy|black|extrabold)$""")
    private val italicTokenRegex = Regex("""(^|[^a-z])(italic|ital|oblique|obl|slant|it)([^a-z]|$)""")
    private val italicSuffixRegex = Regex("""(italic|ital|oblique|obl|slant)$""")
    private val styleStripRegex = Regex(
        """[-_\s]*(bolditalic|boldoblique|semibolditalic|regular|normal|roman|medium|book|light|thin|semibold|demibold|demi|extrabold|heavy|black|bold|bld|italic|ital|oblique|obl|slant)+$""",
        RegexOption.IGNORE_CASE,
    )
    private val safeFileNameRegex = Regex("""[^A-Za-z0-9._-]""")

    /**
     * Recursively collects all [PDFont] instances from [page]'s own resources and any
     * nested [PDFormXObject] resource dictionaries, guarded against cyclic references.
     */
    fun collectPageFonts(page: PDPage): List<PDFont> {
        val result = mutableListOf<PDFont>()
        val visitedResources: MutableSet<COSBase> = Collections.newSetFromMap(IdentityHashMap())
        val visitedFonts: MutableSet<COSBase> = Collections.newSetFromMap(IdentityHashMap())
        collectFontsRecursive(page.resources, visitedResources, visitedFonts, result)
        return result
    }

    private fun collectFontsRecursive(
        resources: PDResources?,
        visitedResources: MutableSet<COSBase>,
        visitedFonts: MutableSet<COSBase>,
        out: MutableList<PDFont>,
    ) {
        if (resources == null) return
        val resCos = resources.cosObject ?: return
        if (!visitedResources.add(resCos)) return

        val fontNames = try {
            resources.fontNames
        } catch (_: Throwable) {
            null
        }
        if (fontNames != null) {
            for (name in fontNames) {
                val font = try {
                    resources.getFont(name)
                } catch (_: Throwable) {
                    null
                } ?: continue
                val fontCos = font.cosObject
                if (fontCos == null || visitedFonts.add(fontCos)) {
                    out.add(font)
                }
            }
        }

        val xObjectNames = try {
            resources.xObjectNames
        } catch (_: Throwable) {
            null
        }
        if (xObjectNames != null) {
            for (name in xObjectNames) {
                val xObj = try {
                    resources.getXObject(name)
                } catch (_: Throwable) {
                    null
                }
                if (xObj is PDFormXObject) {
                    val formCos = xObj.cosObject
                    if (formCos != null && !visitedResources.add(formCos)) continue
                    collectFontsRecursive(xObj.resources, visitedResources, visitedFonts, out)
                }
            }
        }
    }

    /**
     * Returns `true` for legacy Rupee-Foradian fonts where backtick (`0x60`) renders `₹`.
     * Matches known names (`RonBsc*`, `Rupee*`, `Rupay*`, `IndianRupee*`) and tiny embedded
     * TrueType fonts (`numGlyphs <= 12`) whose `cmap` maps only `0x20` and `0x60`.
     */
    fun isLegacyRupeeFont(font: PDFont): Boolean {
        val cleaned = FontMatcherEngine.stripSubsetPrefix(font.name.orEmpty())
            .lowercase(Locale.ROOT)
        val alphaNum = cleaned.replace(Regex("[^a-z0-9]"), "")
        if (legacyRupeeNameTokens.any { alphaNum.contains(it) }) {
            return true
        }

        val ttfBytes = readFontFileBytes(font, onlyFontFile2 = true) ?: return false
        val numGlyphs = readTtfNumGlyphs(ttfBytes) ?: return false
        if (numGlyphs > 12) return false
        val mapped = readTtfCmapCodePoints(ttfBytes) ?: return false
        return mapped == setOf(0x20, 0x60)
    }

    /**
     * Converts backtick glyphs emitted by legacy Rupee fonts into Unicode `₹` (`U+20B9`).
     */
    fun normalizeTextFromLegacyFont(unicode: String, font: PDFont): String {
        if (unicode.isEmpty()) return unicode
        return if (unicode.indexOf(LEGACY_RUPEE_CHAR) >= 0 && isLegacyRupeeFont(font)) {
            unicode.replace(LEGACY_RUPEE_CHAR, RUPEE_CHAR)
        } else {
            unicode
        }
    }

    /**
     * Checks whether [font] is bold via font name tokens or `FontDescriptor` weight/flags.
     */
    fun isFontBold(font: PDFont): Boolean {
        val cleaned = FontMatcherEngine.stripSubsetPrefix(font.name.orEmpty())
            .lowercase(Locale.ROOT)
        if (boldTokenRegex.containsMatchIn(cleaned) || boldSuffixRegex.containsMatchIn(cleaned)) {
            return true
        }
        val descriptor = try {
            font.fontDescriptor
        } catch (_: Throwable) {
            null
        } ?: return false
        if (descriptor.isForceBold) return true
        val weight = descriptor.fontWeight
        return weight.isFinite() && weight >= 600f
    }

    /**
     * Checks whether [font] is italic/oblique via font name tokens or `FontDescriptor` flags.
     */
    fun isFontItalic(font: PDFont): Boolean {
        val cleaned = FontMatcherEngine.stripSubsetPrefix(font.name.orEmpty())
            .lowercase(Locale.ROOT)
        if (italicTokenRegex.containsMatchIn(cleaned) || italicSuffixRegex.containsMatchIn(cleaned)) {
            return true
        }
        val descriptor = try {
            font.fontDescriptor
        } catch (_: Throwable) {
            null
        } ?: return false
        return descriptor.isItalic
    }

    /**
     * Reads `post.isFixedPitch` directly from an embedded `FontFile2` TrueType stream.
     * Returns `false` when `isFixedPitch == 0`, `true` when non-zero, or `null` if unavailable.
     */
    fun readTtfIsFixedPitch(font: PDFont): Boolean? {
        val ttfBytes = readFontFileBytes(font, onlyFontFile2 = true) ?: return null
        val post = findTtfTable(ttfBytes, "post") ?: return null
        if (post.length < 16 || post.offset + 16 > ttfBytes.size) return null
        val isFixedPitch = readUInt32BE(ttfBytes, post.offset + 12)
        return isFixedPitch != 0L
    }

    /**
     * Finds a [PDFont] on [page] (including nested [PDFormXObject]s) matching [baseName],
     * stripping subset prefixes and preferring embedded font streams when duplicates exist.
     */
    fun findEmbeddedFontByBaseName(page: PDPage, baseName: String): PDFont? {
        val target = normalizeFontKey(baseName)
        if (target.isEmpty()) return null
        val targetCompact = target.replace(Regex("[^a-z0-9]"), "")
        val fonts = collectPageFonts(page)

        val exactMatches = fonts.filter { normalizeFontKey(it.name.orEmpty()) == target }
        if (exactMatches.isNotEmpty()) {
            return exactMatches.firstOrNull { hasEmbeddedFontStream(it) } ?: exactMatches.first()
        }

        val compactMatches = fonts.filter {
            normalizeFontKey(it.name.orEmpty()).replace(Regex("[^a-z0-9]"), "") == targetCompact
        }
        if (compactMatches.isNotEmpty()) {
            return compactMatches.firstOrNull { hasEmbeddedFontStream(it) } ?: compactMatches.first()
        }
        return null
    }

    /**
     * Finds an embedded legacy Rupee font on [page] (including nested [PDFormXObject]s),
     * preferring bold/regular according to [preferBold].
     */
    fun findEmbeddedRupeeFont(page: PDPage, preferBold: Boolean): PDFont? {
        val rupeeFonts = collectPageFonts(page).filter { isLegacyRupeeFont(it) }
        if (rupeeFonts.isEmpty()) return null
        val preferred = rupeeFonts.filter { isFontBold(it) == preferBold }
        return preferred.firstOrNull { hasEmbeddedFontStream(it) }
            ?: preferred.firstOrNull()
            ?: rupeeFonts.firstOrNull { hasEmbeddedFontStream(it) }
            ?: rupeeFonts.first()
    }

    /**
     * Finds a sibling embedded font on [page] in the same family as [baseName] matching
     * [wantBold] and [wantItalic] (e.g. switching `Tondo-Regular` ↔ `Tondo-Bold`).
     * Returns `null` if no matching embedded sibling exists on the page.
     */
    fun findSiblingEmbeddedFont(
        page: PDPage,
        baseName: String,
        wantBold: Boolean,
        wantItalic: Boolean,
    ): PDFont? {
        val targetFamily = extractFamilyPrefix(baseName)
        if (targetFamily.isEmpty()) return null

        val exactStyle = collectPageFonts(page).filter { font ->
            !isLegacyRupeeFont(font) &&
                hasEmbeddedFontStream(font) &&
                extractFamilyPrefix(font.name.orEmpty()) == targetFamily &&
                isFontBold(font) == wantBold &&
                isFontItalic(font) == wantItalic
        }
        return exactStyle.firstOrNull()
    }

    /**
     * Checks whether [font] can encode every character in [text] exactly.
     * For legacy Rupee fonts, maps `₹` (`U+20B9`) to backtick (`0x60`) before checking.
     */
    fun canEncodeExact(font: PDFont, text: String): Boolean {
        if (text.isEmpty()) return true
        if (isLegacyRupeeFont(font)) {
            val allRupeeOrSpace = text.all { it == RUPEE_CHAR || it == LEGACY_RUPEE_CHAR || it == ' ' }
            if (!allRupeeOrSpace) return false
            return try {
                font.encode(LEGACY_RUPEE_CHAR.toString()).isNotEmpty()
            } catch (_: Throwable) {
                false
            }
        }
        if (text.indexOf(RUPEE_CHAR) >= 0) {
            // Confirm font genuinely supports U+20B9 rather than silently accepting it
            try {
                if (font.encode(RUPEE_CHAR.toString()).isEmpty()) return false
            } catch (_: Throwable) {
                return false
            }
        }
        val encoded = try {
            font.encode(text)
        } catch (_: Throwable) {
            return false
        }
        if (encoded.isEmpty()) return false

        // Guard against subsetted TrueType fonts that pass WinAnsi encoding yet map missing chars to GID 0 (.notdef)
        if (font is PDTrueTypeFont && hasEmbeddedFontStream(font)) {
            val ttfBytes = readFontFileBytes(font, onlyFontFile2 = true) ?: return true
            val cmap = readTtfCmapCodePoints(ttfBytes)
            if (cmap != null && cmap.isNotEmpty()) {
                var i = 0
                while (i < text.length) {
                    val cp = text.codePointAt(i)
                    if (cp !in cmap) {
                        val charStr = String(Character.toChars(cp))
                        val charBytes = try {
                            font.encode(charStr)
                        } catch (_: Throwable) {
                            return false
                        }
                        if (charBytes.isEmpty()) return false
                        val singleCode = charBytes[0].toInt() and 0xFF
                        if (!hasTrueTypeGlyphForChar(font, singleCode)) {
                            return false
                        }
                    }
                    i += Character.charCount(cp)
                }
            }
        }
        return true
    }

    /**
     * Extracts the embedded `FontFile2` (`.ttf`) or `FontFile3` (`.otf`) stream for
     * [fontBaseName] on [pageIndex] of [pdfFile] into a sanitized cached file inside [outputDir].
     * Returns `null` if the font is missing or not embedded.
     */
    fun extractEmbeddedFontFile(
        pdfFile: File,
        pageIndex: Int,
        fontBaseName: String,
        outputDir: File,
    ): File? {
        if (!pdfFile.exists() || pdfFile.length() <= 0L || pageIndex < 0) return null
        if (fontBaseName.isBlank()) return null

        return try {
            PDDocument.load(pdfFile, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                if (pageIndex !in 0 until doc.numberOfPages) return null
                val page = doc.getPage(pageIndex)
                val font = findEmbeddedFontByBaseName(page, fontBaseName) ?: return null
                val descriptor = font.fontDescriptor ?: return null

                val (stream, ext) = when {
                    descriptor.fontFile2 != null -> descriptor.fontFile2 to "ttf"
                    descriptor.fontFile3 != null -> descriptor.fontFile3 to "otf"
                    else -> return null
                }
                val bytes = stream.toByteArray()
                if (bytes.size < 16) return null
                if (ext == "ttf" && !hasValidSfntHeader(bytes)) return null

                val crc = CRC32().apply { update(bytes) }.value.toString(16)
                val sanitized = FontMatcherEngine.stripSubsetPrefix(fontBaseName)
                    .replace(safeFileNameRegex, "_")
                    .trim('_')
                    .ifEmpty { "embedded_font" }
                    .take(64)

                outputDir.mkdirs()
                val target = File(outputDir, "${sanitized}_${bytes.size}_$crc.$ext")
                if (target.exists() && target.length() == bytes.size.toLong()) {
                    return target
                }
                PdfIoUtils.saveAtomically(target) { tmp ->
                    tmp.writeBytes(bytes)
                }
                target
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Returns `true` when [font] carries an embedded `FontFile2` or `FontFile3` stream.
     */
    fun hasEmbeddedFontStream(font: PDFont): Boolean {
        val descriptor = try {
            font.fontDescriptor
        } catch (_: Throwable) {
            null
        } ?: return false
        return descriptor.fontFile2 != null || descriptor.fontFile3 != null || descriptor.fontFile != null
    }

    private fun normalizeFontKey(rawName: String): String =
        FontMatcherEngine.stripSubsetPrefix(rawName).lowercase(Locale.ROOT)

    private fun extractFamilyPrefix(rawName: String): String {
        val cleaned = normalizeFontKey(rawName)
        val stripped = cleaned.replace(styleStripRegex, "")
        return stripped.replace(Regex("[^a-z0-9]"), "")
    }

    private fun hasTrueTypeGlyphForChar(font: PDTrueTypeFont, charCode: Int): Boolean {
        return try {
            font.codeToGID(charCode) > 0
        } catch (_: Throwable) {
            false
        }
    }

    private fun readFontFileBytes(font: PDFont, onlyFontFile2: Boolean): ByteArray? {
        val descriptor = try {
            font.fontDescriptor
        } catch (_: Throwable) {
            null
        } ?: return null
        val stream: PDStream = descriptor.fontFile2
            ?: (if (!onlyFontFile2) descriptor.fontFile3 else null)
            ?: return null
        return try {
            stream.toByteArray().takeIf { it.size >= 16 }
        } catch (_: Throwable) {
            null
        }
    }

    private data class TtfTableEntry(val offset: Int, val length: Int)

    private fun hasValidSfntHeader(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        val b3 = bytes[3].toInt() and 0xFF
        // TrueType 0x00010000, 'true' (0x74727565), 'typ1', or OpenType 'OTTO'
        val isTtfVersion = b0 == 0x00 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00
        val tag = String(bytes, 0, 4, Charsets.ISO_8859_1)
        return isTtfVersion || tag == "true" || tag == "typ1" || tag == "OTTO"
    }

    private fun findTtfTable(bytes: ByteArray, tableTag: String): TtfTableEntry? {
        if (!hasValidSfntHeader(bytes)) return null
        val numTables = readUInt16BE(bytes, 4)
        var pos = 12
        for (i in 0 until numTables) {
            if (pos + 16 > bytes.size) return null
            val tag = String(bytes, pos, 4, Charsets.ISO_8859_1)
            if (tag == tableTag) {
                val offset = readUInt32BE(bytes, pos + 8).toInt()
                val length = readUInt32BE(bytes, pos + 12).toInt()
                if (offset < 0 || length < 0 || offset.toLong() + length.toLong() > bytes.size) {
                    return null
                }
                return TtfTableEntry(offset, length)
            }
            pos += 16
        }
        return null
    }

    private fun readTtfNumGlyphs(bytes: ByteArray): Int? {
        val maxp = findTtfTable(bytes, "maxp") ?: return null
        if (maxp.length < 6 || maxp.offset + 6 > bytes.size) return null
        return readUInt16BE(bytes, maxp.offset + 4)
    }

    /**
     * Parses TrueType `cmap` subtables (formats 0, 4, 6, 12) and returns the set of
     * mapped code points (excluding `.notdef`/GID 0 and sentinel `0xFFFF`).
     * Returns `null` if the `cmap` table is missing or unreadable.
     */
    private fun readTtfCmapCodePoints(bytes: ByteArray): Set<Int>? {
        val cmap = findTtfTable(bytes, "cmap") ?: return null
        if (cmap.length < 4) return null
        val numSubtables = readUInt16BE(bytes, cmap.offset + 2)
        val mapped = mutableSetOf<Int>()
        var foundReadable = false

        var recPos = cmap.offset + 4
        for (i in 0 until numSubtables) {
            if (recPos + 8 > cmap.offset + cmap.length) break
            val platformId = readUInt16BE(bytes, recPos)
            val subOffsetRel = readUInt32BE(bytes, recPos + 4)
            recPos += 8
            val subOffset = cmap.offset.toLong() + subOffsetRel
            if (subOffset < 0 || subOffset + 2 > bytes.size) continue
            val off = subOffset.toInt()
            val format = readUInt16BE(bytes, off)

            // Prefer Unicode / Windows / Mac Roman subtables
            if (platformId != 0 && platformId != 1 && platformId != 3) continue
            when (format) {
                0 -> if (off + 262 <= bytes.size) {
                    foundReadable = true
                    for (code in 0..255) {
                        val gid = bytes[off + 6 + code].toInt() and 0xFF
                        if (gid != 0) mapped.add(code)
                    }
                }
                4 -> if (off + 14 <= bytes.size) {
                    val segCountX2 = readUInt16BE(bytes, off + 6)
                    val segCount = segCountX2 / 2
                    val endCodesOff = off + 14
                    val startCodesOff = endCodesOff + segCountX2 + 2
                    val idDeltaOff = startCodesOff + segCountX2
                    val idRangeOff = idDeltaOff + segCountX2
                    if (idRangeOff + segCountX2 <= bytes.size) {
                        foundReadable = true
                        for (s in 0 until segCount) {
                            val endCode = readUInt16BE(bytes, endCodesOff + s * 2)
                            val startCode = readUInt16BE(bytes, startCodesOff + s * 2)
                            if (startCode == 0xFFFF && endCode == 0xFFFF) continue
                            val idDelta = readUInt16BE(bytes, idDeltaOff + s * 2).toShort().toInt()
                            val rangeOffsetPos = idRangeOff + s * 2
                            val rangeOffset = readUInt16BE(bytes, rangeOffsetPos)
                            val upper = minOf(endCode, 0xFFFE)
                            // Guard against huge synthetic ranges
                            if (upper - startCode > 4096) return null
                            for (code in startCode..upper) {
                                val gid = if (rangeOffset == 0) {
                                    (code + idDelta) and 0xFFFF
                                } else {
                                    val glyphIdxPos = rangeOffsetPos + rangeOffset + (code - startCode) * 2
                                    if (glyphIdxPos + 2 <= bytes.size) {
                                        val rawGid = readUInt16BE(bytes, glyphIdxPos)
                                        if (rawGid == 0) 0 else (rawGid + idDelta) and 0xFFFF
                                    } else {
                                        0
                                    }
                                }
                                if (gid != 0) {
                                    // Symbol cmap (platform 3, encoding 0) may shift ASCII to 0xF000..0xF0FF
                                    val normalized = if (code in 0xF020..0xF0FF) code - 0xF000 else code
                                    mapped.add(normalized)
                                }
                            }
                        }
                    }
                }
                6 -> if (off + 10 <= bytes.size) {
                    val firstCode = readUInt16BE(bytes, off + 6)
                    val entryCount = readUInt16BE(bytes, off + 8)
                    if (off + 10 + entryCount * 2 <= bytes.size) {
                        foundReadable = true
                        for (j in 0 until entryCount) {
                            val gid = readUInt16BE(bytes, off + 10 + j * 2)
                            if (gid != 0) mapped.add(firstCode + j)
                        }
                    }
                }
                12 -> if (off + 16 <= bytes.size) {
                    val numGroups = readUInt32BE(bytes, off + 12).toInt()
                    if (numGroups in 0..4096 && off + 16 + numGroups * 12 <= bytes.size) {
                        foundReadable = true
                        for (g in 0 until numGroups) {
                            val gOff = off + 16 + g * 12
                            val startCode = readUInt32BE(bytes, gOff)
                            val endCode = readUInt32BE(bytes, gOff + 4)
                            val startGid = readUInt32BE(bytes, gOff + 8)
                            if (endCode - startCode > 4096) return null
                            if (startGid != 0L) {
                                for (code in startCode..endCode) {
                                    mapped.add(code.toInt())
                                }
                            }
                        }
                    }
                }
            }
        }
        return if (foundReadable) mapped else null
    }

    private fun readUInt16BE(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

    private fun readUInt32BE(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xFF) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
            (bytes[offset + 3].toLong() and 0xFF)
}
