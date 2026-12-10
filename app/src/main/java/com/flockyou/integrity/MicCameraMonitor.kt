package com.flockyou.integrity

import android.app.AppOpsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.flockyou.data.model.ThreatLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Reports when another app starts using the microphone or camera.
 *
 * Runs in the `:scanning` process for as long as the scanning service is alive (started and
 * stopped from ScanningService), so it works with the app's UI closed, and so it shares a
 * process with the ultrasonic detector whose own recording it must ignore
 * ([OwnAudioSessions]). It records no audio and opens no camera: it only listens to the
 * system's "in use" callbacks.
 *
 * Sources:
 *  - sideload: `AudioManager.registerAudioRecordingCallback` (active recordings, without the
 *    recording app's identity) and `CameraManager.registerAvailabilityCallback` (a camera
 *    became unavailable, i.e. some app opened it). No attribution is possible.
 *  - system / OEM with WATCH_APPOPS (Android 11+): `AppOpsManager.startWatchingActive` for
 *    the record-audio and camera ops, which names the package. When this is active it is the
 *    only source, so each use is reported once.
 *
 * Events go to the multi-process integrity store (the screen reads them from there) and,
 * for MEDIUM and above, to a notification. They are not stored as detections: every
 * detection protocol is a radio/sensor of the surroundings and has no fit for "an app on
 * this phone used the camera".
 */
object MicCameraMonitor {
    private const val TAG = "MicCameraMonitor"
    private const val WATCH_APPOPS = "android.permission.WATCH_APPOPS"

    private val lock = Any()
    private var scope: CoroutineScope? = null
    private var registration: Registration? = null

    /** Start following the settings toggle; registers the callbacks while it is on. */
    fun start(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            if (scope != null) return
            val newScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            scope = newScope
            val repository = IntegritySettingsRepository(app)
            newScope.launch {
                try {
                    repository.settings.map { it.micCameraMonitorEnabled }.distinctUntilChanged().collect { enabled ->
                        synchronized(lock) {
                            // stop() may have run while this update was in flight
                            if (scope !== newScope) return@synchronized
                            if (enabled && registration == null) {
                                registration = Registration(app, repository, newScope).also { it.register() }
                            } else if (!enabled) {
                                registration?.unregister()
                                registration = null
                            }
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Settings collection failed: ${e.message}")
                }
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            registration?.unregister()
            registration = null
            scope?.cancel()
            scope = null
        }
    }

    /** True when this install can name the app using a sensor. */
    fun hasAttribution(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            ContextCompat.checkSelfPermission(context, WATCH_APPOPS) == PackageManager.PERMISSION_GRANTED

    private class Registration(
        private val context: Context,
        private val repository: IntegritySettingsRepository,
        private val scope: CoroutineScope
    ) {
        private val thread = HandlerThread("IntegrityMicCamera").apply { start() }
        private val handler = Handler(thread.looper)
        private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        private val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager

        // Touched on the handler thread only
        private var foreignRecordingActive = false
        private val camerasInUse = HashSet<String>()
        /** Cameras reported unavailable by the initial state dump on registration are a baseline, not events. */
        private var cameraBaselineDone = false

        private var opListener: Any? = null

        private val audioCallback = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
                onRecordings(configs.orEmpty())
            }
        }

        private val cameraCallback = object : CameraManager.AvailabilityCallback() {
            override fun onCameraUnavailable(cameraId: String) {
                val isNew = camerasInUse.add(cameraId)
                // Opening one lens can make its siblings unavailable too: report the first only
                if (isNew && cameraBaselineDone && camerasInUse.size == 1) report(SensorKind.CAMERA)
            }

            override fun onCameraAvailable(cameraId: String) {
                camerasInUse.remove(cameraId)
            }
        }

        fun register() {
            val attributed = hasAttribution(context) && registerOpWatcher()
            if (attributed) {
                Log.d(TAG, "Watching microphone/camera use with app attribution")
                return
            }
            try {
                // Baseline: what is already recording is not a new event
                foreignRecordingActive = foreign(audioManager?.activeRecordingConfigurations.orEmpty()).isNotEmpty()
                audioManager?.registerAudioRecordingCallback(audioCallback, handler)
            } catch (e: Exception) {
                Log.w(TAG, "Could not watch recordings: ${e.message}")
            }
            try {
                cameraManager?.registerAvailabilityCallback(cameraCallback, handler)
                // The current state of every camera is delivered right after registration,
                // on the handler; anything posted now runs after that dump
                handler.post { cameraBaselineDone = true }
            } catch (e: Exception) {
                Log.w(TAG, "Could not watch camera availability: ${e.message}")
            }
            Log.d(TAG, "Watching microphone/camera use (no app attribution on this install)")
        }

        fun unregister() {
            try { audioManager?.unregisterAudioRecordingCallback(audioCallback) } catch (e: Exception) { /* not registered */ }
            try { cameraManager?.unregisterAvailabilityCallback(cameraCallback) } catch (e: Exception) { /* not registered */ }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) unregisterOpWatcher()
            thread.quitSafely()
        }

        private fun foreign(configs: List<AudioRecordingConfiguration>): Set<Int> =
            MicCameraClassifier.foreignSessions(configs.map { it.clientAudioSessionId }, OwnAudioSessions.snapshot())

        private fun onRecordings(configs: List<AudioRecordingConfiguration>) {
            val active = foreign(configs).isNotEmpty()
            if (active && !foreignRecordingActive) report(SensorKind.MICROPHONE)
            foreignRecordingActive = active
        }

        private fun inCall(): Boolean = try {
            val mode = audioManager?.mode
            mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION
        } catch (e: Exception) {
            false
        }

        private fun report(sensor: SensorKind, packageName: String? = null, uid: Int = -1) {
            var label: String? = null
            var isSystem = false
            if (packageName != null) {
                try {
                    val info = context.packageManager.getApplicationInfo(packageName, 0)
                    label = info.loadLabel(context.packageManager).toString()
                    isSystem = info.flags and ApplicationInfo.FLAG_SYSTEM != 0
                } catch (e: Exception) {
                    // Not visible: keep the package name
                }
                // Shared system uids (android, phone, ...) are the platform itself
                if (uid in 0 until Process.FIRST_APPLICATION_UID) isSystem = true
            }
            val event = MicCameraClassifier.classify(
                SensorUse(
                    sensor = sensor,
                    deviceLocked = DeviceLockState.isLocked(context),
                    screenOn = DeviceLockState.isScreenOn(context),
                    inCall = sensor == SensorKind.MICROPHONE && inCall(),
                    packageName = packageName,
                    appLabel = label,
                    isSystemApp = isSystem,
                    isOwnApp = packageName == context.packageName || uid == Process.myUid()
                )
            ) ?: return

            scope.launch {
                try {
                    val recorded = repository.recordEvent(event)
                    if (recorded && event.severity.severity >= ThreatLevel.MEDIUM.severity &&
                        repository.current().notificationsEnabled
                    ) {
                        IntegrityNotifier.notify(context, event)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Could not record event: ${e.message}")
                }
            }
        }

        private fun registerOpWatcher(): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
            return try {
                registerOpWatcherR()
                true
            } catch (e: Exception) {
                // SecurityException when WATCH_APPOPS is declared but not actually granted
                Log.w(TAG, "App-op watching unavailable: ${e.message}")
                false
            }
        }

        @RequiresApi(Build.VERSION_CODES.R)
        private fun registerOpWatcherR() {
            val listener = AppOpsManager.OnOpActiveChangedListener { op, uid, packageName, active ->
                if (!active) return@OnOpActiveChangedListener
                val sensor = when (op) {
                    AppOpsManager.OPSTR_RECORD_AUDIO -> SensorKind.MICROPHONE
                    AppOpsManager.OPSTR_CAMERA -> SensorKind.CAMERA
                    else -> return@OnOpActiveChangedListener
                }
                report(sensor, packageName, uid)
            }
            appOps?.startWatchingActive(
                arrayOf(AppOpsManager.OPSTR_RECORD_AUDIO, AppOpsManager.OPSTR_CAMERA),
                { command -> handler.post(command) },
                listener
            ) ?: throw IllegalStateException("no AppOpsManager")
            opListener = listener
        }

        @RequiresApi(Build.VERSION_CODES.R)
        private fun unregisterOpWatcher() {
            val listener = opListener as? AppOpsManager.OnOpActiveChangedListener ?: return
            try { appOps?.stopWatchingActive(listener) } catch (e: Exception) { /* already gone */ }
            opListener = null
        }
    }
}
