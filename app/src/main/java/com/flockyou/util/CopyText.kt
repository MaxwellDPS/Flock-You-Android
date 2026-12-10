package com.flockyou.util

/**
 * Small wording helpers shared by the text producers (ai/) and the UI, so counts, articles,
 * durations and relative times are written one way everywhere.
 *
 * Pure Kotlin: usable from the scanning process, from Compose and from unit tests.
 */
object CopyText {

    /** "1 detection", "2 detections", "0 detections". Pass [plural] for irregular nouns. */
    fun count(n: Int, singular: String, plural: String = singular + "s"): String =
        "$n ${if (n == 1) singular else plural}"

    /** Same as [count] for a Long quantity. */
    fun count(n: Long, singular: String, plural: String = singular + "s"): String =
        "$n ${if (n == 1L) singular else plural}"

    /** The noun alone in the right number: `noun(1, "day") == "day"`, `noun(3, "day") == "days"`. */
    fun noun(n: Int, singular: String, plural: String = singular + "s"): String =
        if (n == 1) singular else plural

    /**
     * Puts "a" or "an" in front of [phrase], keeping the phrase's own capitalisation:
     * "Apple AirTag" -> "an Apple AirTag", "Tile Tracker" -> "a Tile Tracker",
     * "IMSI catcher" -> "an IMSI catcher", "USB device" -> "a USB device".
     */
    fun withIndefiniteArticle(phrase: String, capitalize: Boolean = false): String {
        val trimmed = phrase.trim()
        if (trimmed.isEmpty()) return trimmed
        val article = if (startsWithVowelSound(trimmed)) "an" else "a"
        return (if (capitalize) article.replaceFirstChar { it.uppercase() } else article) + " " + trimmed
    }

    private fun startsWithVowelSound(phrase: String): Boolean {
        val firstWord = phrase.takeWhile { it.isLetterOrDigit() }
        if (firstWord.isEmpty()) return false
        val first = firstWord[0]
        // Initialisms are spoken letter by letter: "an IMSI", "an RF", "an LTE", but "a USB", "a GPS".
        val isInitialism = firstWord.length >= 2 && firstWord.all { it.isUpperCase() || it.isDigit() }
        if (isInitialism || firstWord.length == 1) {
            return first.uppercaseChar() in "AEFHILMNORSX8"
        }
        val lower = firstWord.lowercase()
        if (SILENT_H.any { lower.startsWith(it) }) return true
        if (CONSONANT_SOUND_VOWEL_START.any { lower.startsWith(it) }) return false
        return lower[0] in "aeiou"
    }

    private val SILENT_H = listOf("hour", "honest", "honor", "honour", "heir")
    private val CONSONANT_SOUND_VOWEL_START = listOf(
        "unif", "uniq", "unit", "univ", "unic", "union", "use", "usa", "usu", "uti", "ufo", "eu", "one", "once", "ubi"
    )

    /**
     * A length of time in words, at most two units: "less than a minute", "1 minute",
     * "41 minutes", "1 hour", "2 hours 5 minutes", "1 day 3 hours". Negative input counts as zero.
     */
    fun duration(millis: Long): String {
        val totalMinutes = millis.coerceAtLeast(0) / MINUTE_MS
        if (totalMinutes < 1) return "less than a minute"
        val days = totalMinutes / (24 * 60)
        val hours = (totalMinutes / 60) % 24
        val minutes = totalMinutes % 60
        val parts = buildList {
            if (days > 0) add(count(days, "day"))
            if (hours > 0) add(count(hours, "hour"))
            if (minutes > 0 && days == 0L) add(count(minutes, "minute"))
        }
        return parts.take(2).joinToString(" ")
    }

    /**
     * How long ago [timestamp] was, relative to [now]: "just now" (under a minute, also for
     * timestamps slightly in the future), "5m ago", "3h ago", "2d ago". Callers that prefer a
     * calendar date for old entries switch to one themselves; see [agoOrNull].
     */
    fun ago(timestamp: Long, now: Long): String {
        val diff = now - timestamp
        return when {
            diff < MINUTE_MS -> "just now"
            diff < HOUR_MS -> "${diff / MINUTE_MS}m ago"
            diff < DAY_MS -> "${diff / HOUR_MS}h ago"
            else -> "${diff / DAY_MS}d ago"
        }
    }

    /** [ago] for anything under a day, null for older timestamps (show a date instead). */
    fun agoOrNull(timestamp: Long, now: Long): String? =
        if (now - timestamp < DAY_MS) ago(timestamp, now) else null

    /**
     * True for values that say nothing and must not be shown as a field value:
     * null, blank, "?", "unknown", "null", "n/a", "none", "-".
     */
    fun isPlaceholder(value: String?): Boolean {
        val v = value?.trim()?.lowercase() ?: return true
        return v.isEmpty() || v in PLACEHOLDERS
    }

    private val PLACEHOLDERS = setOf("?", "??", "unknown", "null", "n/a", "na", "none", "-", "--", "undefined")

    private const val MINUTE_MS = 60_000L
    private const val HOUR_MS = 60 * MINUTE_MS
    private const val DAY_MS = 24 * HOUR_MS
}
