package com.flockyou.service

import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.repository.OwnDeviceMatcher

private const val TAG = "ScanningService"

/**
 * Whether [detection] is a tracker / following detection of a device the user marked as their
 * own, matched on its exact address ([OwnDeviceMatcher.suppressesTrackingAlert]). Such a
 * detection is stored and shown (with its "yours" marker) but raises no alert, notification
 * or Following Pattern card.
 *
 * Any failure (database wiped, locked, unavailable) answers false, so the alert is delivered.
 */
internal suspend fun ScanningService.isOwnTrackedDevice(detection: Detection): Boolean {
    if (!OwnDeviceMatcher.isTrackingDetection(detection)) return false
    if (!ScanningServiceState.isDatabaseAvailable.value) return false
    return try {
        val own = com.flockyou.data.repository.FlockYouDatabase.getDatabase(this).ownDeviceDao().getAll()
        own.isNotEmpty() && OwnDeviceMatcher.suppressesTrackingAlert(detection, OwnDeviceMatcher.keySet(own))
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Own-device lookup failed, alerting normally: ${e.message}")
        false
    }
}
