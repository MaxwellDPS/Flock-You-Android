package com.flockyou.ui.screens

import com.flockyou.data.QuietTrackerPolicy
import com.flockyou.data.model.Detection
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
internal fun MainUiState.detectionsWithoutQuietedTrackers(): List<Detection> =
    QuietTrackerPolicy.visible(detections, quietedTrackerTypes, quietTrackerCorrelatedIds(), showQuietedTrackers)

/** How many trackers the switches hide; 0 when all are off. */
internal fun MainUiState.quietedTrackerCount(): Int =
    QuietTrackerPolicy.hiddenCount(detections, quietedTrackerTypes, quietTrackerCorrelatedIds())

/** Show / hide the quieted trackers in the list. Not persisted: hidden again after a restart. */
fun MainViewModel.toggleShowQuietedTrackers() {
    _uiState.update { it.copy(showQuietedTrackers = !it.showQuietedTrackers) }
}
