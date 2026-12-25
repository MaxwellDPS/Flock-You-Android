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
 *
 * When it runs: the user's switch only allows it. Capture enters by itself after WiFi has
 * been unconnected for 30 s and stays until the user switches WiFi on
 * (`WifiMonitorAutoPolicy`, `WifiMonitorAutoMode.kt`).
 */

/** Read by `WifiScanController`: monitor-mode capture has the WiFi radio. */
internal object WifiMonitorGate {
    val handover = MonitorRadioHandover()
    var ownsRadio: Boolean by handover::ownsRadio

    /**
     * Capture stays stopped until this wall-clock time: the daemon serves one client and
     * cannot send while it streams, so the presence check (`ActiveConfirmController`) needs
     * the connection for a moment. A deadline, not a switch: capture comes back by itself
     * even if the holder never lets go.
     */
    @Volatile var heldForActionUntilMs: Long = 0L

    /** The user asked for WiFi: the next stop sends `STOP wifi=on`. Cleared by that stop. */
    @Volatile var leavingForWifi: Boolean = false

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
    val switchedOn = settings.enableWifiMonitorMode &&
        ScanningServiceState.currentSettings.value.enableWifi &&
        ScanningServiceState.isScanning.value
    if (!switchedOn) {
        WifiMonitorAuto.stopWatching()
        stopWifiMonitorCapture()
        return
    }
    // The switch allows capture; whether it runs follows WiFi (WifiMonitorAutoMode.kt): only
    // while WiFi is not connected, and then until the user switches WiFi on. Without a
    // picture of WiFi the chip is left alone.
    val now = System.currentTimeMillis()
    val wanted = WifiMonitorAuto.ensureWatching(this, now) && WifiMonitorAuto.policy.wanted(now)
    if (!wanted) {
        stopWifiMonitorCapture()
        return
    }
    val running = wifiMonitorScanner
    if (running?.isRunning == true) {
        // A changed dwell needs a new START: stop here, the next call starts it again
        val channels = com.flockyou.scanner.monitor.MonitorCaptureChannels.frequencies(settings.wifiMonitorFixedMhz)
        if (running.request.dwellMs != settings.wifiMonitorDwellMs || running.request.frequenciesMhz != channels) {
            stopWifiMonitorCapture()
        }
        return
    }

    val scanner = WifiMonitorModeScanner(
        request = com.flockyou.scanner.monitor.MonitorCaptureRequest(
            frequenciesMhz = com.flockyou.scanner.monitor.MonitorCaptureChannels.frequencies(settings.wifiMonitorFixedMhz),
            dwellMs = settings.wifiMonitorDwellMs
        ),
        // Same test as WifiScanController: a platform scan needs WiFi on or "WiFi scanning" on
        platformScansPossible = {
            runCatching { wifiManager.isWifiEnabled || wifiManager.isScanAlwaysAvailable }.getOrDefault(true)
        }
    ).also { wifiMonitorScanner = it }
    val deauthDetector = DeauthFloodDetector()
    wifiMonitorJob?.cancel()
    wifiMonitorJob = serviceScope.launch {
        launch {
            var wasCapturing = false
            scanner.state.collect { state ->
                val capturing = state is WifiMonitorState.Capturing
                WifiMonitorGate.ownsRadio = capturing
                WifiMonitorGate.handover.connecting = state is WifiMonitorState.Connecting
                ScanningServiceState.wifiMonitorStatus.value = when (state) {
                    WifiMonitorState.Idle, WifiMonitorState.Connecting -> SubsystemStatus.Idle
                    is WifiMonitorState.Capturing -> SubsystemStatus.Active
                    is WifiMonitorState.Unavailable -> SubsystemStatus.Error(
                        if (state.health == MonitorHealth.RECONNECTING) -4 else -1, state.reason
                    )
                }
                broadcastServiceFlagsThrottled()
                // Say why WiFi dropped (and that it is back) at once, not a scan cycle later
                if (capturing != wasCapturing) {
                    wasCapturing = capturing
                    if (capturing) {
                        WifiMonitorAuto.policy.onCaptureStarted()
                        showWifiMonitorNotification()
                    } else {
                        WifiMonitorAuto.policy.onCaptureEnded(System.currentTimeMillis())
                        cancelWifiMonitorNotification()
                    }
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
    val hadScanner = wifiMonitorScanner != null
    wifiMonitorScanner?.stop(turnWifiOn = WifiMonitorGate.leavingForWifi)
    WifiMonitorGate.leavingForWifi = false
    wifiMonitorScanner = null
    val wasCapturing = WifiMonitorGate.ownsRadio
    WifiMonitorGate.ownsRadio = false
    WifiMonitorGate.handover.connecting = false
    ScanningServiceState.wifiMonitorStatus.value = SubsystemStatus.Idle
    broadcastServiceFlagsThrottled()
    // The state collector was cancelled above, so the notices are taken down here
    WifiMonitorAuto.policy.onCaptureEnded(System.currentTimeMillis())
    // This runs on every pass while capture is not wanted: only touch the notification
    // when there was something to take down
    if (hadScanner || wasCapturing) cancelWifiMonitorNotification()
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

/**
 * Where a batch of raw-frame observations came from. Monitor mode replaces the phone's own
 * WiFi scan; a USB sniffer board runs next to it.
 */
internal class RawFrameSource(
    /** Shown in pattern lines and factors: "monitor mode", "USB sniffer board". */
    val label: String,
    /** True when this source stands in for the platform scan (stats, health watchdog). */
    val replacesPlatformScan: Boolean,
    /** Access points this source should leave alone because the phone reported them itself. */
    val skipAccessPoint: (bssid: String, nowMs: Long) -> Boolean = { _, _ -> false }
) {
    val stationPattern: String get() = "Seen as a WiFi client device ($label)"

    companion object {
        val MONITOR_MODE = RawFrameSource("monitor mode", replacesPlatformScan = true)
    }
}

/**
 * Remembers where each address was last heard, for the presence check (memory only).
 *
 * Only the phone's own receivers count. The presence check transmits only where the phone
 * has just heard the device; a USB board is an untrusted input that hears farther and on
 * channels the phone is not on, and must not decide whether or where the phone transmits.
 * Letting a board's sightings count would widen what the presence check is allowed to do.
 */
internal fun noteHeardChannels(batch: MonitorBatch, source: RawFrameSource) {
    if (!source.replacesPlatformScan) return
    batch.accessPoints.forEach { WifiChannelMemory.note(it.bssid, it.frequencyMhz) }
    batch.stations.forEach { station ->
        if (!station.randomized) station.frequencyMhz?.let { WifiChannelMemory.note(station.mac, it) }
    }
}

internal suspend fun ScanningService.processWifiMonitorBatch(
    batch: MonitorBatch,
    deauthDetector: DeauthFloodDetector,
    source: RawFrameSource = RawFrameSource.MONITOR_MODE
) {
    if (!ScanningServiceState.currentSettings.value.enableWifi) return
    val now = System.currentTimeMillis()

    if (source.replacesPlatformScan) {
        // A batch counts as a successful WiFi scan for the stats and the health watchdog
        ScanningServiceState.wifiStatus.value = SubsystemStatus.Active
        ScanningServiceState.scanStats.update {
            it.copy(successfulWifiScans = it.successfulWifiScans + 1, lastWifiSuccessTime = now)
        }
        detectorCallbackImpl.onScanSuccess(DetectorHealthStatus.DETECTOR_WIFI)
    }

    noteHeardChannels(batch, source)

    if (source.replacesPlatformScan) {
        val aps = batch.accessPoints.map { toCaptureAp(it.ssid, it.bssid, it.frequencyMhz, it.signalDbm, it.capabilities, it.hidden) }
        val results = aps.mapNotNull { ReplayWifiScanResults.create(it) }
        val settings = currentDetectionSettings
        val plan = MonitorPlan(settings.wifiMonitorFixedMhz, settings.wifiMonitorDwellMs)
        if (results.isNotEmpty()) processWifiResults(results, plan)
        // Frames but no access point: only the RF analysis has a use for that. Without a single
        // frame it cannot be told from a receiver that stopped delivering, so it says nothing
        else if (batch.accessPoints.isEmpty() && batch.framesParsed + batch.framesDropped > 0 && settings.enableRfDetection &&
            !com.flockyou.capture.CaptureTaps.replayActive
        ) rfSignalAnalyzer?.analyzeMonitorBatch(emptyList(), plan)
    } else if (!com.flockyou.capture.CaptureTaps.replayActive) {
        processSupplementalAccessPoints(
            batch.accessPoints.filterNot { source.skipAccessPoint(it.bssid, now) }, batch.accessPoints.size, source
        )
    }

    val ssidByBssid = batch.accessPoints.associate { it.bssid to it.ssid }
    for (flood in deauthDetector.onBursts(batch.deauthBursts, now)) {
        reportDeauthFlood(flood, ssidByBssid[flood.bssid]?.takeIf { it.isNotEmpty() }, source)
    }
    // Karma, beacon inconsistency, RTS/CTS flood, probe matches, Remote ID (WifiRawFrameDetections.kt)
    processRawFrameFindings(batch, source.label)

    if (com.flockyou.capture.CaptureTaps.replayActive) return
    processMonitorStations(batch.stations, batch.accessPoints.size, source)
}

/**
 * Access points a second receiver heard that the phone's own scan did not report recently.
 * They get the per-network checks only: learned networks, signatures, custom rules,
 * seen-device tracking. The scan-level analysis (rogue-AP monitor, RF analyzer) compares
 * whole scans with each other; a partial list would look to it like most networks had
 * vanished, so it is not fed from here.
 */
private suspend fun ScanningService.processSupplementalAccessPoints(
    accessPoints: List<com.flockyou.scanner.monitor.MonitorAccessPoint>, nearbyApCount: Int, source: RawFrameSource
) {
    // A board is an input like the air is; its rows say where they came from
    val label = MatchedPatterns.toJson(listOf("Heard by the ${source.label}"))
    fun labelled(d: com.flockyou.data.model.Detection) =
        d.copy(matchedPatterns = MatchedPatterns.merge(d.matchedPatterns, label))
    if (accessPoints.isEmpty()) return
    val location = currentLocation
    val matched = HashSet<String>()
    for (ap in accessPoints) {
        val rssi = WifiRssi.storedValue(ap.signalDbm)
        learnedSignatureHandler.takeIf { it.hasSignatures() }?.processWifiNetwork(
            com.flockyou.detection.handler.LearnedSignatureContext.Wifi(ap.bssid, ap.ssid.ifEmpty { null }, rssi)
        )?.let { matched += ap.bssid; handleDetection(labelled(it)) }
        val match = wifiDetectionHandler.handlePatternMatching(
            WifiDetectionContext(
                ssid = ap.ssid,
                bssid = ap.bssid,
                rssi = rssi,
                frequency = ap.frequencyMhz,
                channel = CaptureContexts.frequencyToChannel(ap.frequencyMhz),
                capabilities = ap.capabilities,
                isHidden = ap.hidden || ap.ssid.isEmpty(),
                latitude = location?.latitude,
                longitude = location?.longitude
            ),
            nearbyApCount
        )
        if (match != null) {
            matched += ap.bssid
            match.enrichedData?.let { enrichedDataCache.putWifiSsidMatch(match.detection.id, it) }
            handleDetection(labelled(match.detection))
        } else if (ap.ssid.isNotEmpty() && ScanningServiceState.currentSettings.value.trackSeenDevices) {
            trackSeenWifiNetwork(
                ap.bssid, ap.ssid, rssi, frequencyMhz = ap.frequencyMhz.takeIf { it > 0 },
                source = if (source === RawFrameSource.MONITOR_MODE) SEEN_BY_PHONE_MONITOR else SEEN_BY_ESP
            )
        }
    }
    // Custom rules take platform scan results
    val unmatched = accessPoints.filter { it.bssid !in matched }
        .mapNotNull { ReplayWifiScanResults.create(toCaptureAp(it.ssid, it.bssid, it.frequencyMhz, it.signalDbm, it.capabilities, it.hidden)) }
    if (unmatched.isNotEmpty()) checkUserRulesWifi(unmatched, matched)
    if (ScanningServiceState.currentSettings.value.trackSeenDevices) broadcastSeenWifiNetworks()
}

/** A missing signal reading is stored as 0 = unknown (`WifiRssi`), never as a value. */
private fun toCaptureAp(ssid: String, bssid: String, frequency: Int, signal: Int?, capabilities: String, hidden: Boolean) =
    CaptureWifiAp(ssid, bssid, frequency, WifiRssi.storedValue(signal), capabilities, hidden)

private fun ScanningService.reportDeauthFlood(flood: DeauthFlood, ssid: String?, source: RawFrameSource) {
    val monitor = rogueWifiMonitor ?: return
    val frames = CopyText.count(flood.frames, "deauthentication frame")
    // The detector adds up two consecutive batches, each of up to WINDOW_MS
    val seconds = 2 * DeauthFloodDetector.WINDOW_MS / 1000
    val factors = buildList {
        add("$frames within $seconds seconds, retransmissions not counted")
        if (flood.broadcastFrames > 0) add("${flood.broadcastFrames} addressed to every device on the network")
        if (flood.targets > 0) add("${CopyText.count(flood.targets, "device")} targeted individually")
        if (flood.reasonCodes.isNotEmpty()) add("Reason codes: ${flood.reasonCodes.sorted().joinToString()}")
        add("Seen directly in raw frames (${source.label})")
    }
    monitor.reportAnomaly(
        type = RogueWifiMonitor.WifiAnomalyType.DEAUTH_ATTACK,
        description = "Deauthentication flood against ${ssid ?: "a nearby network"}",
        technicalDetails = "$frames for BSSID ${flood.bssid} within " +
            "$seconds seconds. Devices are being forced off this " +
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
private suspend fun ScanningService.processMonitorStations(
    stations: List<MonitorStation>, nearbyApCount: Int, source: RawFrameSource
) {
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
        // A vendor prefix on a client is a weak sign (WifiStationRules)
        val rated = WifiStationRules.rate(match.detection)
        handleDetection(
            rated.copy(
                matchedPatterns = MatchedPatterns.merge(
                    rated.matchedPatterns, MatchedPatterns.toJson(listOf(source.stationPattern))
                )
            )
        )
    }
}
