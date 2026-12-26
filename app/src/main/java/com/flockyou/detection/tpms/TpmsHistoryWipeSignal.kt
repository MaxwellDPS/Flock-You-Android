package com.flockyou.detection.tpms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * "The tyre sensor history was wiped", told to every process of the app.
 *
 * [TpmsMonitor] keeps the sensors it heard in the memory of the UI process and saves them once a
 * minute, while a wipe can start in `:scanning` (screen-lock purge) or in a component that does not
 * hold the monitor (quick wipe tile). Deleting only the file would let the next save write the
 * history back. Separate from TrackerHistoryWipeSignal, which is also sent when the consumer
 * trackers switch goes off: that must not touch tyre sensors.
 *
 * Limited to this package, received by a receiver that is not exported, and carries no data.
 */
object TpmsHistoryWipeSignal {
    private const val TAG = "TpmsHistoryWipeSignal"
    const val ACTION = "com.flockyou.action.TPMS_HISTORY_WIPED"

    /** Throws when it cannot be sent, so that the purge reports the step as failed. */
    fun announce(context: Context) {
        context.sendBroadcast(Intent(ACTION).setPackage(context.packageName))
    }

    /** Run [onWipe] whenever a wipe is announced, for as long as the process lives. */
    fun register(context: Context, onWipe: () -> Unit) {
        try {
            ContextCompat.registerReceiver(
                context.applicationContext ?: context,
                object : BroadcastReceiver() {
                    override fun onReceive(c: Context?, intent: Intent?) {
                        if (intent?.action == ACTION) onWipe()
                    }
                },
                IntentFilter(ACTION),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        } catch (e: Exception) {
            Log.e(TAG, "Could not listen for tyre sensor wipes: ${e.message}")
        }
    }
}
