package com.flockyou.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import com.flockyou.config.OemFeatureFlags
import com.flockyou.scanner.flipper.FlipperLinkService
import com.flockyou.scanner.flipper.FlipperSettingsRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The scanning service's hold on the Flipper link of the main process
 * ([FlipperLinkService]): bound while scanning runs and the Flipper integration is on, so
 * Flipper scanning does not end when the system reclaims the app's screens.
 */
private const val TAG = "FlipperLinkBinding"

/** True when the link must be held. Pure, for tests. */
internal fun flipperLinkWanted(flipperEnabled: Boolean, scanning: Boolean, featureEnabled: Boolean): Boolean =
    featureEnabled && flipperEnabled && scanning

/** Process-local binding state of the scanning service. */
internal object FlipperLinkRuntime {
    var collectorJob: Job? = null
    var bound = false
    val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            Log.i(TAG, "Flipper link service connected")
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            // The main process died. The binding stays and BIND_AUTO_CREATE recreates it.
            Log.w(TAG, "Flipper link service disconnected; the system will recreate it")
        }
    }
}

/** Follows the Flipper integration switch and the scanning state. Started with the settings collectors. */
internal fun ScanningService.startFlipperLinkCollector() {
    if (!OemFeatureFlags.FLIPPER_ZERO_ENABLED) return
    FlipperLinkRuntime.collectorJob?.cancel()
    val repository = FlipperSettingsRepository(applicationContext)
    FlipperLinkRuntime.collectorJob = serviceScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
        val self = coroutineContext[Job]
        try {
            combine(repository.settings.map { it.flipperEnabled }, ScanningServiceState.isScanning) { enabled, scanning ->
                flipperLinkWanted(enabled, scanning, OemFeatureFlags.FLIPPER_ZERO_ENABLED)
            }.distinctUntilChanged().collect { wanted -> applyFlipperLinkWanted(wanted) }
        } finally {
            // A collector that was replaced must not release what its successor holds
            synchronized(FlipperLinkRuntime) {
                if (FlipperLinkRuntime.collectorJob === self) applyFlipperLinkWanted(false)
            }
        }
    }.also { it.start() }
}

private fun ScanningService.applyFlipperLinkWanted(wanted: Boolean): Unit = synchronized(FlipperLinkRuntime) {
    if (wanted == FlipperLinkRuntime.bound) return
    val context: Context = applicationContext
    if (wanted) {
        try {
            FlipperLinkRuntime.bound = context.bindService(
                Intent(context, FlipperLinkService::class.java),
                FlipperLinkRuntime.connection,
                Context.BIND_AUTO_CREATE
            )
            if (!FlipperLinkRuntime.bound) {
                Log.w(TAG, "Could not bind the Flipper link service")
                // bindService() returning false still leaves a connection to release
                try { context.unbindService(FlipperLinkRuntime.connection) } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            Log.w(TAG, "Binding the Flipper link service failed: ${e.message}")
            FlipperLinkRuntime.bound = false
        }
    } else {
        try {
            context.unbindService(FlipperLinkRuntime.connection)
        } catch (e: Exception) {
            Log.w(TAG, "Releasing the Flipper link service failed: ${e.message}")
        }
        FlipperLinkRuntime.bound = false
    }
}
