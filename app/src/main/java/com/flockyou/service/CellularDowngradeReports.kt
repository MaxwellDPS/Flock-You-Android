package com.flockyou.service

import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.CellularMonitor.CellSnapshot
import com.flockyou.service.CellularMonitor.CellularAnomalyAnalysis

/** What was seen together with a change to 2G. A sign not reported before makes a new report. */
internal enum class DowngradeSign {
    NEW_TOWER, STRONG_SIGNAL, NOT_MOVING, IMPOSSIBLE_MOVE, NETWORK_CHANGED,
    NO_NEIGHBOURS, VERY_CLOSE, CELL_NEVER_SEEN, IDENTITY_REUSED, ONLY_2G, DISTANCE_MISMATCH;

    companion object {
        fun of(
            analysis: CellularAnomalyAnalysis,
            stationary: Boolean,
            radioWatch: RadioWatchContribution,
            hood: NeighbourhoodContribution
        ): Set<DowngradeSign> = buildSet {
            if (analysis.downgradeWithNewTower) add(NEW_TOWER)
            if (analysis.downgradeWithSignalSpike) add(STRONG_SIGNAL)
            if (stationary) add(NOT_MOVING)
            if (analysis.impossibleSpeed) add(IMPOSSIBLE_MOVE)
            if (analysis.operatorChanged) add(NETWORK_CHANGED)
            if (radioWatch.neighbourCollapse) add(NO_NEIGHBOURS)
            if (radioWatch.timingAdvanceNear) add(VERY_CLOSE)
            if (hood.servingNeverSeen) add(CELL_NEVER_SEEN)
            if (hood.identityReused) add(IDENTITY_REUSED)
            if (hood.only2g) add(ONLY_2G)
            if (hood.timingAdvanceMismatch) add(DISTANCE_MISMATCH)
        }
    }
}

/**
 * One stored row and one alert a day for changes to one and the same 2G cell.
 *
 * Every change from 3G/4G/5G to 2G used to be a new row with its own alert, so a phone at the
 * edge of 4G coverage that kept falling back to the same 2G cell alerted each time. A further
 * change to that cell is now a re-sighting (CellularAnomaly.resightingOf: it updates the row,
 * its seen count and time).
 *
 * Detection-lowering change, justification (approved by the owner): the user was alerted about
 * exactly this cell with exactly these signs. The first alert is unchanged. A new row and alert
 * still come for another cell (operator, area code, cell ID), the same cell ID on another
 * channel or with another physical identity, any [DowngradeSign] not in the row, a higher
 * level, or 24 h after the row was made, counted from its alert, so a cell used every day
 * alerts every day. A cell without a full identity, or with values typical of test equipment,
 * is never merged. The network scan and the 2G lockout still react to every change.
 *
 * Remaining gap: a fake 2G cell that comes back within 24 h with the same identity, channel
 * and signs updates its first row and does not alert again. That includes one that copies the
 * identity and channel of a real 2G cell the user was alerted about that day.
 *
 * Pure; times are on the monitor's monotonic clock. In memory only.
 */
internal class DowngradeReports(
    private val realertMs: Long = REALERT_MS,
    private val maxCells: Int = MAX_CELLS,
    private val maxRowsPerCell: Int = MAX_ROWS_PER_CELL
) {
    sealed class Decision {
        /** Raise a new anomaly (stored and alerted as usual). */
        object Report : Decision()
        /** Raise a re-sighting of [anomalyId]: updates its stored row, no new alert. */
        data class Resight(val anomalyId: String) : Decision()
    }

    /** PCI / BSIC and channel number; null where the modem did not report one. */
    data class PhysicalId(val pci: Int?, val arfcn: Int?) {
        fun differsFrom(other: PhysicalId): Boolean =
            (pci != null && other.pci != null && pci != other.pci) ||
                (arfcn != null && other.arfcn != null && arfcn != other.arfcn)
    }

    private class Row(
        val anomalyId: String,
        val physicalId: PhysicalId,
        val severity: Int,
        val signs: Set<DowngradeSign>,
        val reportedAtMs: Long
    )

    private val cells = LinkedHashMap<String, MutableList<Row>>(8, 0.75f, true)

    @Synchronized
    fun decide(
        cellKey: String?, physicalId: PhysicalId, level: ThreatLevel, signs: Set<DowngradeSign>, nowMs: Long
    ): Decision {
        val rows = cellKey?.let { cells[it] } ?: return Decision.Report
        rows.removeAll { nowMs - it.reportedAtMs !in 0L..realertMs }
        val row = rows.lastOrNull {
            level.severity <= it.severity && it.signs.containsAll(signs) && !physicalId.differsFrom(it.physicalId)
        } ?: return Decision.Report
        return Decision.Resight(row.anomalyId)
    }

    @Synchronized
    fun reported(
        cellKey: String?, physicalId: PhysicalId, anomalyId: String, level: ThreatLevel,
        signs: Set<DowngradeSign>, nowMs: Long
    ) {
        cellKey ?: return
        val rows = cells.getOrPut(cellKey) { mutableListOf() }
        rows.add(Row(anomalyId, physicalId, level.severity, signs, nowMs))
        while (rows.size > maxRowsPerCell) rows.removeAt(0)
        while (cells.size > maxCells) {
            val eldest = cells.keys.firstOrNull() ?: break
            cells.remove(eldest)
        }
    }

    @Synchronized
    fun clear() = cells.clear()

    companion object {
        const val REALERT_MS = 24 * 60 * 60_000L
        const val MAX_CELLS = 64
        const val MAX_ROWS_PER_CELL = 8

        /** "No value" markers of the platform and of TS 23.003 (LAC 0, FFFE, FFFF; all-ones cell IDs). */
        private val NO_AREA = setOf(0, 0xFFFE, 0xFFFF, Int.MAX_VALUE)
        private val NO_CELL_ID = setOf(0L, 0xFFFFL, 0xFFF_FFFFL, Int.MAX_VALUE.toLong(), Long.MAX_VALUE)

        /**
         * Operator, area code and cell ID, or null (never merged) when one of them is missing,
         * a placeholder, or typical of test equipment.
         */
        fun cellKey(cell: CellSnapshot): String? {
            val mcc = cell.mcc?.takeIf { it.length == 3 && it.all(Char::isDigit) && it != "000" } ?: return null
            val mnc = cell.mnc?.takeIf { it.length in 2..3 && it.all(Char::isDigit) } ?: return null
            val area = cell.lac?.takeIf { it > 0 && it !in NO_AREA } ?: return null
            val cellId = cell.cellId?.takeIf { it > 0 && it !in NO_CELL_ID } ?: return null
            if (CellularScoring.hasSuspiciousIdentity(cell)) return null
            return "$mcc-$mnc|$area|$cellId"
        }

        fun physicalId(cell: CellSnapshot): PhysicalId = PhysicalId(cell.pci, cell.arfcn)
    }
}
