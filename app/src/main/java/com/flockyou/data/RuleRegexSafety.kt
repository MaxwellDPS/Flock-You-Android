package com.flockyou.data

/**
 * Validation and bounded matching for user-written custom rule patterns.
 *
 * Custom rules run in the scanning service against SSIDs and BLE names that anyone nearby
 * can choose, so a pattern with catastrophic backtracking (e.g. `(a+)+$`) would let a
 * broadcast name stall the scan loop. Three layers:
 *  1. [validateRule] at save time: length limit, must compile, no backreferences, and no
 *     quantified group that itself contains a quantifier or an alternation.
 *  2. Inputs are truncated to [MAX_INPUT_LENGTH] characters.
 *  3. [containsMatch] runs every match with a step budget (counted character reads); a
 *     match that exceeds it is abandoned and treated as "no match".
 */
object RuleRegexSafety {

    const val MAX_PATTERN_LENGTH = 200
    const val MAX_INPUT_LENGTH = 256
    const val MAX_STEPS = 100_000

    private val MAC_PREFIX_FORMAT = Regex("^([0-9A-Fa-f]{2}[:-]){0,5}[0-9A-Fa-f]{2}$")
    private val UUID_FULL_FORMAT = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    private val UUID_SHORT_FORMAT = Regex("^[0-9a-fA-F]{4}$")
    private val RANGE_FORMAT = Regex("^\\d{1,9}-\\d{1,9}$")

    /** Rule types the scanning service evaluates (the others are stored but not matched). */
    val EVALUATED_TYPES: Set<RuleType> = setOf(
        RuleType.SSID_REGEX, RuleType.MAC_PREFIX, RuleType.BLE_NAME_REGEX, RuleType.BLE_SERVICE_UUID
    )

    /** @return an error message, or null when the pattern is acceptable for [type]. */
    fun validateRule(type: RuleType, pattern: String): String? {
        if (pattern.isBlank()) return "Pattern is empty"
        if (pattern.length > MAX_PATTERN_LENGTH) return "Pattern is longer than $MAX_PATTERN_LENGTH characters"
        return when (type) {
            RuleType.SSID_REGEX, RuleType.BLE_NAME_REGEX -> validateRegex(pattern)
            RuleType.MAC_PREFIX ->
                if (MAC_PREFIX_FORMAT.matches(pattern)) null else "Use hex octets like AA:BB:CC"
            RuleType.BLE_SERVICE_UUID ->
                if (UUID_FULL_FORMAT.matches(pattern) || UUID_SHORT_FORMAT.matches(pattern)) null
                else "Use a full UUID or a 4-digit hex short UUID"
            RuleType.CELLULAR_LAC_RANGE, RuleType.RF_FREQUENCY_RANGE, RuleType.ULTRASONIC_FREQUENCY -> {
                val parts = pattern.split("-")
                if (RANGE_FORMAT.matches(pattern) && parts[0].toLong() <= parts[1].toLong()) null
                else "Use a range like 1000-2000"
            }
            RuleType.CELLULAR_MCC_MNC, RuleType.CELLULAR_CELL_ID, RuleType.SATELLITE_NETWORK_ID ->
                if (pattern.all { it.isLetterOrDigit() || it in "-_*. " }) null
                else "Use letters, digits, '-', '_' and '*' only"
        }
    }

    /** @return an error message, or null when [pattern] is a safe regular expression. */
    fun validateRegex(pattern: String): String? {
        if (pattern.length > MAX_PATTERN_LENGTH) return "Pattern is longer than $MAX_PATTERN_LENGTH characters"
        try {
            Regex(pattern)
        } catch (e: Exception) {
            return "Not a valid regular expression"
        }
        if (Regex("\\\\[1-9]|\\\\k<").containsMatchIn(pattern)) return "Backreferences are not allowed"
        if (hasNestedQuantifier(pattern)) {
            return "Repeated groups that contain a repeat or '|' (e.g. (a+)+) are not allowed"
        }
        return null
    }

    /** Compile a stored pattern, or null when it is not (or no longer) acceptable. */
    fun compile(pattern: String): Regex? =
        if (validateRegex(pattern) == null) Regex(pattern) else null

    /** Bounded `containsMatchIn`: false when the match does not finish within [MAX_STEPS]. */
    fun containsMatch(regex: Regex, input: String, maxSteps: Int = MAX_STEPS): Boolean {
        val bounded = BudgetedCharSequence(input.take(MAX_INPUT_LENGTH), intArrayOf(maxSteps))
        return try {
            regex.toPattern().matcher(bounded).find()
        } catch (e: StepBudgetExceeded) {
            false
        }
    }

    /**
     * True when a group closed by ')' is directly followed by a quantifier (*, +, {n,})
     * and the group's body contains a quantifier or an alternation.
     */
    internal fun hasNestedQuantifier(pattern: String): Boolean {
        val groupStarts = ArrayDeque<Int>()
        var inClass = false
        var i = 0
        while (i < pattern.length) {
            val c = pattern[i]
            when {
                c == '\\' -> { i += 2; continue }
                inClass -> if (c == ']') inClass = false
                c == '[' -> inClass = true
                c == '(' -> groupStarts.addLast(i)
                c == ')' -> {
                    val start = groupStarts.removeLastOrNull() ?: 0
                    val next = pattern.getOrNull(i + 1)
                    val repeated = next == '*' || next == '+' || (next == '{' && isOpenEndedOrLarge(pattern, i + 1))
                    if (repeated && bodyHasRepeatOrAlternation(pattern.substring(start + 1, i))) return true
                }
            }
            i++
        }
        return false
    }

    private fun isOpenEndedOrLarge(pattern: String, braceIndex: Int): Boolean {
        val close = pattern.indexOf('}', braceIndex)
        if (close < 0) return false
        val body = pattern.substring(braceIndex + 1, close)
        val parts = body.split(",")
        if (parts.size == 2 && parts[1].isBlank()) return true
        return parts.mapNotNull { it.trim().toIntOrNull() }.any { it > 1 }
    }

    private fun bodyHasRepeatOrAlternation(body: String): Boolean {
        var inClass = false
        var i = 0
        while (i < body.length) {
            val c = body[i]
            when {
                c == '\\' -> { i += 2; continue }
                inClass -> if (c == ']') inClass = false
                c == '[' -> inClass = true
                c == '*' || c == '+' || c == '|' -> return true
                c == '{' -> return true
                c == '?' && i > 0 && body[i - 1] != '(' -> return true
            }
            i++
        }
        return false
    }

    private class StepBudgetExceeded : RuntimeException() {
        override fun fillInStackTrace(): Throwable = this
    }

    /** CharSequence that throws once [budget] character reads have been used up. */
    private class BudgetedCharSequence(
        private val inner: CharSequence,
        private val budget: IntArray
    ) : CharSequence {
        override val length: Int get() = inner.length
        override fun get(index: Int): Char {
            if (--budget[0] < 0) throw StepBudgetExceeded()
            return inner[index]
        }
        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
            BudgetedCharSequence(inner.subSequence(startIndex, endIndex), budget)
        override fun toString(): String = inner.toString()
    }
}
