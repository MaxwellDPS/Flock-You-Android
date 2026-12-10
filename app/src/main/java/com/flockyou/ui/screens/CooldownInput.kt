package com.flockyou.ui.screens

/** Longest cooldown entry accepted in the rule editor (7 digits, under 116 days). */
internal const val COOLDOWN_MAX_DIGITS = 7

/**
 * Whether [text] may be shown in the cooldown field while the user edits it: empty (so the
 * field can be cleared) or up to [COOLDOWN_MAX_DIGITS] ASCII digits. Signs, decimals and
 * other characters are rejected.
 */
internal fun isAcceptableCooldownInput(text: String): Boolean =
    text.length <= COOLDOWN_MAX_DIGITS && text.all { it in '0'..'9' }

/**
 * Parses the cooldown field to whole non-negative seconds, or null when it is empty or not a
 * valid value (the rule must not be saved then).
 */
internal fun parseCooldownSeconds(text: String): Long? {
    val trimmed = text.trim()
    if (trimmed.isEmpty() || !isAcceptableCooldownInput(trimmed)) return null
    return trimmed.toLongOrNull()
}
