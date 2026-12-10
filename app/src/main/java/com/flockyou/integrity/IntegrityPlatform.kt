package com.flockyou.integrity

import android.Manifest
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.flockyou.R
import com.flockyou.data.model.ThreatLevel

/** Opens the system settings page a finding points at. */
object IntegritySettingsLauncher {
    private const val TAG = "IntegritySettings"

    fun intentFor(target: SettingsTarget, packageName: String?): Intent {
        val intent = Intent(target.action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (target.packageScoped && packageName != null) {
            intent.data = Uri.fromParts("package", packageName, null)
        }
        return intent
    }

    /** Falls back to the app's details page, then to the main Settings screen. */
    fun open(context: Context, target: SettingsTarget, packageName: String?) {
        val candidates = buildList {
            // A package-scoped page without a package would open on nothing useful
            if (!target.packageScoped || packageName != null) add(intentFor(target, packageName))
            if (packageName != null && target != SettingsTarget.APP_DETAILS) {
                add(intentFor(SettingsTarget.APP_DETAILS, packageName))
            }
            add(intentFor(SettingsTarget.SETTINGS_HOME, null))
        }
        for (intent in candidates) {
            try {
                context.startActivity(intent)
                return
            } catch (e: ActivityNotFoundException) {
                Log.d(TAG, "No activity for ${intent.action}")
            } catch (e: SecurityException) {
                Log.d(TAG, "Not allowed to open ${intent.action}")
            }
        }
    }
}

/** Lock / screen state shared by the monitors. */
internal object DeviceLockState {
    fun isLocked(context: Context): Boolean = try {
        (context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isKeyguardLocked == true
    } catch (e: Exception) {
        false
    }

    fun isScreenOn(context: Context): Boolean = try {
        (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive != false
    } catch (e: Exception) {
        true
    }
}

/** Notifications for monitor events. Findings from a manual scan are shown on the screen only. */
object IntegrityNotifier {
    private const val TAG = "IntegrityNotifier"
    private const val CHANNEL_ID = "device_integrity"
    private const val NOTIFICATION_ID_BASE = 48_300

    fun notify(context: Context, event: IntegrityEvent) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) return
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Device integrity", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Microphone, camera and USB activity on this phone that looks unexpected"
                }
            )
            val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            val pending = launch?.let {
                PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            }
            val text = "${event.detail} See Settings > Device Integrity in Flock You."
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_warning)
                .setContentTitle(event.title)
                .setContentText(event.detail)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(
                    if (event.severity.severity >= ThreatLevel.HIGH.severity) NotificationCompat.PRIORITY_HIGH
                    else NotificationCompat.PRIORITY_DEFAULT
                )
                // The lock screen shows that something happened, not which app or what
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build()
            // One notification per kind: a newer event of the same kind replaces the older one
            manager.notify(NOTIFICATION_ID_BASE + event.kind.ordinal, notification)
        } catch (t: Throwable) {
            Log.d(TAG, "Could not post integrity notification: ${t.message}")
        }
    }
}
