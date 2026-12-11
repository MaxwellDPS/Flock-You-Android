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
