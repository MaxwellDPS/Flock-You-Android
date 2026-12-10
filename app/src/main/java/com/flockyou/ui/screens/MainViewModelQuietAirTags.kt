package com.flockyou.ui.screens

import com.flockyou.data.QuietAirTagPolicy
import com.flockyou.data.model.Detection
import kotlinx.coroutines.flow.update

// ========== Quiet AirTags (extension functions on MainViewModel / MainUiState) ==========
//
// The rule and the list filter live in QuietAirTagPolicy; this file only feeds them the UI
// state. The setting itself is DetectionSettings.quietAirTags (multi-process DataStore).

/** Ids in a correlation that keeps an AirTag loud and listed; see [QuietAirTagPolicy.correlatedIds]. */
internal fun MainUiState.quietAirTagCorrelatedIds(): Set<String> =
    if (quietAirTags) QuietAirTagPolicy.correlatedIds(correlatedThreats) else emptySet()

/** The detections every list starts from: all of them, minus quieted AirTags unless shown. */
internal fun MainUiState.detectionsWithoutQuietedAirTags(): List<Detection> =
    QuietAirTagPolicy.visible(detections, quietAirTags, quietAirTagCorrelatedIds(), showQuietedAirTags)

/** How many AirTags the setting hides; 0 when the setting is off. */
internal fun MainUiState.quietedAirTagCount(): Int =
    QuietAirTagPolicy.hiddenCount(detections, quietAirTags, quietAirTagCorrelatedIds())

/** Show / hide the quieted AirTags in the list. Not persisted: hidden again after a restart. */
fun MainViewModel.toggleShowQuietedAirTags() {
    _uiState.update { it.copy(showQuietedAirTags = !it.showQuietedAirTags) }
}
