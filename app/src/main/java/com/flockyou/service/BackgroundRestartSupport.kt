package com.flockyou.service

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.flockyou.MainActivity
import com.flockyou.R
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.privilege.PrivilegeModeDetector
import com.flockyou.util.NotificationChannelIds
import com.flockyou.util.NotificationIds

/**
 * Starting [ScanningService] from the background (restart alarms, the JobScheduler backup,
 * boot) on Android 12+.
 *
 * Android 12 only lets an app start a foreground service from the background while it holds an
 * exemption. Of the paths the app uses, an exact alarm firing carries one; a regular job or an
 * inexact alarm does not. Standing exemptions that apply regardless of the trigger are being
 * exempt from battery optimisation and, for the platform-signed OEM build, being a privileged
 * system app. Without any of these startForegroundService() throws
 * ForegroundServiceStartNotAllowedException; that used to be caught and logged only, so every
 * restart path failed silently after a background kill. Now the user is told instead.
 */
internal object BackgroundRestartSupport {
    private const val TAG = "BackgroundRestart"

    enum class StartResult { STARTED, NOT_ALLOWED, FAILED }

    /** Exact alarms can be scheduled (and so carry the FGS start exemption when they fire). */
    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return try {
            (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager).canScheduleExactAlarms()
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Whether the app may start a foreground service from the background whatever triggered
     * it: always before Android 12, otherwise when exempt from battery optimisation or running
     * as the platform-signed OEM build.
     */
    fun hasStandingFgsStartExemption(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val ignoringBatteryOptimisations = try {
            (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
                .isIgnoringBatteryOptimizations(context.packageName)
        } catch (e: Exception) {
            false
        }
        if (ignoringBatteryOptimisations) return true
        return try {
            PrivilegeModeDetector.detect(context) is PrivilegeMode.OEM
        } catch (e: Exception) {
            false
        }
    }

    private fun isFgsStartNotAllowed(e: Throwable): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            e is android.app.ForegroundServiceStartNotAllowedException

    /** Try to start the scanning service in the foreground with [action]. Never throws. */
    fun startScanningService(context: Context, action: String): StartResult {
        return try {
            val intent = Intent(context, ScanningService::class.java).apply { this.action = action }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ContextCompat.startForegroundService(context, intent)
            } else {
                context.startService(intent)
            }
            StartResult.STARTED
        } catch (e: Exception) {
            if (isFgsStartNotAllowed(e)) {
                Log.w(TAG, "Background foreground-service start not allowed")
                StartResult.NOT_ALLOWED
            } else {
                Log.e(TAG, "Failed to start scanning service", e)
                StartResult.FAILED
            }
        }
    }

    /**
     * Scanning stopped and cannot be restarted from the background: tell the user. The
     * "Resume" action starts the service directly (a notification tap is a user interaction,
     * which is allowed to start a foreground service); tapping the body opens the app.
     */
    fun notifyScanningStopped(context: Context) {
        try {
            val openApp = PendingIntent.getActivity(
                context, NotificationIds.SCANNING_STOPPED,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val resumeIntent = Intent(context, ScanningService::class.java).apply {
                action = "com.flockyou.START_SCANNING"
            }
            val resume = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                PendingIntent.getForegroundService(
                    context, NotificationIds.SCANNING_STOPPED, resumeIntent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            } else {
                PendingIntent.getService(
                    context, NotificationIds.SCANNING_STOPPED, resumeIntent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            }
            val notification = NotificationCompat.Builder(context, NotificationChannelIds.SERVICE_STATUS)
                .setSmallIcon(R.drawable.ic_warning)
                .setContentTitle("Surveillance scanning stopped")
                .setContentText("Android stopped background scanning. Tap Resume or open the app.")
                .setStyle(
                    NotificationCompat.BigTextStyle().bigText(
                        "Android stopped background scanning and did not allow it to restart on " +
                            "its own. Tap Resume or open the app to continue. Turning off battery " +
                            "optimisation for the app lets it restart by itself."
                    )
                )
                .setContentIntent(openApp)
                .addAction(R.drawable.ic_radar, "Resume", resume)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .build()
            context.getSystemService(NotificationManager::class.java)
                .notify(NotificationIds.SCANNING_STOPPED, notification)
        } catch (e: Exception) {
            // e.g. notification permission missing
            Log.w(TAG, "Could not post scanning-stopped notification: ${e.message}")
        }
    }

    /** Scanning is running again: remove the stale notice. */
    fun cancelScanningStoppedNotification(context: Context) {
        try {
            context.getSystemService(NotificationManager::class.java).cancel(NotificationIds.SCANNING_STOPPED)
        } catch (e: Exception) {
            // ignore
        }
    }
}
