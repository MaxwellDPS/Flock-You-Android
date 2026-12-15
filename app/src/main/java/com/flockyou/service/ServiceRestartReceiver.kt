package com.flockyou.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log

/**
 * Handles service restart requests, ensuring the scanning service
 * stays alive even after system kills it for resources.
 *
 * Uses multiple strategies for maximum reliability:
 * 1. AlarmManager exact alarms (primary)
 * 2. JobScheduler as fallback
 * 3. Aggressive retry with exponential backoff
 */
class ServiceRestartReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "ServiceRestartReceiver"
        private const val ACTION_RESTART = "com.flockyou.RESTART_SERVICE"
        private const val ACTION_HEARTBEAT = "com.flockyou.SERVICE_HEARTBEAT"
        private const val RESTART_DELAY_MS = 3000L // 3 seconds (faster restart)
        private const val WATCHDOG_INTERVAL_MS = 5 * 60 * 1000L // 5 minutes (more frequent)
        private const val HEARTBEAT_INTERVAL_MS = 60 * 1000L // 1 minute heartbeat
        private const val JOB_ID_RESTART = 1001
        private const val PREFS_NAME = "service_watchdog"
        private const val KEY_LAST_HEARTBEAT = "last_heartbeat"
        private const val KEY_RESTART_ATTEMPTS = "restart_attempts"
        private const val KEY_RESTART_WINDOW_START = "restart_window_start"
        private const val MAX_RESTART_ATTEMPTS = RestartAttemptBudget.MAX_ATTEMPTS
        private const val REQUEST_CODE_RESTART = 0
        private const val REQUEST_CODE_WATCHDOG = 1
        private const val REQUEST_CODE_HEARTBEAT = 2
        // Set on alarms scheduled as exact: their firing carries the Android 12+ exemption to
        // start a foreground service from the background, inexact ones do not
        private const val EXTRA_EXACT = "exact_alarm"
        // Set on the watchdog alarm, which is one-shot and re-armed by the receiver
        private const val EXTRA_WATCHDOG = "watchdog"
        
        /**
         * Schedule a service restart using AlarmManager
         */
        fun scheduleRestart(context: Context, delayMs: Long = RESTART_DELAY_MS) {
            Log.d(TAG, "Scheduling service restart in ${delayMs}ms")
            
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val exact = BackgroundRestartSupport.canScheduleExactAlarms(context)
            val intent = Intent(context, ServiceRestartReceiver::class.java).apply {
                action = ACTION_RESTART
                putExtra(EXTRA_EXACT, exact)
            }
            
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            
            val triggerTime = SystemClock.elapsedRealtime() + delayMs
            
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    // Android 12+ requires checking exact alarm permission
                    if (exact) {
                        alarmManager.setExactAndAllowWhileIdle(
                            AlarmManager.ELAPSED_REALTIME_WAKEUP,
                            triggerTime,
                            pendingIntent
                        )
                    } else {
                        // Fall back to inexact alarm
                        alarmManager.setAndAllowWhileIdle(
                            AlarmManager.ELAPSED_REALTIME_WAKEUP,
                            triggerTime,
                            pendingIntent
                        )
                    }
                } else {
                    alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        triggerTime,
                        pendingIntent
                    )
                }
                
                Log.d(TAG, "Restart alarm scheduled")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to schedule restart alarm", e)
            }
        }
        
        /**
         * Schedule the watchdog: one alarm [WATCHDOG_INTERVAL_MS] from now that restarts the
         * service if it is no longer running. The running service pushes it forward (start and
         * every 10 scan cycles), and the receiver re-arms it each time it fires.
         *
         * It used to be `setInexactRepeating`. An inexact alarm without allow-while-idle is
         * held back by Doze: in deep idle the next delivery was measured about 57 minutes out
         * (dumpsys alarm, policy device_idle), so a dead service stayed dead for that long.
         * It also carried no exemption to start a foreground service from the background.
         * Now it is exact and allowed while idle when exact alarms may be scheduled, else
         * inexact but still allowed while idle.
         */
        fun scheduleWatchdog(context: Context) {
            Log.d(TAG, "Scheduling watchdog alarm")

            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val exact = BackgroundRestartSupport.canScheduleExactAlarms(context)
            val intent = Intent(context, ServiceRestartReceiver::class.java).apply {
                action = ACTION_RESTART
                putExtra(EXTRA_WATCHDOG, true)
                putExtra(EXTRA_EXACT, exact)
            }

            val pendingIntent = PendingIntent.getBroadcast(
                context,
                REQUEST_CODE_WATCHDOG,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val triggerTime = SystemClock.elapsedRealtime() + WATCHDOG_INTERVAL_MS

            try {
                if (exact) {
                    alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        triggerTime,
                        pendingIntent
                    )
                } else {
                    alarmManager.setAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        triggerTime,
                        pendingIntent
                    )
                }
                Log.d(TAG, "Watchdog alarm scheduled (exact=$exact)")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to schedule watchdog alarm", e)
            }
        }

        /**
         * Cancel the watchdog alarm
         */
        fun cancelWatchdog(context: Context) {
            Log.d(TAG, "Canceling watchdog, heartbeat and restart alarms")

            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

            // All three alarms must go: the repeating watchdog (1), the self-rescheduling
            // heartbeat (2) and any pending one-shot restart (0). Previously only the watchdog
            // was cancelled, so the heartbeat kept firing every minute after a stop.
            val alarms = listOf(
                REQUEST_CODE_RESTART to ACTION_RESTART,
                REQUEST_CODE_WATCHDOG to ACTION_RESTART,
                REQUEST_CODE_HEARTBEAT to ACTION_HEARTBEAT
            )
            for ((requestCode, alarmAction) in alarms) {
                try {
                    val intent = Intent(context, ServiceRestartReceiver::class.java).apply {
                        action = alarmAction
                    }
                    val pendingIntent = PendingIntent.getBroadcast(
                        context,
                        requestCode,
                        intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    alarmManager.cancel(pendingIntent)
                    pendingIntent.cancel()
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to cancel alarm $requestCode", e)
                }
            }

            // Also cancel JobScheduler backup
            cancelJobSchedulerBackup(context)
        }

        /**
         * Schedule a heartbeat alarm - more frequent check
         */
        fun scheduleHeartbeat(context: Context) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val exact = BackgroundRestartSupport.canScheduleExactAlarms(context)
            val intent = Intent(context, ServiceRestartReceiver::class.java).apply {
                action = ACTION_HEARTBEAT
                putExtra(EXTRA_EXACT, exact)
            }

            val pendingIntent = PendingIntent.getBroadcast(
                context,
                2, // Different request code for heartbeat
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val triggerTime = SystemClock.elapsedRealtime() + HEARTBEAT_INTERVAL_MS

            try {
                if (!exact) {
                    // Exact alarms need SCHEDULE_EXACT_ALARM on Android 12+; without it the
                    // exact call throws and the heartbeat chain silently ended.
                    alarmManager.setAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        triggerTime,
                        pendingIntent
                    )
                } else {
                    alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        triggerTime,
                        pendingIntent
                    )
                }
                Log.d(TAG, "Heartbeat alarm scheduled for ${HEARTBEAT_INTERVAL_MS}ms")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to schedule heartbeat alarm", e)
            }
        }

        /**
         * Record service heartbeat - call this from ScanningService periodically
         */
        fun recordHeartbeat(context: Context) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_LAST_HEARTBEAT, System.currentTimeMillis())
                .putInt(KEY_RESTART_ATTEMPTS, 0) // Reset on successful heartbeat
                .apply()
        }

        /**
         * Check if service has gone silent (no heartbeat)
         */
        internal fun isServiceSilent(context: Context): Boolean {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val lastHeartbeat = prefs.getLong(KEY_LAST_HEARTBEAT, 0)
            val silentDuration = System.currentTimeMillis() - lastHeartbeat
            // Consider silent if no heartbeat for 2 minutes
            return silentDuration > 2 * 60 * 1000L
        }

        /**
         * Schedule JobScheduler as backup restart mechanism
         */
        fun scheduleJobSchedulerBackup(context: Context) {
            val jobScheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler

            val jobInfo = JobInfo.Builder(
                JOB_ID_RESTART,
                ComponentName(context, ServiceRestartJobService::class.java)
            )
                .setPersisted(true) // Survive reboots
                .setPeriodic(15 * 60 * 1000L) // Every 15 minutes minimum
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_NONE)
                .setRequiresCharging(false)
                .setRequiresDeviceIdle(false)
                .build()

            val result = jobScheduler.schedule(jobInfo)
            Log.d(TAG, "JobScheduler backup scheduled: ${if (result == JobScheduler.RESULT_SUCCESS) "SUCCESS" else "FAILED"}")
        }

        /**
         * Cancel JobScheduler backup
         */
        fun cancelJobSchedulerBackup(context: Context) {
            val jobScheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            jobScheduler.cancel(JOB_ID_RESTART)
        }

        /**
         * Get restart delay with exponential backoff
         */
        private fun getRestartDelay(context: Context): Long {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val attempts = prefs.getInt(KEY_RESTART_ATTEMPTS, 0)
            // Exponential backoff: 3s, 6s, 12s, 24s, 48s, capped at 60s
            val delay = (RESTART_DELAY_MS * (1 shl attempts.coerceAtMost(4))).coerceAtMost(60000L)
            Log.d(TAG, "Restart delay: ${delay}ms (attempt $attempts)")
            return delay
        }

        /**
         * Count one restart attempt against [RestartAttemptBudget]; returns the attempt number
         * within the current window.
         */
        private fun incrementRestartAttempts(context: Context): Int {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val state = RestartAttemptBudget.next(
                RestartAttemptBudget.State(
                    attempts = prefs.getInt(KEY_RESTART_ATTEMPTS, 0),
                    windowStartMs = prefs.getLong(KEY_RESTART_WINDOW_START, 0L)
                ),
                System.currentTimeMillis()
            )
            prefs.edit()
                .putInt(KEY_RESTART_ATTEMPTS, state.attempts)
                .putLong(KEY_RESTART_WINDOW_START, state.windowStartMs)
                .apply()
            return state.attempts
        }

        /** One line on the restart state, for the service dump. */
        fun diagnostics(context: Context, now: Long): String {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val heartbeat = prefs.getLong(KEY_LAST_HEARTBEAT, 0L)
            return "heartbeatAgeS=${if (heartbeat > 0) (now - heartbeat) / 1000 else -1} " +
                "restartAttempts=${prefs.getInt(KEY_RESTART_ATTEMPTS, 0)}/$MAX_RESTART_ATTEMPTS"
        }

        /**
         * Ask the receiver (in the :scanning process) to bring the service back right now.
         * Safe to call from any process: the receiver itself decides, from the enabled flag
         * and the service state it reads in its own process, whether a restart is wanted.
         */
        fun requestRestartNow(context: Context) {
            try {
                context.sendBroadcast(
                    Intent(context, ServiceRestartReceiver::class.java).setAction(ACTION_RESTART)
                )
            } catch (e: Exception) {
                Log.e(TAG, "Failed to request service restart", e)
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        Log.d(TAG, "Received broadcast: $action")

        // Check if service should be running
        if (!BootReceiver.isServiceEnabled(context)) {
            Log.d(TAG, "Service is disabled, not restarting")
            return
        }

        when (action) {
            ACTION_HEARTBEAT -> {
                // Heartbeat check - verify service is alive
                if (!ScanningService.isScanning.value || isServiceSilent(context)) {
                    Log.w(TAG, "Service appears dead (isScanning=${ScanningService.isScanning.value}, silent=${isServiceSilent(context)})")
                    startScanningService(context, intent)
                } else {
                    Log.d(TAG, "Heartbeat OK - service is running")
                }
                // Schedule next heartbeat
                scheduleHeartbeat(context)
            }
            ACTION_RESTART -> {
                // The watchdog is a one-shot alarm: arm the next one before anything else
                if (intent.getBooleanExtra(EXTRA_WATCHDOG, false)) {
                    scheduleWatchdog(context)
                }
                // Check if service is already running
                if (ScanningService.isScanning.value && !isServiceSilent(context)) {
                    Log.d(TAG, "Service is already running and responsive")
                    return
                }

                Log.d(TAG, "Restarting scanning service")
                startScanningService(context, intent)
            }
            else -> {
                // Unknown action, try to restart
                if (!ScanningService.isScanning.value || isServiceSilent(context)) {
                    startScanningService(context, intent)
                }
            }
        }
    }

    private fun startScanningService(context: Context, trigger: Intent) {
        val attempts = incrementRestartAttempts(context)

        if (attempts > MAX_RESTART_ATTEMPTS) {
            // The budget refills RestartAttemptBudget.WINDOW_MS after the window's first
            // attempt and the heartbeat keeps firing, so this is a pause, not a final stop.
            Log.e(TAG, "Restart budget ($MAX_RESTART_ATTEMPTS) used up; pausing restarts until it refills")
            BackgroundRestartSupport.notifyScanningStopped(context)
            return
        }

        when (BackgroundRestartSupport.startScanningService(context, "com.flockyou.RESTART_SCANNING")) {
            BackgroundRestartSupport.StartResult.STARTED -> {
                Log.d(TAG, "Service restart requested successfully (attempt $attempts)")
                // Schedule JobScheduler backup
                scheduleJobSchedulerBackup(context)
            }
            BackgroundRestartSupport.StartResult.NOT_ALLOWED -> {
                // Android 12+: this trigger carried no exemption (inexact alarm). An exact
                // alarm does, so retry through one when possible; otherwise, or when even an
                // exact alarm was refused, tell the user instead of failing silently.
                val wasExact = trigger.getBooleanExtra(EXTRA_EXACT, false)
                if (!wasExact && BackgroundRestartSupport.canScheduleExactAlarms(context)) {
                    Log.w(TAG, "Background start not allowed (attempt $attempts); retrying via exact alarm")
                    scheduleRestart(context, getRestartDelay(context))
                } else {
                    Log.w(TAG, "Background start not allowed (attempt $attempts); asking the user to reopen the app")
                    BackgroundRestartSupport.notifyScanningStopped(context)
                }
            }
            BackgroundRestartSupport.StartResult.FAILED -> {
                Log.e(TAG, "Failed to restart service (attempt $attempts)")
                // Schedule another restart attempt with backoff
                val delay = getRestartDelay(context)
                scheduleRestart(context, delay)
            }
        }
    }
}
