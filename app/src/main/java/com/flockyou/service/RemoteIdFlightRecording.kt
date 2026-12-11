package com.flockyou.service

import android.util.Log
import com.flockyou.detection.remoteid.DroneFlightWrite
import com.flockyou.detection.remoteid.RemoteIdSnapshot
import com.flockyou.detection.remoteid.RemoteIdTrackPoint
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Recording of drone flights for the replay on the Drones map, for [ScanningService].
 *
 * Every Remote ID update goes to the service's [com.flockyou.detection.remoteid.DroneFlightRecorder];
 * a flight being received is rewritten to the `drone_flights` table every few seconds and once
 * more after its last position. Nothing is recorded in ephemeral mode. Only the drone's own
 * broadcast positions are stored, never the phone's.
 */

private const val TAG = "RemoteIdFlightRecording"

/** How often flights that stopped sending are written out and dropped from memory. */
private const val FLUSH_INTERVAL_MS = 30_000L

/** Record the newest position of a drone. [droneKey] is its detection row address. */
internal suspend fun ScanningService.recordDroneFlight(
    droneKey: String,
    snapshot: RemoteIdSnapshot,
    track: List<RemoteIdTrackPoint>
) {
    val now = System.currentTimeMillis()
    if (useEphemeralStorage) {
        // Also moves the recorder's cutoff: what is received in ephemeral mode is not recorded
        // later from the tracker's window when the mode is switched off
        droneFlightRecorder.clear(now)
        return
    }
    val write = droneFlightRecorder.onUpdate(droneKey, snapshot, now, track)
    if (write != null) saveDroneFlight(write)
    ensureDroneFlightFlush()
}

private suspend fun ScanningService.saveDroneFlight(write: DroneFlightWrite) {
    try {
        if (!droneFlightRepository.save(write.record, write.firstWrite)) {
            // The row was deleted since the last write (history cleared from the UI process):
            // do not bring the flight back, nor what the tracker still holds of it
            droneFlightRecorder.forget(write.record.id, System.currentTimeMillis())
            return
        }
        if (write.firstWrite) droneFlightRepository.trim()
    } catch (e: kotlinx.coroutines.CancellationException) {
        droneFlightRecorder.onWriteFailed(write)
        throw e
    } catch (e: Exception) {
        // Database locked or busy: keep the flight unsaved, the next write carries it
        droneFlightRecorder.onWriteFailed(write)
        Log.w(TAG, "Could not store drone flight: ${e.message}")
    }
}

/**
 * One loop, alive only while a flight is in memory: writes the positions received since the
 * last write (the end of a flight has no later update to trigger it) and drops ended flights.
 */
private fun ScanningService.ensureDroneFlightFlush() {
    if (droneFlightFlushJob?.isActive == true) return
    synchronized(droneFlightFlushLock) {
        if (droneFlightFlushJob?.isActive == true) return
        droneFlightFlushJob = serviceScope.launch {
            while (droneFlightRecorder.size > 0) {
                delay(FLUSH_INTERVAL_MS)
                flushDroneFlights()
            }
        }
    }
}

/** Write what is unsaved and drop the flights that are over. */
internal suspend fun ScanningService.flushDroneFlights() {
    val now = System.currentTimeMillis()
    if (useEphemeralStorage) {
        droneFlightRecorder.clear(now)
        return
    }
    droneFlightRecorder.unsaved(now).forEach { saveDroneFlight(it) }
    droneFlightRecorder.dropEnded(now)
}

/**
 * Scanning stops: write the positions received since the last write. Runs outside the service
 * scope's cancellation, so it completes when the service is being destroyed.
 */
internal fun ScanningService.flushDroneFlightsOnStop() {
    if (droneFlightRecorder.size == 0) return
    serviceScope.launch(kotlinx.coroutines.NonCancellable) {
        try {
            flushDroneFlights()
        } catch (e: Exception) {
            Log.w(TAG, "Could not store drone flights on stop: ${e.message}")
        }
    }
}

/**
 * Forget the flights in memory (purge paths: quick wipe, screen-lock purge, nuke). The recorder
 * also refuses everything received up to now, so the positions the tracker still holds are not
 * recorded again after the purge.
 */
internal fun ScanningService.clearDroneFlightRecorder() {
    droneFlightRecorder.clear(System.currentTimeMillis())
}
