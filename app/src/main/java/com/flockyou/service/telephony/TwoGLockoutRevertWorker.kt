package com.flockyou.service.telephony

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.flockyou.data.OemCellularSettingsRepository
import java.util.concurrent.TimeUnit

/**
 * Backstop for the timed end of a 2G lockout.
 *
 * The in-process timer in [TwoGLockout] is cancelled whenever scanning stops, and the
 * persisted deadline is otherwise only checked at the next start. This worker is scheduled
 * for the same deadline so 2G is restored on time even if scanning is stopped, the process
 * dies or the device reboots, as the lockout notification promises.
 *
 * No permission or manifest change: WorkManager is already used by the app, and this worker
 * has the plain (Context, WorkerParameters) constructor the default factory instantiates.
 */
class TwoGLockoutRevertWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val scheduledUntil = inputData.getLong(KEY_UNTIL_MS, Long.MAX_VALUE)
        val settings = OemCellularSettingsRepository(applicationContext)
        val record = try {
            settings.readLockoutRecord()
        } catch (t: Throwable) {
            Log.w(TAG, "Could not read lockout record", t)
            return Result.retry()
        } ?: return Result.success() // already ended (timer, settings screen, wipe)

        // Extended since this run was scheduled: the extension scheduled its own run.
        // Compared to the deadline we were scheduled for rather than to the wall clock,
        // which a fake base station can move.
        if (record.untilMs > scheduledUntil) return Result.success()

        val outcome = TwoGLockout.revert(applicationContext, settings)
        Log.i(TAG, "2G lockout backstop: $outcome")
        TwoGLockout.cancelLockoutNotification(applicationContext)
        // revert() keeps the record when it could not restore yet; try again later.
        return if (settings.readLockoutRecord() == null) Result.success() else Result.retry()
    }

    companion object {
        private const val TAG = "TwoGLockoutRevert"
        private const val WORK_NAME = "two_g_lockout_revert"
        private const val KEY_UNTIL_MS = "until_ms"

        /** Schedule (or move) the backstop for a lockout ending at wall-clock [untilMs]. */
        fun schedule(context: Context, untilMs: Long) {
            try {
                val delayMs = (untilMs - System.currentTimeMillis()).coerceAtLeast(0L)
                val request = OneTimeWorkRequestBuilder<TwoGLockoutRevertWorker>()
                    .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                    .setInputData(Data.Builder().putLong(KEY_UNTIL_MS, untilMs).build())
                    .build()
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request)
            } catch (t: Throwable) {
                // The in-process timer and the start-up recovery still apply
                Log.w(TAG, "Could not schedule 2G lockout backstop", t)
            }
        }

        fun cancel(context: Context) {
            try {
                WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_NAME)
            } catch (t: Throwable) {
                Log.d(TAG, "Could not cancel 2G lockout backstop: ${t.message}")
            }
        }
    }
}
