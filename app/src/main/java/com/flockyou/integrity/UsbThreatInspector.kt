package com.flockyou.integrity

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.provider.Settings
import android.util.Log
import com.flockyou.data.model.ThreatLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Reads the current USB state. Read-only; needs no permission. */
object UsbThreatInspector {
    private const val TAG = "UsbThreatInspector"

    // Sticky system broadcast describing the device-side (gadget) USB state, and its extras.
    // Same names the wipe trigger reads (service/nuke/UsbWatchdogReceiver.kt).
    private const val ACTION_USB_STATE = "android.hardware.usb.action.USB_STATE"
    private const val EXTRA_CONNECTED = "connected"
    private const val EXTRA_CONFIGURED = "configured"
    private const val EXTRA_DATA_UNLOCKED = "unlocked"
    private val FUNCTIONS = listOf("mtp", "ptp", "rndis", "midi", "ncm", "uvc", "accessory", "adb")

    /**
     * Wireless debugging switch (Android 11+). The key is not in the public SDK, so it could
     * not be checked against the stubs; a release without it simply reads as off.
     */
    private const val GLOBAL_ADB_WIFI_ENABLED = "adb_wifi_enabled"

    fun snapshot(context: Context): UsbSnapshot {
        val app = context.applicationContext
        val state: Intent? = try {
            app.registerReceiver(null, IntentFilter(ACTION_USB_STATE))
        } catch (e: Exception) {
            Log.d(TAG, "Could not read USB state: ${e.message}")
            null
        }
        val usb = app.getSystemService(Context.USB_SERVICE) as? UsbManager
        val devices = try {
            usb?.deviceList?.values?.map { device ->
                AttachedUsbDevice(
                    name = device.productName ?: device.deviceName.orEmpty(),
                    vendorId = device.vendorId,
                    productId = device.productId,
                    interfaceClasses = (0 until device.interfaceCount)
                        .map { device.getInterface(it).interfaceClass }
                        .toSet() + device.deviceClass
                )
            }.orEmpty()
        } catch (e: Exception) {
            Log.d(TAG, "Could not list USB devices: ${e.message}")
            emptyList()
        }
        val accessory = try { !usb?.accessoryList.isNullOrEmpty() } catch (e: Exception) { false }

        return UsbSnapshot(
            connectedToHost = state?.getBooleanExtra(EXTRA_CONNECTED, false) == true,
            configured = state?.getBooleanExtra(EXTRA_CONFIGURED, false) == true,
            dataUnlocked = state?.getBooleanExtra(EXTRA_DATA_UNLOCKED, false) == true,
            functions = FUNCTIONS.filter { state?.getBooleanExtra(it, false) == true }.toSet(),
            accessoryAttached = accessory,
            attachedDevices = devices,
            deviceLocked = DeviceLockState.isLocked(app),
            adbEnabled = globalFlag(app, Settings.Global.ADB_ENABLED),
            wirelessAdbEnabled = globalFlag(app, GLOBAL_ADB_WIFI_ENABLED),
            developerOptionsEnabled = globalFlag(app, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED)
        )
    }

    private fun globalFlag(context: Context, key: String): Boolean = try {
        Settings.Global.getInt(context.contentResolver, key, 0) == 1
    } catch (e: Exception) {
        false
    }
}

/**
 * Evaluates the USB state when something is plugged in and raises an event for anything
 * risky. Called by `service/nuke/NukeTriggerMonitor`, which already holds the runtime
 * registration for USB events; no receiver of its own.
 *
 * NukeTriggerMonitor runs in every app process, so the same plug-in can arrive here twice
 * (UI process and `:scanning`). [IntegritySettingsRepository.recordEvent] dedupes across
 * processes, and a notification is only posted by the process whose write won.
 */
object UsbIntegrityWatcher {
    private const val TAG = "UsbIntegrityWatcher"

    /** USB_STATE fires several times while a link comes up; evaluate once it has settled. */
    private const val SETTLE_DELAY_MS = 1_500L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun onUsbEvent(context: Context) {
        val app = context.applicationContext
        scope.launch {
            try {
                val repository = IntegritySettingsRepository(app)
                val settings = repository.current()
                if (!settings.usbAlertsEnabled) return@launch
                delay(SETTLE_DELAY_MS)

                val findings = UsbThreatClassifier.alertWorthy(UsbThreatClassifier.classify(UsbThreatInspector.snapshot(app)))
                    .filter { it.id !in settings.dismissedFindingIds }
                // All of them go in the log; only the most severe new one is notified
                var notified = false
                for (finding in findings.sortedBySeverity()) {
                    val event = IntegrityEvent(
                        timestampMs = System.currentTimeMillis(),
                        kind = IntegrityEventKind.USB,
                        severity = finding.severity,
                        title = finding.title,
                        detail = finding.advice,
                        dedupeKey = finding.id
                    )
                    val recorded = repository.recordEvent(event)
                    if (recorded && !notified && settings.notificationsEnabled &&
                        finding.severity.severity >= ThreatLevel.MEDIUM.severity
                    ) {
                        IntegrityNotifier.notify(app, event)
                        notified = true
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "USB integrity check failed: ${e.message}")
            }
        }
    }
}
