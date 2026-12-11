// These constants are compile-time ints that are only compared; inlining them is safe below their API level.
@file:SuppressLint("InlinedApi")

package com.flockyou.service

import android.annotation.SuppressLint
import android.os.Build
import android.os.SystemClock
import android.telephony.CellInfo
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.CellIdentityNr
import android.telephony.ServiceState
import android.telephony.TelephonyManager
import android.util.Log
import com.flockyou.service.CellularMonitor.AnomalyType
import com.flockyou.service.CellularMonitor.CellSnapshot
import com.flockyou.service.CellularMonitor.Companion.TAG
import com.flockyou.service.telephony.CellRegistration
import com.flockyou.service.telephony.RegistrationClassifier

// Neighbour-list and timing-advance inputs of CellularMonitor, and the glue between the
// monitor and the pure rules in CellularNeighbourWatch.kt.

/** Factor texts. They must not contain "unknown", "signal spiked" or "cell changed while":
 *  the analysis picks its primary anomaly type by matching those words. */
internal const val NEIGHBOUR_COLLAPSE_FACTOR =
    "Neighbour cells no longer reported while the serving cell is strong"
internal const val TIMING_ADVANCE_NEAR_FACTOR =
    "Timing advance near zero on a strong cell not yet trusted (cell within about 150 m)"

/** Radio inputs read from one `getAllCellInfo` / `onCellInfoChanged` list. */
internal data class RadioInputs(val neighbourCount: Int?, val timingAdvance: Int?, val infoAgeMs: Long?)

/**
 * Neighbour count, serving-cell timing advance and age of the cell info.
 *
 * Android facts relied on (android.telephony, API 34 reference):
 *  - CellInfo.isRegistered(): the cell "is being used or would be used for network
 *    signaling", so every SIM's serving cell is registered and is never counted here.
 *  - CellInfo.getCellConnectionStatus() (API 28): CONNECTION_SECONDARY_SERVING is a cell the
 *    phone is connected to for data (carrier aggregation), not a neighbour; CONNECTION_NONE
 *    is "measured but neither camped nor serving".
 *  - CellInfo.getTimestampMillis() (API 30) / getTimeStamp() (nanoseconds, older): when the
 *    info was received from the modem, in the SystemClock.elapsedRealtime() time base.
 *  - CellSignalStrengthLte.getTimingAdvance(): 0..1282, CellInfo.UNAVAILABLE "when there is
 *    no active RRC connection". An idle phone therefore has no value at all.
 *  - CellSignalStrengthNr.getTimingAdvanceMicros() exists only from API 34 and returns the
 *    raw 3GPP TS 38.213 index, whose distance per step depends on the subcarrier spacing.
 *    It is not used: timing advance is judged on LTE serving cells only.
 */
internal fun CellularMonitor.readRadioInputs(
    cellInfoList: List<CellInfo>,
    servingCell: CellInfo,
    servingPlmn: String?
): RadioInputs {
    val neighbours = try {
        cellInfoList.count { cell ->
            // Same technology only: a phone on LTE that also lists 2G/3G cells from another
            // SIM or an inter-RAT measurement has still lost its LTE neighbours.
            cell !== servingCell && cell.javaClass == servingCell.javaClass &&
                !cell.isRegistered && !isSecondaryServing(cell) &&
                // A neighbour that names another operator belongs to the other SIM.
                // Neighbours often carry no operator at all; those count.
                radioPlmn(cell).let { it == null || servingPlmn == null || it == servingPlmn }
        }
    } catch (e: Exception) {
        null
    }
    val timingAdvance = (servingCell as? CellInfoLte)?.let {
        CellularNeighbourWatch.normaliseTimingAdvance(it.cellSignalStrength.timingAdvance)
    }
    val receivedAtMs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        servingCell.timestampMillis
    } else {
        @Suppress("DEPRECATION")
        servingCell.timeStamp / 1_000_000L
    }
    val age = (SystemClock.elapsedRealtime() - receivedAtMs).takeIf { receivedAtMs > 0 && it >= 0 }
    return RadioInputs(neighbours, timingAdvance, age)
}

private fun isSecondaryServing(cell: CellInfo): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
        (cell.cellConnectionStatus == CellInfo.CONNECTION_SECONDARY_SERVING ||
            cell.cellConnectionStatus == CellInfo.CONNECTION_PRIMARY_SERVING)

private fun radioPlmn(cell: CellInfo): String? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
    val (mcc, mnc) = when {
        cell is CellInfoLte -> cell.cellIdentity.mccString to cell.cellIdentity.mncString
        cell is CellInfoGsm -> cell.cellIdentity.mccString to cell.cellIdentity.mncString
        cell is CellInfoWcdma -> cell.cellIdentity.mccString to cell.cellIdentity.mncString
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && cell is CellInfoNr ->
            (cell.cellIdentity as? CellIdentityNr)?.let { it.mccString to it.mncString } ?: (null to null)
        else -> null to null
    }
    return if (mcc != null && mnc != null) mcc + mnc else null
}

/**
 * Feed one snapshot to the rules. Runs inside processSnapshot, i.e. after the baseline gate:
 * the trust database is loaded before a cell is called untrusted.
 */
internal fun CellularMonitor.feedRadioWatch(snapshot: CellSnapshot) {
    // A SIM that is not registered for normal service (refused, emergency only, WiFi calling
    // only) camps where it can; what it sees there says nothing about a fake cell.
    if (normalCellularService == false) return
    val cellKey = snapshot.cellId
    val verdict = radioWatch.onSample(
        RadioSample(
            timeMs = elapsedClock(),
            infoAgeMs = snapshot.cellInfoAgeMs,
            cellKey = cellKey,
            plmn = if (snapshot.mcc != null && snapshot.mnc != null) snapshot.mcc + snapshot.mnc else null,
            rat = snapshot.networkType,
            isLte = snapshot.networkType == TelephonyManager.NETWORK_TYPE_LTE,
            signalDbm = snapshot.signalStrength,
            neighbourCount = snapshot.neighbourCount,
            timingAdvance = snapshot.timingAdvance,
            // Same test as the analysis ("trusted" from 5 sightings, CellTrust)
            cellTrusted = CellTrust.score(cellKey?.let { trustedCells[it.toString()]?.seenCount }) >= CellTrust.TRUSTED_SCORE
        )
    )
    // Release builds strip Log.d/i; these are what a tester needs, so Log.w. No cell
    // identifiers, operator codes or location in these lines.
    if (verdict.neighbourCollapseFired) {
        if (neighbourCollapseRuleEnabled) pendingNeighbourCollapseReport = true
        Log.w(TAG, "Neighbour rule fired: no neighbour cells over several fresh snapshots, " +
            "serving ${snapshot.signalStrength} dBm" + if (neighbourCollapseRuleEnabled) "" else " (switched off in settings)")
    }
    if (verdict.timingAdvanceNearFired) {
        if (timingAdvanceRuleEnabled) pendingTimingAdvanceReport = true
        Log.w(TAG, "Timing advance rule fired: TA ${snapshot.timingAdvance ?: "-"} over several fresh snapshots, " +
            "serving ${snapshot.signalStrength} dBm" + if (timingAdvanceRuleEnabled) "" else " (switched off in settings)")
    }
    verdict.notes.forEach { Log.w(TAG, "Radio watch: ${it.logText}") }
}

/** What the two rules contribute to the analysis of the current snapshot. */
internal data class RadioWatchContribution(
    val neighbourCollapse: Boolean,
    val timingAdvanceNear: Boolean,
    /** A rule started to hold and has not been reported yet: worth a report of its own. */
    val reportType: AnomalyType?
) {
    val active: Boolean get() = neighbourCollapse || timingAdvanceNear
    val factors: List<String>
        get() = buildList {
            if (neighbourCollapse) add(NEIGHBOUR_COLLAPSE_FACTOR)
            if (timingAdvanceNear) add(TIMING_ADVANCE_NEAR_FACTOR)
        }
    val points: Int get() = RadioWatchScoring.points(neighbourCollapse, timingAdvanceNear)
}

internal fun CellularMonitor.radioWatchContribution(): RadioWatchContribution {
    val verdict = radioWatch.current
    val neighbour = neighbourCollapseRuleEnabled && verdict.neighbourCollapse
    val near = timingAdvanceRuleEnabled && verdict.timingAdvanceNear
    if (!neighbour) pendingNeighbourCollapseReport = false
    if (!near) pendingTimingAdvanceReport = false
    return RadioWatchContribution(
        neighbourCollapse = neighbour,
        timingAdvanceNear = near,
        reportType = when {
            pendingNeighbourCollapseReport -> AnomalyType.NEIGHBOUR_LIST_COLLAPSE
            pendingTimingAdvanceReport -> AnomalyType.TIMING_ADVANCE_NEAR_ZERO
            else -> null
        }
    )
}

/** The factors went out with a report (or a timeline entry): do not report them again. */
internal fun CellularMonitor.radioWatchReported() {
    pendingNeighbourCollapseReport = false
    pendingTimingAdvanceReport = false
}

/** Switch the rules on or off from the user's CellularPattern toggles. */
fun CellularMonitor.setRadioWatchRules(neighbourCollapse: Boolean, timingAdvance: Boolean) {
    neighbourCollapseRuleEnabled = neighbourCollapse
    timingAdvanceRuleEnabled = timingAdvance
}

/**
 * Service state for the rules. Out of service, emergency only, radio off (airplane mode) and
 * a SIM that is refused all end in "no normal cellular service": everything learned is
 * dropped, and nothing is judged until service is back. API 30+ reads the registration
 * entries (only HOME/ROAMING on the cellular transport counts, see RegistrationClassifier);
 * older versions fall back to ServiceState.getState().
 */
internal fun CellularMonitor.onServiceStateForRadioWatch(state: ServiceState?) {
    state ?: return
    val normal = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            RegistrationClassifier.hasNormalCellularService(
                state.networkRegistrationInfoList.map { info ->
                    @Suppress("DEPRECATION") // public getter; true for HOME and ROAMING only
                    CellRegistration(
                        info.transportType,
                        if (info.isRegistered) RegistrationClassifier.STATE_HOME
                        else RegistrationClassifier.STATE_NOT_REGISTERED_OR_SEARCHING
                    )
                },
                state.state
            )
        } else {
            state.state == ServiceState.STATE_IN_SERVICE
        }
    } catch (t: Throwable) {
        state.state == ServiceState.STATE_IN_SERVICE
    }
    if (!normal && normalCellularService != false) resetRadioWatch()
    normalCellularService = normal
}

internal fun CellularMonitor.resetRadioWatch() {
    radioWatch.reset()
    radioWatchReported()
}
