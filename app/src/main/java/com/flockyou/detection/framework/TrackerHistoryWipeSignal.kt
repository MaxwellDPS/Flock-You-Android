package com.flockyou.detection.framework

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat

/**
 * "The tracker sighting history was wiped", told to every process of the app.
 *
 * Tracker sightings live in two processes: the BLE handler's ledger and its table in `:scanning`
 * (service/BleTrackerPersistence.kt), and the Flipper Zero link's address tracker and
 * unwanted-tracking detector in the main process (scanner/flipper/FlipperDetectionAdapter.kt).
 * A wipe can start in either process (quick wipe from the settings screen, the tile or its
 * confirmation; screen-lock purge; ephemeral mode; the trackers toggle going off), so the
 * holder of each copy listens for this broadcast instead of every wipe path knowing every
 * holder. The nuke needs no signal: it ends every process of the app.
 *
 * The broadcast is limited to this package and the receiver is registered not exported, so no
 * other app can send or see it. It carries no data.
 */
object TrackerHistoryWipeSignal {
    const val ACTION = "com.flockyou.action.TRACKER_HISTORY_WIPED"

    /** Tell every process of the app. Never throws: a wipe must not fail on the signal. */
    fun announce(context: Context) {
        try {
            context.sendBroadcast(Intent(ACTION).setPackage(context.packageName))
        } catch (_: Exception) {
            // Not deliverable (e.g. no Android runtime in a JVM test): the holders in this
            // process are cleared by their own wipe paths as well
        }
    }

    /**
     * Run [onWipe] whenever a wipe is announced, in this process, for as long as the process
     * lives. Returns the receiver, or null when it could not be registered (JVM tests).
     */
    fun register(context: Context, onWipe: () -> Unit): BroadcastReceiver? = try {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                if (intent?.action == ACTION) onWipe()
            }
        }
        ContextCompat.registerReceiver(
            context.applicationContext ?: context,
            receiver,
            IntentFilter(ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        receiver
    } catch (_: Exception) {
        null
    }
}
