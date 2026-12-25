package com.flockyou.service

import com.flockyou.data.CellularPattern
import com.flockyou.service.CellularMonitor.AnomalyType
import com.flockyou.service.CellularMonitor.CellSnapshot
import com.flockyou.service.CellularMonitor.Companion.TRUSTED_CELL_LOCATION_RADIUS

// Glue between CellularMonitor and the per-cell evidence (CellularEvidence.kt): the key a cell's
// evidence is held under, the user's pattern toggles, the foreign-area-code check, and the
// retention / purge of everything the monitor learned about places.

/** Key of the serving cell's evidence: its full trust identity, or the bare cell ID. */
internal fun CellularMonitor.evidenceKey(cell: CellSnapshot): String? =
    trustKey(cell) ?: cell.cellId?.let { "cid:$it" }

/**
 * Whether indicators of [type] may contribute: its CellularPattern is enabled (or has none).
 * A disabled pattern adds no factor, no points and no indicator to any report; the handler
 * then accepts a combined report when any of its contributing patterns is enabled.
 */
internal fun CellularMonitor.patternOn(type: AnomalyType): Boolean {
    val enabled = enabledCellularPatterns ?: return true
    val pattern = com.flockyou.detection.handler.cellularPatternOf(type) ?: return true
    return pattern in enabled
}

/** The user's cellular pattern toggles (ServiceSettingsCollectors). */
fun CellularMonitor.setEnabledCellularPatterns(patterns: Set<CellularPattern>) {
    enabledCellularPatterns = patterns
}

/** Trusted cells of the same operator needed at this place before an area code can be "foreign". */
internal const val FOREIGN_AREA_MIN_TRUSTED_CELLS = 2

/**
 * Factor text when [current] (an untrusted cell) announces a tracking / location area code that
 * none of the trusted cells of the same operator and technology family recorded at the user's
 * position uses; null otherwise. LTE / NR cells are compared by TAC, 2G / 3G cells by LAC.
 *
 * Why it is evidence: an LTE catcher announces a TAC different from the surrounding network so
 * that the phone starts a tracking area update, during which it can be asked for its identity.
 * An operator's new cell normally joins the local tracking area. A place on the border of two
 * areas has trusted cells of both, so neither looks foreign there.
 */
internal fun CellularMonitor.foreignAreaCodeFactor(current: CellSnapshot): String? {
    val lat = currentLatitude ?: return null
    val lon = currentLongitude ?: return null
    val packetArea = CellularScoring.generation(current.networkType) >= 4
    val code = (if (packetArea) current.tac else current.lac) ?: return null
    val codesHere = seenCellTowerMap.values.filter { tower ->
        tower.isTrusted && tower.mcc == current.mcc && tower.mnc == current.mnc &&
            tower.cellId != current.cellId?.toString() &&
            tower.latitude != null && tower.longitude != null &&
            kotlin.math.abs(tower.latitude - lat) < TRUSTED_CELL_LOCATION_RADIUS &&
            kotlin.math.abs(tower.longitude - lon) < TRUSTED_CELL_LOCATION_RADIUS
    }.mapNotNull { tower -> if (packetArea) tower.tac else tower.lac }
    if (codesHere.size < FOREIGN_AREA_MIN_TRUSTED_CELLS || code in codesHere) return null
    val kind = if (packetArea) "Tracking" else "Location"
    return "$kind area code $code is not used by any of the ${codesHere.size} trusted cells of this network at this place " +
        "(they use ${codesHere.distinct().sorted().joinToString()})"
}

/**
 * Apply the retention period to what the monitor keeps in memory about places: timing advance
 * readings (with the user's exact position), the place records of the neighbour rules and the
 * per-cell evidence. [maxAgeMs] is the user's retention period.
 */
fun CellularMonitor.pruneLocationTraces(maxAgeMs: Long) {
    val cutoff = elapsedClock() - maxAgeMs
    allSims().forEach { track ->
        track.timingAdvanceHistory.pruneOlderThan(cutoff)
        track.neighbourhood.pruneOlderThan(cutoff)
    }
}

/**
 * Purge (quick wipe, screen-lock purge, nuke): forget the in-memory place records, timing
 * advance readings, cell evidence and snapshot history (snapshots carry the user's position).
 * The last serving cell is kept without its position, so that a downgrade right after the
 * purge is still seen. The trust table stays: it is the learned baseline and is wiped through
 * clearPersistedData.
 */
fun CellularMonitor.forgetLocationTraces() {
    allSims().forEach { track ->
        synchronized(track.cellHistoryLock) { track.cellHistory.clear() }
        track.lastKnownCell = track.lastKnownCell?.copy(latitude = null, longitude = null, locationAccuracyM = null)
        track.stationaryCellChanges.clear()
        track.neighbourhood.clear()
        track.timingAdvanceHistory.clear()
        track.cellEvidence.clear()
        track.downgradeReports.clear()
        track.pendingNeighbourhoodReport = false
        track.pendingTimingAdvanceMismatchReport = false
    }
}
