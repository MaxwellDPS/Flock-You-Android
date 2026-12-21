package com.flockyou.service

import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.repository.OwnDeviceMatcher
import com.flockyou.detection.framework.TrackerDeviceKey

private const val TAG = "ScanningService"

/**
 * Whether [detection] is a tracker / following detection of a device the user marked as their
 * own, matched on its exact address ([OwnDeviceMatcher.suppressesTrackingAlert]), or, for a
 * Bluetooth tracker that rotates its address, on the tracker key the ledger gives [incoming]
 * for this sighting ([TrackerDeviceKey.isOwnByKey]). Such a detection is stored and shown (with
 * its "yours" marker) but raises no alert, notification or Following Pattern card.
 *
 * The key is taken from [incoming] (what the handler produced now), never from the stored row:
 * the row keeps the key it was stored under, while the handler's key changes as soon as the
 * ledger undoes a link, so a mark ends with the link and never covers another device that was
 * matched into the row by address.
 *
 * Any failure (database wiped, locked, unavailable) answers false, so the alert is delivered.
 */
internal suspend fun ScanningService.isOwnTrackedDevice(detection: Detection, incoming: Detection? = null): Boolean {
    if (!OwnDeviceMatcher.isTrackingDetection(detection)) return false
    if (!ScanningServiceState.isDatabaseAvailable.value) return false
    return try {
        val own = com.flockyou.data.repository.FlockYouDatabase.getDatabase(this).ownDeviceDao().getAll()
        if (own.isEmpty()) return false
        val keys = OwnDeviceMatcher.keySet(own)
        OwnDeviceMatcher.suppressesTrackingAlert(detection, keys) ||
            (incoming != null && TrackerDeviceKey.isOwnByKey(incoming, keys))
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Own-device lookup failed, alerting normally: ${e.message}")
        false
    }
}
