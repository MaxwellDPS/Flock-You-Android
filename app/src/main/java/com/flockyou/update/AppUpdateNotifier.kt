package com.flockyou.update

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.flockyou.R
import com.flockyou.util.NotificationChannelIds
import com.flockyou.util.NotificationIds

/** The one update notification: shown only when the user has something to do. */
internal object AppUpdateNotifier {

    /** Android wants the user to confirm; [confirm] is the prompt it handed over. */
    fun confirm(context: Context, confirm: Intent, versionName: String) =
        notify(context, "Update ready", "Tap to install version $versionName", confirm)

    /** An automatic check found a version but Android does not let this app install apps yet. */
    fun available(context: Context, versionName: String) {
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
        notify(context, "Version $versionName is available", "To install it, open Settings > App updates", open)
    }

    fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(NotificationIds.UPDATE_AVAILABLE)
    }

    private fun notify(context: Context, title: String, text: String, tapIntent: Intent) {
        val tap = PendingIntent.getActivity(
            context, 0, tapIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, NotificationChannelIds.UPDATES)
            .setSmallIcon(R.drawable.ic_radar)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build()
        context.getSystemService(NotificationManager::class.java)
            ?.notify(NotificationIds.UPDATE_AVAILABLE, notification)
    }
}
