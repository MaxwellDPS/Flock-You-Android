package com.flockyou.data.repository

import com.flockyou.data.model.Detection

/**
 * Outcome of storing one detection.
 *
 * [detection] is the row as it is stored after the call: the inserted detection for
 * [Outcome.NEW], the existing row (with its raised level/method for [Outcome.ESCALATED],
 * refreshed seen count/location for [Outcome.SEEN_AGAIN]), and the incoming one when THROTTLED.
 */
data class UpsertResult(val outcome: Outcome, val detection: Detection) {
    enum class Outcome {
        /** No matching row existed; the detection was inserted. */
        NEW,
        /** A matching row existed and the new sighting is more serious; the row was raised. */
        ESCALATED,
        /** A matching row existed; only its seen count / location / RSSI were refreshed. */
        SEEN_AGAIN,
        /** Suppressed by the rapid-detection throttle; nothing was written. */
        THROTTLED
    }

    val isNew: Boolean get() = outcome == Outcome.NEW

    /** True when the user should be alerted: a new device or an escalation of a known one. */
    val shouldAlert: Boolean get() = outcome == Outcome.NEW || outcome == Outcome.ESCALATED
}

/**
 * Pure rules shared by [DetectionRepository] and [EphemeralDetectionRepository] for merging
 * a new sighting into an existing row.
 */
object DetectionUpsertPolicy {

    /** Prefix written into Detection.matchedPatterns by test mode ("[TEST_MODE]" or "[TEST_MODE,...]"). */
    const val TEST_MODE_MARKER = "[TEST_MODE"

    /**
     * True only when the marker is where the app itself writes it: at the very start of
     * matchedPatterns ("[TEST_MODE]...", "[TEST_MODE,...]") or as the first element of the JSON
     * list (replay: ["[TEST_MODE,REPLAY]", ...]). Test data never alerts, so the marker must not
     * be matched anywhere else in the field: text taken from a device (a name, an SSID, a rule
     * or pack label) that happened to contain it would otherwise silence a real detection.
     */
    fun isTestMode(detection: Detection): Boolean = isTestModePatterns(detection.matchedPatterns)

    fun isTestModePatterns(matchedPatterns: String?): Boolean =
        matchedPatterns != null &&
            (matchedPatterns.startsWith(TEST_MODE_MARKER) ||
                matchedPatterns.startsWith("[\"" + TEST_MODE_MARKER))

    /**
     * Test-mode rows and real rows must never be merged: a real tracker sighting merged into a
     * test row would be deleted by the test-mode purge, and test data must never overwrite a
     * real row.
     */
    fun canMerge(incoming: Detection, existing: Detection): Boolean =
        isTestMode(incoming) == isTestMode(existing)

    /**
     * Whether the fuzzy fallback (composite key, location proximity, SSID similarity) may
     * merge [incoming] into [existing]. Remote ID drones are told apart by their broadcast
     * ID and matched by exact address only: two drones heard from the same spot are the same
     * device type, protocol and phone location, and the fuzzy fallback would fold them into
     * one row.
     */
    fun canFuzzyMerge(incoming: Detection, existing: Detection): Boolean =
        canMerge(incoming, existing) &&
            incoming.detectionMethod != com.flockyou.data.model.DetectionMethod.DRONE_REMOTE_ID &&
            existing.detectionMethod != com.flockyou.data.model.DetectionMethod.DRONE_REMOTE_ID

    /**
     * Returns the existing row raised to the incoming sighting's severity, or null when the
     * incoming sighting is not more serious.
     *
     * Escalation happens when the incoming threat level is higher, or when the detection
     * method differs and the incoming threat score is higher (e.g. a tracker first stored by
     * name match that is later seen following the user). A lower or equal severity re-sighting
     * never changes the stored level/method/score, so rows are never downgraded and two
     * methods at the same severity cannot alternately re-alert.
     */
    fun escalate(existing: Detection, incoming: Detection): Detection? {
        val higherLevel = incoming.threatLevel.severity > existing.threatLevel.severity
        val moreSeriousMethod = incoming.detectionMethod != existing.detectionMethod &&
            incoming.threatScore > existing.threatScore &&
            incoming.threatLevel.severity >= existing.threatLevel.severity
        if (!higherLevel && !moreSeriousMethod) return null

        return existing.copy(
            threatLevel = incoming.threatLevel,
            threatScore = maxOf(existing.threatScore, incoming.threatScore),
            detectionMethod = incoming.detectionMethod,
            matchedPatterns = mergeMatchedPatterns(existing.matchedPatterns, incoming.matchedPatterns)
        )
    }

    /**
     * Keep the stored patterns and add the incoming ones. Patterns are stored either as a
     * JSON array or a free-form string; when both are JSON arrays the result is one array,
     * otherwise the incoming value wins if the stored one is empty, else both are joined.
     */
    internal fun mergeMatchedPatterns(stored: String?, incoming: String?): String? {
        if (incoming.isNullOrBlank()) return stored
        if (stored.isNullOrBlank() || stored == incoming) return incoming
        val s = stored.trim()
        val i = incoming.trim()
        if (s.startsWith("[") && s.endsWith("]") && i.startsWith("[") && i.endsWith("]")) {
            val storedItems = s.substring(1, s.length - 1).split(",").map { it.trim() }.filter { it.isNotEmpty() }
            val incomingItems = i.substring(1, i.length - 1).split(",").map { it.trim() }.filter { it.isNotEmpty() }
            return (storedItems + incomingItems).distinct().joinToString(",", prefix = "[", postfix = "]")
        }
        return "$s; $i"
    }
}
