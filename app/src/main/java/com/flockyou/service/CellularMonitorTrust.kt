package com.flockyou.service

import com.flockyou.service.CellularMonitor.CellSnapshot
import com.flockyou.service.CellularMonitor.Companion.TRUSTED_CELL_RECOUNT_INTERVAL_MS
import com.flockyou.service.CellularMonitor.TrustedCellInfo
import java.util.concurrent.ConcurrentHashMap

// How a cell earns trust in CellularMonitor: which record a serving cell maps to, when a
// sighting counts, and when it does not. Extracted for file-size management.

/**
 * Cells that raised an anomaly recently. Their sightings do not count toward trust.
 *
 * Without this, trust learned the attacker: a phone pulled onto a fake cell five times (or
 * camped on it for under an hour) made that cell "trusted", which silenced the unknown-cell
 * and stationary-change rules for it and was saved for later sessions.
 *
 * Held by bare cell ID, so a hold also covers a cell with the same ID under another PLMN or
 * area: slower trust for a real cell whose ID is being copied is the safe side. Times are on
 * the monitor's monotonic clock; in memory only, so a hold ends with the scanning process.
 */
internal class CellTrustHold(private val holdMs: Long = HOLD_MS) {
    private val lastAnomalyAt = ConcurrentHashMap<Long, Long>()

    fun onAnomaly(cellId: Long, now: Long) {
        lastAnomalyAt[cellId] = now
        if (lastAnomalyAt.size > MAX_ENTRIES) lastAnomalyAt.values.removeIf { now - it >= holdMs }
    }

    /** True while [cellId] raised an anomaly less than the hold time before [now]. */
    fun isHeld(cellId: Long, now: Long): Boolean {
        val at = lastAnomalyAt[cellId] ?: return false
        return now - at < holdMs
    }

    /** True when [cellId] raised an anomaly at or after [since]. */
    fun anomalySince(cellId: Long, since: Long): Boolean {
        val at = lastAnomalyAt[cellId] ?: return false
        return at >= since
    }

    fun clear() = lastAnomalyAt.clear()

    companion object {
        /** A day: longer than the camped re-count would need to make a cell trusted. */
        const val HOLD_MS = 24 * 60 * 60_000L
        private const val MAX_ENTRIES = 500
    }
}

internal fun CellularMonitor.trustKey(snapshot: CellSnapshot): String? = CellTrust.key(
    snapshot.mcc, snapshot.mnc, snapshot.lac, snapshot.tac, snapshot.cellId, snapshot.networkType
)

/** The trust record of exactly this cell (PLMN, area, cell ID, radio type), if there is one. */
internal fun CellularMonitor.trustedInfoFor(snapshot: CellSnapshot): TrustedCellInfo? =
    trustKey(snapshot)?.let { trustedCells[it] }

/**
 * An anomaly was raised for [cellId], or for the serving cell when the anomaly names none.
 * Called for every anomaly, including repeats the rate limit keeps out of the list.
 */
internal fun CellularMonitor.holdTrustAfterAnomaly(cellId: Long?) {
    val id = cellId ?: (processingCell ?: lastKnownCell)?.cellId ?: return
    trustHold.onAnomaly(id, elapsedClock())
}

/**
 * Count this sighting of the serving cell toward its trust, unless the cell is on hold.
 *
 * A sighting is counted once per visit: on arrival on the cell, or every
 * TRUSTED_CELL_RECOUNT_INTERVAL_MS while camped on it. onCellInfoChanged also fires on plain
 * signal updates, which would otherwise make a brand-new (possibly rogue) cell "trusted"
 * within seconds.
 *
 * @return true when the sighting was counted; pass it to [settleTrustSighting].
 */
internal fun CellularMonitor.countTrustSighting(snapshot: CellSnapshot, previous: CellSnapshot?): Boolean {
    val cellId = snapshot.cellId ?: return false
    val key = trustKey(snapshot) ?: return false
    val trusted = getOrCreateTrustedCellInfo(key)
    val elapsedNow = elapsedClock()
    val arrivedOnCell = previous == null || previous.cellId != cellId
    val due = arrivedOnCell || elapsedNow - trusted.lastCountedAt >= TRUSTED_CELL_RECOUNT_INTERVAL_MS
    val counted = due && !trustHold.isHeld(cellId, elapsedNow)
    if (counted) {
        trusted.seenCount++
        trusted.lastCountedAt = elapsedNow
    }
    trusted.lastSeen = System.currentTimeMillis()
    trusted.operator = telephonyManager.networkOperatorName
    trusted.networkType = getNetworkTypeName(snapshot.networkType)
    snapshot.latitude?.let { lat ->
        snapshot.longitude?.let { lon ->
            if (trusted.locations.size < 10) trusted.locations.add(lat to lon)
        }
    }
    return counted
}

/**
 * Finish the sighting started by [countTrustSighting] once the snapshot has been analysed,
 * and save the record. The count is taken back when the analysis of this visit raised an
 * anomaly for the cell ([passStartedAt] = clock reading before the analysis; null when no
 * analysis ran). The count is made first because the analysis reads it, as it always did.
 */
internal fun CellularMonitor.settleTrustSighting(snapshot: CellSnapshot, counted: Boolean, passStartedAt: Long?) {
    val cellId = snapshot.cellId ?: return
    val key = trustKey(snapshot) ?: return
    val trusted = trustedCells[key] ?: return
    if (counted && passStartedAt != null && trustHold.anomalySince(cellId, passStartedAt)) {
        trusted.seenCount = (trusted.seenCount - 1).coerceAtLeast(0)
    }
    persistTrustedCell(key, trusted)
}
