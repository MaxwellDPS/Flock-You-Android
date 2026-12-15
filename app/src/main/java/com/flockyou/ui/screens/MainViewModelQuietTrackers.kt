package com.flockyou.ui.screens

import com.flockyou.data.QuietTrackerPolicy
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DeviceType
import com.flockyou.data.repository.OwnDeviceMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

// ========== Quiet trackers (extension functions on MainViewModel / MainUiState) ==========
//
// The rule and the list filter live in QuietTrackerPolicy; this file only feeds them the UI
// state. The switches themselves are DetectionSettings.quietAirTags / quietTiles /
// quietSmartTags (multi-process DataStore).

/** Ids in a correlation that keeps a tracker loud and listed; see [QuietTrackerPolicy.correlatedIds]. */
internal fun MainUiState.quietTrackerCorrelatedIds(): Set<String> =
    if (quietedTrackerTypes.isEmpty()) emptySet() else QuietTrackerPolicy.correlatedIds(correlatedThreats)

/** The detections every list starts from: all of them, minus quieted trackers unless shown. */
internal fun MainUiState.detectionsWithoutQuietedTrackers(showHidden: Boolean = showQuietedTrackers): List<Detection> =
    QuietTrackerPolicy.visible(detections, quietedTrackerTypes, quietTrackerCorrelatedIds(), showHidden)

/**
 * Ids of the quieted trackers among the members of [threats], empty while quieted trackers are
 * shown. A pattern card that stays on screen (it has a member of another kind) leaves these
 * members out of its list, so a hidden tracker does not come back through the card.
 */
internal fun MainUiState.quietedMemberIds(
    threats: List<com.flockyou.ai.correlation.CorrelatedThreat>
): Set<String> {
    if (quietedTrackerTypes.isEmpty() || showQuietedTrackers) return emptySet()
    val correlated = quietTrackerCorrelatedIds()
    val byId = detections.associateBy { it.id }
    val ids = HashSet<String>()
    for (threat in threats) for (member in threat.detections) {
        // Judged as the row is now, and as it was in the card: either being loud keeps it listed
        val row = byId[member.id] ?: member
        if (QuietTrackerPolicy.isQuietedTracker(row, quietedTrackerTypes, correlated) &&
            QuietTrackerPolicy.isQuietedTracker(member, quietedTrackerTypes, correlated)
        ) ids.add(member.id)
    }
    return ids
}

/** How many trackers the switches hide; 0 when all are off. */
internal fun MainUiState.quietedTrackerCount(): Int =
    QuietTrackerPolicy.hiddenCount(detections, quietedTrackerTypes, quietTrackerCorrelatedIds())

/**
 * Pattern cards without the ones made only of quieted trackers ([QuietTrackerPolicy.isQuietedCard]).
 * Cards are hidden only while the "N trackers hidden · Show" row is on screen (it is drawn
 * when the count is above zero), so a hidden card always has a visible way back.
 */
internal fun MainUiState.correlationsWithoutQuietedCards(
    threats: List<com.flockyou.ai.correlation.CorrelatedThreat>
): List<com.flockyou.ai.correlation.CorrelatedThreat> {
    if (quietedTrackerTypes.isEmpty() || showQuietedTrackers || quietedTrackerCount() == 0) return threats
    val byId = detections.associateBy { it.id }
    return QuietTrackerPolicy.visibleCards(threats, quietedTrackerTypes, showHidden = false) { byId[it] }
}

/** Show / hide the quieted trackers in the list. Not persisted: hidden again after a restart. */
fun MainViewModel.toggleShowQuietedTrackers() {
    _uiState.update { it.copy(showQuietedTrackers = !it.showQuietedTrackers) }
}

// ========== Nearby: quiet trackers on the live device lists ==========
//
// Nearby rows are seen devices, not detections, so the exceptions of QuietTrackerPolicy are
// read from the detections of the same address: a row of a quieted brand is hidden only when no
// detection of its address is loud (following / behavioural, HIGH+ by severity, confirmed,
// correlated). A tracker with no detection at all is an ordinary passer-by.

/**
 * What the Nearby list needs to apply the quiet-tracker switches.
 *
 * @property quietedTypes brands switched to quiet; empty = nothing is hidden
 * @property loudAddresses normalised addresses ([OwnDeviceMatcher.normalizeMac]) of detections
 *   that are not quieted trackers; a row with one of these addresses is never hidden
 * @property showHidden the user tapped "Show" (shared with the Detections list)
 */
@androidx.compose.runtime.Immutable
internal data class NearbyQuietInputs(
    val quietedTypes: Set<DeviceType> = emptySet(),
    val loudAddresses: Set<String> = emptySet(),
    val showHidden: Boolean = false
)

/** [NearbyQuietInputs] from one state snapshot; empty sets when no switch is on. */
internal fun MainUiState.nearbyQuietInputs(): NearbyQuietInputs =
    nearbyQuietInputs(detections, quietedTrackerTypes, quietTrackerCorrelatedIds(), showQuietedTrackers)

/** Pure form of [MainUiState.nearbyQuietInputs]. */
internal fun nearbyQuietInputs(
    detections: List<Detection>,
    quietedTypes: Set<DeviceType>,
    correlatedIds: Set<String>,
    showHidden: Boolean
): NearbyQuietInputs {
    if (quietedTypes.isEmpty()) return NearbyQuietInputs(showHidden = showHidden)
    val loud = HashSet<String>()
    for (d in detections) {
        val mac = OwnDeviceMatcher.normalizeMac(d.macAddress) ?: continue
        if (!QuietTrackerPolicy.isQuietedTracker(d, quietedTypes, correlatedIds)) loud.add(mac)
    }
    return NearbyQuietInputs(quietedTypes, loud, showHidden)
}

/**
 * The quiet-tracker inputs of Nearby, derived from [MainViewModel.uiState] on Dispatchers.Default
 * and only when the detections, switches, correlations or the Show toggle change. Call once per
 * screen (inside `remember(viewModel)`).
 */
internal fun MainViewModel.nearbyQuietInputsFlow(): Flow<NearbyQuietInputs> = (uiState as Flow<MainUiState>)
    .distinctUntilChanged { a, b ->
        a.detections === b.detections &&
            a.quietedTrackerTypes == b.quietedTrackerTypes &&
            a.correlatedThreats === b.correlatedThreats &&
            a.showQuietedTrackers == b.showQuietedTrackers
    }
    .map { it.nearbyQuietInputs() }
    .distinctUntilChanged()
    .flowOn(Dispatchers.Default)

/** True when a Nearby row is an ordinary tracker of a quieted brand (see [NearbyQuietInputs]). */
internal fun isQuietedNearbyRow(row: NearbyDeviceRowModel, inputs: NearbyQuietInputs): Boolean {
    val type = row.trackerType ?: return false
    if (row.tag != NearbyTag.TRACKER) return false
    if (type !in inputs.quietedTypes || type !in QuietTrackerPolicy.quietableDeviceTypes) return false
    val mac = OwnDeviceMatcher.normalizeMac(row.device.id)
    return mac == null || mac !in inputs.loudAddresses
}

/**
 * One Nearby list after the switches.
 *
 * @property rows the rows to draw, in their original order
 * @property hiddenCount quieted rows (the same number whether shown or not)
 * @property quietedKeys row keys of quieted rows that are drawn (Show on); drawn dimmed with a
 *   "Quieted" tag in advanced mode
 */
@androidx.compose.runtime.Immutable
internal data class NearbyQuietResult(
    val rows: List<NearbyDeviceRowModel>,
    val hiddenCount: Int = 0,
    val quietedKeys: Set<String> = emptySet()
)

/** Applies [inputs] to [rows]: quieted rows removed, or kept and marked when [NearbyQuietInputs.showHidden]. */
internal fun nearbyQuietResult(rows: List<NearbyDeviceRowModel>, inputs: NearbyQuietInputs): NearbyQuietResult {
    if (inputs.quietedTypes.isEmpty()) return NearbyQuietResult(rows)
    val quieted = HashSet<String>()
    for (row in rows) if (isQuietedNearbyRow(row, inputs)) quieted.add(row.key)
    if (quieted.isEmpty()) return NearbyQuietResult(rows)
    return if (inputs.showHidden) {
        NearbyQuietResult(rows, quieted.size, quieted)
    } else {
        NearbyQuietResult(rows.filterNot { it.key in quieted }, quieted.size)
    }
}

/** Both Nearby device lists after the switches; built on Dispatchers.Default. */
@androidx.compose.runtime.Immutable
internal data class NearbyQuietView(
    val ble: NearbyQuietResult,
    val wifi: NearbyQuietResult,
    val showing: Boolean
)

internal fun nearbyQuietView(rows: NearbyRows, inputs: NearbyQuietInputs): NearbyQuietView =
    NearbyQuietView(
        ble = nearbyQuietResult(rows.bleRows, inputs),
        wifi = nearbyQuietResult(rows.wifiRows, inputs),
        showing = inputs.showHidden
    )

/** [rows] with the Bluetooth / Wi-Fi lists after the switches (for the hold-list "N new" count). */
internal fun NearbyRows.withoutQuietedTrackers(inputs: NearbyQuietInputs): NearbyRows =
    if (inputs.quietedTypes.isEmpty()) {
        this
    } else {
        copy(bleRows = nearbyQuietResult(bleRows, inputs).rows, wifiRows = nearbyQuietResult(wifiRows, inputs).rows)
    }
