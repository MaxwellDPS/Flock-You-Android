package com.flockyou.service

import com.flockyou.data.model.ThreatLevel

/**
 * One stored row per rapid-switching episode on a serving cell.
 *
 * Rapid switching is re-evaluated on every cell snapshot (every 2-3 s) and stays true for as
 * long as the last minute holds enough changes, so one episode used to be stored as a new row
 * every few seconds: on a 2026-12-20 drive, ten rows in 40 s for the same cell. A later report
 * of the same cell within [openMs] of the previous one is now a re-sighting of the episode's
 * first anomaly (CellularAnomaly.resightingOf: it updates that row, seen count and time).
 *
 * Detection-lowering change, justification: only rows are merged, nothing is dropped. A report
 * MORE severe than the episode's level is reported as a new anomaly (stored and alerted as
 * before), so an escalating fake cell is never held under an earlier lower row. Downgrades,
 * test networks and modem cipher reports are other types and are not affected.
 */
internal class RapidSwitchEpisodes(
    private val openMs: Long = OPEN_MS,
    private val maxCells: Int = MAX_CELLS
) {
    sealed class Decision {
        /** Raise a new anomaly (stored and alerted as usual). */
        object Report : Decision()
        /** Raise a re-sighting of [anomalyId]: updates its stored row, no new alert. */
        data class Resight(val anomalyId: String) : Decision()
    }

    private class Episode(val anomalyId: String, val severity: Int, var lastMs: Long)

    private val episodes = LinkedHashMap<String, Episode>(8, 0.75f, true)

    @Synchronized
    fun decide(cellKey: String?, level: ThreatLevel, nowMs: Long): Decision {
        cellKey ?: return Decision.Report
        val episode = episodes[cellKey] ?: return Decision.Report
        if (nowMs - episode.lastMs > openMs || nowMs < episode.lastMs) {
            episodes.remove(cellKey)
            return Decision.Report
        }
        // Escalation: a more severe report starts a new row and alerts
        if (level.severity > episode.severity) return Decision.Report
        episode.lastMs = nowMs
        return Decision.Resight(episode.anomalyId)
    }

    @Synchronized
    fun reported(cellKey: String?, anomalyId: String, level: ThreatLevel, nowMs: Long) {
        cellKey ?: return
        episodes[cellKey] = Episode(anomalyId, level.severity, nowMs)
        while (episodes.size > maxCells) {
            val eldest = episodes.keys.firstOrNull() ?: break
            episodes.remove(eldest)
        }
    }

    @Synchronized
    fun clear() = episodes.clear()

    companion object {
        /** An episode stays open while reports keep coming at most this far apart. */
        const val OPEN_MS = 5 * 60_000L
        const val MAX_CELLS = 64
    }
}
