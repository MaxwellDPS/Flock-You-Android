package com.flockyou.service.nuke

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.BatteryManager
import android.provider.Settings
import android.util.Log
import com.flockyou.data.NukeSettings
import com.flockyou.data.NukeSettingsRepository
import com.flockyou.security.NukeManager
import com.flockyou.security.NukeTriggerSource
import com.flockyou.worker.NukeWorker
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Broadcast receiver that monitors USB/ADB connections and triggers
 * a nuke when forensic extraction tools are detected.
 *
 * Detects:
 * - Connection to a USB host with a data function active (potential Cellebrite/GrayKey)
 * - USB accessory attachment
 * - ADB debugging enabled while USB connected
 * - USB data transfer mode (vs charge-only)
 */
@AndroidEntryPoint
class UsbWatchdogReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "UsbWatchdogReceiver"

        /** Explicit in-app request to re-check the USB state (sent by [NukeTriggerMonitor]). */
        const val ACTION_CHECK_USB = "com.flockyou.nuke.CHECK_USB"

        // Sticky system broadcast describing the device-side (gadget) USB state
        private const val ACTION_USB_STATE = "android.hardware.usb.action.USB_STATE"
        private const val USB_CONNECTED = "connected"
        private const val USB_CONFIGURED = "configured"
        private const val USB_DATA_UNLOCKED = "unlocked"
        private const val USB_FUNCTION_ACCESSORY = "accessory"
        private const val USB_FUNCTION_ADB = "adb"

        // Functions that expose data to the USB host. Android Open Accessory ("accessory")
        // is deliberately not one: it is how wired Android Auto head units connect.
        internal val USB_DATA_FUNCTIONS = listOf("mtp", "ptp", "rndis", "midi", "ncm", "uvc")

        /**
         * True when the USB link is in Android Open Accessory mode only (e.g. an Android
         * Auto head unit) - no file transfer, tethering or debugging function is exposed.
         */
        internal fun isAccessoryOnly(functions: Set<String>): Boolean =
            USB_FUNCTION_ACCESSORY in functions &&
                USB_DATA_FUNCTIONS.none { it in functions } &&
                USB_FUNCTION_ADB !in functions

        /** True when a function that exposes data to the host is active. */
        internal fun hasDataFunction(functions: Set<String>, dataUnlocked: Boolean): Boolean =
            USB_DATA_FUNCTIONS.any { it in functions } ||
                (dataUnlocked && !isAccessoryOnly(functions))

        private fun activeFunctions(state: Intent): Set<String> =
            (USB_DATA_FUNCTIONS + USB_FUNCTION_ACCESSORY + USB_FUNCTION_ADB)
                .filter { state.getBooleanExtra(it, false) }
                .toSet()
    }

    @Inject
    lateinit var nukeSettingsRepository: NukeSettingsRepository

    @Inject
    lateinit var nukeManager: NukeManager

    override fun onReceive(context: Context, intent: Intent) {
        Log.d(TAG, "Received: ${intent.action}")

        when (intent.action) {
            ACTION_CHECK_USB,
            UsbManager.ACTION_USB_ACCESSORY_ATTACHED,
            Intent.ACTION_POWER_CONNECTED -> {
                // Use goAsync() to allow async work in BroadcastReceiver
                // This keeps the receiver alive until we call pendingResult.finish()
                val pendingResult = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        handleUsbEvent(context, intent)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
        }
    }

    @Suppress("UNUSED_PARAMETER")
    private suspend fun handleUsbEvent(context: Context, intent: Intent) {
        val settings = nukeSettingsRepository.settings.first()

        // Check if USB trigger is enabled
        if (!settings.nukeEnabled || !settings.usbTriggerEnabled) {
            Log.d(TAG, "USB trigger is disabled")
            return
        }

        val shouldTrigger = when {
            // Check for ADB debugging
            settings.usbTriggerOnAdbConnection && isAdbEnabled(context) &&
                (isUsbConnected(context) || isConnectedToUsbHost(context)) &&
                !isAccessoryOnlyConnection(context) -> {
                Log.d(TAG, "ADB debugging detected while USB connected!")
                true
            }
            // Check for USB data connection
            settings.usbTriggerOnDataConnection && isUsbDataMode(context) -> {
                Log.d(TAG, "USB data transfer mode detected!")
                true
            }
            else -> false
        }

        if (shouldTrigger) {
            triggerNuke(context, settings)
        }
    }

    private fun isAdbEnabled(context: Context): Boolean {
        return try {
            Settings.Global.getInt(
                context.contentResolver,
                Settings.Global.ADB_ENABLED,
                0
            ) == 1
        } catch (e: Exception) {
            Log.e(TAG, "Failed to check ADB status", e)
            false
        }
    }

    private fun isUsbConnected(context: Context): Boolean {
        return try {
            val batteryStatus = context.registerReceiver(null,
                android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))

            val plugged = batteryStatus?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) ?: -1
            plugged == BatteryManager.BATTERY_PLUGGED_USB
        } catch (e: Exception) {
            Log.e(TAG, "Failed to check USB connection", e)
            false
        }
    }

    /**
     * Current device-side USB state, from the sticky USB_STATE broadcast.
     */
    private fun usbState(context: Context): Intent? {
        return try {
            context.registerReceiver(null, android.content.IntentFilter(ACTION_USB_STATE))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read USB state", e)
            null
        }
    }

    /** True when a USB host (computer, extraction box) has enumerated this device. */
    private fun isConnectedToUsbHost(context: Context): Boolean {
        return usbState(context)?.getBooleanExtra(USB_CONNECTED, false) == true
    }

    /** An Android Auto head unit (AOA host) with no data/debug function exposed. */
    private fun isAccessoryOnlyConnection(context: Context): Boolean {
        val state = usbState(context) ?: return false
        return state.getBooleanExtra(USB_CONNECTED, false) && isAccessoryOnly(activeFunctions(state))
    }

    private fun isUsbDataMode(context: Context): Boolean {
        // Data transfer mode vs charge-only.
        //
        // A forensic tool is a USB *host* and this device is the peripheral, so the state
        // to look at is the gadget state. UsbManager.deviceList is the opposite direction:
        // it lists peripherals plugged into this phone (e.g. a Flipper Zero or a USB
        // stick), and must not cause a wipe.
        return try {
            val state = usbState(context)
            if (state != null &&
                state.getBooleanExtra(USB_CONNECTED, false) &&
                state.getBooleanExtra(USB_CONFIGURED, false)
            ) {
                if (hasDataFunction(activeFunctions(state), state.getBooleanExtra(USB_DATA_UNLOCKED, false))) {
                    Log.d(TAG, "USB data function active")
                    return true
                }
            }

            // Android Open Accessory mode alone (UsbManager.accessoryList, the "accessory"
            // function) is not a data connection: wired Android Auto head units use it.
            false
        } catch (e: Exception) {
            Log.e(TAG, "Failed to check USB data mode", e)
            false
        }
    }

    private suspend fun triggerNuke(context: Context, settings: NukeSettings) {
        val delaySeconds = settings.usbTriggerDelaySeconds

        if (delaySeconds > 0) {
            Log.d(TAG, "Scheduling nuke in ${delaySeconds}s due to USB trigger")
            NukeWorker.scheduleUsbNuke(context, delaySeconds)
        } else {
            Log.d(TAG, "Executing immediate nuke due to USB trigger")
            // Persist the request first: the receiver's process may not live long enough
            NukeWorker.scheduleUsbNuke(context, 0)
            nukeManager.executeNuke(NukeTriggerSource.USB_CONNECTION)
        }
    }
}
