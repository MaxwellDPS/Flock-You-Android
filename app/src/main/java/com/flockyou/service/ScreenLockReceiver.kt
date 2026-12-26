package com.flockyou.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.app.ActivityManager
import android.app.Application
import android.os.Build
import android.os.Process
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.flockyou.data.EphemeralStoredDataPurge
import com.flockyou.data.PrivacySettingsRepository
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.data.repository.EphemeralDetectionRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * Broadcast receiver for screen lock events.
 * Handles Priority 5: Screen-Lock Auto-Purge Option
 *
 * When the user has enabled auto-purge on screen lock, this receiver
 * will automatically delete all detection history when the device locks.
 */
@AndroidEntryPoint
class ScreenLockReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "ScreenLockReceiver"
        private const val UI_PROBE_WIPE_WORK_NAME = "screen_lock_ui_probe_wipe"
        internal const val UI_PROBE_WIPE_TIMEOUT_MS = 15_000L
        private const val UI_PROBE_WIPE_POLL_MS = 250L

        /**
         * Register this receiver dynamically in the scanning service.
         */
        fun register(context: Context): ScreenLockReceiver {
            val receiver = ScreenLockReceiver()
            // Registered by the scanning service: kept so the purge can refresh its clients
            receiver.service = java.lang.ref.WeakReference(context as? ScanningService)
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            context.registerReceiver(receiver, filter)
            Log.d(TAG, "Screen lock receiver registered")
            return receiver
        }

        /**
         * Unregister this receiver.
         */
        fun unregister(context: Context, receiver: ScreenLockReceiver) {
            try {
                context.unregisterReceiver(receiver)
                Log.d(TAG, "Screen lock receiver unregistered")
            } catch (e: Exception) {
                Log.e(TAG, "Error unregistering screen lock receiver", e)
            }
        }
    }

    @Inject
    lateinit var privacySettingsRepository: PrivacySettingsRepository

    @Inject
    lateinit var detectionRepository: DetectionRepository

    @Inject
    lateinit var ephemeralRepository: EphemeralDetectionRepository

    @Inject
    lateinit var ownDeviceRepository: com.flockyou.data.repository.OwnDeviceRepository

    @Inject
    lateinit var placeBaselineRepository: com.flockyou.data.PlaceBaselineRepository

    @Inject
    lateinit var tpmsOwnVehicleRepository: com.flockyou.data.TpmsOwnVehicleRepository

    @Inject
    lateinit var analysisFeedbackTracker: com.flockyou.ai.AnalysisFeedbackTracker

    private val receiverScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private var service: java.lang.ref.WeakReference<ScanningService?>? = null
    private var applicationContext: Context? = null

    override fun onReceive(context: Context, intent: Intent) {
        applicationContext = context.applicationContext
        when (intent.action) {
            Intent.ACTION_SCREEN_OFF -> {
                Log.d(TAG, "Screen turned off")
                handleScreenOff()
            }
            Intent.ACTION_USER_PRESENT -> {
                Log.d(TAG, "User present (unlocked)")
                // Could be used for additional functionality in the future
            }
        }
    }

    private fun handleScreenOff() {
        receiverScope.launch {
            try {
                val settings = privacySettingsRepository.settings.first()

                if (settings.autoPurgeOnScreenLock) {
                    Log.w(TAG, "Auto-purge on screen lock")
                    performAutoPurge()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error checking auto-purge settings", e)
            }
        }
    }

    private suspend fun performAutoPurge() {
        try {
            val app = applicationContext ?: error("No application context")
            // Includes active-probe runs in both Room and this process's fenced session memory.
            val storedFailures = EphemeralStoredDataPurge.purge(app, detectionRepository).toMutableList()
            // The own-device list holds the user's own MACs/SSIDs: wipe it too
            ownDeviceRepository.clear()
            // Saved places (coordinates) and their learned baselines
            placeBaselineRepository.clearAll()

            // Own tyre sensors, learned devices, scan captures, presence check state
            storedFailures += com.flockyou.data.QuickWipe.run(
                com.flockyou.data.QuickWipe.recordedDataSteps(
                    app, tpmsOwnVehicleRepository, analysisFeedbackTracker
                )
            )

            // Clear ephemeral storage
            ephemeralRepository.clearAll()
            // Plaintext export copies left in the cache for the share sheet
            service?.get()?.let { com.flockyou.export.ExportShareFiles.wipe(it.cacheDir) }

            // Clear service runtime data
            ScanningService.clearSeenDevices()
            ScanningService.clearCellularHistory()
            ScanningService.clearSatelliteHistory()
            ScanningService.clearErrors()
            // The saved signatures hold observed addresses
            service?.get()?.learnedSignatureHandler?.clearSignatures()
            ScanningService.detectionCount.value = 0
            ScanningService.lastDetection.value = null
            service?.get()?.let { com.flockyou.surface.SurfaceUpdater.onHistoryCleared(it.applicationContext) }

            // WiFi/RF anomaly lists, then push the emptied state to the UI process and
            // Android Auto, which otherwise keep showing the purged detections
            service?.get()?.let { svc ->
                svc.clearWifiRfAnomalies()
                svc.notifyClientsAfterPurge()
            }

            // Last, because it waits on work owned by another process and can take the whole
            // timeout: nothing else in the purge may be held up behind it.
            try {
                // The real Flipper coordinator belongs to the UI process, not :scanning. Room
                // deletion alone leaves both memory-only runs and durable session mirrors there.
                wipeUiProbeRuns(app)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                storedFailures += "UI probe runs"
                Log.e(TAG, "Could not wipe UI-process probe runs", e)
            }

            Log.i(TAG, "Auto-purge on screen lock completed")
            if (storedFailures.isNotEmpty()) {
                Log.e(TAG, "Auto-purge incomplete: ${storedFailures.joinToString(", ")}")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error during auto-purge", e)
        }
    }

    /** Run the wipe where the UI coordinator lives and surface enqueue/worker/timeout failures. */
    private suspend fun wipeUiProbeRuns(context: Context) {
        val workManager = WorkManager.getInstance(context.applicationContext)
        val request = OneTimeWorkRequestBuilder<ScreenLockProbeWipeWorker>()
            .apply {
                // Expedited work uses SystemJobService in the application's default (UI) process,
                // even when WorkManager was just initialized by this :scanning process. Before
                // Android 12 it would instead need a foreground notification from the worker, and
                // fails without one; a plain unconstrained job is started promptly there.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                }
            }
            .build()
        workManager.enqueueUniqueWork(UI_PROBE_WIPE_WORK_NAME, ExistingWorkPolicy.REPLACE, request)
        // Poll rather than observe: the worker finishes in the UI process, and WorkManager's
        // database is not set up to notify observers in another process, so a flow here can
        // miss the terminal state and report a timeout for a wipe that did happen.
        val completed = awaitFinished(UI_PROBE_WIPE_TIMEOUT_MS, UI_PROBE_WIPE_POLL_MS) {
            withContext(Dispatchers.IO) { workManager.getWorkInfoById(request.id).get() }
        } ?: throw IllegalStateException("UI probe run cleanup timed out; cleanup remains queued")
        if (completed.state != WorkInfo.State.SUCCEEDED) {
            val detail = completed.outputData.getString(ScreenLockProbeWipeWorker.KEY_FAILURE)
            throw IllegalStateException(detail ?: "UI probe run cleanup ended as ${completed.state}")
        }
    }
}

/**
 * Re-read a work record every [pollMs] until it is finished; null when [timeoutMs] passes first.
 * A record that is missing (not yet written, or pruned) counts as not finished.
 */
internal suspend fun awaitFinished(
    timeoutMs: Long,
    pollMs: Long,
    read: suspend () -> WorkInfo?
): WorkInfo? = withTimeoutOrNull(timeoutMs) {
    while (true) {
        val info = read()
        if (info != null && info.state.isFinished) return@withTimeoutOrNull info
        delay(pollMs)
    }
    @Suppress("UNREACHABLE_CODE")
    null
}

/** Main-process owner of the UI's coordinator/session; used only by screen-lock auto-purge. */
@HiltWorker
class ScreenLockProbeWipeWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted parameters: WorkerParameters
) : CoroutineWorker(context, parameters) {
    companion object {
        const val KEY_FAILURE = "failure"
    }

    override suspend fun doWork(): Result {
        if (!isMainProcess()) {
            // An out-of-quota fallback can be run by the process which initialized WorkManager.
            // Never report success if that happened to be :scanning instead of the UI owner.
            return Result.retry()
        }
        return try {
            EphemeralStoredDataPurge.wipeProbeRuns(applicationContext)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(androidx.work.Data.Builder().putString(KEY_FAILURE, e.javaClass.simpleName).build())
        }
    }

    private fun isMainProcess(): Boolean {
        val processName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Application.getProcessName()
        } else {
            val manager = applicationContext.getSystemService(ActivityManager::class.java)
            manager?.runningAppProcesses?.firstOrNull { it.pid == Process.myPid() }?.processName
        }
        return processName == applicationContext.packageName
    }
}
