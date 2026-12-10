package com.flockyou.surface

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import androidx.annotation.RequiresApi
import com.flockyou.R
import com.flockyou.service.ScanningServiceState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Shared plumbing of the two status tiles. Both are "active" tiles
 * (android.service.quicksettings.ACTIVE_TILE): the system does not bind them every time the
 * shade opens; [SurfaceUpdater] calls requestListeningState when the state changes and the
 * tile redraws in onStartListening. They run in the `:scanning` process, next to the state.
 */
@RequiresApi(Build.VERSION_CODES.N)
abstract class SurfaceTileService : TileService() {

    protected val tileScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Icon when the tile may say what it is. */
    protected abstract val iconRes: Int

    protected abstract fun stateFor(snapshot: SurfaceSnapshot, privacy: SurfacePrivacy): TileUiState

    override fun onCreate() {
        super.onCreate()
        SurfaceUpdater.ensureStarted(applicationContext)
    }

    override fun onStartListening() {
        super.onStartListening()
        refresh()
    }

    override fun onTileAdded() {
        super.onTileAdded()
        refresh()
    }

    protected fun refresh() {
        tileScope.launch {
            val privacy = SurfaceUpdater.loadContext(applicationContext).privacy
            apply(stateFor(SurfaceUpdater.snapshot(), privacy))
        }
    }

    protected fun apply(state: TileUiState) {
        val tile = qsTile ?: return
        tile.state = if (state.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.icon = Icon.createWithResource(this, if (state.neutralIcon) R.drawable.ic_surface_neutral else iconRes)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.label = state.label
            tile.subtitle = state.subtitle
        } else {
            tile.label = state.legacyLabel
        }
        tile.contentDescription = "${state.label}: ${state.subtitle}"
        tile.updateTile()
    }

    /** Launch [intent] and close the shade (PendingIntent form is mandatory on Android 14). */
    @Suppress("DEPRECATION")
    @SuppressLint("StartActivityAndCollapseDeprecated")
    protected fun launchAndCollapse(intent: Intent, pendingIntent: PendingIntent) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startActivityAndCollapse(pendingIntent)
            } else {
                startActivityAndCollapse(intent)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not launch from tile", e)
        }
    }

    override fun onDestroy() {
        tileScope.cancel()
        super.onDestroy()
    }

    protected companion object {
        const val TAG = "SurfaceTileService"
    }
}

/** Starts / stops scanning. */
@RequiresApi(Build.VERSION_CODES.N)
class ScanToggleTileService : SurfaceTileService() {

    override val iconRes: Int = R.drawable.ic_radar

    override fun stateFor(snapshot: SurfaceSnapshot, privacy: SurfacePrivacy): TileUiState =
        TileStateLogic.scanTile(snapshot.scanning, privacy)

    override fun onClick() {
        super.onClick()
        val scanning = ScanningServiceState.isScanning.value
        when (TileStateLogic.onScanTileClick(scanning, deviceLocked = isLocked)) {
            ScanTileAction.STOP -> stopScanning()
            ScanTileAction.UNLOCK_THEN_STOP -> unlockAndRun { stopScanning() }
            ScanTileAction.START -> startScanning()
            ScanTileAction.UNLOCK_THEN_START -> unlockAndRun { startScanning() }
        }
    }

    private fun stopScanning() {
        // Re-check: the state may have changed while the keyguard was up
        if (ScanningServiceState.isScanning.value) {
            ScanningServiceState.forceStop(applicationContext)
        }
        refresh()
        SurfaceUpdater.requestUpdate(applicationContext)
    }

    /** See [ScanControlActivity] for why starting goes through an activity. */
    private fun startScanning() {
        launchAndCollapse(ScanControlActivity.intent(this), SurfaceViews.startScanIntent(this))
    }
}

/** Shows the highest threat level of the recent window; a tap opens the app. */
@RequiresApi(Build.VERSION_CODES.N)
class ThreatStatusTileService : SurfaceTileService() {

    override val iconRes: Int = R.drawable.ic_shield

    override fun stateFor(snapshot: SurfaceSnapshot, privacy: SurfacePrivacy): TileUiState =
        TileStateLogic.statusTile(snapshot, privacy)

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, com.flockyou.MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        launchAndCollapse(
            intent,
            SurfaceViews.openAppIntent(this, detectionId = null, requestCode = SurfaceViews.REQUEST_OPEN_FROM_TILE)
        )
    }
}
