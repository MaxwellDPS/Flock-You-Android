package com.flockyou.service

import android.util.Log
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.BlePattern
import com.flockyou.data.EspSnifferSettingsRepository
import com.flockyou.data.RfPattern
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.MatchedPatterns
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.detection.handler.BleDetectionContext
import com.flockyou.detection.remoteid.RemoteIdParser
import com.flockyou.detection.remoteid.RemoteIdTransport
import com.flockyou.scanner.esp.EspAdvertRate
import com.flockyou.scanner.esp.EspBleAdData
import com.flockyou.scanner.esp.EspBleAdvert
import com.flockyou.scanner.esp.EspIeee154Census
import com.flockyou.scanner.esp.EspIeee154Frame
import com.flockyou.scanner.esp.EspNrf24Energy
import com.flockyou.scanner.esp.EspRfEnergyDetector
import com.flockyou.scanner.esp.EspRfInterference
import com.flockyou.scanner.esp.EspSnifferManager
import com.flockyou.scanner.esp.EspSnifferSink
import com.flockyou.scanner.esp.EspSnifferWants
import com.flockyou.scanner.esp.EspSourceArbiter
import com.flockyou.scanner.esp.EspSubGhzLevel
import com.flockyou.scanner.monitor.DeauthFloodDetector
import com.flockyou.scanner.monitor.MonitorBatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * ESP32 USB sniffer boards in the scanning service (`docs/ESP32_SNIFFER_PROTOCOL.md`).
 * Receive-only, any build flavour, no special OS image, and the phone keeps its WiFi.
 *
 * Where the data goes:
 * - 802.11 frames: the same observations and detectors as monitor-mode capture
 *   ([processWifiMonitorBatch]), except that access points the phone's own scan reported
 *   recently are left to the phone ([EspSourceArbiter]).
 * - BLE advertisements: drone Remote ID, then the BLE detection handler, custom rules and
 *   learned signatures, for devices the phone's own scan has not just delivered.
 * - Sub-GHz levels and 2.4 GHz channel energy: a continuous-carrier check
 *   ([EspRfEnergyDetector]) reported as an RF jammer.
 * - 802.15.4 frames: counted only.
 */

private const val ESP_TAG = "EspSnifferSubsystem"

/** How often an expired firmware-write pause is noticed. */
private const val FLASH_PAUSE_CHECK_MS = 5_000L

/** Pattern line on a detection that only the board heard. */
internal const val ESP_BLE_PATTERN = "Heard by the USB sniffer board"

private val ESP_SOURCE = RawFrameSource(
    label = "USB sniffer board",
    replacesPlatformScan = false,
    skipAccessPoint = { bssid, now -> EspSourceArbiter.phoneWifi.seenRecently(bssid, now) }
)

/** The service is one per process; this keeps the board state out of ScanningService.kt. */
private object EspSnifferRuntime {
    var collectorJob: Job? = null
    var workerJob: Job? = null
    var manager: EspSnifferManager? = null
    var wants: EspSnifferWants? = null
    /** Set while a service owns the boards; lets the stop path update its notification. */
    var refreshNotification: (() -> Unit)? = null
    /** The service that owns the boards; lets the stop path tell UI clients. */
    var service: ScanningService? = null
}

/** Follow the sniffer settings, the protocol switches and the scanning state. */
internal fun ScanningService.startEspSnifferCollector() {
    if (!OemFeatureFlags.ESP32_SNIFFER_ENABLED) return
    EspSnifferRuntime.collectorJob?.cancel()
    val repository = EspSnifferSettingsRepository(applicationContext)
    EspSnifferRuntime.collectorJob = serviceScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
        val self = coroutineContext[Job]
        try {
            // The tick re-checks a firmware-write pause, which ends by the clock
            val tick = kotlinx.coroutines.flow.flow { while (true) { emit(Unit); kotlinx.coroutines.delay(FLASH_PAUSE_CHECK_MS) } }
            combine(
                repository.settings, ScanningServiceState.isScanning, ScanningServiceState.currentSettings, tick
            ) { settings, scanning, scan, _ ->
                // While the app writes firmware to a board, the port belongs to the flasher
                if (!settings.enabled || !scanning || settings.pausedForFlashing(System.currentTimeMillis())) null
                else EspSnifferWants(
                    wifi = settings.wifi && scan.enableWifi,
                    ble = settings.ble && scan.enableBle,
                    ieee154 = settings.ieee154,
                    ieee154OnSharedBoard = settings.ieee154OnSharedBoard,
                    subGhz = settings.subGhz,
                    nrf24 = settings.nrf24
                ) to settings.chosenDevices
            }.distinctUntilChanged().collect { wanted -> applyEspSnifferWants(wanted?.first, wanted?.second.orEmpty()) }
        } finally {
            // A collector that was replaced must not stop what its successor started
            synchronized(EspSnifferRuntime) { if (EspSnifferRuntime.collectorJob === self) stopEspSniffer() }
        }
    }.also { it.start() }
}

private fun ScanningService.applyEspSnifferWants(
    wants: EspSnifferWants?, chosenDevices: Set<String>
): Unit = synchronized(EspSnifferRuntime) {
    if (wants == null) { stopEspSniffer(); return }
    EspSnifferRuntime.wants = wants
    // Workers die with the service scope; a manager without them would capture into nothing
    if (EspSnifferRuntime.manager != null && EspSnifferRuntime.workerJob?.isActive != true) stopEspSniffer()
    EspSnifferRuntime.manager?.let { it.start(wants, chosenDevices); return }

    val bleQueue = Channel<EspBleAdvert>(capacity = 512, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val wifiQueue = Channel<MonitorBatch>(capacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val rfQueue = Channel<EspRfInterference>(capacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val rfDetector = EspRfEnergyDetector()
    val census = EspIeee154Census()

    val manager = EspSnifferManager(applicationContext, object : EspSnifferSink {
        override fun onWifiBatch(batch: MonitorBatch) { wifiQueue.trySend(batch) }
        override fun onBleAdvert(advert: EspBleAdvert) { bleQueue.trySend(advert) }
        override fun onIeee154Frame(frame: EspIeee154Frame) = census.onFrame(frame.frame)
        override fun onSubGhzLevel(level: EspSubGhzLevel) {
            synchronized(rfDetector) { rfDetector.onSubGhzLevel(level, System.currentTimeMillis()) }?.let { rfQueue.trySend(it) }
        }
        override fun onNrf24Energy(energy: EspNrf24Energy) {
            synchronized(rfDetector) { rfDetector.onNrf24Energy(energy, System.currentTimeMillis()) }?.let { rfQueue.trySend(it) }
        }
    })
    EspSnifferRuntime.manager = manager
    EspSnifferRuntime.refreshNotification = { refreshStatusNotification() }
    EspSnifferRuntime.service = this

    EspSnifferRuntime.workerJob = serviceScope.launch {
        launch {
            var shown = 0
            manager.status.collect { status ->
                ScanningServiceState.espSnifferStatus.value = status.copy(
                    zigbeeThreadDevices = census.deviceCount,
                    zigbeeThreadDeviceKeys = census.snapshot()
                )
                broadcastServiceFlagsThrottled()
                // The notification says when a board starts or stops capturing
                val capturing = status.boards.count { it.capturing }
                if (capturing != shown) { shown = capturing; refreshStatusNotification() }
            }
        }
        launch {
            val deauthDetector = DeauthFloodDetector()
            for (batch in wifiQueue) guarded("WiFi batch") { processWifiMonitorBatch(batch, deauthDetector, ESP_SOURCE) }
        }
        launch {
            val rates = EspAdvertRate()
            for (advert in bleQueue) guarded("BLE advertisement") { processEspBleAdvert(advert, rates) }
        }
        launch {
            for (event in rfQueue) guarded("RF level") { reportEspRfInterference(event) }
        }
    }
    manager.start(wants, chosenDevices)
    Log.i(ESP_TAG, "USB sniffer boards enabled: $wants")
}

private fun stopEspSniffer(): Unit = synchronized(EspSnifferRuntime) {
    val service = EspSnifferRuntime.service
    EspSnifferRuntime.workerJob?.cancel()
    EspSnifferRuntime.workerJob = null
    EspSnifferRuntime.manager?.stop()
    EspSnifferRuntime.manager = null
    EspSnifferRuntime.wants = null
    val hadBoards = ScanningServiceState.espSnifferStatus.value.capturing
    ScanningServiceState.espSnifferStatus.value = com.flockyou.scanner.esp.EspSnifferStatus()
    // UI clients learn the boards are gone (the service may be stopping: the call is cheap)
    service?.broadcastServiceFlagsThrottled()
    EspSnifferRuntime.service = null
    if (hadBoards) EspSnifferRuntime.refreshNotification?.invoke()
}

private suspend inline fun guarded(what: String, block: () -> Unit) {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(ESP_TAG, "Error processing $what", e)
    }
}

private suspend fun ScanningService.processEspBleAdvert(advert: EspBleAdvert, rates: EspAdvertRate) {
    if (!ScanningServiceState.currentSettings.value.enableBle) return
    if (com.flockyou.capture.CaptureTaps.replayActive) return
    // The board's own rate is kept up to date even for adverts the phone also heard
    val rate = rates.onAdvert(advert.address, advert.timestampMs, advert.heldBack)
    val now = System.currentTimeMillis()
    if (EspSourceArbiter.phoneBle.seenRecently(advert.address, now)) return

    val ad = EspBleAdData.parse(advert.data)

    // Drone Remote ID (ASTM F3411) service data, as in RemoteIdScanHooks.processRemoteIdBle
    ad.serviceData16[RemoteIdParser.BLE_SERVICE_UUID_16]?.let { hex ->
        if (BlePattern.DRONE_REMOTE_ID !in currentDetectionSettings.enabledBlePatterns) return@let
        val frame = RemoteIdParser.parseBleServiceData(hexToBytes(hex)) ?: return@let
        val transport = if (advert.legacy) RemoteIdTransport.BLUETOOTH_LEGACY else RemoteIdTransport.BLUETOOTH_EXTENDED
        handleRemoteIdFrame(transport, advert.address, advert.rssiDbm, frame, ssid = null)
        return
    }

    val location = currentLocation
    val result = bleDetectionHandler.handleDetection(
        BleDetectionContext(
            macAddress = advert.address,
            deviceName = ad.name,
            rssi = advert.rssiDbm,
            serviceUuids = ad.serviceUuids,
            manufacturerData = ad.manufacturerData,
            advertisingRate = rate,
            timestamp = now,
            latitude = location?.latitude,
            longitude = location?.longitude,
            locationAccuracyMeters = location?.takeIf { it.hasAccuracy() }?.accuracy,
            locationAgeMs = location?.let {
                (android.os.SystemClock.elapsedRealtime() - it.fixElapsedRealtimeMs()).coerceAtLeast(0L)
            },
            fastPairServiceData = ad.serviceData16[FAST_PAIR_UUID_16],
            // The board hangs on the phone: the phone's motion is the board's
            lastMotionAtMs = com.flockyou.detection.framework.DeviceMotionMonitor.run {
                ensureStarted(this@processEspBleAdvert)
                lastMotionAtOrNull()
            },
            motionMonitoredSinceMs = com.flockyou.detection.framework.DeviceMotionMonitor.monitoringSinceOrNull(),
            serviceData16 = ad.serviceData16,
            serviceData128 = ad.serviceData128,
            // A scan response says nothing about connections or flags of the advert it answers
            isConnectable = advert.connectable.takeUnless { advert.scanResponse },
            advertiseFlags = ad.flags
        )
    )
    if (result != null) {
        handleDetection(
            result.detection.copy(
                matchedPatterns = MatchedPatterns.merge(
                    result.detection.matchedPatterns, MatchedPatterns.toJson(listOf(ESP_BLE_PATTERN))
                )
            ),
            result.readings?.let { com.flockyou.ai.EnrichedDetectorData.Ble(it) }
        )
        return
    }

    if (ScanningServiceState.currentSettings.value.trackSeenDevices) {
        trackSeenBleDevice(advert.address, ad.name, advert.rssiDbm, ad.serviceUuids, ad.manufacturerData, rate,
            isConnectable = advert.connectable.takeUnless { advert.scanResponse }, source = SEEN_BY_ESP,
            serviceData16 = ad.serviceData16, advertiseFlags = ad.flags)
    }
    if (checkUserRulesBle(advert.address, ad.name, advert.rssiDbm, ad.serviceUuids, ad.manufacturerData.keys)) return
    if (learnedSignatureHandler.hasSignatures()) {
        checkLearnedSignaturesViaHandler(advert.address, ad.name, advert.rssiDbm, ad.serviceUuids, ad.manufacturerData)
    }
}

/** 16-bit form of `BleDetectionHandler.UUID_GOOGLE_FAST_PAIR` (0000FE2C-...). */
private val FAST_PAIR_UUID_16: Int =
    (com.flockyou.detection.handler.BleDetectionHandler.UUID_GOOGLE_FAST_PAIR.mostSignificantBits ushr 32).toInt() and 0xFFFF

private fun hexToBytes(hex: String): ByteArray =
    ByteArray(hex.length / 2) { ((Character.digit(hex[it * 2], 16) shl 4) or Character.digit(hex[it * 2 + 1], 16)).toByte() }

private suspend fun ScanningService.reportEspRfInterference(event: EspRfInterference) {
    if (!anomalyAllowed(RfPattern.JAMMER)) return
    val seconds = event.sustainedMs / 1000
    val frequency = event.frequencyHz
    val (name, key, factors) = if (frequency != null) {
        val mhz = "%.2f".format(java.util.Locale.US, frequency / 1_000_000.0)
        Triple(
            "Continuous signal on $mhz MHz",
            "${com.flockyou.data.model.DetectionAddress.BOARD_RF_ROW_PREFIX}$frequency",
            listOf(
                "Average level ${event.levelDbm} dBm for $seconds seconds without a gap",
                event.baselineDbm?.let { "Normal level on this frequency here: $it dBm" }
                    ?: "The signal was there from the start, so the normal level here is not known",
                "Remotes and sensors on this band send short bursts; a held carrier blocks them",
                "Measured by the sub-GHz radio of the USB sniffer board; the level is not calibrated"
            ) + if (event.frequenciesHeld >= 2) listOf("${event.frequenciesHeld} sub-GHz frequencies are held at the same time") else emptyList()
        )
    } else {
        Triple(
            "Strong signal across the 2.4 GHz band",
            "${com.flockyou.data.model.DetectionAddress.BOARD_RF_ROW_PREFIX}2400",
            listOf(
                "${event.occupiedPercent}% of the 2.4 GHz channels showed a strong carrier for $seconds seconds",
                "WiFi and Bluetooth normally leave most channels free at any moment",
                "Measured by the 2.4 GHz energy sweep of the USB sniffer board"
            )
        )
    }
    val location = currentLocation
    val rssi = event.levelDbm ?: -60
    handleDetection(
        Detection(
            deviceType = DeviceType.RF_JAMMER,
            protocol = DetectionProtocol.RF,
            detectionMethod = DetectionMethod.RF_JAMMER,
            deviceName = name,
            // RF detections have no address: the band is the identity, as for other RF anomalies
            macAddress = key,
            ssid = null,
            rssi = rssi,
            signalStrength = rssiToSignalStrength(rssi),
            latitude = location?.latitude,
            longitude = location?.longitude,
            threatLevel = if (event.high) ThreatLevel.HIGH else ThreatLevel.MEDIUM,
            threatScore = if (event.high) ESP_JAMMER_SCORE else ESP_HELD_CARRIER_SCORE,
            matchedPatterns = MatchedPatterns.toJson(factors)
        )
    )
}

/** Same base score as `RfSignalAnalyzer.RfAnomalyType.POSSIBLE_JAMMER`. */
private const val ESP_JAMMER_SCORE = 85

/** One held sub-GHz frequency: could be a legitimate continuous transmitter. Medium band (50-69). */
private const val ESP_HELD_CARRIER_SCORE = 60

/** Persist the master switch. Used by the settings screen and the OEM shell hook. */
internal suspend fun setEspSnifferEnabled(context: android.content.Context, enabled: Boolean) {
    EspSnifferSettingsRepository(context).setEnabled(enabled)
}
