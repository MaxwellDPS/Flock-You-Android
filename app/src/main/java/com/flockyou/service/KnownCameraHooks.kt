package com.flockyou.service

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.location.Location
import android.util.Log
import androidx.core.app.NotificationCompat
import com.flockyou.MainActivity
import com.flockyou.R
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.DeviceAlertMode
import com.flockyou.data.VibratePattern
import com.flockyou.data.cameras.KnownCamera
import com.flockyou.data.cameras.KnownCameraRepository
import com.flockyou.data.cameras.KnownCameraSettings
import com.flockyou.data.cameras.KnownCameraSettingsRepository
import com.flockyou.data.model.Detection
import com.flockyou.data.repository.UpsertResult
import com.flockyou.detection.cameras.KnownCameraAdvisory
import com.flockyou.detection.cameras.KnownCameraCorroboration
import com.flockyou.detection.cameras.KnownCameraProximityEngine
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Known-camera dataset in the scanning service: proximity alerts ("known ALPR ahead") from
 * location fixes, and corroboration of live Flock / ALPR detections.
 *
 * Kept out of ScanningService.kt (file size): the service reaches [KnownCameraMonitor]
 * through a Hilt entry point instead of an injected field.
 */

private const val TAG = "KnownCameraHooks"

/** One notification that is replaced by the next advisory, so they never pile up. */
private const val KNOWN_CAMERA_NOTIFICATION_ID = 0x4B43414D // "KCAM"

/** Fixes older or coarser than this say too little about where the user is now. */
private const val MAX_FIX_AGE_MS = 2 * 60 * 1000L
private const val MAX_FIX_ACCURACY_M = 250f

@EntryPoint
@InstallIn(SingletonComponent::class)
interface KnownCameraEntryPoint {
    fun knownCameraMonitor(): KnownCameraMonitor
}

/** Process-wide state of the known-camera feature in the scanning process. */
@Singleton
class KnownCameraMonitor @Inject constructor(
    private val repository: KnownCameraRepository,
    private val settingsRepository: KnownCameraSettingsRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val started = AtomicBoolean(false)
    private val engine = KnownCameraProximityEngine()

    // Per-process salt for the opaque camera reference used when location storage is off
    private val salt = SecureRandom().nextLong()

    /** Latest settings; the defaults (alerts off) apply until the store has been read. */
    @Volatile
    var settings = KnownCameraSettings()
        private set

    fun ensureStarted() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            try {
                settingsRepository.settings.collect { settings = it }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Known camera settings unavailable: ${e.message}")
                started.set(false)
            }
        }
    }

    /** Blocking file I/O. The alert for this fix, or null. */
    fun checkProximity(fix: KnownCameraProximityEngine.Fix): KnownCameraProximityEngine.Alert? {
        val current = settings
        if (!current.proximityAlertsEnabled) return null
        return engine.onFix(
            fix = fix,
            radiusMeters = current.alertRadiusMeters.toDouble(),
            includeGeneric = current.alertForGenericCameras,
            query = repository::queryRadius
        )
    }

    /** Blocking file I/O. [detection] annotated when it is at a mapped ALPR, else unchanged. */
    fun corroborate(detection: Detection, storeLocation: Boolean): Detection {
        if (!settings.corroborationEnabled || !KnownCameraCorroboration.isCandidate(detection)) return detection
        val lat = detection.latitude ?: return detection
        val lon = detection.longitude ?: return detection
        val hit = repository.queryRadius(lat, lon, KnownCameraCorroboration.MATCH_RADIUS_M)
            .firstOrNull { it.camera.type == com.flockyou.data.cameras.KnownCameraType.ALPR }
            ?: return detection
        return KnownCameraCorroboration.apply(detection, hit, includeIdentity = storeLocation)
    }

    /** Distinguishes cameras without saying where they are. */
    fun opaqueReference(camera: KnownCamera): String =
        java.lang.Long.toHexString((camera.key.hashCode().toLong() * 31 + salt) and 0xFFFFFFFFL)
}

private fun ScanningService.knownCameraMonitor(): KnownCameraMonitor =
    EntryPointAccessors.fromApplication(applicationContext, KnownCameraEntryPoint::class.java)
        .knownCameraMonitor()

/**
 * Called for every location fix (main thread). Checks the fix against the imported dataset
 * off the main thread and raises at most one advisory.
 */
internal fun ScanningService.checkKnownCameraProximity(location: Location) {
    // The dataset is a map feature: builds without the map have no way to import one
    if (!OemFeatureFlags.MAP_ENABLED) return
    val monitor = knownCameraMonitor()
    monitor.ensureStarted()
    if (!monitor.settings.proximityAlertsEnabled) return

    val now = System.currentTimeMillis()
    if (now - location.time > MAX_FIX_AGE_MS) return
    if (location.hasAccuracy() && location.accuracy > MAX_FIX_ACCURACY_M) return

    val fix = KnownCameraProximityEngine.Fix(
        latitude = location.latitude,
        longitude = location.longitude,
        speedMps = if (location.hasSpeed()) location.speed else null,
        bearingDeg = if (location.hasBearing()) location.bearing else null,
        timeMs = now
    )
    serviceScope.launch(Dispatchers.IO) {
        try {
            val alert = monitor.checkProximity(fix) ?: return@launch
            val radius = monitor.settings.alertRadiusMeters.toDouble()
            val storeLocation = currentPrivacySettings.storeLocationWithDetections
            val camera = alert.nearest.camera
            val detection = KnownCameraAdvisory.toDetection(
                alert = alert,
                radiusMeters = radius,
                fromLatitude = fix.latitude,
                fromLongitude = fix.longitude,
                now = now,
                reference = if (storeLocation) camera.key else monitor.opaqueReference(camera),
                storeLocation = storeLocation
            )
            handleKnownCameraAdvisory(
                detection = detection,
                title = KnownCameraAdvisory.title(alert, radius),
                text = KnownCameraAdvisory.summary(alert, fix.latitude, fix.longitude)
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Known camera proximity check failed", e)
        }
    }
}

/**
 * Stores an advisory like any detection (history, map, automation broadcast) and posts the
 * low-noise notification. Deliberately not [handleDetection]: an advisory is not something
 * the phone sensed, so it skips false-positive analysis, the LLM queue and the cross-domain
 * correlation register, and it has its own wording instead of "Surveillance Device Detected".
 */
private suspend fun ScanningService.handleKnownCameraAdvisory(detection: Detection, title: String, text: String) {
    val upsert = if (useEphemeralStorage) {
        ephemeralRepository.upsertDetectionWithResult(detection).also { broadcastEphemeralDetections() }
    } else {
        repository.upsertDetectionWithResult(detection)
    }
    if (upsert.outcome == UpsertResult.Outcome.THROTTLED) return

    val stored = upsert.detection
    if (upsert.isNew) {
        ScanningServiceState.detectionCount.update { it + 1 }
        ScanningServiceState.scanStats.update { it.copy(detectionsCreated = it.detectionsCreated + 1) }
    }
    ScanningServiceState.lastDetection.value = stored
    broadcastLastDetection()
    broadcastStateToClients()
    broadcastDetectionRefresh()

    if (upsert.shouldAlert) sendDetectionBroadcast(stored)
    // The proximity engine already decided this is worth telling the user (cooldowns,
    // aggregation). A row merged into an earlier advisory of the same camera still notifies.
    sendKnownCameraNotification(stored, title, text)
}

/**
 * The user switched proximity alerts on explicitly, so this does not depend on the INFO
 * level toggle. It does honour the notification master switch, a per-device-type mute, Do
 * Not Disturb and quiet hours (silent then), and it never uses the alarm category or the
 * full-screen popup.
 */
private fun ScanningService.sendKnownCameraNotification(detection: Detection, title: String, text: String) {
    val settings = currentNotificationSettings
    if (!settings.enabled) return
    val mode = settings.deviceTypeAlertModes[detection.deviceType.name] ?: DeviceAlertMode.DEFAULT
    if (mode == DeviceAlertMode.MUTE) return
    val silent = mode == DeviceAlertMode.SILENT || isDoNotDisturbActive() || isInQuietHours(settings)

    val pendingIntent = PendingIntent.getActivity(
        this,
        detection.id.hashCode(),
        Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(com.flockyou.scanner.flipper.FlipperAlertManager.EXTRA_DETECTION_ID, detection.id)
        },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
    val channelId = if (silent) ScanningService.CHANNEL_ID
    else com.flockyou.util.NotificationChannelIds.DETECTION_ALERTS

    val notification = NotificationCompat.Builder(this, channelId)
        .setContentTitle(title)
        .setContentText(text)
        .setSmallIcon(R.drawable.ic_warning)
        .setContentIntent(pendingIntent)
        .setPriority(if (silent) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_DEFAULT)
        .setCategory(NotificationCompat.CATEGORY_STATUS)
        .setVisibility(
            if (settings.showOnLockScreen) NotificationCompat.VISIBILITY_PUBLIC
            else NotificationCompat.VISIBILITY_SECRET
        )
        .setSilent(silent || !settings.sound)
        .setAutoCancel(true)
        // Stale once the camera is behind the user
        .setTimeoutAfter(10 * 60 * 1000L)
        .build()

    getSystemService(NotificationManager::class.java).notify(KNOWN_CAMERA_NOTIFICATION_ID, notification)
    if (!silent && settings.vibrate) vibrateForAlert(VibratePattern.GENTLE.pattern)
}

/**
 * Annotates a live Flock / ALPR detection that is within
 * [KnownCameraCorroboration.MATCH_RADIUS_M] of a mapped ALPR. Returns [detection] unchanged
 * in every other case (no dataset, no match, feature off, any error).
 */
internal suspend fun ScanningService.corroborateWithKnownCameras(detection: Detection): Detection {
    if (!OemFeatureFlags.MAP_ENABLED || !KnownCameraCorroboration.isCandidate(detection)) return detection
    return try {
        val monitor = knownCameraMonitor()
        monitor.ensureStarted()
        withContext(Dispatchers.IO) {
            monitor.corroborate(detection, currentPrivacySettings.storeLocationWithDetections)
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Known camera corroboration failed: ${e.message}")
        detection
    }
}
