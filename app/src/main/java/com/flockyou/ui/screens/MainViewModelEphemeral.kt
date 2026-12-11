package com.flockyou.ui.screens

import androidx.lifecycle.viewModelScope
import com.flockyou.data.model.Detection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Ephemeral mode: detections made in the UI process reach the list the app shows.
 *
 * In ephemeral mode the list, the map and the export show the scanning service's in-memory
 * detections (sent over IPC). The Flipper Zero scanner and the TPMS monitor run in the UI
 * process and keep theirs in this process's own in-memory repository, which nothing
 * displays: a Flipper detection alerted but never appeared anywhere. They are handed to
 * the service here. Nothing is written to disk on either side.
 */

/** What of the local in-memory detections has to be sent or taken back. Not thread-safe. */
internal class EphemeralForwardPlan {
    private val sent = HashMap<String, Detection>()

    /** The detections of [local] not yet sent in this state. Call [markSent] for each one sent. */
    fun pending(local: List<Detection>): List<Detection> = local.filter { sent[it.id] != it }

    /** Ids that were sent and are no longer in [local] (deleted here): to be deleted there too. */
    fun removed(local: List<Detection>): List<String> {
        val ids = local.mapTo(HashSet()) { it.id }
        val gone = sent.keys.filter { it !in ids }
        gone.forEach { sent.remove(it) }
        return gone
    }

    fun markSent(detection: Detection) {
        sent[detection.id] = detection
    }

    val hasSent: Boolean get() = sent.isNotEmpty()

    /** Everything is sent again (reconnect), or nothing of it exists any more. */
    fun reset() = sent.clear()
}

internal fun MainViewModel.startEphemeralForwarding() {
    val plan = EphemeralForwardPlan()
    var serviceListHadRows = false
    viewModelScope.launch(Dispatchers.Default) {
        combine(
            privacySettingsRepository.settings.map { it.ephemeralModeEnabled }.distinctUntilChanged(),
            ephemeralRepository.allDetections,
            serviceConnection.isBound,
            serviceConnection.ephemeralDetections.map { it.isEmpty() }.distinctUntilChanged()
        ) { ephemeral, local, bound, serviceEmpty -> ForwardInput(ephemeral, local, bound, serviceEmpty) }
            .collect { input ->
                if (!input.ephemeral || !input.bound) {
                    // Sent again after a reconnect or when the mode comes back
                    plan.reset()
                    serviceListHadRows = false
                    return@collect
                }
                if (input.serviceEmpty && serviceListHadRows && plan.hasSent) {
                    // The service's list was emptied (it restarted its scan, a purge, the
                    // retention period, "clear history"): what was handed over is gone with
                    // it and must not come back from this process's copy
                    serviceListHadRows = false
                    plan.reset()
                    ephemeralRepository.clearAll()
                    return@collect
                }
                if (!input.serviceEmpty) serviceListHadRows = true
                plan.removed(input.local).forEach { serviceConnection.deleteEphemeralDetection(it) }
                plan.pending(input.local).forEach { detection ->
                    if (serviceConnection.addEphemeralDetection(detection)) plan.markSent(detection)
                }
            }
    }
}

private class ForwardInput(
    val ephemeral: Boolean,
    val local: List<Detection>,
    val bound: Boolean,
    val serviceEmpty: Boolean
)
