package com.flockyou.service

import com.flockyou.adsb.airframe.fill
import android.util.Log
import com.flockyou.adsb.history.AircraftSightingWrite
import com.flockyou.adsb.live.AdsbLiveSnapshot
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch

/**
 * The history of aircraft heard, for [ScanningService]: every snapshot of the receiver goes to
 * the service's [com.flockyou.adsb.history.AircraftSightingRecorder], and a sighting is
 * rewritten to the `aircraft_sightings` table every half minute while the aircraft is heard
 * and once more at its end. Nothing is recorded in ephemeral mode, and demo traffic never is.
 * No position is stored.
 */

private const val TAG = "AdsbSightingRecording"

internal suspend fun ScanningService.recordAircraftSightings(snapshot: AdsbLiveSnapshot) {
    val now = System.currentTimeMillis()
    if (useEphemeralStorage) {
        // Also moves the cutoff: what is heard in ephemeral mode is not recorded later
        aircraftSightingRecorder.clear(now)
        return
    }
    val writes = aircraftSightingRecorder.onSnapshot(snapshot, now)
    if (writes.isEmpty()) return
    writes.forEach { saveAircraftSighting(it) }
    aircraftSightingRecorder.dropEnded(now)
}

private suspend fun ScanningService.saveAircraftSighting(write: AircraftSightingWrite) {
    try {
        // Owner, registration and type from the bundled US registry, for the history list
        val record = com.flockyou.adsb.airframe.FaaAirframeDb.get(applicationContext).fill(write.record)
        if (!aircraftSightingRepository.save(record, write.firstWrite)) {
            // The history was cleared from the UI process since the last write
            aircraftSightingRecorder.forget(write.record.id, System.currentTimeMillis())
            return
        }
        if (write.firstWrite) aircraftSightingRepository.trim()
    } catch (e: kotlinx.coroutines.CancellationException) {
        aircraftSightingRecorder.onWriteFailed(write)
        throw e
    } catch (e: Exception) {
        aircraftSightingRecorder.onWriteFailed(write)
        Log.w(TAG, "Could not store an aircraft sighting: ${e.javaClass.simpleName}")
    }
}

/** The receiver or scanning stops: write what is not written yet, outside the scope's cancellation. */
internal fun ScanningService.flushAircraftSightings() {
    if (aircraftSightingRecorder.size == 0) return
    serviceScope.launch(NonCancellable) {
        val now = System.currentTimeMillis()
        if (useEphemeralStorage) {
            aircraftSightingRecorder.clear(now)
            return@launch
        }
        try {
            aircraftSightingRecorder.unsaved(now).forEach { saveAircraftSighting(it) }
            aircraftSightingRecorder.dropEnded(now)
        } catch (e: Exception) {
            Log.w(TAG, "Could not store aircraft sightings on stop: ${e.javaClass.simpleName}")
        }
    }
}
