package com.flockyou.ui.screens

import android.util.Log
import androidx.lifecycle.viewModelScope
import com.flockyou.data.model.Detection
import com.flockyou.data.repository.OwnDeviceMatcher
import kotlinx.coroutines.CancellationException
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

/** The device behind [detection] is in the user's own-device list ([ownKeys] from [MainViewModel.ownDeviceKeys]). */
fun MainViewModel.isOwnDevice(detection: Detection, ownKeys: Set<String>): Boolean =
    OwnDeviceMatcher.shouldLowerAlert(detection, ownKeys)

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

fun MainViewModel.unmarkOwnDevice(detection: Detection) {
    viewModelScope.launch {
        try {
            ownDeviceRepository.unmark(detection)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("MainViewModel", "Failed to unmark own device: ${e.message}")
        }
    }
}
