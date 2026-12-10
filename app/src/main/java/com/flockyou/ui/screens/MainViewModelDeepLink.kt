package com.flockyou.ui.screens

import com.flockyou.data.model.Detection
import kotlinx.coroutines.flow.update

/**
 * Look up the detection a notification asked to show, in whichever store is active (Room or
 * the ephemeral in-memory list). The id is only a lookup key; unknown ids return null.
 */
suspend fun MainViewModel.findDetectionForDeepLink(id: String): Detection? =
    try {
        detectionStore.get(id) ?: uiState.value.detections.firstOrNull { it.id == id }
    } catch (e: Exception) {
        null
    }

/** Make a correlation alert visible again (a notification tap asks to see it). */
fun MainViewModel.showCorrelation(correlationId: String) {
    _uiState.update { it.copy(dismissedCorrelationIds = it.dismissedCorrelationIds - correlationId) }
}
