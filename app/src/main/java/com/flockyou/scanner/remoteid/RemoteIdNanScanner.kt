package com.flockyou.scanner.remoteid

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.aware.AttachCallback
import android.net.wifi.aware.DiscoverySessionCallback
import android.net.wifi.aware.PeerHandle
import android.net.wifi.aware.SubscribeConfig
import android.net.wifi.aware.SubscribeDiscoverySession
import android.net.wifi.aware.WifiAwareManager
import android.net.wifi.aware.WifiAwareSession
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.flockyou.detection.remoteid.RemoteIdFrame
import com.flockyou.detection.remoteid.RemoteIdParser

/**
 * Receives drone Remote ID over WiFi Neighbour Awareness Networking (WiFi Aware).
 *
 * A passive subscription to the service "org.opendroneid.remoteid" delivers each publish
 * frame's service info (message counter + message pack). This needs only what a normal app
 * can hold: the `android.hardware.wifi.aware` feature, ACCESS/CHANGE_WIFI_STATE,
 * ACCESS_FINE_LOCATION and (Android 13+) NEARBY_WIFI_DEVICES. No privileged permission.
 *
 * Limits, all platform side:
 *  - The phone has to attach to (or start) the local NAN cluster, so unlike the Bluetooth
 *    and beacon receivers this one makes the phone transmit NAN discovery/sync beacons.
 *    The user setting for it is therefore off by default.
 *  - Many phones have no WiFi Aware hardware; it is unavailable while WiFi is off and on
 *    some devices while a hotspot or WiFi Direct is active.
 *  - The API exposes neither the publisher's MAC address nor an RSSI: the peer is known
 *    only by an opaque per-session [PeerHandle].
 *
 * Nothing is published and no data path is opened: the phone sends none of its own data.
 */
class RemoteIdNanScanner(
    private val context: Context,
    /** Called on the main thread with a per-session peer token and the decoded frame. */
    private val onFrame: (peerToken: String, frame: RemoteIdFrame) -> Unit
) {
    companion object {
        private const val TAG = "RemoteIdNanScanner"

        fun isSupported(context: Context): Boolean =
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE)

        fun hasPermissions(context: Context): Boolean {
            val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
            val nearby = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.NEARBY_WIFI_DEVICES) ==
                PackageManager.PERMISSION_GRANTED
            return fine && nearby
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var awareSession: WifiAwareSession? = null
    private var discoverySession: SubscribeDiscoverySession? = null

    @Volatile
    private var attaching = false

    /** True while attached (or attaching) to WiFi Aware. */
    val isRunning: Boolean get() = attaching || awareSession != null

    /**
     * Attach and subscribe. Safe to call repeatedly: it does nothing while running, so the
     * caller can use it to recover after WiFi Aware became unavailable.
     * @return false when WiFi Aware cannot be used right now
     */
    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (isRunning) return true
        if (!isSupported(context) || !hasPermissions(context)) return false
        val manager = context.getSystemService(Context.WIFI_AWARE_SERVICE) as? WifiAwareManager ?: return false
        return try {
            if (!manager.isAvailable) return false
            attaching = true
            manager.attach(attachCallback, handler)
            true
        } catch (e: Exception) {
            // SecurityException (permission revoked) or a vendor stack failure
            Log.w(TAG, "WiFi Aware attach failed: ${e.message}")
            attaching = false
            false
        }
    }

    fun stop() {
        attaching = false
        try {
            discoverySession?.close()
            awareSession?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error closing WiFi Aware session: ${e.message}")
        }
        discoverySession = null
        awareSession = null
    }

    private val attachCallback = object : AttachCallback() {
        @SuppressLint("MissingPermission")
        override fun onAttached(session: WifiAwareSession) {
            if (!attaching) {
                // stop() was called while attaching
                session.close()
                return
            }
            attaching = false
            awareSession = session
            try {
                val config = SubscribeConfig.Builder()
                    .setServiceName(RemoteIdParser.NAN_SERVICE_NAME)
                    .setSubscribeType(SubscribeConfig.SUBSCRIBE_TYPE_PASSIVE)
                    .build()
                session.subscribe(config, discoveryCallback, handler)
            } catch (e: Exception) {
                Log.w(TAG, "WiFi Aware subscribe failed: ${e.message}")
                stop()
            }
        }

        override fun onAttachFailed() {
            Log.w(TAG, "WiFi Aware attach failed")
            attaching = false
        }
    }

    private val discoveryCallback = object : DiscoverySessionCallback() {
        override fun onSubscribeStarted(session: SubscribeDiscoverySession) {
            discoverySession = session
            Log.d(TAG, "Subscribed to ${RemoteIdParser.NAN_SERVICE_NAME}")
        }

        override fun onServiceDiscovered(
            peerHandle: PeerHandle,
            serviceSpecificInfo: ByteArray?,
            matchFilter: MutableList<ByteArray>?
        ) {
            val frame = RemoteIdParser.parseNanServiceInfo(serviceSpecificInfo) ?: return
            onFrame("NAN:%08X".format(peerHandle.hashCode()), frame)
        }

        override fun onSessionConfigFailed() {
            Log.w(TAG, "WiFi Aware subscribe configuration failed")
            stop()
        }

        override fun onSessionTerminated() {
            // WiFi Aware went away (WiFi off, resource conflict): start() recovers later
            Log.d(TAG, "WiFi Aware session terminated")
            stop()
        }
    }
}
