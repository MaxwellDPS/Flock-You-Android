package com.flockyou.service

import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.repository.DetectionUpsertPolicy
import com.flockyou.detection.remoteid.RemoteIdDetectionFactory
import com.flockyou.detection.remoteid.RemoteIdTracker

/**
 * Alerts for the flight pattern of a Remote ID drone relative to this phone: approaching,
 * circling, following (detection/remoteid/DroneFlightPatternAnalyzer.kt).
 *
 * The pattern is found by [RemoteIdTracker] from the drone's track, which also decides WHEN an
 * alert is due (once per pattern episode, with a cooldown: DroneFlightEpisodes). This file does
 * the rest through the app's normal paths: the drone's own detection row is raised to the
 * pattern's method / score / level and gets the pattern as a matched-pattern line, and the user
 * is alerted through [alertUser], so every notification setting (master switch, per-level
 * toggles, quiet hours, Do Not Disturb, discreet alerts) and the automation broadcast apply as
 * for any other detection.
 *
 * The regular Remote ID update keeps flowing through handleDetection; it never lowers the row
 * again (DetectionUpsertPolicy.escalate), so the history shows the most serious thing the
 * drone did, while the live state is in the row's snapshot (flightPattern / flightStatus).
 */

private const val TAG = "RemoteIdFlightAlerts"

/**
 * @param detection the drone's regular detection of this update, as passed to handleDetection
 * @param canonical the drone's row address
 */
internal suspend fun ScanningService.raiseDroneFlightAlert(
    update: RemoteIdTracker.Update,
    detection: Detection,
    canonical: String,
    storeInMemory: Boolean
) {
    // Two patterns starting in the same update: one alert, for the more serious one
    val finding = update.flightAlerts.maxByOrNull { it.pattern.score } ?: return
    if (DetectionUpsertPolicy.isTestMode(detection)) return

    val incoming = RemoteIdDetectionFactory.withFlightPattern(
        base = detection,
        finding = finding,
        // Same rule as the snapshot's distances: no range next to the drone's coordinates
        storeDetail = currentPrivacySettings.storeLocationWithDetections
    )
    val row = if (storeInMemory) {
        ephemeralRepository.raiseRemoteIdFlightPattern(canonical, incoming)?.also { broadcastEphemeralDetections() }
    } else {
        repository.raiseRemoteIdFlightPattern(canonical, incoming)
    }
    if (row == null) {
        // The drone's row was not stored (throttled, or removed by the user a moment ago)
        Log.w(TAG, "Flight pattern ${finding.pattern} found but the drone has no stored row; no alert")
        return
    }
    // No identifier or position in the log
    Log.w(TAG, "Drone flight pattern alert: ${finding.pattern} (row level ${row.threatLevel})")

    ScanningServiceState.lastDetection.value = row
    broadcastLastDetection()
    com.flockyou.surface.SurfaceUpdater.onDetection(this, row)
    // Behavioural finding: never lowered as "my own device", never quietened as a likely false
    // positive of a device signature (OwnDeviceMatcher.isBehavioural covers these methods)
    alertUser(
        row.copy(detectionMethod = incoming.detectionMethod),
        isOwnDevice = false,
        fpScore = null,
        alertText = AlertTextOverride(title = finding.pattern.headline, text = finding.detail)
    )
}
