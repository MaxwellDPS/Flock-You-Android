package com.flockyou.scanner.flipper

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.util.Log
import com.flockyou.config.OemFeatureFlags
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Keeps the Flipper Zero link alive without the app's screens.
 *
 * The link ([FlipperScannerManager]) lives in the main process and was only ever started by a
 * screen's ViewModel, so Flipper scanning ended whenever the system reclaimed the main process
 * while the scanning service (its own process, a foreground service) carried on. The scanning
 * service binds this service while it is scanning and the Flipper integration is switched on
 * (service/FlipperLinkBinding.kt). A bound service of a foreground-service client gives this
 * process that client's standing, and BIND_AUTO_CREATE brings the process and this service
 * back if it is killed all the same; [onCreate] then starts the link again, which reconnects
 * as far as the user's auto-connect switches allow.
 *
 * Nothing is exported and no data crosses this binding: detections go to the scanning service
 * through [FlipperDetectionIngest].
 */
@AndroidEntryPoint
class FlipperLinkService : Service() {

    @Inject lateinit var flipperScannerManager: FlipperScannerManager

    private val binder = Binder()

    override fun onCreate() {
        super.onCreate()
        if (!OemFeatureFlags.FLIPPER_ZERO_ENABLED) return
        Log.i(TAG, "Flipper link held by the scanning service")
        // Does nothing while the integration switch is off or a connection already exists
        flipperScannerManager.start()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    // Not stopped in onDestroy: the screens may still be using the link, and the user's own
    // Disconnect / integration switch are what end it.

    private companion object {
        const val TAG = "FlipperLinkService"
    }
}
