package com.flockyou.service

import com.flockyou.service.CellularMonitor.AnomalyType

/**
 * What the cellular analysis has found out about one serving cell, collected over the time the
 * phone stays on it, so that indicators found on different passes are counted together. Pure:
 * no Android types, no clock of its own; unit tested in CellularEvidenceTest.
 *
 * Before, each pass counted only what it saw itself: the arrival pass of an LTE catcher saw
 * "changed cell while standing still" (twice, as two restatements), the place rule could only
 * speak on the next pass, and no pass ever reached three indicators.
 *
 * The facts are chosen to be independent: each is measured from different data, or says
 * something the others do not. Restatements of one fact are one fact:
 *  - [NEW_CELL_HERE]: a cell this phone does not trust took over at a place it knows or while
 *    the user stood still. "Changed cell while stationary" and "unknown cell in a familiar
 *    area" are this one fact (both read the trust table at the user's position).
 *  - [PROXIMITY]: the transmitter is unusually close or loud: a same-technology signal jump, an
 *    unusually strong untrusted cell (per technology, CellularScoring.isUnusuallyStrong), or
 *    LTE timing advance near zero. All three measure the same thing: distance to the antenna.
 *  - [PLACE_MISMATCH]: the physical cell (PCI/channel) is not in this phone's record of the
 *    place although it measures that channel here, or a known physical identity now carries
 *    another cell ID. Read from the neighbour lists recorded here, not from the trust table, so
 *    it is independent of [NEW_CELL_HERE]: a cell that was listed as a neighbour for weeks is
 *    untrusted until it serves, but it is not "never seen here".
 *  - [FOREIGN_AREA_CODE]: the untrusted cell's tracking / location area code is not used by any
 *    trusted cell of the same operator at this place. LTE catchers announce a different TAC to
 *    make the phone run a tracking area update; operators' new cells join the local area.
 *  - [NO_NEIGHBOURS]: the neighbour list collapsed while the cell is strong.
 *  - [ONLY_2G], [TIMING_MISMATCH]: see CellularNeighbourhoodWatch.kt.
 *  - [TEST_IDENTITY]: LAC/TAC/cell ID values typical of test equipment.
 *  - [AREA_CODE_CHANGE]: LAC/TAC changed on the same cell.
 *  - [NETWORK_CHANGE]: MCC-MNC changed between two snapshots.
 *  - [UNUSUAL_NETWORK]: network code in the shared international range (MCC 901).
 *  - [IMPOSSIBLE_MOVE]: the cell change implies a speed nobody travels at (accurate fixes only).
 *  - [RAPID_SWITCHING]: many cell changes a minute while standing still.
 *
 * Lifetime: a fact is kept [LIFETIME_MS] after it was last observed, also while the phone is
 * briefly on another cell (a catcher and the real cell can bounce the phone between them).
 * The table holds at most [MAX_CELLS] cells, least recently seen dropped first.
 */
internal enum class CellFact {
    NEW_CELL_HERE, PROXIMITY, PLACE_MISMATCH, FOREIGN_AREA_CODE, NO_NEIGHBOURS, ONLY_2G,
    TIMING_MISMATCH, TEST_IDENTITY, AREA_CODE_CHANGE, NETWORK_CHANGE, UNUSUAL_NETWORK,
    IMPOSSIBLE_MOVE, RAPID_SWITCHING
}

/** One fact seen on this pass: the anomaly type (and so the pattern toggle) it belongs to, and its text. */
internal data class FactObservation(val fact: CellFact, val type: AnomalyType, val factor: String)

internal class ServingCellEvidence(
    private val lifetimeMs: Long = LIFETIME_MS,
    private val maxCells: Int = MAX_CELLS
) {
    private class Held(val type: AnomalyType, val factor: String, var lastMs: Long)

    private class Cell {
        val facts = LinkedHashMap<CellFact, Held>()
        /** ThreatLevel.severity of the highest report made for this cell; -1 = none. */
        var reportedSeverity = -1
        var lastMs = 0L
    }

    /** What is known about a cell after a pass. */
    data class View(
        val count: Int,
        /** Factor texts of every live fact, oldest first. */
        val factors: List<String>,
        /** Anomaly type of every live fact (for the pattern gate of a combined report). */
        val types: List<AnomalyType>,
        /** Facts that were not held before this pass. */
        val newFacts: Set<CellFact>,
        val reportedSeverity: Int,
        /** Every live fact. */
        val facts: Set<CellFact> = emptySet()
    )

    private val cells = LinkedHashMap<String, Cell>(16, 0.75f, true)

    /** True when [fact] is currently held for [key]. */
    @Synchronized
    fun holds(key: String, fact: CellFact, nowMs: Long): Boolean {
        val held = cells[key]?.facts?.get(fact) ?: return false
        return nowMs - held.lastMs < lifetimeMs
    }

    /** Record this pass's facts for [key] and return the cell's evidence. */
    @Synchronized
    fun observe(key: String, nowMs: Long, observed: List<FactObservation>): View {
        expire(nowMs)
        val cell = cells.getOrPut(key) {
            while (cells.size >= maxCells) cells.keys.firstOrNull()?.let { cells.remove(it) } ?: break
            Cell()
        }
        cell.lastMs = nowMs
        val added = HashSet<CellFact>()
        for (o in observed) {
            val held = cell.facts[o.fact]
            if (held == null) {
                cell.facts[o.fact] = Held(o.type, o.factor, nowMs)
                added += o.fact
            } else {
                held.lastMs = nowMs
            }
        }
        return View(
            count = cell.facts.size,
            factors = cell.facts.values.map { it.factor },
            types = cell.facts.values.map { it.type }.distinct(),
            newFacts = added,
            reportedSeverity = cell.reportedSeverity,
            facts = cell.facts.keys.toSet()
        )
    }

    /** A report of [severity] (ThreatLevel.severity) went out for [key]. */
    @Synchronized
    fun markReported(key: String, severity: Int) {
        val cell = cells[key] ?: return
        if (severity > cell.reportedSeverity) cell.reportedSeverity = severity
    }

    @Synchronized
    fun clear() = cells.clear()

    private fun expire(nowMs: Long) {
        val iter = cells.values.iterator()
        while (iter.hasNext()) {
            val cell = iter.next()
            cell.facts.values.removeAll { held -> nowMs - held.lastMs >= lifetimeMs }
            if (cell.facts.isNotEmpty()) continue
            // Nothing left: the cell starts over, including what was reported for it, also while
            // the phone stays on it. (The level used to stay for as long as the phone was camped
            // there, so new signs at the same level hours later did not count as an escalation.)
            cell.reportedSeverity = -1
            if (nowMs - cell.lastMs >= lifetimeMs) iter.remove()
        }
    }

    companion object {
        /** Half an hour: longer than a catcher session at one spot is likely to need to show its signs. */
        const val LIFETIME_MS = 30 * 60_000L
        const val MAX_CELLS = 16
    }
}

/**
 * Report decisions for a test / reserved network ID (SUSPICIOUS_NETWORK), per camped cell.
 *
 * It used to be raised on every snapshot (every 3 s with the cell info poll), and each one was
 * stored and alerted. Now: one report per camped cell; while the phone stays on it, a
 * re-sighting at most every [resightMs] that updates the stored row without a new alert; a new
 * report (and alert) only after the phone was away from the cell for [returnAbsenceMs] and came
 * back, or after [realertMs]. The first report is never held back. Pure; tested in
 * CellularEvidenceTest. Times are on the monitor's monotonic clock.
 */
internal class CampedTestNetworkReports(
    private val resightMs: Long = RESIGHT_MS,
    private val returnAbsenceMs: Long = RETURN_ABSENCE_MS,
    private val realertMs: Long = REALERT_MS,
    private val maxCells: Int = MAX_CELLS
) {
    sealed class Decision {
        /** Raise a new anomaly (stored and alerted). */
        object Report : Decision()
        /** Raise a re-sighting of the anomaly [anomalyId] (updates the stored row, no alert). */
        data class Resight(val anomalyId: String) : Decision()
        /** Nothing to raise. */
        object Quiet : Decision()
    }

    private class Camp(val anomalyId: String, val reportedAtMs: Long) {
        var lastResightMs = reportedAtMs
        var leftAtMs: Long? = null
    }

    private val camps = LinkedHashMap<String, Camp>(8, 0.75f, true)
    private var servingKey: String? = null

    /** Every snapshot, test network or not: marks the cells the phone has left. */
    @Synchronized
    fun onServing(key: String?, nowMs: Long) {
        if (key == servingKey) return
        servingKey?.let { previous -> camps[previous]?.let { if (it.leftAtMs == null) it.leftAtMs = nowMs } }
        servingKey = key
    }

    @Synchronized
    fun onTestNetwork(key: String, nowMs: Long): Decision {
        val camp = camps[key] ?: return Decision.Report
        val left = camp.leftAtMs
        if (left != null) {
            if (nowMs - left >= returnAbsenceMs) return Decision.Report
            camp.leftAtMs = null // a short excursion: the same camp
        }
        if (nowMs - camp.reportedAtMs >= realertMs) return Decision.Report
        if (nowMs - camp.lastResightMs >= resightMs) {
            camp.lastResightMs = nowMs
            return Decision.Resight(camp.anomalyId)
        }
        return Decision.Quiet
    }

    /** The anomaly raised for a [Decision.Report] on [key] went out. */
    @Synchronized
    fun reported(key: String, anomalyId: String, nowMs: Long) {
        camps.remove(key)
        while (camps.size >= maxCells) camps.keys.firstOrNull()?.let { camps.remove(it) } ?: break
        camps[key] = Camp(anomalyId, nowMs)
    }

    @Synchronized
    fun clear() {
        camps.clear()
        servingKey = null
    }

    companion object {
        const val RESIGHT_MS = 60_000L
        /** Away this long and back counts as a new arrival (shorter: the phone bouncing). */
        const val RETURN_ABSENCE_MS = 2 * 60_000L
        const val REALERT_MS = 6 * 60 * 60_000L
        const val MAX_CELLS = 16
    }
}
