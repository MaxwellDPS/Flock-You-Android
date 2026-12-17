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
    snapshot.mcc, snapshot.mnc, snapshot.lac, snapshot.tac, snapshot.cellId, snapshot.networkType,
    snapshot.pci, snapshot.arfcn
)

/** Trust score (0-100) of a record: counted sightings, and the time they are spread over. */
internal fun CellularMonitor.trustScoreOf(info: TrustedCellInfo?): Int =
    CellTrust.score(info?.seenCount, trustedCellThreshold, info?.let { (wallClock() - it.firstSeen).coerceAtLeast(0L) })

internal fun CellularMonitor.isTrustedInfo(info: TrustedCellInfo?): Boolean =
    trustScoreOf(info) >= CellTrust.TRUSTED_SCORE

/**
 * The trust record of [snapshot]'s cell, created if there is none. A row the previous build
 * saved for the same cell (without PCI / channel number) is adopted here, once.
 */
private fun CellularMonitor.trustRecordFor(snapshot: CellSnapshot, key: String): TrustedCellInfo {
    trustedCells[key]?.let { return it }
    val legacyKey = CellTrust.legacyKey(
        snapshot.mcc, snapshot.mnc, snapshot.lac, snapshot.tac, snapshot.cellId, snapshot.networkType
    )
    val legacy = legacyKey?.let { legacyTrustedCells.remove(it) }
    if (legacy != null) {
        val adopted = legacy.copy(cellId = key)
        val record = trustedCells.putIfAbsent(key, adopted) ?: adopted
        deletePersistedTrustedCell(legacyKey)
        return record
    }
    return getOrCreateTrustedCellInfo(key)
}

/** Keep the trusted-cell table bounded: the least recently seen records go first. */
internal fun CellularMonitor.pruneTrustedCells() {
    if (trustedCells.size <= CellularMonitor.MAX_TRUSTED_CELLS) return
    CellTrust.overflowKeys(trustedCells.entries.map { it.key to it.value.lastSeen }, CellularMonitor.MAX_TRUSTED_CELLS)
        .forEach { key ->
            trustedCells.remove(key)
            deletePersistedTrustedCell(key)
        }
}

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
 * At most one sighting per TRUSTED_CELL_RECOUNT_INTERVAL_MS counts (CellTrust.sightingDue),
 * whether the phone arrived on the cell or stayed on it. onCellInfoChanged also fires on plain
 * signal updates, and a phone can be bounced between two cells many times a minute; either
 * would otherwise make a brand-new (possibly rogue) cell "trusted" within minutes.
 *
 * @return true when the sighting was counted; pass it to [settleTrustSighting].
 */
internal fun CellularMonitor.countTrustSighting(snapshot: CellSnapshot, previous: CellSnapshot?): Boolean {
    val cellId = snapshot.cellId ?: return false
    val key = trustKey(snapshot) ?: return false
    val isNewRecord = !trustedCells.containsKey(key)
    val trusted = trustRecordFor(snapshot, key)
    if (isNewRecord) pruneTrustedCells()
    val elapsedNow = elapsedClock()
    val wallNow = wallClock()
    val due = CellTrust.sightingDue(
        trusted.seenCount, trusted.lastCountedAt, elapsedNow, trusted.lastSeen, wallNow,
        TRUSTED_CELL_RECOUNT_INTERVAL_MS
    )
    val counted = due && !trustHold.isHeld(cellId, elapsedNow)
    if (counted) {
        trusted.seenCount++
        trusted.lastCountedAt = elapsedNow
    }
    trusted.lastSeen = wallNow
    trusted.operator = telephonyManager.networkOperatorName
    trusted.networkType = getNetworkTypeName(snapshot.networkType)
    snapshot.latitude?.let { lat ->
        snapshot.longitude?.let { lon ->
            val place = lat to lon
            if (trusted.locations.size < 10 && place !in trusted.locations) trusted.locations.add(place)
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
    // Written when the count changed or the record is new to the table, not on every cell
    // info update (the poll alone would otherwise mean a database write every few seconds)
    if (counted) persistTrustedCell(key, trusted)
}
