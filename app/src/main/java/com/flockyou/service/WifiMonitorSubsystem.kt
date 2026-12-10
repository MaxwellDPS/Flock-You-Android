package com.flockyou.service

import android.util.Log
import com.flockyou.capture.CaptureContexts
import com.flockyou.capture.CaptureWifiAp
import com.flockyou.capture.ReplayWifiScanResults
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.model.MatchedPatterns
import com.flockyou.detection.handler.WifiDetectionContext
import com.flockyou.scanner.monitor.DeauthFlood
import com.flockyou.scanner.monitor.DeauthFloodDetector
import com.flockyou.scanner.monitor.MonitorBatch
import com.flockyou.scanner.monitor.MonitorHealth
import com.flockyou.scanner.monitor.MonitorStation
import com.flockyou.scanner.monitor.WifiMonitorModeScanner
import com.flockyou.scanner.monitor.WifiMonitorState
import com.flockyou.util.CopyText
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * WiFi monitor-mode capture in the scanning service (OEM images with the sniffer daemon,
 * `docs/WIFI_MONITOR_DAEMON.md`). Receive-only.
 *
 * What a batch feeds:
 * - access points go through the same path as a platform scan ([processWifiResults]), so
 *   every WiFi rule, the rogue-AP monitor, user rules and the capture recorder see them;
 * - deauthentication floods are reported through `RogueWifiMonitor.reportAnomaly`, which
 *   until now could only infer them from the phone's own disconnects;
 * - the raw-frame detectors (karma responder, beacon inconsistency, RTS/CTS flood, probe
 *   requests for surveillance networks, drone Remote ID) run in [processRawFrameFindings];
 * - stations (devices that are not access points) with a vendor address are checked against
 *   the WiFi OUI signatures. Stations with a private (rotating) address are counted and
 *   otherwise ignored: nothing is stored about them.
 *
 * While capture runs the chip is in monitor mode: [WifiMonitorGate.ownsRadio] makes
 * `WifiScanController` hold back platform scans, which could not succeed.
 */

/** Read by `WifiScanController`: monitor-mode capture has the WiFi radio. */
internal object WifiMonitorGate {
    @Volatile var ownsRadio: Boolean = false

    /**
     * Capture stays stopped until this wall-clock time: the daemon serves one client and
     * cannot send while it streams, so the presence check (`ActiveConfirmController`) needs
     * the connection for a moment. A deadline, not a switch: capture comes back by itself
     * even if the holder never lets go.
     */
    @Volatile var heldForActionUntilMs: Long = 0L

    const val ACTION_HOLD_MAX_MS = 30_000L

    fun isHeldForAction(nowMs: Long = System.currentTimeMillis()): Boolean =
        nowMs < heldForActionUntilMs && heldForActionUntilMs - nowMs <= ACTION_HOLD_MAX_MS
}

/** Text of the pattern line added to a detection that came from a station sighting. */
internal const val MONITOR_STATION_PATTERN = "Seen as a WiFi client device (monitor mode)"

private const val MONITOR_TAG = "WifiMonitorSubsystem"

/** Start or stop capture to match the user's switch, the WiFi switch and the scan state. */
internal fun ScanningService.updateWifiMonitorCapture(
    settings: com.flockyou.data.DetectionSettings
): Unit = synchronized(WifiMonitorGate) {
    // Called from the settings collector and from the WiFi scan loop: one at a time
    if (!OemFeatureFlags.WIFI_MONITOR_ENABLED) return
    // The presence check has the daemon for a moment; the WiFi scan loop calls this again
    if (WifiMonitorGate.isHeldForAction()) return
    val wanted = settings.enableWifiMonitorMode &&
        ScanningServiceState.currentSettings.value.enableWifi &&
        ScanningServiceState.isScanning.value
    if (!wanted) {
        stopWifiMonitorCapture()
        return
    }
    if (wifiMonitorScanner?.isRunning == true) return

    val scanner = WifiMonitorModeScanner().also { wifiMonitorScanner = it }
    val deauthDetector = DeauthFloodDetector()
    wifiMonitorJob?.cancel()
    wifiMonitorJob = serviceScope.launch {
        launch {
            var wasCapturing = false
            scanner.state.collect { state ->
                val capturing = state is WifiMonitorState.Capturing
                WifiMonitorGate.ownsRadio = capturing
                ScanningServiceState.wifiMonitorStatus.value = when (state) {
                    WifiMonitorState.Idle, WifiMonitorState.Connecting -> SubsystemStatus.Idle
                    is WifiMonitorState.Capturing -> SubsystemStatus.Active
                    is WifiMonitorState.Unavailable -> SubsystemStatus.Error(
                        if (state.health == MonitorHealth.RECONNECTING) -4 else -1, state.reason
                    )
                }
                // Say why WiFi dropped (and that it is back) at once, not a scan cycle later
                if (capturing != wasCapturing) {
                    wasCapturing = capturing
                    refreshStatusNotification()
                }
            }
        }
        scanner.batches.collect { batch ->
            try {
                processWifiMonitorBatch(batch, deauthDetector)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(MONITOR_TAG, "Error processing monitor batch", e)
            }
        }
    }
    scanner.start()
    Log.i(MONITOR_TAG, "WiFi monitor-mode capture requested")
}

internal fun ScanningService.stopWifiMonitorCapture(): Unit = synchronized(WifiMonitorGate) {
    wifiMonitorJob?.cancel()
    wifiMonitorJob = null
    wifiMonitorScanner?.stop()
    wifiMonitorScanner = null
    val wasCapturing = WifiMonitorGate.ownsRadio
    WifiMonitorGate.ownsRadio = false
    ScanningServiceState.wifiMonitorStatus.value = SubsystemStatus.Idle
    // The state collector was cancelled above, so the notice is taken down here
    if (wasCapturing) refreshStatusNotification()
}

/**
 * Stops capture and keeps it stopped for the presence check. Returns whether capture had a
 * scanner (running or trying to connect). Always paired with
 * [releaseWifiMonitorCaptureAfterAction] in a `finally`.
 */
internal fun ScanningService.holdWifiMonitorCaptureForAction(): Boolean = synchronized(WifiMonitorGate) {
    WifiMonitorGate.heldForActionUntilMs = System.currentTimeMillis() + WifiMonitorGate.ACTION_HOLD_MAX_MS
    val hadScanner = wifiMonitorScanner != null
    stopWifiMonitorCapture()
    hadScanner
}

/** Takes the hold only when capture has no connection of its own; false = leave the daemon alone. */
internal fun ScanningService.tryHoldIdleWifiMonitorDaemon(): Boolean = synchronized(WifiMonitorGate) {
    if (wifiMonitorScanner != null) return false
    WifiMonitorGate.heldForActionUntilMs = System.currentTimeMillis() + WifiMonitorGate.ACTION_HOLD_MAX_MS
    true
}

/** Ends the hold and lets capture resume at once if its switch is still on. */
internal fun ScanningService.releaseWifiMonitorCaptureAfterAction() {
    WifiMonitorGate.heldForActionUntilMs = 0L
    try {
        updateWifiMonitorCapture(currentDetectionSettings)
    } catch (e: Exception) {
        // The WiFi scan loop calls updateWifiMonitorCapture again on its next pass
        Log.e(MONITOR_TAG, "Could not resume monitor capture after a presence check", e)
    }
}

private suspend fun ScanningService.processWifiMonitorBatch(batch: MonitorBatch, deauthDetector: DeauthFloodDetector) {
    if (!ScanningServiceState.currentSettings.value.enableWifi) return
    val now = System.currentTimeMillis()

    // A batch counts as a successful WiFi scan for the stats and the health watchdog
    ScanningServiceState.wifiStatus.value = SubsystemStatus.Active
    ScanningServiceState.scanStats.update {
        it.copy(successfulWifiScans = it.successfulWifiScans + 1, lastWifiSuccessTime = now)
    }
    detectorCallbackImpl.onScanSuccess(DetectorHealthStatus.DETECTOR_WIFI)

    // Where each address was last heard, for the presence check (memory only)
    batch.accessPoints.forEach { WifiChannelMemory.note(it.bssid, it.frequencyMhz) }
    batch.stations.forEach { station ->
        if (!station.randomized) station.frequencyMhz?.let { WifiChannelMemory.note(station.mac, it) }
    }

    val aps = batch.accessPoints.map { toCaptureAp(it.ssid, it.bssid, it.frequencyMhz, it.signalDbm, it.capabilities, it.hidden) }
    val results = aps.mapNotNull { ReplayWifiScanResults.create(it) }
    if (results.isNotEmpty()) processWifiResults(results)

    val ssidByBssid = batch.accessPoints.associate { it.bssid to it.ssid }
    for (flood in deauthDetector.onBursts(batch.deauthBursts, now)) {
        reportDeauthFlood(flood, ssidByBssid[flood.bssid]?.takeIf { it.isNotEmpty() })
    }
    // Karma, beacon inconsistency, RTS/CTS flood, probe matches, Remote ID (WifiRawFrameDetections.kt)
    processRawFrameFindings(batch)

    if (com.flockyou.capture.CaptureTaps.replayActive) return
    processMonitorStations(batch.stations, batch.accessPoints.size)
}

/** A missing signal reading is stored as 0 = unknown (`WifiRssi`), never as a value. */
private fun toCaptureAp(ssid: String, bssid: String, frequency: Int, signal: Int?, capabilities: String, hidden: Boolean) =
    CaptureWifiAp(ssid, bssid, frequency, WifiRssi.storedValue(signal), capabilities, hidden)

private fun ScanningService.reportDeauthFlood(flood: DeauthFlood, ssid: String?) {
    val monitor = rogueWifiMonitor ?: return
    val frames = CopyText.count(flood.frames, "deauthentication frame")
    val factors = buildList {
        add("$frames in ${DeauthFloodDetector.WINDOW_MS / 1000} seconds, retransmissions not counted")
        if (flood.broadcastFrames > 0) add("${flood.broadcastFrames} addressed to every device on the network")
        if (flood.targets > 0) add("${CopyText.count(flood.targets, "device")} targeted individually")
        if (flood.reasonCodes.isNotEmpty()) add("Reason codes: ${flood.reasonCodes.sorted().joinToString()}")
        add("Seen directly in raw frames (monitor mode)")
    }
    monitor.reportAnomaly(
        type = RogueWifiMonitor.WifiAnomalyType.DEAUTH_ATTACK,
        description = "Deauthentication flood against ${ssid ?: "a nearby network"}",
        technicalDetails = "$frames for BSSID ${flood.bssid} within " +
            "${DeauthFloodDetector.WINDOW_MS / 1000} seconds. Devices are being forced off this " +
            "network, which is how they get pushed onto a rogue access point or made to repeat " +
            "their handshake.",
        ssid = ssid,
        bssid = flood.bssid,
        rssi = flood.signalDbm,
        confidence = if (flood.high) RogueWifiMonitor.AnomalyConfidence.HIGH else RogueWifiMonitor.AnomalyConfidence.MEDIUM,
        contributingFactors = factors
    )
}

/**
 * OUI signature check for stations. Only vendor addresses: a private address says nothing
 * about the maker, and storing rows for every phone walking past is not what the app is for.
 */
private suspend fun ScanningService.processMonitorStations(stations: List<MonitorStation>, nearbyApCount: Int) {
    val location = currentLocation
    for (station in stations) {
        if (station.randomized) continue
        val frequency = station.frequencyMhz ?: 0
        val match = wifiDetectionHandler.handlePatternMatching(
            WifiDetectionContext(
                ssid = "",
                bssid = station.mac,
                rssi = WifiRssi.storedValue(station.signalDbm),
                frequency = frequency,
                channel = CaptureContexts.frequencyToChannel(frequency),
                capabilities = "",
                // Not a hidden network: a station has no network name at all
                isHidden = false,
                latitude = location?.latitude,
                longitude = location?.longitude
            ),
            nearbyApCount
        ) ?: continue
        match.enrichedData?.let { enrichedDataCache.putWifiSsidMatch(match.detection.id, it) }
        handleDetection(
            match.detection.copy(
                matchedPatterns = MatchedPatterns.merge(
                    match.detection.matchedPatterns, MatchedPatterns.toJson(listOf(MONITOR_STATION_PATTERN))
                )
            )
        )
    }
}
