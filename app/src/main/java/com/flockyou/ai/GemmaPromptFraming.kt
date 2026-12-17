package com.flockyou.ai

/**
 * Cleans a prompt for the local-model engine without destroying its turn structure.
 *
 * The prompt builders produce one user turn in Gemma's chat format:
 *
 *     <start_of_turn>user
 *     ...instructions and detection data...
 *     <end_of_turn>
 *     <start_of_turn>model
 *
 * The client used to run its cleaner over the whole string, which removed these markers as
 * well: Gemma then received an unframed blob with no "the model answers now" cue, and its
 * output degraded. The frame is the template's own text. Only what sits between the opening
 * and the closing markers can contain detection-derived (attacker-chosen) text.
 *
 * So: the leading `<start_of_turn>user` and the trailing `<end_of_turn><start_of_turn>model`
 * are recognised by POSITION, kept, and re-emitted in canonical form. Everything in between
 * is cleaned, and any control token found there is removed ([PromptSanitizer.stripControlTokens]).
 * The builders already sanitize each untrusted value with [PromptSanitizer.clean]; this is the
 * second line of defence for a value that reached a prompt unsanitized. A marker injected
 * through an SSID or device name can never be the first or last thing in the prompt, because
 * the template's own text surrounds it.
 *
 * Pure (no Android types) so it can be unit tested.
 */
internal object GemmaPromptFraming {

    const val USER_TURN_OPEN = "<start_of_turn>user\n"
    const val MODEL_TURN_OPEN = "<end_of_turn>\n<start_of_turn>model\n"

    private const val TRUNCATION_MARKER = "\n[...truncated...]\n"

    private val LEADING_USER_TURN = Regex("^\\s*<start_of_turn>user[ \\t]*\\r?\\n?")
    private val TRAILING_MODEL_TURN = Regex("<end_of_turn>\\s*<start_of_turn>model\\s*$")

    // Control characters except newline and tab
    private val CONTROL_CHARS = Regex("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F]")
    // Non-ASCII confuses the tokenizer/detokenizer (fatal RET_CHECK id >= 0 in native code)
    private val NON_ASCII = Regex("[^\\x20-\\x7E\\n\\t]")
    private val BLANK_LINE_RUNS = Regex("\\n{3,}")
    private val SPACE_RUNS = Regex(" {3,}")

    /**
     * @param prompt the assembled prompt, with or without the Gemma turn frame
     * @param maxLength upper bound for the returned prompt, frame included
     */
    fun sanitize(prompt: String, maxLength: Int): String {
        val opening = LEADING_USER_TURN.find(prompt)
        val afterOpening = if (opening != null) prompt.substring(opening.range.last + 1) else prompt
        val closing = TRAILING_MODEL_TURN.find(afterOpening)
        val rawBody = if (closing != null) afterOpening.substring(0, closing.range.first) else afterOpening

        val prefix = if (opening != null) USER_TURN_OPEN else ""
        val suffix = if (closing != null) "\n" + MODEL_TURN_OPEN else ""

        var body = cleanBody(rawBody)
        val bodyLimit = (maxLength - prefix.length - suffix.length).coerceAtLeast(0)
        if (body.length > bodyLimit) {
            body = truncatePreservingFooter(body, bodyLimit)
        }
        return prefix + body + suffix
    }

    /**
     * The cleaned prompt body WITHOUT the turn frame, for a runtime that applies the model's
     * chat template itself (LiteRT-LM). Sending such a runtime the framed prompt would nest
     * one user turn inside another.
     *
     * @param maxLength upper bound for the returned text
     */
    fun sanitizeUnframed(prompt: String, maxLength: Int): String {
        val opening = LEADING_USER_TURN.find(prompt)
        val afterOpening = if (opening != null) prompt.substring(opening.range.last + 1) else prompt
        val closing = TRAILING_MODEL_TURN.find(afterOpening)
        val rawBody = if (closing != null) afterOpening.substring(0, closing.range.first) else afterOpening

        val body = cleanBody(rawBody)
        val limit = maxLength.coerceAtLeast(0)
        return if (body.length > limit) truncatePreservingFooter(body, limit) else body
    }

    /** Text between the turn markers: printable ASCII, no control tokens, whitespace collapsed. */
    internal fun cleanBody(body: String): String {
        val printable = NON_ASCII.replace(CONTROL_CHARS.replace(body, ""), "")
        val withoutTokens = PromptSanitizer.stripControlTokens(printable)
        return SPACE_RUNS.replace(BLANK_LINE_RUNS.replace(withoutTokens, "\n\n"), "  ").trim()
    }

    /**
     * Shorten an over-long prompt body by cutting the MIDDLE (the data section), never the end.
     *
     * The end of every prompt body holds the output-format instructions. Cutting those off
     * left the model with no format to follow, and whatever it produced then replaced the
     * curated analysis.
     */
    internal fun truncatePreservingFooter(text: String, limit: Int): String {
        if (text.length <= limit) return text
        if (limit <= TRUNCATION_MARKER.length) return text.takeLast(limit)

        // Footer = the tail of the text, at most ~40% of the budget, starting on a line
        // boundary so no instruction line is split.
        val maxFooter = limit * 2 / 5
        var footerStart = text.length - maxFooter
        val lineBreak = text.indexOf('\n', footerStart)
        if (lineBreak in footerStart until text.length - 1) footerStart = lineBreak + 1
        val footer = text.substring(footerStart)

        val headBudget = (limit - footer.length - TRUNCATION_MARKER.length).coerceAtLeast(0)
        var head = text.take(minOf(headBudget, footerStart))
        // Prefer to end the head on a line boundary if that keeps most of it
        val lastNewline = head.lastIndexOf('\n')
        if (lastNewline > head.length / 2) head = head.substring(0, lastNewline)

        return head + TRUNCATION_MARKER + footer
    }
}
