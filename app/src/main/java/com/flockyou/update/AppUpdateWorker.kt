package com.flockyou.update

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.flockyou.config.OemFeatureFlags
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Runs [AppUpdater]: daily while automatic updates are on, or once when the user asks. */
@HiltWorker
class AppUpdateWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val updater: AppUpdater,
    private val settings: AppUpdateSettingsRepository
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (!OemFeatureFlags.SELF_UPDATE_ENABLED) return Result.success()
        val userInitiated = inputData.getBoolean(KEY_USER_INITIATED, false)
        // NETWORK GATE: automatic updates are opt-in.
        if (!userInitiated && !settings.settings.first().autoUpdateEnabled) return Result.success()
        return try {
            updater.checkAndInstall(userInitiated)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val transient = if (e is AppUpdateException) e.transient else e is IOException
            // The user sees the error and can press the button again.
            if (transient && !userInitiated && runAttemptCount < MAX_RETRIES) Result.retry() else Result.failure()
        }
    }

    companion object {
        private const val TAG = "AppUpdateWorker"
        private const val WORK_PERIODIC = "app_update_periodic"
        private const val WORK_NOW = "app_update_now"
        private const val KEY_USER_INITIATED = "user_initiated"
        private const val MAX_RETRIES = 3

        /** Schedules or cancels the daily run. Called on app start and when the switch changes. */
        fun applySetting(context: Context, settings: AppUpdateSettings) {
            val workManager = WorkManager.getInstance(context)
            if (!OemFeatureFlags.SELF_UPDATE_ENABLED || !settings.autoUpdateEnabled) {
                workManager.cancelUniqueWork(WORK_PERIODIC)
                return
            }
            // Installing restarts the app and interrupts scanning for a moment. Charging and on
            // an unmetered network is mostly at home, not on a drive.
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.UNMETERED)
                .setRequiresCharging(true)
                .build()
            val request = PeriodicWorkRequestBuilder<AppUpdateWorker>(1, TimeUnit.DAYS)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES)
                .build()
            workManager.enqueueUniquePeriodicWork(WORK_PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
            Log.d(TAG, "Daily update check scheduled")
        }

        /** Downloads and installs the newest version now, on any network. */
        fun installNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<AppUpdateWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInputData(workDataOf(KEY_USER_INITIATED to true))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NOW, ExistingWorkPolicy.KEEP, request)
        }
    }
}
