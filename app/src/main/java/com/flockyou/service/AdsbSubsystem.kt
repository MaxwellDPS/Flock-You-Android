package com.flockyou.service

import android.os.SystemClock
import android.util.Log
import com.flockyou.adsb.decode.GeoPoint
import com.flockyou.adsb.live.AdsbLiveSnapshot
import com.flockyou.adsb.live.AdsbPipeline
import com.flockyou.adsb.live.AdsbReceiverState
import com.flockyou.adsb.live.AdsbSourceKind
import com.flockyou.adsb.source.AdsbMessageSource
import com.flockyou.adsb.source.AdsbSources
import com.flockyou.adsb.source.DemoAdsbSource
import com.flockyou.adsb.source.RtlSdrUsbAccess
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
 * memory only; which aircraft were heard and when (no positions) is kept for the history list
 * (AdsbSightingRecording.kt). Only an aircraft flagged by the surveillance-aircraft rules becomes a detection
 * row (AdsbDetections.kt, phase 4).
 *
 * Sources: an RTL-SDR stick on USB (AdsbUsbReceiver.kt), when the driver is in this build
 * ([AdsbSources.USB_DRIVER_AVAILABLE]), or the developer's demo traffic, which replaces the
 * stick while it is on. Without a driver and without demo traffic the state is "No receiver
 * attached".
 */
private const val ADSB_TAG = "AdsbSubsystem"
private const val SNAPSHOT_INTERVAL_MS = 1_000L
/** How long the demo waits for the phone's position before it uses [DEMO_FALLBACK_CENTRE]. */
private const val DEMO_LOCATION_WAIT_MS = 10_000L
private val DEMO_FALLBACK_CENTRE = GeoPoint(0.0, 0.0)

/** The service is one per process; this keeps the receiver state out of ScanningService.kt. */
internal object AdsbRuntime {
    var collectorJob: Job? = null
    var workerJob: Job? = null
    /** USB access of the running USB receiver, for "Allow USB access"; null otherwise. */
    @Volatile var usbAccess: RtlSdrUsbAccess? = null
}

/** What the settings ask for; a change restarts the worker. */
internal data class AdsbWants(val demo: Boolean, val restartRequest: Int, val gainStep: Int)

/**
 * "Allow USB access" in the UI (MSG_ADSB_REQUEST_USB_PERMISSION): shows Android's USB
 * permission dialog for the attached stick. Does nothing unless the USB receiver is running
 * and waiting for permission.
 */
internal fun ScanningService.requestAdsbUsbPermission() {
    if (!OemFeatureFlags.ADSB_ENABLED) return
    val asked = AdsbRuntime.usbAccess?.requestPermission() ?: false
    Log.i(ADSB_TAG, if (asked) "USB permission requested for the aircraft receiver" else "No stick waiting for USB permission")
}

/** Follow the receiver settings and the scanning state. */
internal fun ScanningService.startAdsbCollector() {
    if (!OemFeatureFlags.ADSB_ENABLED) return
    AdsbRuntime.collectorJob?.cancel()
    val repository = AdsbSettingsRepository(applicationContext)
    AdsbRuntime.collectorJob = serviceScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
        val self = coroutineContext[Job]
        try {
            combine(repository.settings, ScanningServiceState.isScanning) { settings, scanning ->
                if (!settings.enabled || !scanning) null else AdsbWants(settings.demoTraffic, settings.restartRequest, settings.gainStep)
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
    // The end of the sightings being recorded
    flushAircraftSightings()
}

internal fun ScanningService.publishAdsb(snapshot: AdsbLiveSnapshot) {
    ScanningServiceState.adsbLive.value = snapshot
    broadcastAdsbData()
}

/** A snapshot with no aircraft, for the states before and between receiving. */
internal fun adsbStateSnapshot(state: AdsbReceiverState, source: AdsbSourceKind?, error: String? = null) =
    AdsbLiveSnapshot(state = state, source = source, errorText = error, atWallMs = System.currentTimeMillis())

private suspend fun ScanningService.runAdsb(wants: AdsbWants) {
    when {
        wants.demo -> {
            awaitDemoLocation()
            val source = DemoAdsbSource(centre = { demoCentre() })
            val pipeline = AdsbPipeline()
            runAdsbSource(source, pipeline)?.let { error ->
                publishAdsb(adsbSnapshot(pipeline, source, AdsbReceiverState.ERROR, null, error.message ?: error.javaClass.simpleName))
            }
        }
        AdsbSources.USB_DRIVER_AVAILABLE -> runAdsbUsbReceiver(wants)
        else -> publishAdsb(adsbStateSnapshot(AdsbReceiverState.NO_RECEIVER, null))
    }
}

internal fun adsbSnapshot(
    pipeline: AdsbPipeline,
    source: AdsbMessageSource,
    state: AdsbReceiverState,
    receivingSinceWallMs: Long?,
    error: String? = null,
) = pipeline.snapshot(
    state = state, source = source.kind, steadyMs = SystemClock.elapsedRealtime(),
    wallMs = System.currentTimeMillis(),
    receivingSinceWallMs = receivingSinceWallMs.takeIf { state == AdsbReceiverState.RECEIVING },
    errorText = error
)

/**
 * Runs [source] into [pipeline] and publishes a snapshot once a second until the source ends.
 * Returns the exception the source failed with, or null when it ended by itself; cancellation
 * is passed on.
 */
internal suspend fun ScanningService.runAdsbSource(source: AdsbMessageSource, pipeline: AdsbPipeline): Exception? {
    val since = System.currentTimeMillis()
    return try {
        coroutineScope {
            val publisher = launch {
                while (isActive) {
                    pipeline.setReceiverPosition(currentLocation?.let { GeoPoint(it.latitude, it.longitude) })
                    // Surveillance-aircraft rules (AdsbDetections.kt) mark the flagged aircraft
                    val evaluated = evaluateSurveillanceAircraft(adsbSnapshot(pipeline, source, AdsbReceiverState.RECEIVING, since))
                    publishAdsb(evaluated)
                    // The history of aircraft heard (AdsbSightingRecording.kt)
                    recordAircraftSightings(evaluated)
                    delay(SNAPSHOT_INTERVAL_MS)
                }
            }
            try {
                source.run { message, repaired -> pipeline.onMessage(message, repaired, SystemClock.elapsedRealtime()) }
            } finally {
                publisher.cancel()
            }
        }
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(ADSB_TAG, "Aircraft receiver stopped: ${e.javaClass.simpleName}: ${e.message}")
        e
    }
}

private suspend fun ScanningService.awaitDemoLocation() {
    val deadline = SystemClock.elapsedRealtime() + DEMO_LOCATION_WAIT_MS
    while (currentLocation == null && SystemClock.elapsedRealtime() < deadline) delay(500)
}

/** Demo traffic is drawn around the phone so it is on screen; the position is not kept. */
private fun ScanningService.demoCentre(): GeoPoint =
    currentLocation?.let { GeoPoint(it.latitude, it.longitude) } ?: DEMO_FALLBACK_CENTRE
