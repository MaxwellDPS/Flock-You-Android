package com.flockyou.worker

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.*
import com.flockyou.BuildConfig
import com.flockyou.data.NukeSettingsRepository
import com.flockyou.security.NukeManager
import com.flockyou.security.NukeTriggerSource
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Worker for executing delayed nuke operations.
 * Used by various triggers that have configurable delays before nuking.
 */
@HiltWorker
class NukeWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted workerParams: WorkerParameters,
    private val nukeManager: NukeManager,
    private val nukeSettingsRepository: NukeSettingsRepository
) : CoroutineWorker(context, workerParams) {

    companion object {
        const val TAG = "NukeWorker"

        // Work names for different triggers
        const val WORK_NAME_USB = "nuke_usb_trigger"
        const val WORK_NAME_SIM = "nuke_sim_trigger"
        const val WORK_NAME_NETWORK = "nuke_network_trigger"
        const val WORK_NAME_GEOFENCE = "nuke_geofence_trigger"
        const val WORK_NAME_DEAD_MAN = "nuke_dead_man_switch"
        const val WORK_NAME_REBOOT = "nuke_reboot_trigger"
        const val WORK_NAME_FAILED_AUTH = "nuke_failed_auth_trigger"
        const val WORK_NAME_DURESS = "nuke_duress_pin_trigger"

        // Input data keys
        const val KEY_TRIGGER_SOURCE = "trigger_source"

        /** Suffix of the unique work holding an immediate (zero-delay) wipe for a trigger. */
        private const val IMMEDIATE_SUFFIX = "_immediate"

        /**
         * Unique work name for a wipe request. Delayed and immediate requests are kept apart
         * so that an immediate wipe never has to wait for, or replace, a pending delayed one.
         */
        internal fun uniqueWorkName(workName: String, delaySeconds: Int): String =
            if (delaySeconds > 0) workName else workName + IMMEDIATE_SUFFIX

        /**
         * Policy for enqueueing a wipe. KEEP: a repeated trigger (every USB_STATE broadcast,
         * every network change) must not restart the delay - the first deadline stands.
         * A user cancellation ([cancelNuke]) removes the work, after which a new trigger
         * starts a fresh timer.
         */
        internal val TRIGGER_WORK_POLICY = ExistingWorkPolicy.KEEP

        /**
         * Schedule a delayed nuke for USB trigger.
         */
        fun scheduleUsbNuke(context: Context, delaySeconds: Int) {
            scheduleNuke(
                context = context,
                workName = WORK_NAME_USB,
                triggerSource = NukeTriggerSource.USB_CONNECTION,
                delaySeconds = delaySeconds
            )
        }

        /**
         * Schedule a delayed nuke for SIM removal trigger.
         */
        fun scheduleSimNuke(context: Context, delaySeconds: Int) {
            scheduleNuke(
                context = context,
                workName = WORK_NAME_SIM,
                triggerSource = NukeTriggerSource.SIM_REMOVAL,
                delaySeconds = delaySeconds
            )
        }

        /**
         * Schedule a delayed nuke for network isolation trigger.
         */
        fun scheduleNetworkIsolationNuke(context: Context, delayHours: Int) {
            scheduleNuke(
                context = context,
                workName = WORK_NAME_NETWORK,
                triggerSource = NukeTriggerSource.NETWORK_ISOLATION,
                delaySeconds = delayHours * 3600
            )
        }

        /**
         * Schedule a delayed nuke for geofence trigger.
         */
        fun scheduleGeofenceNuke(context: Context, delaySeconds: Int) {
            scheduleNuke(
                context = context,
                workName = WORK_NAME_GEOFENCE,
                triggerSource = NukeTriggerSource.GEOFENCE,
                delaySeconds = delaySeconds
            )
        }

        /**
         * Schedule the dead man's switch check.
         */
        fun scheduleDeadManSwitchCheck(context: Context, checkIntervalHours: Int = 1) {
            val workRequest = PeriodicWorkRequestBuilder<DeadManSwitchWorker>(
                checkIntervalHours.toLong(), TimeUnit.HOURS
            )
                .addTag(TAG)
                .addTag(WORK_NAME_DEAD_MAN)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME_DEAD_MAN,
                ExistingPeriodicWorkPolicy.UPDATE,
                workRequest
            )

            Log.d(TAG, "Scheduled dead man's switch check every $checkIntervalHours hour(s)")
        }

        /**
         * Schedule an immediate nuke for failed auth trigger.
         */
        fun scheduleFailedAuthNuke(context: Context) {
            scheduleNuke(
                context = context,
                workName = WORK_NAME_FAILED_AUTH,
                triggerSource = NukeTriggerSource.FAILED_AUTH,
                delaySeconds = 0
            )
        }

        /**
         * Persist an immediate nuke for the duress PIN, so that force-closing the app
         * right after entering the PIN cannot prevent the wipe.
         */
        fun scheduleDuressNuke(context: Context) {
            scheduleNuke(
                context = context,
                workName = WORK_NAME_DURESS,
                triggerSource = NukeTriggerSource.DURESS_PIN,
                delaySeconds = 0
            )
        }

        /**
         * Schedule an immediate nuke for rapid reboot trigger.
         */
        fun scheduleRebootNuke(context: Context) {
            scheduleNuke(
                context = context,
                workName = WORK_NAME_REBOOT,
                triggerSource = NukeTriggerSource.RAPID_REBOOT,
                delaySeconds = 0
            )
        }

        /**
         * Generic method to schedule a nuke with a specific trigger source.
         */
        private fun scheduleNuke(
            context: Context,
            workName: String,
            triggerSource: NukeTriggerSource,
            delaySeconds: Int
        ) {
            val inputData = Data.Builder()
                .putString(KEY_TRIGGER_SOURCE, triggerSource.name)
                .build()

            val workRequestBuilder = OneTimeWorkRequestBuilder<NukeWorker>()
                .setInputData(inputData)
                .addTag(TAG)
                .addTag(workName)

            if (delaySeconds > 0) {
                workRequestBuilder.setInitialDelay(delaySeconds.toLong(), TimeUnit.SECONDS)
            }

            WorkManager.getInstance(context).enqueueUniqueWork(
                uniqueWorkName(workName, delaySeconds),
                TRIGGER_WORK_POLICY,
                workRequestBuilder.build()
            )

            if (BuildConfig.DEBUG) Log.d(TAG, "Scheduled nuke from $triggerSource with ${delaySeconds}s delay")
        }

        /**
         * Cancel a specific nuke trigger.
         */
        fun cancelNuke(context: Context, workName: String) {
            val workManager = WorkManager.getInstance(context)
            workManager.cancelUniqueWork(workName)
            workManager.cancelUniqueWork(workName + IMMEDIATE_SUFFIX)
            Log.d(TAG, "Cancelled nuke: $workName")
        }

        /**
         * Cancel all pending nuke triggers.
         */
        fun cancelAllNukes(context: Context) {
            WorkManager.getInstance(context).cancelAllWorkByTag(TAG)
            Log.d(TAG, "Cancelled all pending nukes")
        }

        /**
         * Check if a specific nuke is pending.
         */
        suspend fun isNukePending(context: Context, workName: String): Boolean {
            val workManager = WorkManager.getInstance(context)
            // Flow API instead of ListenableFuture.await(), which is restricted to the WorkManager library.
            val workInfo = workManager.getWorkInfosForUniqueWorkFlow(workName).first() +
                workManager.getWorkInfosForUniqueWorkFlow(workName + IMMEDIATE_SUFFIX).first()

            return workInfo.any { info -> info.state == WorkInfo.State.ENQUEUED || info.state == WorkInfo.State.RUNNING }
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val triggerSourceName = inputData.getString(KEY_TRIGGER_SOURCE)
            ?: NukeTriggerSource.MANUAL.name

        val triggerSource = try {
            NukeTriggerSource.valueOf(triggerSourceName)
        } catch (e: IllegalArgumentException) {
            NukeTriggerSource.MANUAL
        }

        if (BuildConfig.DEBUG) Log.d(TAG, "Executing nuke from trigger: $triggerSource")

        // Verify that nuke is still enabled before executing
        val settings = nukeSettingsRepository.settings.first()
        if (!settings.nukeEnabled) {
            Log.w(TAG, "Nuke cancelled - system is disabled")
            return@withContext Result.success()
        }

        // Verify that the specific trigger type is still enabled
        // A user could disable a specific trigger after scheduling the work
        val triggerStillEnabled = when (triggerSource) {
            NukeTriggerSource.USB_CONNECTION -> settings.usbTriggerEnabled
            NukeTriggerSource.ADB_DETECTED -> settings.usbTriggerOnAdbConnection
            NukeTriggerSource.SIM_REMOVAL -> settings.simRemovalTriggerEnabled
            NukeTriggerSource.NETWORK_ISOLATION -> settings.networkIsolationTriggerEnabled
            NukeTriggerSource.GEOFENCE -> settings.geofenceTriggerEnabled
            NukeTriggerSource.DEAD_MAN_SWITCH -> settings.deadManSwitchEnabled
            NukeTriggerSource.FAILED_AUTH -> settings.failedAuthTriggerEnabled
            NukeTriggerSource.RAPID_REBOOT -> settings.rapidRebootTriggerEnabled
            NukeTriggerSource.MANUAL -> true // Manual trigger is always allowed if nuke is enabled
            NukeTriggerSource.DURESS_PIN -> settings.duressPinEnabled
        }

        if (!triggerStillEnabled) {
            Log.w(TAG, "Nuke cancelled - trigger no longer enabled")
            return@withContext Result.success()
        }

        // Execute the nuke
        val result = nukeManager.executeNuke(triggerSource)

        if (result.success) {
            if (BuildConfig.DEBUG) Log.d(TAG, "Nuke completed successfully: $result")
            Result.success()
        } else {
            Log.e(TAG, "Nuke failed: ${result.errorMessage}")
            // CRITICAL: Use retry() instead of failure() for emergency wipe.
            // WorkManager will reschedule with exponential backoff.
            // An emergency wipe MUST succeed - we cannot just give up.
            Result.retry()
        }
    }
}
