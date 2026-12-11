package com.flockyou.service

import com.flockyou.ai.correlation.CorrelatedThreat

/**
 * Sizes the correlated-threat list for one IPC message. Each threat embeds its detections,
 * so twenty threats in a busy area (a drive past many devices) can exceed what a Binder
 * transaction carries; the send then fails and the UI misses the update.
 *
 * The most severe threats are kept. If the list is still too long, threats are dropped from
 * the least severe end; only when a single threat is too large by itself are its detections
 * cut to the most recent few, so the threat is still shown.
 *
 * Pure Kotlin, unit tested in `CorrelatedThreatPayloadTest`.
 */
internal object CorrelatedThreatPayload {

    const val MAX_THREATS = 20

    /** Threats sent after a payload was still rejected as too large. */
    const val TRUNCATED_THREATS = 5

    /** Detections kept per threat when one threat alone does not fit. */
    const val TRIMMED_DETECTIONS = 10

    fun json(
        threats: List<CorrelatedThreat>,
        truncated: Boolean,
        maxChars: Int = IpcPayloadLimits.MAX_JSON_CHARS,
        toJson: (List<CorrelatedThreat>) -> String
    ): String {
        val top = threats
            .sortedWith(
                compareByDescending<CorrelatedThreat> { it.combinedThreatLevel.severity }
                    .thenByDescending { it.correlationScore }
            )
            .take(if (truncated) TRUNCATED_THREATS else MAX_THREATS)
        if (top.isEmpty()) return toJson(top)

        var kept = 0
        val whole = IpcPayloadLimits.boundedJson(top, top.size, countingHead { kept = it }, maxChars, toJson)
        if (kept > 0) return whole

        // Not even the most severe threat fits: send it and its peers with fewer detections
        val trimmed = top.map { threat ->
            if (threat.detections.size <= TRIMMED_DETECTIONS) threat
            else threat.copy(
                detections = threat.detections.sortedByDescending { it.lastSeenTimestamp }.take(TRIMMED_DETECTIONS)
            )
        }
        return IpcPayloadLimits.boundedJson(trimmed, trimmed.size, IpcPayloadLimits.head(), maxChars, toJson)
    }

    /** [IpcPayloadLimits.head] that reports how many items the last selection kept. */
    private fun <T> countingHead(onSelect: (Int) -> Unit) = IpcPayloadLimits.Selector<T> { list, n ->
        IpcPayloadLimits.head<T>().select(list, n).also { onSelect(it.size) }
    }
}
