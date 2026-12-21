package com.flockyou.ui.screens

import android.util.Log
import androidx.lifecycle.viewModelScope
import com.flockyou.data.model.Detection
import com.flockyou.data.repository.OwnDeviceMatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * "This is my device" actions (issue #26), as extension functions on [MainViewModel].
 *
 * Marking a device as own only lowers alerting for it in the scanning service. The detection
 * stays in the list, with a "Yours" marker.
 */

/** Whether the detail sheet should offer "This is mine" for [detection]. */
fun MainViewModel.canMarkAsOwnDevice(detection: Detection): Boolean =
    OwnDeviceMatcher.canMark(detection)

/**
 * The device behind [detection] is in the user's own-device list ([ownKeys] from
 * [MainViewModel.ownDeviceKeys]): by address / stable id, or for a Bluetooth tracker by the
 * tracker key of its row (TrackerDeviceKey), which stays with the device across address
 * rotations. Display only ("Yours"); whether an alert is raised is decided in the scanning
 * service on the live key of each sighting.
 */
fun MainViewModel.isOwnDevice(detection: Detection, ownKeys: Set<String>): Boolean =
    OwnDeviceMatcher.shouldLowerAlert(detection, ownKeys) ||
        com.flockyou.detection.framework.TrackerDeviceKey.isOwnByKey(detection, ownKeys)

fun MainViewModel.markAsOwnDevice(detection: Detection) {
    viewModelScope.launch {
        try {
            ownDeviceRepository.markAsOwn(detection)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("MainViewModel", "Failed to mark own device: ${e.message}")
        }
    }
}

/**
 * Groups of own-device rows that [detection] matches. One "This is mine" tap stores several
 * rows (e.g. a BLE device's MAC and its stable id) under one groupId; when the MAC has rotated
 * since, only the stable-id row matches the current detection, so the whole group is removed.
 */
internal fun ownDeviceGroupsMatching(
    detection: Detection,
    devices: List<com.flockyou.data.repository.OwnDevice>
): Set<String> {
    // The tracker key too: after a rotation it is the only entry that still matches the row
    val keys = (OwnDeviceMatcher.keysFor(detection) + listOfNotNull(OwnDeviceMatcher.deviceKeyOf(detection)))
        .mapTo(HashSet()) { (type, value) -> OwnDeviceMatcher.key(type, value) }
    return devices
        .filter { OwnDeviceMatcher.key(it.matchType, it.matchValue) in keys }
        .mapTo(LinkedHashSet()) { it.groupId }
}

fun MainViewModel.unmarkOwnDevice(detection: Detection) {
    viewModelScope.launch {
        try {
            val all = ownDeviceRepository.ownDevices.first()
            ownDeviceGroupsMatching(detection, all).forEach { groupId ->
                all.firstOrNull { it.groupId == groupId }?.let { ownDeviceRepository.remove(it) }
            }
            // Rows the lookup above did not see (written meanwhile) are still removed by key
            ownDeviceRepository.unmark(detection)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("MainViewModel", "Failed to unmark own device: ${e.message}")
        }
    }
}
