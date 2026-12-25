package com.flockyou.service

import android.util.Log
import com.flockyou.service.CellularMonitor.AnomalyType
import com.flockyou.service.CellularMonitor.CellSnapshot
import com.flockyou.service.CellularMonitor.Companion.TAG

// Glue between CellularMonitor and the place-based rules in CellularNeighbourhoodWatch.kt:
// builds their inputs from a serving-cell snapshot and turns their verdicts into factors,
// score points and indicator counts for the analysis (CellularMonitorAnalysis.kt).
//
// Privacy: the rules learn where cells were seen, in memory only. That record goes with
// clearHistory(), clearSensitiveData() (lock, ephemeral mode off, nuke) and the process.

/** Factor texts. They must not contain "unknown", "signal spiked" or "cell changed while":
 *  the analysis picks its primary anomaly type by matching those words. */
internal object NeighbourhoodFactors {
    fun neverSeen(knownOnChannel: Int): String =
        "Serving cell is not among the cells this phone recorded at this place, although it measures the " +
            "cell's channel here ($knownOnChannel cells recorded on it)"

    const val IDENTITY_REUSED =
        "Same physical cell identity and channel as an earlier cell at this place, but a different cell ID"

    /** Line of the technical details behind [IDENTITY_REUSED]: which cell had this identity here before. */
    fun earlierCellDetails(earlier: EarlierCell): String =
        "Earlier cell at this place: cell ID ${earlier.cellIds.joinToString(" / ")}, " +
            "PCI ${earlier.pci ?: "?"}, channel ${earlier.arfcn ?: "?"}"

    fun only2g(modernSharePercent: Int): String =
        "No 4G/5G cell reported here now; one was present in $modernSharePercent% of earlier observations at this place"

    fun timingAdvanceMismatch(nowMeters: Int, earlierMinMeters: Int, earlierMaxMeters: Int): String =
        "Timing advance puts this cell about ${km(nowMeters)} km away; the same cell read " +
            "${km(earlierMinMeters)}-${km(earlierMaxMeters)} km from this spot before"

    private fun km(meters: Int): String = String.format(java.util.Locale.US, "%.1f", meters / 1000.0)
}

/** Feed one snapshot to the place-based rules. Runs inside processSnapshot, after feedRadioWatch. */
internal fun CellularMonitor.feedNeighbourhood(snapshot: CellSnapshot) {
    // Same reason as feedRadioWatch: a SIM without normal service camps where it can
    if (normalCellularService == false) return
    val track = sim
    val now = elapsedClock()
    // A fix too old for the current speed no longer names the place (NeighbourhoodRules.fixStillNamesPlace)
    val fresh = hasRecentLocationData() &&
        NeighbourhoodRules.fixStillNamesPlace(fixSpeedMps(), locationFixAgeMs())
    val lat = snapshot.latitude.takeIf { fresh }
    val lon = snapshot.longitude.takeIf { fresh }
    val plmn = if (snapshot.mcc != null && snapshot.mnc != null) snapshot.mcc + snapshot.mnc else null

    val hood = track.neighbourhood.onSample(
        NeighbourhoodSample(
            timeMs = now,
            infoAgeMs = snapshot.cellInfoAgeMs,
            placeKey = NeighbourhoodRules.placeKey(lat, lon),
            serving = CellSight(
                generation = getNetworkGeneration(snapshot.networkType),
                pci = snapshot.pci,
                arfcn = snapshot.arfcn,
                cellId = snapshot.cellId,
                plmn = plmn
            ),
            neighbours = snapshot.neighbours
        )
    )
    val ta = track.timingAdvanceHistory.onSample(
        TimingAdvanceSample(
            timeMs = now,
            infoAgeMs = snapshot.cellInfoAgeMs,
            cellKey = trustKey(snapshot),
            distance = snapshot.timingAdvanceDistance,
            latitude = lat,
            longitude = lon
        )
    )
    // Log.w: release builds strip Log.d/i. No cell identifiers or location in these lines.
    if (hood.fired.isNotEmpty()) {
        if (neighbourhoodRuleEnabled) track.pendingNeighbourhoodReport = true
        Log.w(TAG, "Neighbourhood rule fired: ${hood.fired.joinToString { it.name }}" +
            if (neighbourhoodRuleEnabled) "" else " (switched off in settings)")
    }
    if (ta.fired) {
        if (timingAdvanceMismatchRuleEnabled) track.pendingTimingAdvanceMismatchReport = true
        Log.w(TAG, "Timing advance mismatch fired" +
            if (timingAdvanceMismatchRuleEnabled) "" else " (switched off in settings)")
    }
}

/** What the place-based rules contribute to the analysis of the current snapshot. */
internal data class NeighbourhoodContribution(
    val servingNeverSeen: Boolean = false,
    val identityReused: Boolean = false,
    val only2g: Boolean = false,
    val timingAdvanceMismatch: Boolean = false,
    /** The timing advance record behind the mismatch is long (TimingAdvanceVerdict.solidHistory). */
    val timingAdvanceSolid: Boolean = false,
    val factors: List<String> = emptyList(),
    /** The cell that had the serving cell's physical identity here before, for the technical details. */
    val earlierCellDetails: String? = null,
    /** A rule started to hold and has not been reported yet: worth a report of its own. */
    val reportType: AnomalyType? = null
) {
    val active: Boolean get() = servingNeverSeen || identityReused || only2g || timingAdvanceMismatch
    /** The reused physical identity is the only place-based rule that holds. */
    val onlyIdentityReused: Boolean
        get() = identityReused && !servingNeverSeen && !only2g && !timingAdvanceMismatch
    val points: Int
        get() = NeighbourhoodScoring.points(servingNeverSeen, identityReused, only2g, timingAdvanceMismatch)
    val indicators: Int
        get() = NeighbourhoodScoring.indicators(servingNeverSeen, identityReused, only2g, timingAdvanceMismatch)
    /** The type of a report these rules are the only reason for. */
    val primaryType: AnomalyType
        get() = if (servingNeverSeen || identityReused || only2g) AnomalyType.NEIGHBOURHOOD_ANOMALY
        else AnomalyType.TIMING_ADVANCE_MISMATCH
}

internal fun CellularMonitor.neighbourhoodContribution(): NeighbourhoodContribution {
    val track = sim
    val hood = if (neighbourhoodRuleEnabled) track.neighbourhood.current else NeighbourhoodVerdict()
    val ta = if (timingAdvanceMismatchRuleEnabled) track.timingAdvanceHistory.current else TimingAdvanceVerdict()
    if (!hood.any) track.pendingNeighbourhoodReport = false
    if (!ta.mismatch) track.pendingTimingAdvanceMismatchReport = false
    if (!hood.any && !ta.mismatch) return NeighbourhoodContribution()
    return NeighbourhoodContribution(
        servingNeverSeen = hood.servingNeverSeen,
        identityReused = hood.identityReused,
        only2g = hood.only2g,
        timingAdvanceMismatch = ta.mismatch,
        timingAdvanceSolid = ta.mismatch && ta.solidHistory,
        factors = buildList {
            if (hood.servingNeverSeen) add(NeighbourhoodFactors.neverSeen(hood.knownCellsOnChannel))
            if (hood.identityReused) add(NeighbourhoodFactors.IDENTITY_REUSED)
            if (hood.only2g) add(NeighbourhoodFactors.only2g(hood.modernSharePercent))
            if (ta.mismatch) {
                add(NeighbourhoodFactors.timingAdvanceMismatch(ta.nowMeters, ta.earlierMinMeters, ta.earlierMaxMeters))
            }
        },
        earlierCellDetails = hood.earlierCell?.let(NeighbourhoodFactors::earlierCellDetails),
        reportType = when {
            track.pendingNeighbourhoodReport -> AnomalyType.NEIGHBOURHOOD_ANOMALY
            track.pendingTimingAdvanceMismatchReport -> AnomalyType.TIMING_ADVANCE_MISMATCH
            else -> null
        }
    )
}

/** The factors went out with a report (or a timeline entry): do not start another for them. */
internal fun CellularMonitor.neighbourhoodReported() {
    sim.pendingNeighbourhoodReport = false
    sim.pendingTimingAdvanceMismatchReport = false
}

/** No registered cell / service lost: running visits and streaks end; learned places are kept. */
internal fun CellularMonitor.resetNeighbourhoodStreaks() {
    val track = sim
    track.neighbourhood.resetStreaks()
    track.timingAdvanceHistory.resetStreak()
    track.pendingNeighbourhoodReport = false
    track.pendingTimingAdvanceMismatchReport = false
}

/** Switch the rules on or off from the user's CellularPattern toggles. */
fun CellularMonitor.setNeighbourhoodRules(neighbourhood: Boolean, timingAdvanceMismatch: Boolean) {
    neighbourhoodRuleEnabled = neighbourhood
    timingAdvanceMismatchRuleEnabled = timingAdvanceMismatch
}
