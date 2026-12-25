package com.flockyou.service

import android.content.Context
import android.content.Intent
import android.util.Log
import com.flockyou.data.model.Detection
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.update

/**
 * Shared state for ScanningService, accessible from any process.
 *
 * IMPORTANT: Process Isolation
 * ScanningService runs in a separate process (":scanning"). These static MutableStateFlows
 * are process-local - they will have different instances in the main app process vs the
 * :scanning process. State synchronization between processes is handled via the
 * Messenger-based IPC mechanism (ScanningServiceIpc).
 *
 * Related files:
 * - ScanningServiceModels.kt: Data classes (ScanConfig, SeenDevice, ScanStatus, etc.)
 * - ScanningService.kt: Service lifecycle, scan loop, detection processing
 * - ScanningServiceIpc.kt: IPC bridge for cross-process state sync
 */
object ScanningServiceState {
    private const val TAG = "ScanningServiceState"

    // Broadcast actions for cross-process communication
    const val ACTION_NUKE_INITIATED = "com.flockyou.NUKE_INITIATED"
    const val ACTION_DATABASE_SHUTDOWN = "com.flockyou.DATABASE_SHUTDOWN"

    // Service start action: stop for good (clear enabled flag + restart alarms, then stopSelf)
    const val ACTION_STOP_COMPLETELY = "com.flockyou.STOP_SERVICE_COMPLETELY"

    // Flag to track if database is available (set to false during nuke)
    val isDatabaseAvailable = MutableStateFlow(true)

    // Current configured values
    val currentSettings = MutableStateFlow(ScanConfig())

    // Core scanning state
    val isScanning = MutableStateFlow(false)
    val lastDetection = MutableStateFlow<Detection?>(null)
    val detectionCount = MutableStateFlow(0)

    // Status tracking
    val scanStatus = MutableStateFlow<ScanStatus>(ScanStatus.Idle)
    val bleStatus = MutableStateFlow<SubsystemStatus>(SubsystemStatus.Idle)
    val wifiStatus = MutableStateFlow<SubsystemStatus>(SubsystemStatus.Idle)
    val locationStatus = MutableStateFlow<SubsystemStatus>(SubsystemStatus.Idle)
    val cellularStatus = MutableStateFlow<SubsystemStatus>(SubsystemStatus.Idle)
    val errorLog = MutableStateFlow<List<ScanError>>(emptyList())

    // Seen but unmatched devices
    val seenBleDevices = MutableStateFlow<List<SeenDevice>>(emptyList())
    val seenWifiNetworks = MutableStateFlow<List<SeenDevice>>(emptyList())

    // Cellular monitoring data
    val cellStatus = MutableStateFlow<CellularMonitor.CellStatus?>(null)
    val seenCellTowers = MutableStateFlow<List<CellularMonitor.SeenCellTower>>(emptyList())
    val cellularAnomalies = MutableStateFlow<List<CellularMonitor.CellularAnomaly>>(emptyList())
    val cellularEvents = MutableStateFlow<List<CellularMonitor.CellularEvent>>(emptyList())
    /** Per-SIM cell info report (serving + neighbour cells, NR-ARFCN analysis); null until first report. */
    val cellInfoReport = MutableStateFlow<com.flockyou.service.cellinfo.CellInfoReport?>(null)

    // Satellite monitoring data
    val satelliteState = MutableStateFlow<com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState?>(null)
    val satelliteAnomalies = MutableStateFlow<List<com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly>>(emptyList())
    val satelliteHistory = MutableStateFlow<List<com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionEvent>>(emptyList())
    val satelliteStatus = MutableStateFlow<SubsystemStatus>(SubsystemStatus.Idle)

    // Rogue WiFi monitoring data
    val rogueWifiStatus = MutableStateFlow<RogueWifiMonitor.WifiEnvironmentStatus?>(null)
    val rogueWifiAnomalies = MutableStateFlow<List<RogueWifiMonitor.WifiAnomaly>>(emptyList())
    val rogueWifiEvents = MutableStateFlow<List<RogueWifiMonitor.WifiEvent>>(emptyList())
    val suspiciousNetworks = MutableStateFlow<List<RogueWifiMonitor.SuspiciousNetwork>>(emptyList())

    // RF signal analysis data
    val rfStatus = MutableStateFlow<RfSignalAnalyzer.RfEnvironmentStatus?>(null)
    val rfAnomalies = MutableStateFlow<List<RfSignalAnalyzer.RfAnomaly>>(emptyList())
    val rfEvents = MutableStateFlow<List<RfSignalAnalyzer.RfEvent>>(emptyList())
    val detectedDrones = MutableStateFlow<List<RfSignalAnalyzer.DroneInfo>>(emptyList())

    // Ultrasonic detection data
    val ultrasonicStatus = MutableStateFlow<UltrasonicDetector.UltrasonicStatus?>(null)
    /** Ultrasonic detection is on but the microphone foreground-service type was refused. */
    val microphoneForegroundRefused = MutableStateFlow(false)
    val ultrasonicAnomalies = MutableStateFlow<List<UltrasonicDetector.UltrasonicAnomaly>>(emptyList())
    val ultrasonicEvents = MutableStateFlow<List<UltrasonicDetector.UltrasonicEvent>>(emptyList())
    val ultrasonicBeacons = MutableStateFlow<List<UltrasonicDetector.BeaconDetection>>(emptyList())

    /** Aircraft receiver: state, counters and the aircraft heard (AdsbSubsystem.kt). Memory only. */
    val adsbLive = MutableStateFlow(com.flockyou.adsb.live.AdsbLiveSnapshot())

    // Shannon SDM diagnostic data (OEM only)
    val shannonDiagStatus = MutableStateFlow<SubsystemStatus>(SubsystemStatus.Idle)
    /** The same, in the form sent to the UI (KEY_SHANNON_STATUS); says "not on this build" when the flag is off. */
    val shannonStatusReport = MutableStateFlow(
        com.flockyou.shannon.ShannonStatusReport.initial(com.flockyou.config.OemFeatureFlags.SHANNON_DIAG_ENABLED)
    )
    /**
     * The user's "Modem diagnostics" switch (DetectionSettings.enableShannonDiagnostics) as
     * last read by the detection settings collector; null until the first read. Process-local.
     */
    @Volatile
    var shannonUserEnabled: Boolean? = null
    val shannonAnomalies = MutableStateFlow<List<com.flockyou.shannon.ShannonAnomaly>>(emptyList())
    /** Shannon SDM decoder counters; null while the monitor is not running. */
    val shannonStatistics = MutableStateFlow<com.flockyou.shannon.ShannonDiagStatistics?>(null)

    // WiFi monitor-mode capture (OEM only): Idle = off, Active = capturing, Error = why not
    val wifiMonitorStatus = MutableStateFlow<SubsystemStatus>(SubsystemStatus.Idle)

    // ESP32 USB sniffer boards: which are plugged in and what each is capturing
    val espSnifferStatus = MutableStateFlow(com.flockyou.scanner.esp.EspSnifferStatus())

    // GNSS satellite monitoring data
    val gnssStatus = MutableStateFlow<com.flockyou.monitoring.GnssSatelliteMonitor.GnssEnvironmentStatus?>(null)
    val gnssSatellites = MutableStateFlow<List<com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo>>(emptyList())
    val gnssAnomalies = MutableStateFlow<List<com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomaly>>(emptyList())
    val gnssEvents = MutableStateFlow<List<com.flockyou.monitoring.GnssSatelliteMonitor.GnssEvent>>(emptyList())
    val gnssMeasurements = MutableStateFlow<com.flockyou.monitoring.GnssSatelliteMonitor.GnssMeasurementData?>(null)
    val gnssMonitorStatus = MutableStateFlow<SubsystemStatus>(SubsystemStatus.Idle)

    // Detector health tracking for all subsystems
    val detectorHealth = MutableStateFlow<Map<String, DetectorHealthStatus>>(emptyMap())

    // Battery-adaptive scanning mode
    val currentBatteryMode = MutableStateFlow(com.flockyou.data.BatteryAdaptiveMode.BALANCED)
    val currentBatteryLevel = MutableStateFlow(100)
    val isBatteryCharging = MutableStateFlow(false)

    // Scan statistics
    val scanStats = MutableStateFlow(ScanStatistics())

    // Detection refresh event - emits when detections are added/updated
    private val _detectionRefreshEvent = MutableSharedFlow<Unit>(replay = 0, extraBufferCapacity = 1)
    val detectionRefreshEvent: SharedFlow<Unit> = _detectionRefreshEvent.asSharedFlow()

    fun emitDetectionRefresh() {
        _detectionRefreshEvent.tryEmit(Unit)
    }

    // Learning mode
    val learningModeEnabled = MutableStateFlow(false)
    val learnedSignatures = MutableStateFlow<List<LearnedSignature>>(emptyList())

    // Packet rate tracking for Signal trigger detection
    private val devicePacketCounts = java.util.concurrent.ConcurrentHashMap<String, MutableList<Long>>()
    private val packetCountsLock = Any()
    val highActivityDevices = MutableStateFlow<List<String>>(emptyList())

    private const val MAX_ERROR_LOG_SIZE = 50
    private const val MAX_SEEN_DEVICES = 100
    private const val PACKET_RATE_WINDOW_MS = 5000L
    private const val HIGH_ACTIVITY_THRESHOLD = 20f
    private const val MAX_TRACKED_PACKET_DEVICES = 2000
    private const val PACKET_PRUNE_INTERVAL_MS = 30_000L
    private const val PACKET_PRUNE_MIN_INTERVAL_MS = 1_000L
    private var lastPacketPruneMs = 0L // guarded by packetCountsLock

    private val seenDevicesLock = Any()

    fun clearErrors() {
        errorLog.value = emptyList()
    }

    fun clearSeenDevices() {
        // Same lock ScanningService's seen-device read-modify-writes hold
        synchronized(this) {
            seenBleDevices.value = emptyList()
            seenWifiNetworks.value = emptyList()
        }
    }

    fun enableLearningMode() {
        learningModeEnabled.value = true
    }

    fun disableLearningMode() {
        learningModeEnabled.value = false
    }

    fun learnDeviceSignature(device: SeenDevice, notes: String? = null) {
        val signature = LearnedSignature(
            id = device.id,
            name = device.name,
            macPrefix = device.id.take(8).uppercase(),
            serviceUuids = device.serviceUuids,
            manufacturerIds = device.manufacturerData.keys.toList(),
            notes = notes
        )

        learnedSignatures.update { current ->
            listOf(signature) + current.filterNot { it.id == device.id }
        }
    }

    fun clearLearnedSignatures() {
        learnedSignatures.value = emptyList()
    }

    fun trackPacket(macAddress: String): Float {
        val now = System.currentTimeMillis()
        val cutoff = now - PACKET_RATE_WINDOW_MS

        val rate = synchronized(packetCountsLock) {
            // Bound the map: with randomized BLE MACs it otherwise grows without limit.
            // Entries whose newest packet is outside the rate window carry no information.
            val sincePrune = now - lastPacketPruneMs
            if (sincePrune > PACKET_PRUNE_INTERVAL_MS ||
                (devicePacketCounts.size > MAX_TRACKED_PACKET_DEVICES && sincePrune > PACKET_PRUNE_MIN_INTERVAL_MS)) {
                lastPacketPruneMs = now
                val stale = devicePacketCounts.entries
                    .filter { (it.value.lastOrNull() ?: 0L) < cutoff }
                    .map { it.key }
                stale.forEach { devicePacketCounts.remove(it) }
                if (stale.isNotEmpty()) {
                    val staleSet = stale.toSet()
                    highActivityDevices.update { list -> list.filterNot { it in staleSet } }
                }
            }

            val packets = devicePacketCounts.getOrPut(macAddress) { mutableListOf() }
            packets.add(now)

            val iterator = packets.iterator()
            while (iterator.hasNext()) {
                if (iterator.next() < cutoff) {
                    iterator.remove()
                }
            }

            if (packets.size > 1) {
                packets.size.toFloat() / (PACKET_RATE_WINDOW_MS / 1000f)
            } else {
                0f
            }
        }

        if (rate >= HIGH_ACTIVITY_THRESHOLD) {
            highActivityDevices.update { current ->
                if (macAddress in current) current else current + macAddress
            }
        }

        return rate
    }

    fun clearCellularHistory() {
        seenCellTowers.value = emptyList()
        cellularAnomalies.value = emptyList()
        cellularEvents.value = emptyList()
        clearCellularSnapshots()
    }

    /**
     * Forget the live cellular snapshots that are not part of the tower history: the per-SIM
     * cell info report and the Shannon SDM anomalies / counters. Used by every purge path
     * (quick wipe, screen-lock purge, nuke).
     * The report refills from the monitor on the next change. The Shannon monitor holds its own
     * copy, which ScanningService.clearCellularSnapshots clears first.
     */
    fun clearCellularSnapshots() {
        cellInfoReport.value = null
        shannonAnomalies.value = emptyList()
        shannonStatistics.value = null
    }

    fun clearSatelliteHistory() {
        satelliteAnomalies.value = emptyList()
        satelliteHistory.value = emptyList()
    }

    fun updateSettings(
        wifiIntervalSeconds: Int = 35,
        bleDurationSeconds: Int = 10,
        inactiveTimeoutSeconds: Int = 60,
        seenDeviceTimeoutMinutes: Int = 5,
        enableBle: Boolean = true,
        enableWifi: Boolean = true,
        enableCellular: Boolean = true,
        trackSeenDevices: Boolean = true
    ) {
        // copy() keeps fields this function does not take (bleCooldown, aggressiveBleMode)
        currentSettings.update {
            it.copy(
                wifiScanInterval = wifiIntervalSeconds * 1000L,
                bleScanDuration = bleDurationSeconds * 1000L,
                inactiveTimeout = inactiveTimeoutSeconds * 1000L,
                seenDeviceTimeout = seenDeviceTimeoutMinutes * 60 * 1000L,
                enableBle = enableBle,
                enableWifi = enableWifi,
                enableCellular = enableCellular,
                trackSeenDevices = trackSeenDevices
            )
        }
    }

    /**
     * Forcefully stop the scanning service and prevent auto-restart.
     */
    fun forceStop(context: Context) {
        Log.w(TAG, "Force stopping scanning service")

        isScanning.value = false
        scanStatus.value = ScanStatus.Idle
        bleStatus.value = SubsystemStatus.Idle
        wifiStatus.value = SubsystemStatus.Idle
        locationStatus.value = SubsystemStatus.Idle
        cellularStatus.value = SubsystemStatus.Idle
        satelliteStatus.value = SubsystemStatus.Idle

        // The service lives in the :scanning process. A bare stopService() left its
        // "service enabled" flag set, so onDestroy() and the watchdog/heartbeat/JobScheduler
        // alarms restarted it within seconds. Cancel the alarms (they are system-global, so this
        // works from any process), then ask the service itself to shut down for good.
        try {
            ServiceRestartReceiver.cancelWatchdog(context)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to cancel restart alarms", e)
        }
        BootReceiver.setServiceEnabled(context, false)

        val stopIntent = Intent(context, ScanningService::class.java).apply {
            action = ACTION_STOP_COMPLETELY
        }
        try {
            // Delivered to onStartCommand() in the service process -> stopServiceCompletely()
            context.startService(stopIntent)
        } catch (e: Exception) {
            // Background start not allowed (caller not in foreground): best effort
            Log.w(TAG, "Could not deliver stop intent, falling back to stopService: ${e.message}")
            context.stopService(Intent(context, ScanningService::class.java))
        }
    }
}
