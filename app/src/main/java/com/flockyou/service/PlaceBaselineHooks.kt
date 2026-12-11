package com.flockyou.service

import android.location.Location
import android.util.Log
import com.flockyou.baseline.BaselineAlertEffect
import com.flockyou.baseline.BaselineAssessment
import com.flockyou.baseline.BaselineIdentity
import com.flockyou.baseline.PlaceBaselinePolicy
import com.flockyou.data.model.Detection
import kotlinx.coroutines.launch

/**
 * Place baseline ("place profiles") hooks of the scanning service, as extension functions on
 * [ScanningService]. The logic lives in [PlaceBaselineEngine] and the pure
 * `com.flockyou.baseline` package; this file only connects it to the service.
 *
 * None of these change a detection, its score or whether it is stored.
 */

private const val TAG = "ScanningService"

/** Start (or restart) collecting the place store and the periodic learning flush. */
internal fun ScanningService.startPlaceBaseline() {
    placeBaselineJob?.cancel()
    placeBaselineEngine.servingCell = {
        ScanningServiceState.cellStatus.value?.let { status ->
            BaselineIdentity.ofCell(
                mcc = status.mcc,
                mnc = status.mnc,
                area = status.tac ?: status.lac,
                cellId = status.cellId,
                description = listOfNotNull(status.networkGeneration, status.operator).joinToString(" ")
            )
        }
    }
    val appContext = applicationContext
    // Ephemeral mode writes nothing that was observed to disk: no learning while it is on
    // (or while the stored setting is not known yet)
    placeBaselineEngine.isLearningAllowed = { !currentPrivacySettings.ephemeralModeEnabled && !storagePrivacyAssumed }
    placeBaselineEngine.isLocationEnabled = {
        try {
            val manager = appContext.getSystemService(android.content.Context.LOCATION_SERVICE)
                as? android.location.LocationManager
            manager != null && androidx.core.location.LocationManagerCompat.isLocationEnabled(manager)
        } catch (e: Exception) {
            false
        }
    }
    placeBaselineJob = placeBaselineEngine.start(serviceScope)
}

/** Stop the collector and write what was learned so far. */
internal fun ScanningService.stopPlaceBaseline() {
    placeBaselineJob?.cancel()
    placeBaselineJob = null
    // NonCancellable: this runs from stopScanning(), which onDestroy() follows with
    // serviceScope.cancel(); the last minute of learning should still be written.
    serviceScope.launch(kotlinx.coroutines.NonCancellable) {
        placeBaselineEngine.flush()
    }
}

/** Feed a location fix to the place baseline (presence at a place, dwell for suggestions). */
internal fun ScanningService.notifyPlaceBaselineLocation(location: Location) {
    try {
        val now = System.currentTimeMillis()
        placeBaselineEngine.onLocation(
            PlaceFix(
                latitude = location.latitude,
                longitude = location.longitude,
                accuracyMeters = if (location.hasAccuracy()) location.accuracy else null,
                // When the fix was taken, so a cached "last known" value is not taken for a
                // new one. From the monotonic clock: GPS time and wall-clock time can differ.
                receivedAt = now - fixAgeMs(location),
                speedMps = if (location.hasSpeed()) location.speed else null
            ),
            now
        )
    } catch (e: Exception) {
        Log.w(TAG, "Place baseline location update failed: ${e.message}")
    }
}

/** Age of a fix in milliseconds, never negative. */
private fun fixAgeMs(location: Location): Long {
    val nanos = location.elapsedRealtimeNanos
    if (nanos <= 0L) return 0L
    return ((android.os.SystemClock.elapsedRealtimeNanos() - nanos) / 1_000_000L).coerceAtLeast(0L)
}

/** Where [detection] stands at the current place. Any failure answers "no baseline". */
internal fun ScanningService.assessPlaceBaseline(
    detection: Detection,
    isEscalation: Boolean = false
): BaselineAssessment = try {
    placeBaselineEngine.assess(detection, isEscalation = isEscalation)
} catch (e: Exception) {
    Log.w(TAG, "Place baseline assessment failed, alerting normally: ${e.message}")
    BaselineAssessment.NONE
}

/** Let the place baseline learn from a real sighting. Never throws. */
internal fun ScanningService.observeForPlaceBaseline(detection: Detection) {
    try {
        placeBaselineEngine.observe(detection)
    } catch (e: Exception) {
        Log.w(TAG, "Place baseline learning failed: ${e.message}")
    }
}

/** Effect of [assessment] on the notification of [detection] under the user's setting. */
internal fun ScanningService.placeBaselineAlertEffect(
    detection: Detection,
    assessment: BaselineAssessment
): BaselineAlertEffect = PlaceBaselinePolicy.alertEffect(
    assessment,
    placeBaselineEngine.snapshot.settings.alertMode,
    detection.threatLevel
)
