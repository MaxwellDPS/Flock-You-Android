package com.flockyou.service

import android.os.SystemClock
import android.util.Log
import com.flockyou.adsb.decode.GeoPoint
import com.flockyou.adsb.live.AdsbLiveSnapshot
import com.flockyou.adsb.live.AdsbPipeline
import com.flockyou.adsb.live.AdsbReceiverState
import com.flockyou.adsb.source.AdsbMessageSource
import com.flockyou.adsb.source.AdsbSources
import com.flockyou.adsb.source.DemoAdsbSource
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.AdsbSettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The aircraft receiver in the scanning service (docs/ADSB_RECEIVER.md): follows its settings,
 * runs a message source into the tracker, and publishes a snapshot once a second
 * (ScanningServiceState.adsbLive, sent to the UI as MSG_ADSB_DATA). Aircraft are live state in
 * memory only. Only an aircraft flagged by the surveillance-aircraft rules becomes a detection
 * row (AdsbDetections.kt, phase 4).
 *
 * Sources: the RTL-SDR USB driver is phase 2 and not in this build
 * ([AdsbSources.USB_DRIVER_AVAILABLE]); until then the only source is the developer's demo
 * traffic. With the receiver switched on and no source, the state is "No receiver attached".
 */
private const val ADSB_TAG = "AdsbSubsystem"
private const val SNAPSHOT_INTERVAL_MS = 1_000L
/** How long the demo waits for the phone's position before it uses [DEMO_FALLBACK_CENTRE]. */
private const val DEMO_LOCATION_WAIT_MS = 10_000L
private val DEMO_FALLBACK_CENTRE = GeoPoint(0.0, 0.0)

/** The service is one per process; this keeps the receiver state out of ScanningService.kt. */
private object AdsbRuntime {
    var collectorJob: Job? = null
    var workerJob: Job? = null
}

/** What the settings ask for; a change restarts the worker. */
private data class AdsbWants(val demo: Boolean, val restartRequest: Int)

/** Follow the receiver settings and the scanning state. */
internal fun ScanningService.startAdsbCollector() {
    if (!OemFeatureFlags.ADSB_ENABLED) return
    AdsbRuntime.collectorJob?.cancel()
    val repository = AdsbSettingsRepository(applicationContext)
    AdsbRuntime.collectorJob = serviceScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
        val self = coroutineContext[Job]
        try {
            combine(repository.settings, ScanningServiceState.isScanning) { settings, scanning ->
                if (!settings.enabled || !scanning) null else AdsbWants(settings.demoTraffic, settings.restartRequest)
            }.distinctUntilChanged().collect { applyAdsbWants(it) }
        } finally {
            // A collector that was replaced must not stop what its successor started
            synchronized(AdsbRuntime) { if (AdsbRuntime.collectorJob === self) stopAdsb() }
        }
    }.also { it.start() }
}

private fun ScanningService.applyAdsbWants(wants: AdsbWants?): Unit = synchronized(AdsbRuntime) {
    stopAdsb()
    if (wants == null) return
    AdsbRuntime.workerJob = serviceScope.launch(Dispatchers.Default) { runAdsb(wants) }
}

private fun ScanningService.stopAdsb(): Unit = synchronized(AdsbRuntime) {
    AdsbRuntime.workerJob?.cancel()
    AdsbRuntime.workerJob = null
    // Rule state holds phone fixes next to aircraft positions: not kept past the receiver
    AircraftDetectionState.clear()
    publishAdsb(AdsbLiveSnapshot(atWallMs = System.currentTimeMillis()))
}

private fun ScanningService.publishAdsb(snapshot: AdsbLiveSnapshot) {
    ScanningServiceState.adsbLive.value = snapshot
    broadcastAdsbData()
}

private suspend fun ScanningService.runAdsb(wants: AdsbWants) {
    val source: AdsbMessageSource? = when {
        wants.demo -> DemoAdsbSource(centre = { demoCentre() })
        // Phase 2: the RTL-SDR source goes here, with its attach and permission states
        else -> null
    }
    if (source == null) {
        publishAdsb(AdsbLiveSnapshot(state = AdsbReceiverState.NO_RECEIVER, atWallMs = System.currentTimeMillis()))
        return
    }
    val pipeline = AdsbPipeline()
    val since = System.currentTimeMillis()
    fun snapshot(state: AdsbReceiverState, error: String? = null) = pipeline.snapshot(
        state = state, source = source.kind, steadyMs = SystemClock.elapsedRealtime(),
        wallMs = System.currentTimeMillis(), receivingSinceWallMs = since.takeIf { state == AdsbReceiverState.RECEIVING },
        errorText = error
    )
    try {
        if (wants.demo) awaitDemoLocation()
        coroutineScope {
            val publisher = launch {
                while (isActive) {
                    pipeline.setReceiverPosition(currentLocation?.let { GeoPoint(it.latitude, it.longitude) })
                    // Surveillance-aircraft rules (AdsbDetections.kt) mark the flagged aircraft
                    publishAdsb(evaluateSurveillanceAircraft(snapshot(AdsbReceiverState.RECEIVING)))
                    delay(SNAPSHOT_INTERVAL_MS)
                }
            }
            try {
                source.run { message, repaired -> pipeline.onMessage(message, repaired, SystemClock.elapsedRealtime()) }
            } finally {
                publisher.cancel()
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(ADSB_TAG, "Aircraft receiver stopped: ${e.javaClass.simpleName}")
        publishAdsb(snapshot(AdsbReceiverState.ERROR, e.message ?: e.javaClass.simpleName))
    }
}

private suspend fun ScanningService.awaitDemoLocation() {
    val deadline = SystemClock.elapsedRealtime() + DEMO_LOCATION_WAIT_MS
    while (currentLocation == null && SystemClock.elapsedRealtime() < deadline) delay(500)
}

/** Demo traffic is drawn around the phone so it is on screen; the position is not kept. */
private fun ScanningService.demoCentre(): GeoPoint =
    currentLocation?.let { GeoPoint(it.latitude, it.longitude) } ?: DEMO_FALLBACK_CENTRE
