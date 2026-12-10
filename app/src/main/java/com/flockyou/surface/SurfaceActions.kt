package com.flockyou.surface

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.core.content.ContextCompat
import com.flockyou.MainActivity
import com.flockyou.service.ScanningService
import com.flockyou.service.ScanningServiceState

/**
 * Receiver for the surfaces, in the `:scanning` process. Not exported: the intents come from
 * this app's own PendingIntents (widget button) and from [SurfaceSignals].
 */
class SurfaceActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        SurfaceUpdater.ensureStarted(context)
        when (intent.action) {
            ACTION_STOP_SCAN -> {
                Log.i(TAG, "Stop requested from a surface")
                if (ScanningServiceState.isScanning.value) {
                    ScanningServiceState.forceStop(context.applicationContext)
                }
                SurfaceUpdater.requestUpdate(context)
            }
            ACTION_REFRESH -> SurfaceUpdater.requestUpdate(context)
            ACTION_WIPE -> SurfaceUpdater.wipe(context)
        }
    }

    companion object {
        private const val TAG = "SurfaceActionReceiver"
        const val ACTION_STOP_SCAN = "com.flockyou.surface.STOP_SCAN"
        const val ACTION_REFRESH = "com.flockyou.surface.REFRESH"
        const val ACTION_WIPE = "com.flockyou.surface.WIPE"
    }
}

/** Entry points for code that may run in the UI process. */
object SurfaceSignals {
    private const val TAG = "SurfaceSignals"

    /** Ask the `:scanning` process to redraw widget and tiles (e.g. a setting changed). */
    fun refresh(context: Context) = send(context, SurfaceActionReceiver.ACTION_REFRESH)

    /**
     * Emergency wipe / duress: blank the widget now, remove the detection alerts from the
     * shade (and from a paired watch, which mirrors them), and have the `:scanning` process
     * drop its recent-detection window. Called before the processes are killed. Never throws.
     */
    fun wipe(context: Context) {
        val app = context.applicationContext
        try {
            SurfaceViews.pushBlank(app)
        } catch (e: Exception) {
            Log.e(TAG, "Could not blank the widget", e)
        }
        try {
            val manager = app.getSystemService(NotificationManager::class.java)
            manager.activeNotifications
                .filter { it.notification.group == AlertChannels.GROUP_KEY }
                .forEach { manager.cancel(it.tag, it.id) }
        } catch (e: Exception) {
            Log.e(TAG, "Could not remove alert notifications", e)
        }
        send(app, SurfaceActionReceiver.ACTION_WIPE)
    }

    private fun send(context: Context, action: String) {
        try {
            context.sendBroadcast(
                Intent(context, SurfaceActionReceiver::class.java).setAction(action)
            )
        } catch (e: Exception) {
            Log.w(TAG, "Could not send $action: ${e.message}")
        }
    }
}

/**
 * Invisible trampoline that starts scanning for the widget button and the scan tile.
 *
 * The scanning service is a location / microphone foreground service. Android 12+ refuses to
 * start a foreground service from the background, and Android 14 additionally refuses those
 * two types unless the app is visible. A widget or tile tap is a user interaction, but the
 * app itself is still in the background at that moment; starting from a resumed activity is
 * the path that is allowed on every version. Not exported.
 */
class ScanControlActivity : Activity() {

    private var handled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handled = savedInstanceState?.getBoolean(KEY_HANDLED) ?: false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_HANDLED, handled)
    }

    override fun onResume() {
        super.onResume()
        if (!handled) {
            handled = true
            startScanning()
        }
        finish()
    }

    private fun startScanning() {
        val hasLocation = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasLocation) {
            // Nothing can be scanned yet: let the app walk the user through its permissions
            openApp()
            return
        }
        try {
            val intent = Intent(this, ScanningService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not start scanning from a surface", e)
            openApp()
        }
        SurfaceSignals.refresh(this)
    }

    private fun openApp() {
        try {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
        } catch (e: Exception) {
            Log.e(TAG, "Could not open the app", e)
        }
    }

    companion object {
        private const val TAG = "ScanControlActivity"
        private const val KEY_HANDLED = "handled"

        fun intent(context: Context): Intent = Intent(context, ScanControlActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }
}
