package org.paperkit.core.ocr

import java.text.Normalizer
import kotlin.math.exp

/**
 * Result of CTC greedy decoding for a single recognized text line.
 */
data class CtcDecodeResult(
    val text: String,
    val confidence: Float,
    val tokenTimesteps: List<CtcToken> = emptyList(),
)

data class CtcToken(
    val index: Int,
    val symbol: String,
    val confidence: Float,
    val startStep: Int,
    val endStep: Int,
)

/**
 * Pure-Kotlin CTC greedy decoder for PaddleOCR PP-OCRv5 SVTR/CTC recognition models.
 *
 * Features:
 * - Blank token removal (configurable [blankIndex], default `0`).
 * - Consecutive duplicate token collapsing (repeats separated by a blank are preserved).
 * - Numerically stable softmax when inputs are raw logits.
 * - Mean probability confidence across emitted tokens.
 * - Unicode-safe Indic combining mark / matra handling via NFC normalization.
 */
object CtcDecoder {

    private const val BLANK_MARKER = "<blank>"

    /**
     * Decodes a flattened `[timeSteps, numClasses]` tensor output.
     *
     * @param output Flattened scores of size `timeSteps * numClasses`.
     * @param timeSteps Number of sequence frames `T`.
     * @param numClasses Vocabulary size `C` (including blank token).
     * @param dictionary Character/token list. When `dictionary.size == numClasses - 1`
     *   and [blankIndex] == 0, index `i` maps to `dictionary[i - 1]`. When
     *   `dictionary.size == numClasses`, index `i` maps directly to `dictionary[i]`.
     * @param blankIndex Index reserved for CTC blank token (0 for PP-OCRv5 ONNX exports).
     * @param isProbabilities Set true if the model already applied softmax; false for raw logits.
     * @param minConfidence Threshold below which low-confidence noise tokens are ignored if requested.
     * @param normalizeIndic Whether to apply Unicode NFC normalization for Indic matras/conjuncts.
     */
    fun decode(
        output: FloatArray,
        timeSteps: Int,
        numClasses: Int,
        dictionary: List<String>,
        blankIndex: Int = 0,
        isProbabilities: Boolean = false,
        minConfidence: Float = 0.0f,
        normalizeIndic: Boolean = true,
    ): CtcDecodeResult {
        if (timeSteps <= 0 || numClasses <= 0) {
            return CtcDecodeResult(text = "", confidence = 0f)
        }
        val expectedLong = timeSteps.toLong() * numClasses.toLong()
        require(expectedLong in 1L..Int.MAX_VALUE.toLong() && output.size.toLong() >= expectedLong) {
            "Expected output size >= $expectedLong, got ${output.size}"
        }

        val argMaxIndices = IntArray(timeSteps)
        val stepConfidences = FloatArray(timeSteps)

        for (t in 0 until timeSteps) {
            val offset = t * numClasses
            var bestIdx = -1
            var bestVal = Float.NEGATIVE_INFINITY
            for (c in 0 until numClasses) {
                val v = output[offset + c]
                if (v.isFinite() && v > bestVal) {
                    bestVal = v
                    bestIdx = c
                }
            }
            if (bestIdx < 0) {
                argMaxIndices[t] = blankIndex
                stepConfidences[t] = 0f
            } else {
                argMaxIndices[t] = bestIdx
                stepConfidences[t] = if (isProbabilities) {
                    bestVal.coerceIn(0f, 1f)
                } else {
                    softmaxAt(output, offset, numClasses, bestIdx, bestVal)
                }
            }
        }

        return decodeIndices(
            indices = argMaxIndices,
            confidences = stepConfidences,
            dictionary = dictionary,
            numClasses = numClasses,
            blankIndex = blankIndex,
            minConfidence = minConfidence,
            normalizeIndic = normalizeIndic,
        )
    }

    /**
     * Decodes a 2D `[timeSteps][numClasses]` probability or logit matrix.
     */
    fun decode(
        matrix: Array<FloatArray>,
        dictionary: List<String>,
        blankIndex: Int = 0,
        isProbabilities: Boolean = false,
        minConfidence: Float = 0.0f,
        normalizeIndic: Boolean = true,
    ): CtcDecodeResult {
        if (matrix.isEmpty() || matrix[0].isEmpty()) {
            return CtcDecodeResult(text = "", confidence = 0f)
        }
        val timeSteps = matrix.size
        val numClasses = matrix[0].size
        val totalLong = timeSteps.toLong() * numClasses.toLong()
        require(totalLong in 1L..Int.MAX_VALUE.toLong()) {
            "Matrix dimensions [$timeSteps x $numClasses] overflow IntArray capacity"
        }
        val flat = FloatArray(totalLong.toInt())
        for (t in 0 until timeSteps) {
            val row = matrix[t]
            require(row.size == numClasses) {
                "Jagged 2D matrix: row $t has size ${row.size}, expected $numClasses"
            }
            System.arraycopy(row, 0, flat, t * numClasses, numClasses)
        }
        return decode(
            output = flat,
            timeSteps = timeSteps,
            numClasses = numClasses,
            dictionary = dictionary,
            blankIndex = blankIndex,
            isProbabilities = isProbabilities,
            minConfidence = minConfidence,
            normalizeIndic = normalizeIndic,
        )
    }

    /**
     * Decodes pre-computed per-timestep argmax indices and confidences.
     */
    fun decodeIndices(
        indices: IntArray,
        confidences: FloatArray,
        dictionary: List<String>,
        numClasses: Int = dictionary.size + 1,
        blankIndex: Int = 0,
        minConfidence: Float = 0.0f,
        normalizeIndic: Boolean = true,
    ): CtcDecodeResult {
        require(indices.size == confidences.size) {
            "indices size (${indices.size}) must match confidences size (${confidences.size})"
        }
        if (indices.isEmpty()) return CtcDecodeResult("", 0f)

        val safeMinConf = if (minConfidence.isFinite()) minConfidence.coerceIn(0f, 1f) else 0f

        val dictOffset = when {
            dictionary.size == numClasses -> 0
            dictionary.size == numClasses - 1 && blankIndex == 0 -> -1
            dictionary.size == numClasses - 2 && blankIndex == 0 -> -1 // trailing space added dynamically
            else -> if (blankIndex == 0) -1 else 0
        }

        val tokens = mutableListOf<CtcToken>()
        val builder = StringBuilder()
        var prevIdx = -1

        var step = 0
        while (step < indices.size) {
            val idx = indices[step]
            val conf = clampConf(confidences[step])

            if (idx != blankIndex && idx != prevIdx) {
                val symbol = resolveSymbol(idx, dictOffset, dictionary, numClasses)
                if (symbol != null && symbol != BLANK_MARKER) {
                    var endStep = step
                    var peakConf = conf
                    var lookAhead = step + 1
                    while (lookAhead < indices.size && indices[lookAhead] == idx) {
                        endStep = lookAhead
                        val nextConf = clampConf(confidences[lookAhead])
                        if (nextConf > peakConf) {
                            peakConf = nextConf
                        }
                        lookAhead++
                    }

                    // Evaluate peak confidence over the whole consecutive run before committing
                    // or updating prevIdx so a noisy leading frame cannot suppress a confident run.
                    if (peakConf >= safeMinConf) {
                        // Keep Indic combining marks (matras, halant/virama, nukta, anusvara, candrabindu)
                        // intact with their preceding base character — never leave spaces before them.
                        if (isIndicCombiningMark(symbol)) {
                            var lastNonSpace = builder.length - 1
                            while (lastNonSpace >= 0 && builder[lastNonSpace] == ' ') {
                                lastNonSpace--
                            }
                            if (lastNonSpace < builder.length - 1 &&
                                lastNonSpace >= 0 &&
                                isIndicCodePoint(builder[lastNonSpace])
                            ) {
                                builder.delete(lastNonSpace + 1, builder.length)
                                while (tokens.isNotEmpty() && tokens.last().symbol == " ") {
                                    tokens.removeAt(tokens.lastIndex)
                                }
                            }
                        }

                        builder.append(symbol)
                        tokens.add(
                            CtcToken(
                                index = idx,
                                symbol = symbol,
                                confidence = peakConf,
                                startStep = step,
                                endStep = endStep,
                            ),
                        )
                        prevIdx = idx
                    }
                    step = lookAhead
                    continue
                }
            }
            prevIdx = idx
            step++
        }

        val rawText = builder.toString()
        val finalText = if (normalizeIndic) {
            Normalizer.normalize(rawText, Normalizer.Form.NFC).trim()
        } else {
            rawText.trim()
        }

        // Exclude trimmed leading/trailing whitespace tokens from confidence calculation
        val trimmedTokens = tokens
            .dropWhile { it.symbol.isBlank() }
            .dropLastWhile { it.symbol.isBlank() }

        val meanConf = if (finalText.isEmpty() || trimmedTokens.isEmpty()) {
            0f
        } else {
            val sum = trimmedTokens.sumOf { clampConf(it.confidence).toDouble() }
            val avg = sum / trimmedTokens.size
            if (avg.isFinite()) avg.toFloat().coerceIn(0f, 1f) else 0f
        }
        return CtcDecodeResult(
            text = finalText,
            confidence = meanConf,
            tokenTimesteps = if (finalText.isEmpty()) emptyList() else trimmedTokens,
        )
    }

    /**
     * Loads a PaddleOCR dictionary file (one token per line, preserving space lines).
     * Strips any leading UTF-8 BOM and appends `" "` only if requested by the caller.
     */
    fun parseDictionary(lines: List<String>, appendSpaceToken: Boolean = true): List<String> {
        val cleaned = lines.mapIndexed { index, raw ->
            val noCr = raw.trimEnd('\r')
            if (index == 0) noCr.removePrefix("\uFEFF") else noCr
        }
            .dropLastWhile { it.isEmpty() }
            .toMutableList()
        if (appendSpaceToken && (cleaned.isEmpty() || cleaned.last() != " ")) {
            cleaned.add(" ")
        }
        return cleaned
    }

    private fun clampConf(value: Float): Float =
        if (value.isFinite()) value.coerceIn(0f, 1f) else 0f

    private fun resolveSymbol(
        index: Int,
        dictOffset: Int,
        dictionary: List<String>,
        numClasses: Int,
    ): String? {
        val dictIndex = index + dictOffset
        if (dictIndex in dictionary.indices) {
            return dictionary[dictIndex]
        }
        // PP-OCR exports often append a single space class at the final index
        if (index == numClasses - 1 && dictIndex == dictionary.size) {
            return " "
        }
        return null
    }

    private fun softmaxAt(
        output: FloatArray,
        offset: Int,
        numClasses: Int,
        targetIdx: Int,
        maxVal: Float,
    ): Float {
        if (!maxVal.isFinite()) return 0f
        val targetVal = output[offset + targetIdx]
        if (!targetVal.isFinite()) return 0f
        var sumExp = 0.0
        for (c in 0 until numClasses) {
            val v = output[offset + c]
            if (!v.isFinite()) continue
            val term = exp((v - maxVal).toDouble())
            if (term.isFinite()) {
                sumExp += term
            }
        }
        if (sumExp <= 0.0 || !sumExp.isFinite()) return 0f
        val targetExp = exp((targetVal - maxVal).toDouble())
        if (!targetExp.isFinite()) return 0f
        val prob = targetExp / sumExp
        return if (prob.isFinite()) prob.toFloat().coerceIn(0f, 1f) else 0f
    }

    /**
     * Detects Unicode combining marks / vowel signs (matras), virama/halant, nukta,
     * anusvara, visarga, and candrabindu across Devanagari, Bengali, Tamil, and Telugu.
     */
    internal fun isIndicCombiningMark(symbol: String): Boolean {
        if (symbol.isEmpty()) return false
        val cp = symbol.codePointAt(0)
        val type = Character.getType(cp)
        if (type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt()
        ) {
            return true
        }
        return cp in 0x0900..0x0903 || // Devanagari signs
            cp in 0x093A..0x094F || // Devanagari matras + virama
            cp in 0x0951..0x0957 || // Devanagari stress marks
            cp in 0x0962..0x0963 || // Devanagari vocalic signs
            cp in 0x0981..0x0983 || // Bengali signs
            cp in 0x09BC..0x09CD || // Bengali nukta/matras/hasanta
            cp == 0x09D7 ||
            cp == 0x0B82 ||
            cp in 0x0BBE..0x0BCD || // Tamil matras + pulli
            cp == 0x0BD7 ||
            cp in 0x0C00..0x0C04 || // Telugu signs
            cp in 0x0C3E..0x0C56 || // Telugu matras + virama
            cp == 0x200C || cp == 0x200D // ZWNJ / ZWJ
    }

    internal fun isIndicCodePoint(ch: Char): Boolean {
        val cp = ch.code
        return cp in 0x0900..0x097F || // Devanagari
            cp in 0x0980..0x09FF || // Bengali
            cp in 0x0B80..0x0BFF || // Tamil
            cp in 0x0C00..0x0C7F // Telugu
    }
}
