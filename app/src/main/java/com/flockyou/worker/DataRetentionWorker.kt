package com.flockyou.worker

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.*
import com.flockyou.BuildConfig
import com.flockyou.data.PrivacySettingsRepository
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.data.repository.FlockYouDatabase
import com.flockyou.data.repository.ProbeRunRepository
import com.flockyou.security.SecureFileWiper
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Worker for automatic data retention policy enforcement.
 *
 * Deletes, by each table's own timestamp, the persisted observations that record where
 * and when the user has been:
 *  - `detections` (timestamp)
 *  - `cellular_events` - the cellular timeline (timestamp)
 *  - `seen_cell_towers` - tower history with last location (lastSeen)
 *  - `probe_runs` (createdAtMs; observations cascade; session memory is pruned too)
 * plus quarantined copies of an unreadable database after [QUARANTINE_MAX_AGE_MS].
 *
 * Exempt:
 *  - `trusted_cells`: the cellular detector's long-lived baseline (sighting count, first
 *    seen = cell age, up to 10 coarse locations per cell for the 200 m / 500 m
 *    "familiar area" checks). Expiring it with a short retention period would reset trust
 *    in the user's home/work cells and cause false IMSI-catcher alarms.
 *  - `own_devices` (user configuration) and `oui_entries` (reference data).
 * `tracker_sightings` (the BLE following history, at most 24 hours of it) is pruned with the
 * detections, in DetectionRepository.deleteOldDetections.
 */
@HiltWorker
class DataRetentionWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted workerParams: WorkerParameters,
    private val detectionRepository: DetectionRepository,
    private val privacySettingsRepository: PrivacySettingsRepository,
    private val database: FlockYouDatabase,
    private val probeRunRepository: ProbeRunRepository
) : CoroutineWorker(context, workerParams) {

    companion object {
        const val TAG = "DataRetentionWorker"
        const val WORK_NAME = "data_retention_cleanup"

        // Input data keys
        const val KEY_RETENTION_DAYS = "retention_days"
        const val KEY_RETENTION_HOURS = "retention_hours"

        // Default retention periods (changed from 30 days to 3 days for privacy)
        const val DEFAULT_RETENTION_DAYS = 3
        const val MIN_RETENTION_DAYS = 0  // 0 means using hours instead
        const val MAX_RETENTION_DAYS = 365

        // New hour-based retention options
        const val RETENTION_HOURS_4 = 4
        const val RETENTION_HOURS_24 = 24  // 1 day
        const val RETENTION_HOURS_72 = 72  // 3 days
        const val RETENTION_HOURS_168 = 168  // 7 days
        const val RETENTION_HOURS_720 = 720  // 30 days

        /**
         * Quarantined copies of a database that could not be opened
         * (DatabaseKeyMigration) are kept this long for a possible key recovery, then deleted.
         */
        const val QUARANTINE_MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

        /**
         * Repeat interval for a retention period: short periods are enforced more often.
         * A row is deleted only at the first run after it expires, so it can outlive the period
         * by up to one interval plus WorkManager's flex. With the default 3 days the interval was
         * daily: a field database held 313 rows last seen 72 to 94 hours earlier. Up to 3 days
         * now runs every 6 hours (at most ~9 hours late).
         */
        fun repeatIntervalHours(retentionHours: Int): Long = when {
            retentionHours <= 4 -> 1L  // Every hour for 4-hour retention
            retentionHours <= 24 -> 4L // Every 4 hours for 1-day retention
            retentionHours <= 72 -> 6L // Every 6 hours up to 3 days (the default)
            else -> 24L // Daily for longer retention periods
        }

        /**
         * Schedule periodic data cleanup with hour-based retention.
         * Runs at appropriate intervals based on retention period.
         */
        fun schedulePeriodicCleanupHours(context: Context, retentionHours: Int) {
            val inputData = Data.Builder()
                .putInt(KEY_RETENTION_HOURS, retentionHours)
                .build()

            // No battery constraint: deleting old rows is cheap, and a privacy deadline
            // should not slip while the battery is low
            val constraints = Constraints.Builder().build()

            // For short retention periods (< 24h), run more frequently
            val repeatInterval = repeatIntervalHours(retentionHours)

            val workRequest = PeriodicWorkRequestBuilder<DataRetentionWorker>(
                repeatInterval, TimeUnit.HOURS,
                repeatInterval / 2, TimeUnit.HOURS  // Flex interval
            )
                .setConstraints(constraints)
                .setInputData(inputData)
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    WorkRequest.MIN_BACKOFF_MILLIS,
                    TimeUnit.MILLISECONDS
                )
                .addTag(TAG)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                workRequest
            )

            if (BuildConfig.DEBUG) {
                Log.d(TAG, "Scheduled periodic data cleanup (retention: $retentionHours hours, interval: $repeatInterval hours)")
            }
        }

        /**
         * Schedule periodic data cleanup.
         * Runs daily to enforce retention policy.
         */
        fun schedulePeriodicCleanup(context: Context, retentionDays: Int) {
            val actualRetentionDays = retentionDays.coerceIn(1, MAX_RETENTION_DAYS)

            val inputData = Data.Builder()
                .putInt(KEY_RETENTION_DAYS, actualRetentionDays)
                .build()

            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .build()

            val workRequest = PeriodicWorkRequestBuilder<DataRetentionWorker>(
                1, TimeUnit.DAYS,  // Run daily
                6, TimeUnit.HOURS  // Flex interval of 6 hours
            )
                .setConstraints(constraints)
                .setInputData(inputData)
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    WorkRequest.MIN_BACKOFF_MILLIS,
                    TimeUnit.MILLISECONDS
                )
                .addTag(TAG)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                workRequest
            )

            if (BuildConfig.DEBUG) {
                Log.d(TAG, "Scheduled periodic data cleanup (retention: $actualRetentionDays days)")
            }
        }

        /**
         * Trigger immediate cleanup.
         */
        fun triggerImmediateCleanup(context: Context, retentionDays: Int): java.util.UUID {
            val actualRetentionDays = retentionDays.coerceIn(MIN_RETENTION_DAYS, MAX_RETENTION_DAYS)

            val inputData = Data.Builder()
                .putInt(KEY_RETENTION_DAYS, actualRetentionDays)
                .build()

            val workRequest = OneTimeWorkRequestBuilder<DataRetentionWorker>()
                .setInputData(inputData)
                .addTag(TAG)
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                "${WORK_NAME}_immediate",
                ExistingWorkPolicy.REPLACE,
                workRequest
            )

            if (BuildConfig.DEBUG) {
                Log.d(TAG, "Triggered immediate data cleanup (retention: $actualRetentionDays days)")
            }
            return workRequest.id
        }

        /**
         * Cancel data retention work.
         */
        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
            if (BuildConfig.DEBUG) {
                Log.d(TAG, "Cancelled data retention work")
            }
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        // The stored setting is authoritative (it may have changed since scheduling);
        // the input data is only a fallback if it cannot be read.
        val storedHours = try {
            privacySettingsRepository.settings.first().retentionPeriod.hours
        } catch (e: Exception) {
            Log.e(TAG, "Could not read retention setting", e)
            -1
        }
        val retentionHours = if (storedHours > 0) storedHours else inputData.getInt(KEY_RETENTION_HOURS, -1)
        val retentionDays = inputData.getInt(KEY_RETENTION_DAYS, DEFAULT_RETENTION_DAYS)

        val cutoffTimestamp = if (retentionHours > 0) {
            if (BuildConfig.DEBUG) {
                Log.d(TAG, "Starting data retention cleanup (retention: $retentionHours hours)")
            }
            System.currentTimeMillis() - (retentionHours * 60 * 60 * 1000L)
        } else {
            if (BuildConfig.DEBUG) {
                Log.d(TAG, "Starting data retention cleanup (retention: $retentionDays days)")
            }
            System.currentTimeMillis() - (retentionDays * 24 * 60 * 60 * 1000L)
        }

        try {
            // Delete old detections
            detectionRepository.deleteOldDetections(cutoffTimestamp)

            // Run creation time drives retention; observations cascade in Room and this also
            // prunes the worker process's session-only mirror.
            probeRunRepository.deleteOlderThan(cutoffTimestamp)

            // Cellular timeline and tower history carry location and time as well
            val cellularDao = database.cellularDao()
            cellularDao.deleteOldCellularEvents(cutoffTimestamp)
            cellularDao.deleteOldSeenCellTowers(cutoffTimestamp)

            // Set-aside copies of an unreadable database still hold old detections
            SecureFileWiper.deleteExpiredQuarantinedDatabases(applicationContext, QUARANTINE_MAX_AGE_MS)

            if (BuildConfig.DEBUG) {
                Log.d(TAG, "Data retention cleanup complete")
            }

            Result.success()
        } catch (e: Exception) {
            Log.e(TAG, "Data retention cleanup failed", e)
            Result.retry()
        }
    }
}
