package com.flockyou.surface

import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.TileService
import android.util.Log
import com.flockyou.data.SecuritySettingsRepository
import com.flockyou.data.SurfaceSettings
import com.flockyou.data.SurfaceSettingsRepository
import com.flockyou.data.model.Detection
import com.flockyou.service.ScanningServiceState
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface SurfaceEntryPoint {
    fun surfaceSettingsRepository(): SurfaceSettingsRepository
    fun securitySettingsRepository(): SecuritySettingsRepository
}

/** Settings the surfaces and the alert notifications depend on, as last read. */
data class SurfaceContext(
    val settings: SurfaceSettings,
    val appLockEnabled: Boolean
) {
    val privacy: SurfacePrivacy get() = SurfacePrivacy.from(settings, appLockEnabled)
}

/**
 * Keeps the widget and the Quick Settings tiles in step with the scanner.
 *
 * Lives in the `:scanning` process: that is where the scanning state
 * ([ScanningServiceState]) and new detections are, and the widget provider, the tile services
 * and the surface receivers are declared in that process too, so nothing has to cross the IPC
 * boundary. Other processes use [SurfaceSignals] to ask for a refresh or a wipe.
 *
 * The recent-detection window is memory only. A fresh `:scanning` process starts with an
 * empty window.
 */
object SurfaceUpdater {
    private const val TAG = "SurfaceUpdater"

    /** At most one widget / tile refresh per this interval. */
    private const val MIN_UPDATE_INTERVAL_MS = 1_500L

    /** Refresh while the window holds detections, so "5 min ago" stays true. */
    private const val AGEING_REFRESH_MS = 60_000L

    private val window = RecentDetectionWindow()
    private val throttle = UpdateThrottle(MIN_UPDATE_INTERVAL_MS)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val started = AtomicBoolean(false)

    @Volatile
    private var cached: SurfaceContext? = null

    /**
     * Set by the running ScanningService: pushes detection changes made outside the scan loop
     * (notification actions) to its IPC clients.
     */
    @Volatile
    var onDetectionStoreChanged: (() -> Unit)? = null

    private var ageingRunnable: Runnable? = null

    private fun entryPoint(context: Context): SurfaceEntryPoint =
        EntryPointAccessors.fromApplication(context.applicationContext, SurfaceEntryPoint::class.java)

    /** Start following the scanning state and the settings. Idempotent. */
    fun ensureStarted(context: Context) {
        if (!started.compareAndSet(false, true)) return
        val app = context.applicationContext
        scope.launch {
            ScanningServiceState.isScanning.collect { requestUpdate(app) }
        }
        scope.launch {
            try {
                val entryPoint = entryPoint(app)
                combine(
                    entryPoint.surfaceSettingsRepository().settings,
                    entryPoint.securitySettingsRepository().settings
                ) { surface, security -> SurfaceContext(surface, security.appLockEnabled) }
                    .distinctUntilChanged()
                    .collect {
                        cached = it
                        requestUpdate(app)
                    }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Settings collection failed", e)
            }
        }
    }

    /** Settings as last read, or null before the first read. */
    fun cachedContext(): SurfaceContext? = cached

    /** Settings, read from the store if nothing is cached yet. Never throws. */
    suspend fun loadContext(context: Context): SurfaceContext {
        cached?.let { return it }
        return try {
            val entryPoint = entryPoint(context)
            SurfaceContext(
                settings = entryPoint.surfaceSettingsRepository().settings.first(),
                appLockEnabled = entryPoint.securitySettingsRepository().settings.first().appLockEnabled
            ).also { cached = it }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Unreadable settings: reveal nothing
            Log.w(TAG, "Could not read surface settings: ${e.message}")
            SurfaceContext(SurfaceSettings(discreetSurfaces = true, discreetAlerts = true), appLockEnabled = false)
        }
    }

    fun snapshot(nowMs: Long = System.currentTimeMillis()): SurfaceSnapshot =
        window.snapshot(ScanningServiceState.isScanning.value, nowMs)

    /** A detection the user should know about was stored (new, or escalated). */
    fun onDetection(context: Context, detection: Detection) {
        val now = System.currentTimeMillis()
        window.record(
            RecentDetection(
                id = detection.id,
                timestampMs = now,
                level = detection.threatLevel,
                label = detection.deviceType.displayName
            ),
            now
        )
        requestUpdate(context)
    }

    /** The user reviewed a detection or marked it a false positive. */
    fun onDetectionResolved(context: Context, detectionId: String) {
        if (window.remove(detectionId)) requestUpdate(context)
    }

    /** Detection history was purged (quick wipe, screen-lock purge, clear history). */
    fun onHistoryCleared(context: Context) {
        window.clear()
        requestUpdate(context)
    }

    /** Emergency wipe: forget everything and blank the surfaces at once, without throttling. */
    fun wipe(context: Context) {
        window.clear()
        cached = null
        SurfaceViews.pushBlank(context)
        requestTileRefresh(context)
    }

    /** Throttled refresh of every widget and tile. Safe from any thread. */
    fun requestUpdate(context: Context) {
        val app = context.applicationContext
        val delayMs = throttle.request(System.currentTimeMillis()) ?: return
        handler.postDelayed({
            throttle.onRun(System.currentTimeMillis())
            scope.launch { renderNow(app) }
        }, delayMs)
    }

    /** Render immediately (widget provider callbacks: the launcher is waiting for views). */
    suspend fun renderNow(context: Context) {
        val app = context.applicationContext
        try {
            val surfaceContext = loadContext(app)
            val now = System.currentTimeMillis()
            SurfaceViews.pushAll(app, WidgetStateMapper.map(snapshot(now), surfaceContext.privacy, now))
            requestTileRefresh(app)
            scheduleAgeingRefresh(app, now)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Surface update failed", e)
        }
    }

    private fun scheduleAgeingRefresh(context: Context, nowMs: Long) {
        handler.post {
            ageingRunnable?.let { handler.removeCallbacks(it) }
            val untilExpiry = window.millisUntilNextExpiry(nowMs) ?: return@post
            val runnable = Runnable { requestUpdate(context) }
            ageingRunnable = runnable
            handler.postDelayed(runnable, minOf(untilExpiry, AGEING_REFRESH_MS))
        }
    }

    /** Active tiles only refresh when asked to. */
    fun requestTileRefresh(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        for (tile in listOf(ScanToggleTileService::class.java, ThreatStatusTileService::class.java)) {
            try {
                TileService.requestListeningState(context, ComponentName(context, tile))
            } catch (e: Exception) {
                // Tile not added by the user, or the system refused: nothing to refresh
                Log.d(TAG, "Tile refresh skipped for ${tile.simpleName}: ${e.message}")
            }
        }
    }
}
