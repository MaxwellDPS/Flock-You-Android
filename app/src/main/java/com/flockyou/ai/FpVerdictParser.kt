package com.flockyou.ai

/**
 * Reads the `FALSE_POSITIVE: YES|NO` verdict out of an LLM reply.
 *
 * The prompt's format line is `FALSE_POSITIVE: YES or NO`. Small models often repeat that
 * line (or `YES/NO`) before, or instead of, answering. Matching the first `YES|NO` after the
 * label read such an echo as YES, i.e. as "this is a false positive", which lowers the
 * detection's standing on no evidence. An echoed choice is not a verdict and is skipped; a
 * word that merely starts with yes/no ("NOT SURE", "NONE") is not one either.
 */
internal object FpVerdictParser {

    // "YES" / "NO" as a whole word, not followed by the other option ("YES or NO", "YES/NO",
    // "YES | NO", "YES, NO").
    private val VERDICT = Regex(
        """FALSE_POSITIVE:\s*(YES|NO)\b(?!\s*(?:or\b|/|\||,)\s*(?:YES|NO)\b)""",
        RegexOption.IGNORE_CASE
    )

    /** @return true = false positive, false = real, null = the reply holds no verdict */
    fun parse(reply: String): Boolean? =
        VERDICT.find(reply)?.groupValues?.get(1)?.equals("YES", ignoreCase = true)
}
