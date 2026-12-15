package com.flockyou.data.repository

import com.flockyou.data.model.Detection
import com.flockyou.data.model.ThreatLevel

/**
 * Which in-memory detections go when the ephemeral store is full.
 *
 * The store used to cut the list after its first N rows. The list is in insertion order, so
 * that dropped the rows inserted first even when they were the ones still being seen (a
 * device following for the whole session) or the most serious ones. The rule here:
 *  - rows the user confirmed as a threat or annotated, and HIGH / CRITICAL rows, go last;
 *  - within each group the row seen longest ago goes first.
 * The remaining rows keep their order. Pure, unit tested.
 */
internal object EphemeralEvictionPolicy {

    /**
     * Rows kept in memory. A detection is a few kilobytes, the list is held once in the
     * scanning process and once in the UI process, and a long drive through a city gives one
     * to two thousand rows, so this leaves room for several days without a restart.
     */
    const val MAX_DETECTIONS = 10_000

    /**
     * Rows dropped at once when the cap is reached (1 %), so a full store does not sort its
     * rows again on every insert.
     */
    const val EVICTION_BATCH = MAX_DETECTIONS / 100

    data class Result(val kept: List<Detection>, val evicted: Int)

    /** [list] unchanged while it has at most [max] rows; otherwise trimmed to [max] - [batch] + 1 or fewer. */
    fun trim(list: List<Detection>, max: Int = MAX_DETECTIONS, batch: Int = EVICTION_BATCH): Result {
        if (list.size <= max) return Result(list, 0)
        val target = (max - batch.coerceAtLeast(1) + 1).coerceIn(0, max)
        val evictCount = list.size - target
        val victims = list.indices
            .sortedWith(compareBy<Int>({ if (isProtected(list[it])) 1 else 0 }, { list[it].lastSeenTimestamp }))
            .take(evictCount)
            .toHashSet()
        return Result(list.filterIndexed { index, _ -> index !in victims }, evictCount)
    }

    private fun isProtected(d: Detection): Boolean =
        d.confirmedThreat || !d.userNote.isNullOrBlank() || d.threatLevel.severity >= ThreatLevel.HIGH.severity
}
