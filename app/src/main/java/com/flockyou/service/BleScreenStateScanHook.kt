package com.flockyou.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.util.Log
import kotlinx.coroutines.launch

/**
 * Screen on/off handling for the BLE scan of [ScanningService].
 *
 * The scan is started unfiltered while the screen is on and with the screen-off filter list
 * while it is off ([com.flockyou.scanner.BleScanFilterPolicy]). The scan loop picks the list at
 * every start, but a burst lasts up to a minute, and an unfiltered scan that is running when
 * the screen goes off is suspended by the Bluetooth stack for the rest of the burst. So the
 * running scan is restarted as soon as the screen state changes.
 */

private const val TAG = "ScanningService"

/** True while the device is interactive (screen on). Unknown counts as on: unfiltered scan. */
internal fun ScanningService.isScreenInteractive(): Boolean = try {
    getSystemService(PowerManager::class.java)?.isInteractive ?: true
} catch (e: Exception) {
    true
}

internal fun ScanningService.registerBleScreenStateReceiver() {
    if (bleScreenStateReceiver != null) return
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_SCREEN_OFF && intent.action != Intent.ACTION_SCREEN_ON) return
            if (!bleScanRunning) return
            serviceScope.launch {
                // startBleScan stops the running scan first and picks the filters for the
                // new screen state; it bails out when scanning was stopped meanwhile.
                Log.d(TAG, "Screen ${if (intent.action == Intent.ACTION_SCREEN_OFF) "off" else "on"}: restarting BLE scan")
                if (bleScanRunning) startBleScan(ScanningServiceState.currentSettings.value.aggressiveBleMode)
            }
        }
    }
    try {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        // System broadcasts are delivered to non-exported receivers
        androidx.core.content.ContextCompat.registerReceiver(
            this, receiver, filter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
        )
        bleScreenStateReceiver = receiver
    } catch (e: Exception) {
        Log.e(TAG, "Failed to register BLE screen-state receiver", e)
    }
}

internal fun ScanningService.unregisterBleScreenStateReceiver() {
    val receiver = bleScreenStateReceiver ?: return
    bleScreenStateReceiver = null
    try {
        unregisterReceiver(receiver)
    } catch (e: Exception) {
        Log.w(TAG, "BLE screen-state receiver was not registered: ${e.message}")
    }
}

/**
 * Warning-level record (kept in release builds, no identifiers) of how the BLE scan is started
 * while the screen is off: with the screen-off filter list, or unfiltered because a filtered
 * start failed earlier. An unfiltered screen-off scan is suspended by the Bluetooth stack, so
 * this line is what tells a silent scanner apart from a quiet neighbourhood. Written only when
 * the state changes.
 */
internal fun ScanningService.logBleScreenOffScanState(filterCount: Int) {
    val state = if (isScreenInteractive()) {
        null
    } else {
        "filtered=$bleScanFiltered filters=$filterCount filtersUsable=${bleFilterFallback.filtersUsable()}"
    }
    if (state == lastLoggedScreenOffScanState) return
    lastLoggedScreenOffScanState = state
    if (state != null) {
        Log.w(TAG, "BLE scan with screen off: $state")
    }
}
