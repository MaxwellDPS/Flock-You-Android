package com.flockyou.service

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.flockyou.R
import com.flockyou.scanner.monitor.WifiMonitorAutoPolicy
import com.flockyou.service.ScanningService.Companion.CHANNEL_ID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Automatic WiFi monitor mode: with "Raw frame capture" switched on, capture takes the chip
 * only while WiFi is not connected, keeps it until the user switches WiFi on, and says so in
 * an ongoing notification. The rules are in [WifiMonitorAutoPolicy]; this file is the Android
 * half: who is connected, the WiFi switch, the notification and the way out.
 *
 * The app never toggles WiFi. Leaving sends `STOP wifi=on` and the daemon brings WiFi back
 * (`docs/WIFI_MONITOR_DAEMON.md`).
 */

private const val AUTO_TAG = "WifiMonitorAuto"

/** Sent by the notification's "Use WiFi" button to the scanning service. */
internal const val ACTION_MONITOR_USE_WIFI = "com.flockyou.action.MONITOR_USE_WIFI"

private const val MONITOR_NOTIFICATION_ID = 0x4D4F4E01 // "MON" 1

internal const val MONITOR_NOTIFICATION_TITLE = "WiFi monitor mode on"
internal const val MONITOR_NOTIFICATION_TEXT =
    "WiFi connectivity is paused while Flock You listens to raw frames. Turn WiFi on to leave."
internal const val MONITOR_NOTIFICATION_ACTION = "Use WiFi"

/**
 * Reports whether any WiFi network is connected and when the WiFi switch changes.
 * [onConnected] and [onSwitch] run on system callback threads.
 */
internal class WifiLinkWatcher(
    private val context: Context,
    private val onConnected: (Boolean) -> Unit,
    private val onSwitch: (Boolean) -> Unit
) {
    private val networks = HashSet<Network>()
    private var registered = false

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            synchronized(networks) { networks.add(network) }
            onConnected(true)
        }

        override fun onLost(network: Network) {
            val any = synchronized(networks) {
                networks.remove(network)
                networks.isNotEmpty()
            }
            onConnected(any)
        }
    }

    private val switchReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(WifiManager.EXTRA_WIFI_STATE, WifiManager.WIFI_STATE_UNKNOWN)) {
                WifiManager.WIFI_STATE_ENABLING, WifiManager.WIFI_STATE_ENABLED -> onSwitch(true)
                WifiManager.WIFI_STATE_DISABLING, WifiManager.WIFI_STATE_DISABLED -> onSwitch(false)
            }
        }
    }

    /** @return false when the system refused; the caller then has no connectivity picture */
    @Synchronized
    fun start(): Boolean {
        if (registered) return true
        return try {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            // Every WiFi network counts, with or without internet access
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(request, networkCallback)
            ContextCompat.registerReceiver(
                context, switchReceiver, IntentFilter(WifiManager.WIFI_STATE_CHANGED_ACTION),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            registered = true
            true
        } catch (e: Exception) {
            Log.w(AUTO_TAG, "Could not watch WiFi connectivity: ${e.message}")
            stopQuietly()
            false
        }
    }

    @Synchronized
    fun stop() {
        if (!registered) return
        registered = false
        stopQuietly()
    }

    private fun stopQuietly() {
        try {
            context.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback)
        } catch (_: Exception) {}
        try { context.unregisterReceiver(switchReceiver) } catch (_: Exception) {}
        synchronized(networks) { networks.clear() }
    }
}

/** One scanning service per process, so the auto-mode state lives here, not in the class. */
internal object WifiMonitorAuto {
    @Volatile var policy: WifiMonitorAutoPolicy = WifiMonitorAutoPolicy()
        private set
    private var watcher: WifiLinkWatcher? = null

    /**
     * Starts watching WiFi (idempotent). @return false when watching is not possible; capture
     * must then stay off, because nothing would tell the app that WiFi is in use.
     */
    @Synchronized
    fun ensureWatching(service: ScanningService, nowMs: Long): Boolean {
        if (watcher != null) return true
        val fresh = WifiMonitorAutoPolicy().apply { reset(nowMs) }
        val w = WifiLinkWatcher(
            service.applicationContext,
            onConnected = { fresh.onWifiConnected(it, System.currentTimeMillis()) },
            onSwitch = { on ->
                if (fresh.onWifiSwitch(on, System.currentTimeMillis())) {
                    Log.i(AUTO_TAG, "WiFi switched on by the user: leaving monitor mode")
                    service.leaveWifiMonitorForWifi()
                }
            }
        )
        policy = fresh
        if (!w.start()) return false
        watcher = w
        return true
    }

    @Synchronized
    fun stopWatching() {
        watcher?.stop()
        watcher = null
    }
}

/**
 * The user wants WiFi back (switched it on, or pressed the notification button after the
 * policy agreed). Sends `STOP wifi=on` and ends capture. Off the calling thread: the caller
 * is a broadcast receiver or `onStartCommand`, and this writes to a socket.
 */
internal fun ScanningService.leaveWifiMonitorForWifi() {
    // Capture is no longer wanted from here on, so the scan loop may stop it before the
    // coroutine below runs: that stop must carry the user's wish too
    WifiMonitorGate.leavingForWifi = true
    serviceScope.launch(Dispatchers.IO) {
        try {
            synchronized(WifiMonitorGate) {
                stopWifiMonitorCapture()
            }
        } catch (e: Exception) {
            Log.e(AUTO_TAG, "Could not leave monitor mode", e)
        }
    }
}

/** The notification button. A press with nothing to leave (stale notification) only clears it. */
internal fun ScanningService.onMonitorUseWifiPressed() {
    if (WifiMonitorAuto.policy.onUserAskedForWifi(System.currentTimeMillis())) {
        Log.i(AUTO_TAG, "\"Use WiFi\" pressed: leaving monitor mode")
        leaveWifiMonitorForWifi()
    } else {
        cancelWifiMonitorNotification()
    }
}

/** Ongoing and silent, on the scanning channel; shown exactly while the chip is in monitor mode. */
internal fun ScanningService.showWifiMonitorNotification() {
    try {
        val useWifi = PendingIntent.getService(
            this, 0,
            Intent(this, ScanningService::class.java).setAction(ACTION_MONITOR_USE_WIFI),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(MONITOR_NOTIFICATION_TITLE)
            .setContentText(MONITOR_NOTIFICATION_TEXT)
            .setStyle(NotificationCompat.BigTextStyle().bigText(MONITOR_NOTIFICATION_TEXT))
            .setSmallIcon(R.drawable.ic_radar)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .addAction(0, MONITOR_NOTIFICATION_ACTION, useWifi)
            .build()
        getSystemService(NotificationManager::class.java).notify(MONITOR_NOTIFICATION_ID, notification)
    } catch (e: Exception) {
        Log.w(AUTO_TAG, "Could not post the monitor-mode notification: ${e.message}")
    }
}

internal fun ScanningService.cancelWifiMonitorNotification() {
    try {
        getSystemService(NotificationManager::class.java).cancel(MONITOR_NOTIFICATION_ID)
    } catch (e: Exception) {
        Log.w(AUTO_TAG, "Could not remove the monitor-mode notification: ${e.message}")
    }
}
