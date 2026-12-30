package org.autojs.feature.ocr

import kotlin.math.exp

/**
 * Greedy CTC decoding for the PP-OCR recognition head, plus dictionary
 * parsing/validation. Pure Kotlin, no Android dependency: fully
 * unit-testable on the JVM.
 *
 * Convention (PaddleOCR): class index 0 is the CTC blank token and is NOT
 * present in the dictionary file; dictionary entry `i` (0-based) is class
 * `i + 1`. Some conversions append a trailing space class, giving
 * `numClasses == keys.size + 2`; that final class is decoded as a space.
 */
object CtcDecoder {

    const val BLANK_INDEX = 0

    data class DecodedText(
        val text: String,
        /** Mean probability of the kept (non-blank, de-duplicated) tokens; 0 when empty. */
        val confidence: Float,
        /** Class indices that produced [text], in order. */
        val tokenIndices: List<Int>,
        /** Per-token probability, aligned with [tokenIndices]. */
        val tokenConfidences: List<Float>,
    )

    /**
     * Parses dictionary file content: one character per line, UTF-8.
     *
     * Lines are deliberately NOT trimmed: a line containing a single
     * space is a legitimate dictionary entry. Only a trailing `\r`
     * (CRLF files) and the final empty line produced by a trailing
     * newline are removed. Empty lines elsewhere are kept so that
     * [validateKeys] can report them instead of silently shifting every
     * following character index.
     */
    fun parseKeys(content: String): List<String> {
        if (content.isEmpty()) return emptyList()
        val lines = content.split('\n').map { it.removeSuffix("\r") }
        return if (lines.last().isEmpty()) lines.dropLast(1) else lines
    }

    /**
     * Validates a parsed dictionary. Returns a problem description or
     * null. [numClasses], when known (after the first rec forward), must
     * be `keys.size + 1` (blank + dictionary) or `keys.size + 2`
     * (blank + dictionary + trailing space class).
     */
    fun validateKeys(keys: List<String>, numClasses: Int? = null): String? = when {
        keys.isEmpty() -> "dictionary is empty"
        keys.any { it.isEmpty() } ->
            "dictionary contains an empty line at index ${keys.indexOfFirst { it.isEmpty() }} " +
                "(one character per line, no blank lines; the CTC blank token must not be listed)"
        numClasses != null && numClasses != keys.size + 1 && numClasses != keys.size + 2 ->
            "rec output classes ($numClasses) do not match dictionary size (${keys.size}): " +
                "expected ${keys.size + 1} (blank + dict) or ${keys.size + 2} (blank + dict + space); " +
                "the keys file probably does not belong to this rec model"
        else -> null
    }

    /**
     * Greedy decode of a `[timeSteps, numClasses]` row-major output.
     *
     * @param inputIsProbability true if rows are already softmax
     *   probabilities; false if they are raw logits (softmax is applied
     *   here, numerically stabilised). The argmax path is the same.
     */
    fun decode(
        output: FloatArray,
        timeSteps: Int,
        numClasses: Int,
        keys: List<String>,
        inputIsProbability: Boolean = false,
    ): DecodedText {
        require(timeSteps >= 0 && numClasses > 0) {
            "invalid CTC shape: timeSteps=$timeSteps numClasses=$numClasses"
        }
        require(output.size >= timeSteps * numClasses) {
            "CTC output too small: ${output.size} < $timeSteps * $numClasses"
        }
        validateKeys(keys, numClasses)?.let { throw IllegalArgumentException(it) }

        val text = StringBuilder()
        val tokenIndices = ArrayList<Int>()
        val tokenConfidences = ArrayList<Float>()
        var previous = BLANK_INDEX

        for (t in 0 until timeSteps) {
            val offset = t * numClasses
            var best = 0
            var bestValue = output[offset]
            for (c in 1 until numClasses) {
                val v = output[offset + c]
                if (v > bestValue) {
                    bestValue = v
                    best = c
                }
            }
            // CTC collapse: drop blanks and repeats of the previous step.
            // A repeated character separated by a blank is kept twice,
            // because `previous` resets to blank in between.
            if (best != BLANK_INDEX && best != previous) {
                text.append(charFor(best, keys))
                tokenIndices += best
                tokenConfidences += probabilityOf(output, offset, numClasses, best, inputIsProbability)
            }
            previous = best
        }

        val confidence =
            if (tokenConfidences.isEmpty()) 0f else tokenConfidences.average().toFloat()
        return DecodedText(text.toString(), confidence, tokenIndices, tokenConfidences)
    }

    private fun charFor(classIndex: Int, keys: List<String>): String = when {
        classIndex in 1..keys.size -> keys[classIndex - 1]
        // Trailing space class of numClasses == keys.size + 2 conversions.
        classIndex == keys.size + 1 -> " "
        else -> throw IllegalArgumentException(
            "class index $classIndex out of range for dictionary size ${keys.size}"
        )
    }

    private fun probabilityOf(
        output: FloatArray,
        offset: Int,
        numClasses: Int,
        index: Int,
        inputIsProbability: Boolean,
    ): Float {
        if (inputIsProbability) return output[offset + index].coerceIn(0f, 1f)
        var max = Float.NEGATIVE_INFINITY
        for (c in 0 until numClasses) max = maxOf(max, output[offset + c])
        var sum = 0.0
        for (c in 0 until numClasses) sum += exp((output[offset + c] - max).toDouble())
        if (sum <= 0.0 || !sum.isFinite()) return 0f
        return (exp((output[offset + index] - max).toDouble()) / sum).toFloat()
    }
}
