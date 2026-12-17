package com.flockyou.adsb.source

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.sync.Mutex

/**
 * USB side of the aircraft receiver, in the scanning service: finds an RTL-SDR stick among
 * the attached devices ([RtlSdrDeviceFilter] only, never anything else), asks for the USB
 * permission with Android's own dialog when the user taps "Allow USB access", and reports
 * plug, unplug and permission answers ([changes]).
 *
 * Nothing here is registered in the manifest: plugging a stick in neither starts the app nor
 * opens a dialog by itself (see docs/ADSB_RECEIVER.md).
 */
class RtlSdrUsbAccess(
    context: Context,
    private val filter: RtlSdrDeviceFilter = RtlSdrDeviceFilter.load(context),
) {
    /** A matching stick and whether the app may open it. */
    data class Stick(val device: UsbDevice, val permitted: Boolean) {
        /** Changes on every plug-in, so a stick that failed is tried again once replugged. */
        val attachId: Int get() = device.deviceId
    }

    companion object {
        private const val TAG = "RtlSdrUsbAccess"
        private const val ACTION_USB_PERMISSION = "com.flockyou.ADSB_USB_PERMISSION"

        /**
         * One owner of the stick at a time in this process: held from open to close, so a
         * receiver restarted while the previous one is still closing waits for it.
         */
        val owner = Mutex()
    }

    private val appContext = context.applicationContext
    private val usbManager = appContext.getSystemService(Context.USB_SERVICE) as? UsbManager

    /** The first matching stick (by device path, so the choice is stable), or null. */
    fun find(): Stick? {
        val manager = usbManager ?: return null
        val device = try {
            manager.deviceList.orEmpty().values
                .filter { filter.matches(it.vendorId, it.productId) }
                .minByOrNull { it.deviceName }
        } catch (e: Exception) {
            Log.w(TAG, "Could not list USB devices: ${e.message}")
            null
        } ?: return null
        val permitted = try { manager.hasPermission(device) } catch (e: Exception) { false }
        return Stick(device, permitted)
    }

    /**
     * Shows Android's USB permission dialog for the attached stick. Only on the user's request
     * ("Allow USB access"); returns false when there is no stick or it is already allowed.
     */
    fun requestPermission(): Boolean {
        val manager = usbManager ?: return false
        val stick = find() ?: return false
        if (stick.permitted) return false
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(appContext.packageName)
        // Mutable: the system adds the device and the user's answer to the intent
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        return try {
            manager.requestPermission(stick.device, PendingIntent.getBroadcast(appContext, 0, intent, flags))
            true
        } catch (e: Exception) {
            Log.w(TAG, "USB permission request failed: ${e.message}")
            false
        }
    }

    /** Opens [device] for the driver; null when it is not a stick of the filter or not permitted. */
    fun openConnection(device: UsbDevice): UsbDeviceConnection? {
        val manager = usbManager ?: return null
        if (!filter.matches(device.vendorId, device.productId)) return null
        return try {
            if (!manager.hasPermission(device)) null else manager.openDevice(device)
        } catch (e: Exception) {
            Log.w(TAG, "Could not open the stick: ${e.message}")
            null
        }
    }

    /**
     * Emits when a USB device is plugged in or out or a permission answer arrives. Only a hint
     * to look again with [find]: the receiver also looks every few seconds.
     */
    fun changes(): Flow<Unit> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                trySend(Unit)
            }
        }
        val intentFilter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(ACTION_USB_PERMISSION)
        }
        // Attach and detach are system broadcasts; the permission answer comes through this
        // app's own PendingIntent. Neither needs an exported receiver.
        ContextCompat.registerReceiver(appContext, receiver, intentFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
        awaitClose {
            try { appContext.unregisterReceiver(receiver) } catch (_: Exception) {}
        }
    }
}
