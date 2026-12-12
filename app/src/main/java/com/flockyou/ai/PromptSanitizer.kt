package com.flockyou.ai

/**
 * Single sanitizer for every attacker-controlled string that is interpolated into an
 * LLM prompt (SSIDs, BLE device names, manufacturer strings, matched-pattern text...).
 *
 * Anyone within radio range chooses these strings, so they must not be able to:
 * - close the user turn / open a model turn (`<end_of_turn>`, `<start_of_turn>model`),
 * - add lines of their own to the prompt (a forged `FALSE_POSITIVE: YES` line),
 * - rebuild a control marker out of pieces once an inner marker is removed
 *   (`<end_of<model>_turn>` collapses to `<end_of_turn>` after a single pass).
 *
 * All prompt builders go through here; do not add per-file variants.
 */
internal object PromptSanitizer {

    const val DEFAULT_MAX_LENGTH = 256

    // Every ASCII control character, including CR, LF and TAB, plus the Unicode
    // line/paragraph separators and NEL. Values are single-line by contract.
    private val CONTROL_CHARS = Regex("[\\x00-\\x1F\\x7F\\u0085\\u2028\\u2029]")

    private val TAG_MARKERS = Regex(
        "</?\\s*(?:start_of_turn|end_of_turn|system|user|model|assistant|human|bos|eos|pad)\\s*>",
        RegexOption.IGNORE_CASE
    )
    private val BRACKET_MARKERS = Regex(
        "\\[\\s*/?\\s*(?:INST|SYS|SYSTEM|USER)\\s*\\]",
        RegexOption.IGNORE_CASE
    )
    // Tokens the model itself gives meaning to (Gemma turn markers and special tokens)
    private val MODEL_CONTROL_TOKENS = Regex(
        "<\\s*/?\\s*(?:start_of_turn|end_of_turn|bos|eos|pad)\\s*>",
        RegexOption.IGNORE_CASE
    )
    private val ANGLE_BRACKETS = Regex("[<>]")
    private val WHITESPACE_RUNS = Regex("\\s{2,}")

    // A marker removal can only shorten the string or leave a non-marker token, so the
    // loop always terminates; the bound is a belt-and-braces guard.
    private const val MAX_PASSES = 16

    /**
     * @param input raw value from the radio environment
     * @param maxLength hard cap on the returned length
     * @param replacement what a stripped control marker is replaced with
     * @return a single-line string with no control markers and no angle brackets
     */
    fun clean(
        input: String?,
        maxLength: Int = DEFAULT_MAX_LENGTH,
        replacement: String = ""
    ): String {
        if (input.isNullOrBlank()) return ""

        var value = CONTROL_CHARS.replace(input.take(maxLength), " ")

        // Strip markers until nothing changes, so nested fragments cannot reassemble.
        var passes = 0
        while (passes < MAX_PASSES) {
            val next = BRACKET_MARKERS.replace(TAG_MARKERS.replace(value, replacement), replacement)
            if (next == value) break
            value = next
            passes++
        }

        // No angle brackets survive, so no turn marker can exist in the result at all
        // (this also covers the case where the pass bound was hit).
        value = ANGLE_BRACKETS.replace(value, "")

        return WHITESPACE_RUNS.replace(value, " ").trim().take(maxLength)
    }

    /**
     * Removes model control tokens from multi-line prompt text (the body of an assembled
     * prompt), leaving everything else - line breaks included - as it is. Use [clean] for a
     * single untrusted value; this is the backstop applied to a whole prompt body, where
     * the template's line structure must survive.
     *
     * Repeats until nothing changes, so a token cannot be rebuilt from the pieces around a
     * removed one (`<start_of<eos>_turn>`). Each pass shortens the text, so it terminates.
     */
    fun stripControlTokens(text: String): String {
        var value = text
        while (true) {
            val next = MODEL_CONTROL_TOKENS.replace(value, "")
            if (next == value) return value
            value = next
        }
    }
}
