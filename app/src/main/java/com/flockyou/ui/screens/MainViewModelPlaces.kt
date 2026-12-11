package com.flockyou.ui.screens

import android.util.Log
import androidx.lifecycle.viewModelScope
import com.flockyou.baseline.BaselineAssessment
import com.flockyou.baseline.BaselineSnapshot
import com.flockyou.baseline.BaselineStatus
import com.flockyou.baseline.PlaceBaselinePolicy
import com.flockyou.data.model.Detection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Place profile ("baseline at Home" / "new at Home") tags for the detection list, as extension
 * functions on [MainViewModel].
 *
 * The tag is derived from the place store every time it or the detection list changes, not
 * stored in the detection: a device that is "new" today is "baseline" next week, and a stored
 * tag would go stale because re-sightings do not rewrite the row.
 */

/**
 * Tags for [detections]: detection id -> assessment, only for detections that have a tag or
 * were marked "not normal". Pure.
 */
internal fun computePlaceTags(
    detections: List<Detection>,
    snapshot: BaselineSnapshot,
    now: Long = System.currentTimeMillis()
): Map<String, BaselineAssessment> {
    if (snapshot.places.isEmpty() || detections.isEmpty()) return emptyMap()
    val tags = HashMap<String, BaselineAssessment>()
    for (detection in detections) {
        val assessment = PlaceBaselinePolicy.describe(detection, snapshot, now)
        if (assessment.status == BaselineStatus.BASELINE || assessment.status == BaselineStatus.NEW_AT_PLACE) {
            tags[detection.id] = assessment
        }
    }
    return tags
}

/** Keep [MainUiState.placeTags] in step with the detection list and the place store. */
internal fun MainViewModel.startPlaceTagUpdates() {
    viewModelScope.launch {
        combine(
            _uiState.map { it.detections }.distinctUntilChanged(),
            placeBaselineRepository.snapshot
        ) { detections, snapshot -> computePlaceTags(detections, snapshot) }
            .flowOn(Dispatchers.Default)
            .catch { e -> Log.w("MainViewModel", "Place tags unavailable: ${e.message}") }
            .distinctUntilChanged()
            .collectLatest { tags -> _uiState.update { it.copy(placeTags = tags) } }
    }
}

/** Toggle the "hide baseline" history filter. */
fun MainViewModel.toggleHideBaseline() {
    _uiState.update { it.copy(hideBaseline = !it.hideBaseline) }
}

/** Detections the "hide baseline" filter hides (or would hide). */
fun MainViewModel.getBaselineCount(): Int {
    val state = _uiState.value
    return countBaseline(state.detections, state.placeTags)
}

/** Detections whose notification may be lowered at a saved place (what "hide baseline" hides). Pure. */
internal fun countBaseline(detections: List<Detection>, placeTags: Map<String, BaselineAssessment>): Int =
    if (placeTags.isEmpty()) 0 else detections.count { placeTags[it.id]?.suppressible == true }
