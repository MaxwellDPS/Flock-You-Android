package com.flockyou.service

import android.app.*
import android.app.Service.STOP_FOREGROUND_REMOVE
import android.bluetooth.*
import android.content.*
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.*
import android.util.Log
import androidx.core.app.NotificationCompat
import com.flockyou.MainActivity
import com.flockyou.R
import com.flockyou.data.model.*
import com.flockyou.service.ScanningService.Companion.CHANNEL_ID
import com.flockyou.service.ScanningService.Companion.NOTIFICATION_ID
import com.flockyou.service.ScanningService.Companion.bleStatus
import com.flockyou.service.ScanningService.Companion.currentBatteryLevel
import com.flockyou.service.ScanningService.Companion.currentBatteryMode
import com.flockyou.service.ScanningService.Companion.detectionCount
import com.flockyou.service.ScanningService.Companion.isBatteryCharging
import com.flockyou.service.ScanningService.Companion.isDatabaseAvailable
import com.flockyou.service.ScanningService.Companion.locationStatus
import com.flockyou.service.ScanningService.Companion.wifiStatus
import com.google.android.gms.location.*
import java.util.*
import kotlinx.coroutines.*

/**
 * Platform plumbing of [ScanningService], extracted for file-size management: wake lock,
 * foreground notification and service type, wipe / database shutdown handling, battery state
 * and the location-fix entry point.
 *
 * The functions that create the broadcast receivers stay in the class.
 */

private const val TAG = "ScanningService"

/**
 * Acquire a partial wake lock to keep CPU running during scans.
 * Uses a 10-minute timeout which is re-acquired in the scan loop.
 */
internal fun ScanningService.acquireWakeLock() {
    if (wakeLock == null) {
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            WAKE_LOCK_TAG
        ).apply {
            setReferenceCounted(false)
        }
    }

    // Always (re)acquire: the lock is not reference counted, so acquiring while held simply
    // restarts the 10-minute timeout. Skipping this when isHeld was true meant the lock
    // silently expired 10 minutes after service start and was only re-taken afterwards.
    try {
        wakeLock?.acquire(10 * 60 * 1000L)
    } catch (e: Exception) {
        Log.e(TAG, "Failed to acquire wake lock", e)
    }
}

/**
 * Release the wake lock
 */
internal fun ScanningService.releaseWakeLock() {
    try {
        if (wakeLock?.isHeld == true) {
            wakeLock?.release()
            Log.d(TAG, "Wake lock released")
        }
    } catch (e: Exception) {
        Log.e(TAG, "Error releasing wake lock", e)
    }
}

internal fun ScanningService.createNotificationChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Surveillance device detection service"
            setShowBadge(false)
        }

        val notificationManager = getSystemService(NotificationManager::class.java)
        notificationManager.createNotificationChannel(channel)
    }
}

internal fun ScanningService.createNotification(contentText: String): Notification {
    val pendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE
    )

    return NotificationCompat.Builder(this, CHANNEL_ID)
        .setContentTitle(getString(R.string.notification_scanning_title))
        .setContentText(contentText)
        .setSmallIcon(R.drawable.ic_radar)
        .setContentIntent(pendingIntent)
        .setOngoing(true)
        .setSilent(true)
        .build()
}

internal fun ScanningService.updateNotification(contentText: String) {
    val notification = createNotification(contentText)
    val notificationManager = getSystemService(NotificationManager::class.java)
    notificationManager.notify(NOTIFICATION_ID, notification)
}

internal fun ScanningService.buildStatusText(): String {
    val parts = mutableListOf<String>()
    parts.add("Detections: ${detectionCount.value}")

    when (val ble = bleStatus.value) {
        is SubsystemStatus.Error -> parts.add("BLE: Error ${ble.code}")
        is SubsystemStatus.PermissionDenied -> parts.add("BLE: No permission")
        is SubsystemStatus.Disabled -> parts.add("BLE: Disabled")
        else -> {}
    }

    when (wifiStatus.value) {
        is SubsystemStatus.Error -> parts.add("WiFi: Error")
        is SubsystemStatus.PermissionDenied -> parts.add("WiFi: No permission")
        is SubsystemStatus.Disabled -> parts.add("WiFi: Disabled")
        else -> {}
    }

    return parts.joinToString(" | ")
}

internal fun ScanningService.unregisterNukeReceiver() {
    nukeReceiver?.let {
        try {
            unregisterReceiver(it)
            Log.d(TAG, "Nuke receiver unregistered")
        } catch (e: Exception) {
            Log.e(TAG, "Error unregistering shutdown receiver", e)
        }
    }
    nukeReceiver = null
}

/**
 * Handle nuke initiated broadcast - stop all scanning and close database.
 */
internal fun ScanningService.handleNukeInitiated() {
    isDatabaseAvailable.value = false
    // In-memory WiFi/RF anomaly lists are not in the database (ServiceDataPurge.kt)
    try { clearWifiRfAnomalies() } catch (e: Exception) { Log.e(TAG, "Failed to clear anomaly lists", e) }
    // Widget / tiles: forget the recent detections and blank the widget
    try { com.flockyou.surface.SurfaceUpdater.wipe(applicationContext) } catch (e: Exception) { Log.e(TAG, "Failed to clear surfaces", e) }

    serviceScope.launch {
        try {
            Log.d(TAG, "Stopping scanning for wipe")
            stopScanning()
            closeDatabaseConnection()
            BootReceiver.setServiceEnabled(this@handleNukeInitiated, false)
            ServiceRestartReceiver.cancelWatchdog(this@handleNukeInitiated)
            Log.d(TAG, "Graceful shutdown complete - stopping service")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        } catch (e: Exception) {
            Log.e(TAG, "Error during shutdown", e)
        }
    }
}

internal fun ScanningService.handleDatabaseShutdown() {
    isDatabaseAvailable.value = false
    closeDatabaseConnection()
}

internal fun ScanningService.closeDatabaseConnection() {
    try {
        com.flockyou.data.repository.FlockYouDatabase.getDatabase(applicationContext).close()
        Log.d(TAG, "Database connection closed")
    } catch (e: Exception) {
        Log.e(TAG, "Error closing database connection", e)
    }
}

internal fun ScanningService.unregisterBatteryReceiver() {
    batteryReceiver?.let {
        try {
            unregisterReceiver(it)
            Log.d(TAG, "Battery receiver unregistered")
        } catch (e: Exception) {
            Log.e(TAG, "Error unregistering battery receiver", e)
        }
    }
    batteryReceiver = null
}

internal fun ScanningService.updateBatteryState(intent: Intent) {
    val level = intent.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
    val scale = intent.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1)
    val status = intent.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1)

    if (level >= 0 && scale > 0) {
        currentBatteryPercent = (level * 100) / scale
        currentBatteryLevel.value = currentBatteryPercent
    }

    isCharging = status == android.os.BatteryManager.BATTERY_STATUS_CHARGING ||
                 status == android.os.BatteryManager.BATTERY_STATUS_FULL
    isBatteryCharging.value = isCharging

    updateEffectiveBatteryMode()
}

internal fun ScanningService.updateEffectiveBatteryMode() {
    val effectiveMode = if (isCharging) {
        com.flockyou.data.BatteryAdaptiveMode.PERFORMANCE
    } else {
        currentScanSettings.getEffectiveMode(currentBatteryPercent)
    }

    if (currentBatteryMode.value != effectiveMode) {
        Log.d(TAG, "Battery mode changed: ${currentBatteryMode.value} -> $effectiveMode " +
                "(battery: $currentBatteryPercent%, charging: $isCharging)")
        currentBatteryMode.value = effectiveMode
        broadcastBatteryState()
    }
}

internal fun ScanningService.getBatteryMultipliers(): Pair<Float, Float> {
    val mode = currentBatteryMode.value
    return Pair(mode.intervalMultiplier, mode.durationMultiplier)
}

/**
 * Enter the foreground state. Prefers the location FGS type; if that is refused (location
 * permission revoked by the user -> SecurityException on Android 14+), falls back to the
 * specialUse type declared in the manifest so BLE/WiFi/cellular scanning continues.
 * Returns false if the service could not be made foreground at all.
 */
internal fun ScanningService.startForegroundSafely(notification: Notification): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        startForeground(NOTIFICATION_ID, notification)
        return true
    }
    return try {
        startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        true
    } catch (e: Exception) {
        Log.w(TAG, "Location FGS type refused: ${e.message}")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
        try {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            true
        } catch (e2: Exception) {
            Log.e(TAG, "specialUse FGS type refused: ${e2.message}")
            false
        }
    }
}

/**
 * Add (or drop) the microphone foreground-service type while ultrasonic detection is running.
 * Android 14+ silences AudioRecord in a foreground service that did not declare the
 * microphone type. Falls back to the plain location/specialUse type if the system refuses
 * (e.g. started from the background, RECORD_AUDIO revoked, type missing from the manifest).
 */
internal fun ScanningService.updateForegroundServiceType(includeMicrophone: Boolean) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
    val notification = createNotification(buildStatusText())
    if (includeMicrophone && hasAudioPermissions()) {
        try {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
            Log.d(TAG, "Foreground service type now includes microphone")
            return
        } catch (e: Exception) {
            Log.w(TAG, "Microphone FGS type refused (ultrasonic capture may be silenced): ${e.message}")
        }
    }
    startForegroundSafely(notification)
}

/** Single entry point for every location fix the service receives. */
internal fun ScanningService.onLocationUpdated(location: Location) {
    currentLocation = location
    // Scan capture tap (dropped or coarsened by the recorder according to the capture options)
    com.flockyou.capture.CaptureTaps.recorder?.let { recorder -> captureLocation(recorder, location) }
    // Learned-signature detections carry the location like every other detection
    learnedSignatureHandler.updateLocation(location.latitude, location.longitude)
    locationStatus.value = SubsystemStatus.Active
    // Place profiles: presence at a saved place (PlaceBaselineHooks.kt)
    notifyPlaceBaselineLocation(location)
    try {
        // Geofence nuke trigger: this is the only place the app receives location updates
        geofenceWatcher.checkLocation(location)
    } catch (e: Exception) {
        Log.e(TAG, "Geofence check failed", e)
    }
    // "Known ALPR ahead" from the imported camera dataset (KnownCameraHooks.kt)
    checkKnownCameraProximity(location)
}
