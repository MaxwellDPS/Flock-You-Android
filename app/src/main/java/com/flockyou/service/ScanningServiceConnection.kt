package com.flockyou.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.*
import android.util.Log
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Manages the connection to the ScanningService from the main process.
 * Handles binding, messaging, and state synchronization across processes.
 *
 * Features robust error handling:
 * - Automatic reconnection on disconnect
 * - Message retry with exponential backoff
 * - Connection state monitoring
 */
class ScanningServiceConnection(private val context: Context) {
    private val tag = "ScanServiceConnection"

    // Coroutine scope for retry operations
    private val connectionScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    // Messenger for sending messages to the service
    private var serviceMessenger: Messenger? = null

    // Background HandlerThread for IPC message processing (JSON deserialization off main thread)
    private val ipcHandlerThread = HandlerThread("IpcClientHandler").apply { start() }

    // Messenger for receiving messages from the service
    private val clientMessenger = Messenger(ScanningServiceIpc.IncomingHandler(this, ipcHandlerThread.looper))

    // Reconnection configuration
    private var reconnectionJob: Job? = null
    private var reconnectAttempt = 0
    private val maxReconnectAttempts = 5
    private val baseReconnectDelayMs = 1000L
    private val maxReconnectDelayMs = 30000L

    // Connection state
    private val _isBound = MutableStateFlow(false)
    val isBound: StateFlow<Boolean> = _isBound.asStateFlow()

    // Connection error tracking
    private val _lastConnectionError = MutableStateFlow<String?>(null)
    val lastConnectionError: StateFlow<String?> = _lastConnectionError.asStateFlow()

    // Mirrored state from the service process
    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _detectionCount = MutableStateFlow(0)
    val detectionCount: StateFlow<Int> = _detectionCount.asStateFlow()

    private val _scanStatus = MutableStateFlow("Idle")
    val scanStatus: StateFlow<String> = _scanStatus.asStateFlow()

    private val _bleStatus = MutableStateFlow("Idle")
    val bleStatus: StateFlow<String> = _bleStatus.asStateFlow()

    private val _wifiStatus = MutableStateFlow("Idle")
    val wifiStatus: StateFlow<String> = _wifiStatus.asStateFlow()

    private val _locationStatus = MutableStateFlow("Idle")
    val locationStatus: StateFlow<String> = _locationStatus.asStateFlow()

    private val _cellularStatus = MutableStateFlow("Idle")
    val cellularStatus: StateFlow<String> = _cellularStatus.asStateFlow()

    private val _satelliteStatus = MutableStateFlow("Idle")
    val satelliteStatus: StateFlow<String> = _satelliteStatus.asStateFlow()

    // Shannon modem diagnostics; "not available on this build" until the service says otherwise
    private val _shannonStatus = MutableStateFlow(
        com.flockyou.shannon.ShannonStatusReport.initial(com.flockyou.config.OemFeatureFlags.SHANNON_DIAG_ENABLED)
    )
    val shannonStatus: StateFlow<com.flockyou.shannon.ShannonStatusReport> = _shannonStatus.asStateFlow()

    // Seen devices (mirrored from service process)
    private val _seenBleDevices = MutableStateFlow<List<SeenDevice>>(emptyList())
    val seenBleDevices: StateFlow<List<SeenDevice>> = _seenBleDevices.asStateFlow()

    private val _seenWifiNetworks = MutableStateFlow<List<SeenDevice>>(emptyList())
    val seenWifiNetworks: StateFlow<List<SeenDevice>> = _seenWifiNetworks.asStateFlow()

    // Cellular monitoring data (mirrored from service process)
    private val _cellStatus = MutableStateFlow<CellularMonitor.CellStatus?>(null)
    val cellStatus: StateFlow<CellularMonitor.CellStatus?> = _cellStatus.asStateFlow()

    private val _seenCellTowers = MutableStateFlow<List<CellularMonitor.SeenCellTower>>(emptyList())
    val seenCellTowers: StateFlow<List<CellularMonitor.SeenCellTower>> = _seenCellTowers.asStateFlow()

    private val _cellularAnomalies = MutableStateFlow<List<CellularMonitor.CellularAnomaly>>(emptyList())
    val cellularAnomalies: StateFlow<List<CellularMonitor.CellularAnomaly>> = _cellularAnomalies.asStateFlow()

    private val _cellularEvents = MutableStateFlow<List<CellularMonitor.CellularEvent>>(emptyList())
    val cellularEvents: StateFlow<List<CellularMonitor.CellularEvent>> = _cellularEvents.asStateFlow()

    /** Per-SIM cell info report (serving + neighbour cells); null until the service sends one. */
    private val _cellInfoReport = MutableStateFlow<com.flockyou.service.cellinfo.CellInfoReport?>(null)
    val cellInfoReport: StateFlow<com.flockyou.service.cellinfo.CellInfoReport?> = _cellInfoReport.asStateFlow()

    // Satellite monitoring data (mirrored from service process)
    private val _satelliteState = MutableStateFlow<com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState?>(null)
    val satelliteState: StateFlow<com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState?> = _satelliteState.asStateFlow()

    private val _satelliteAnomalies = MutableStateFlow<List<com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly>>(emptyList())
    val satelliteAnomalies: StateFlow<List<com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly>> = _satelliteAnomalies.asStateFlow()

    private val _satelliteHistory = MutableStateFlow<List<com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionEvent>>(emptyList())
    val satelliteHistory: StateFlow<List<com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionEvent>> = _satelliteHistory.asStateFlow()

    // Rogue WiFi monitoring data (mirrored from service process)
    private val _rogueWifiStatus = MutableStateFlow<RogueWifiMonitor.WifiEnvironmentStatus?>(null)
    val rogueWifiStatus: StateFlow<RogueWifiMonitor.WifiEnvironmentStatus?> = _rogueWifiStatus.asStateFlow()

    private val _rogueWifiAnomalies = MutableStateFlow<List<RogueWifiMonitor.WifiAnomaly>>(emptyList())
    val rogueWifiAnomalies: StateFlow<List<RogueWifiMonitor.WifiAnomaly>> = _rogueWifiAnomalies.asStateFlow()

    private val _suspiciousNetworks = MutableStateFlow<List<RogueWifiMonitor.SuspiciousNetwork>>(emptyList())
    val suspiciousNetworks: StateFlow<List<RogueWifiMonitor.SuspiciousNetwork>> = _suspiciousNetworks.asStateFlow()

    /** Rogue WiFi monitor timeline events, newest first (bounded to the most recent items). */
    private val _rogueWifiEvents = MutableStateFlow<List<RogueWifiMonitor.WifiEvent>>(emptyList())
    val rogueWifiEvents: StateFlow<List<RogueWifiMonitor.WifiEvent>> = _rogueWifiEvents.asStateFlow()

    // RF signal analysis data (mirrored from service process)
    private val _rfStatus = MutableStateFlow<RfSignalAnalyzer.RfEnvironmentStatus?>(null)
    val rfStatus: StateFlow<RfSignalAnalyzer.RfEnvironmentStatus?> = _rfStatus.asStateFlow()

    private val _rfAnomalies = MutableStateFlow<List<RfSignalAnalyzer.RfAnomaly>>(emptyList())
    val rfAnomalies: StateFlow<List<RfSignalAnalyzer.RfAnomaly>> = _rfAnomalies.asStateFlow()

    private val _detectedDrones = MutableStateFlow<List<RfSignalAnalyzer.DroneInfo>>(emptyList())
    val detectedDrones: StateFlow<List<RfSignalAnalyzer.DroneInfo>> = _detectedDrones.asStateFlow()

    /** RF analyzer timeline events, newest first (bounded to the most recent items). */
    private val _rfEvents = MutableStateFlow<List<RfSignalAnalyzer.RfEvent>>(emptyList())
    val rfEvents: StateFlow<List<RfSignalAnalyzer.RfEvent>> = _rfEvents.asStateFlow()

    // Ultrasonic detection data (mirrored from service process)
    private val _ultrasonicStatus = MutableStateFlow<UltrasonicDetector.UltrasonicStatus?>(null)
    val ultrasonicStatus: StateFlow<UltrasonicDetector.UltrasonicStatus?> = _ultrasonicStatus.asStateFlow()

    private val _ultrasonicAnomalies = MutableStateFlow<List<UltrasonicDetector.UltrasonicAnomaly>>(emptyList())
    val ultrasonicAnomalies: StateFlow<List<UltrasonicDetector.UltrasonicAnomaly>> = _ultrasonicAnomalies.asStateFlow()

    private val _ultrasonicBeacons = MutableStateFlow<List<UltrasonicDetector.BeaconDetection>>(emptyList())
    val ultrasonicBeacons: StateFlow<List<UltrasonicDetector.BeaconDetection>> = _ultrasonicBeacons.asStateFlow()

    /** Ultrasonic detector timeline events, newest first (bounded to the most recent items). */
    private val _ultrasonicEvents = MutableStateFlow<List<UltrasonicDetector.UltrasonicEvent>>(emptyList())
    val ultrasonicEvents: StateFlow<List<UltrasonicDetector.UltrasonicEvent>> = _ultrasonicEvents.asStateFlow()

    // Shannon SDM diagnostics (OEM only; mirrored from service process)
    /** Shannon SDM anomalies, newest first (bounded to the most recent items). */
    private val _shannonAnomalies = MutableStateFlow<List<com.flockyou.shannon.ShannonAnomaly>>(emptyList())
    val shannonAnomalies: StateFlow<List<com.flockyou.shannon.ShannonAnomaly>> = _shannonAnomalies.asStateFlow()

    /** Shannon SDM decoder counters; null while the monitor is not running. */
    /** Aircraft receiver snapshot from the service; the default (Off, empty) while not connected. */
    private val _adsbLive = MutableStateFlow(com.flockyou.adsb.live.AdsbLiveSnapshot())
    val adsbLive: StateFlow<com.flockyou.adsb.live.AdsbLiveSnapshot> = _adsbLive.asStateFlow()

    private val _shannonStatistics = MutableStateFlow<com.flockyou.shannon.ShannonDiagStatistics?>(null)
    val shannonStatistics: StateFlow<com.flockyou.shannon.ShannonDiagStatistics?> = _shannonStatistics.asStateFlow()

    // Last detection (mirrored from service process)
    private val _lastDetection = MutableStateFlow<com.flockyou.data.model.Detection?>(null)
    val lastDetection: StateFlow<com.flockyou.data.model.Detection?> = _lastDetection.asStateFlow()

    // Active detections list (mirrored from service process for cross-process clients like Android Auto)
    private val _activeDetections = MutableStateFlow<List<com.flockyou.data.model.Detection>>(emptyList())
    val activeDetections: StateFlow<List<com.flockyou.data.model.Detection>> = _activeDetections.asStateFlow()

    // GNSS satellite monitoring data (mirrored from service process)
    private val _gnssStatus = MutableStateFlow<com.flockyou.monitoring.GnssSatelliteMonitor.GnssEnvironmentStatus?>(null)
    val gnssStatus: StateFlow<com.flockyou.monitoring.GnssSatelliteMonitor.GnssEnvironmentStatus?> = _gnssStatus.asStateFlow()

    private val _gnssSatellites = MutableStateFlow<List<com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo>>(emptyList())
    val gnssSatellites: StateFlow<List<com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo>> = _gnssSatellites.asStateFlow()

    private val _gnssAnomalies = MutableStateFlow<List<com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomaly>>(emptyList())
    val gnssAnomalies: StateFlow<List<com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomaly>> = _gnssAnomalies.asStateFlow()

    private val _gnssEvents = MutableStateFlow<List<com.flockyou.monitoring.GnssSatelliteMonitor.GnssEvent>>(emptyList())
    val gnssEvents: StateFlow<List<com.flockyou.monitoring.GnssSatelliteMonitor.GnssEvent>> = _gnssEvents.asStateFlow()

    private val _gnssMeasurements = MutableStateFlow<com.flockyou.monitoring.GnssSatelliteMonitor.GnssMeasurementData?>(null)
    val gnssMeasurements: StateFlow<com.flockyou.monitoring.GnssSatelliteMonitor.GnssMeasurementData?> = _gnssMeasurements.asStateFlow()

    /** GNSS spoofing/jamming monitor status (Idle / Active / Disabled / PermissionDenied ...). */
    private val _gnssMonitorStatus = MutableStateFlow<SubsystemStatus>(SubsystemStatus.Idle)
    val gnssMonitorStatus: StateFlow<SubsystemStatus> = _gnssMonitorStatus.asStateFlow()

    // Detector health status (mirrored from service process)
    private val _detectorHealth = MutableStateFlow<Map<String, DetectorHealthStatus>>(emptyMap())
    val detectorHealth: StateFlow<Map<String, DetectorHealthStatus>> = _detectorHealth.asStateFlow()

    // Error log (mirrored from service process)
    private val _errorLog = MutableStateFlow<List<ScanError>>(emptyList())
    val errorLog: StateFlow<List<ScanError>> = _errorLog.asStateFlow()

    // Scan statistics (mirrored from service process)
    private val _scanStats = MutableStateFlow(ScanStatistics())
    val scanStats: StateFlow<ScanStatistics> = _scanStats.asStateFlow()

    // The service's live ScanConfig; null until the service has reported it.
    private val _liveScanConfig = MutableStateFlow<ScanConfig?>(null)
    val liveScanConfig: StateFlow<ScanConfig?> = _liveScanConfig.asStateFlow()

    // The service's learning-mode switch; null until the service has reported it.
    private val _learningModeEnabled = MutableStateFlow<Boolean?>(null)
    val learningModeEnabled: StateFlow<Boolean?> = _learningModeEnabled.asStateFlow()

    // Detection refresh event (notifies UI to refresh detections from database)
    private val _detectionRefreshEvent = MutableSharedFlow<Unit>(replay = 0, extraBufferCapacity = 1)
    val detectionRefreshEvent: SharedFlow<Unit> = _detectionRefreshEvent.asSharedFlow()

    // Threading monitor data (mirrored from service process)
    private val _threadingSystemState = MutableStateFlow<com.flockyou.monitoring.ScannerThreadingMonitor.SystemThreadingState?>(null)
    val threadingSystemState: StateFlow<com.flockyou.monitoring.ScannerThreadingMonitor.SystemThreadingState?> = _threadingSystemState.asStateFlow()

    private val _threadingScannerStates = MutableStateFlow<Map<String, com.flockyou.monitoring.ScannerThreadingMonitor.ScannerThreadState>>(emptyMap())
    val threadingScannerStates: StateFlow<Map<String, com.flockyou.monitoring.ScannerThreadingMonitor.ScannerThreadState>> = _threadingScannerStates.asStateFlow()

    private val _threadingAlerts = MutableStateFlow<List<com.flockyou.monitoring.ScannerThreadingMonitor.ThreadingAlert>>(emptyList())
    val threadingAlerts: StateFlow<List<com.flockyou.monitoring.ScannerThreadingMonitor.ThreadingAlert>> = _threadingAlerts.asStateFlow()

    /** Whether Android Auto boost mode is currently active */
    internal val _isBoostModeActive = MutableStateFlow(false)
    val isBoostModeActive: StateFlow<Boolean> = _isBoostModeActive.asStateFlow()

    /** Battery-adaptive scanning state reported by the service (null until first report). */
    private val _batteryState = MutableStateFlow<ScanningServiceIpc.BatteryState?>(null)
    val batteryState: StateFlow<ScanningServiceIpc.BatteryState?> = _batteryState.asStateFlow()

    /** Home flags from the service (mic FGS refused, DB available, high activity, Shannon). */
    private val _serviceFlags = MutableStateFlow(ServiceFlags())
    val serviceFlags: StateFlow<ServiceFlags> = _serviceFlags.asStateFlow()

    /** Cross-domain correlated threats computed in the service process. */
    private val _correlatedThreats = MutableStateFlow<List<com.flockyou.ai.correlation.CorrelatedThreat>>(emptyList())
    val correlatedThreats: StateFlow<List<com.flockyou.ai.correlation.CorrelatedThreat>> = _correlatedThreats.asStateFlow()

    /**
     * Detections held only in the service's memory (ephemeral mode, or database unavailable).
     * Empty in normal persistent mode - read the database for those.
     */
    private val _ephemeralDetections = MutableStateFlow<List<com.flockyou.data.model.Detection>>(emptyList())
    val ephemeralDetections: StateFlow<List<com.flockyou.data.model.Detection>> = _ephemeralDetections.asStateFlow()

    /**
     * Rows the service dropped from its in-memory list because the list was full
     * (EphemeralEvictionPolicy); the list above is then "N of N + this".
     */
    private val _ephemeralEvictedCount = MutableStateFlow(0)
    val ephemeralEvictedCount: StateFlow<Int> = _ephemeralEvictedCount.asStateFlow()

    /**
     * The scanning service process went away while it held detections in memory only: how many
     * were shown here and are lost. For a message to the user; the list above is emptied.
     */
    private val _memoryDetectionsLost = kotlinx.coroutines.flow.MutableSharedFlow<Int>(extraBufferCapacity = 1)
    val memoryDetectionsLost: kotlinx.coroutines.flow.SharedFlow<Int> = _memoryDetectionsLost

    // Assembles the chunked transfers of the in-memory list (ScanningServiceConnectionSync.kt)
    private val ephemeralSync = EphemeralSyncClient()
    private val sightingSeriesRequests = SightingSeriesRequests()

    // Set by unbind(): this connection object is finished (thread and scope are gone)
    @Volatile
    private var released = false
    /**
     * A bind is under way: bindService() accepted, or the service died and the binding brings
     * it back. A Flipper ingest waits briefly for it ([FlipperIngestExchange.BIND_WAIT_MS]).
     */
    @Volatile private var bindPending = false

    // Android Auto wants boost mode; remembered so it can be (re)sent once the service connects
    @Volatile
    private var androidAutoConnected = false

    // Pending getEnrichedData() callbacks keyed by detection ID
    private val pendingEnrichedDataCallbacks =
        java.util.concurrent.ConcurrentHashMap<String, MutableList<(com.flockyou.ai.EnrichedDetectorData?) -> Unit>>()

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            Log.d(tag, "onServiceConnected called, service=$service")
            // A connection that completes after unbind() must not register a client
            if (released) return
            serviceMessenger = Messenger(service)
            bindPending = false
            _isBound.update { true }
            _lastConnectionError.update { null }
            reconnectAttempt = 0 // Reset reconnection counter on successful connection
            Log.d(tag, "Service connected, isBound=${_isBound.value}")

            // Register this client with the service
            try {
                Log.d(tag, "Registering client with service...")
                val msg = Message.obtain(null, ScanningServiceIpc.MSG_REGISTER_CLIENT)
                msg.replyTo = clientMessenger
                serviceMessenger?.send(msg)
                Log.d(tag, "Client registration message sent")

                // bind() is asynchronous, so a notifyAndroidAutoConnected() issued right after
                // it had no messenger to send on. Deliver it now (also covers service restarts,
                // where the new service instance has lost its boost-mode client count).
                if (androidAutoConnected) {
                    serviceMessenger?.send(Message.obtain(null, ScanningServiceIpc.MSG_ANDROID_AUTO_CONNECTED).apply { replyTo = clientMessenger })
                }

                // Request current state
                Log.d(tag, "Requesting initial state...")
                requestState()
                Log.d(tag, "Initial state request sent")
            } catch (e: RemoteException) {
                Log.e(tag, "Failed to register client", e)
                _lastConnectionError.update { "Failed to register: ${e.message}" }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            Log.d(tag, "Service disconnected unexpectedly")
            serviceMessenger = null
            // The binding persists: Android restarts the service and connects again
            bindPending = !released
            _isBound.update { false }
            _lastConnectionError.update { "Service disconnected" }
            // The service process is gone and its in-memory sensor streams with it
            resetSensorStreams()
            // A new service instance starts its list transfers from a snapshot
            ephemeralSync.onDisconnected()
            // Its in-memory detections are gone with it: do not keep showing them, and say so
            val lost = _ephemeralDetections.value.size
            _ephemeralDetections.update { emptyList() }
            _ephemeralEvictedCount.update { 0 }
            if (lost > 0) _memoryDetectionsLost.tryEmit(lost)

            // Attempt to reconnect automatically
            scheduleReconnect()
        }
    }

    /**
     * Drop the sensor-page streams mirrored from the service (cell info report, WiFi / RF /
     * ultrasonic events, Shannon anomalies + statistics, GNSS monitor status). They live only
     * in the service's memory, so after a disconnect they are stale until the next full sync.
     */
    private fun resetSensorStreams() {
        _cellInfoReport.value = null
        _rogueWifiEvents.value = emptyList()
        _rfEvents.value = emptyList()
        _ultrasonicEvents.value = emptyList()
        _shannonAnomalies.value = emptyList()
        _shannonStatistics.value = null
        _adsbLive.value = com.flockyou.adsb.live.AdsbLiveSnapshot()
        _gnssMonitorStatus.value = SubsystemStatus.Idle
        _liveScanConfig.value = null
        _learningModeEnabled.value = null
    }

    /**
     * Schedule a reconnection attempt with exponential backoff.
     */
    private fun scheduleReconnect() {
        if (reconnectAttempt >= maxReconnectAttempts) {
            Log.e(tag, "Max reconnection attempts ($maxReconnectAttempts) reached, giving up")
            _lastConnectionError.update { "Connection lost after $maxReconnectAttempts attempts" }
            return
        }

        reconnectionJob?.cancel()
        reconnectionJob = connectionScope.launch {
            val delay = calculateBackoffDelay(reconnectAttempt)
            Log.d(tag, "Scheduling reconnection attempt ${reconnectAttempt + 1} in ${delay}ms")
            kotlinx.coroutines.delay(delay)

            if (!_isBound.value) {
                reconnectAttempt++
                Log.d(tag, "Attempting reconnection (attempt $reconnectAttempt)")
                bindInternal()
            }
        }
    }

    /**
     * Calculate exponential backoff delay with jitter.
     */
    private fun calculateBackoffDelay(attempt: Int): Long {
        val exponentialDelay = baseReconnectDelayMs * (1L shl attempt.coerceAtMost(5))
        val jitter = (Math.random() * 0.3 * exponentialDelay).toLong()
        return (exponentialDelay + jitter).coerceAtMost(maxReconnectDelayMs)
    }

    /**
     * Bind to the scanning service.
     */
    fun bind() {
        Log.d(tag, "bind() called, isBound=${_isBound.value}")
        reconnectAttempt = 0 // Reset on manual bind
        bindInternal()
    }

    /**
     * Internal bind implementation used by both bind() and reconnection.
     */
    private fun bindInternal() {
        if (released) {
            Log.w(tag, "bind() after unbind(): create a new ScanningServiceConnection")
            return
        }
        if (_isBound.value) {
            Log.d(tag, "Already bound, skipping")
            return
        }

        try {
            val intent = Intent(context, ScanningService::class.java)
            val result = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            Log.d(tag, "bindService result: $result")
            bindPending = result

            if (!result) {
                _lastConnectionError.update { "Failed to initiate service bind" }
                scheduleReconnect()
            }
        } catch (e: Exception) {
            Log.e(tag, "Exception during bind", e)
            _lastConnectionError.update { "Bind failed: ${e.message}" }
            scheduleReconnect()
        }
    }

    /**
     * Unbind from the scanning service.
     */
    fun unbind() {
        released = true
        bindPending = false
        // Cancel any pending reconnection
        reconnectionJob?.cancel()
        reconnectionJob = null

        // Unregister this client (only possible once connected)
        serviceMessenger?.let { messenger ->
            try {
                val msg = Message.obtain(null, ScanningServiceIpc.MSG_UNREGISTER_CLIENT)
                msg.replyTo = clientMessenger
                messenger.send(msg)
            } catch (e: RemoteException) {
                Log.e(tag, "Failed to unregister client", e)
            }
        }

        // Always unbind and clean up, also before onServiceConnected (bind still pending) and
        // after onServiceDisconnected (the binding persists and would reconnect): returning
        // early on !isBound left a zombie client that kept receiving full state every 5 s.
        try {
            context.unbindService(connection)
        } catch (e: IllegalArgumentException) {
            // Never bound (or already unbound)
        } catch (e: Exception) {
            Log.e(tag, "Exception during unbind", e)
        }
        _isBound.update { false }
        serviceMessenger = null
        resetSensorStreams()

        // Clean up the handler thread
        ipcHandlerThread.quitSafely()

        // Cancel all coroutines
        connectionScope.cancel()
    }

    /**
     * Force reconnection - call this to manually retry connection.
     */
    fun forceReconnect() {
        Log.d(tag, "Force reconnect requested")
        reconnectAttempt = 0
        reconnectionJob?.cancel()

        if (_isBound.value) {
            try {
                context.unbindService(connection)
            } catch (e: Exception) {
                Log.e(tag, "Exception during force unbind", e)
            }
            _isBound.update { false }
            serviceMessenger = null
        }

        bindInternal()
    }

    /**
     * Send a message with retry logic on failure.
     *
     * @param messageType The IPC message type to send
     * @param configureMessage Optional lambda to configure the message (e.g., set data bundle)
     * @param maxRetries Maximum number of retry attempts (default 3)
     * @param onFailure Optional callback when all retries are exhausted
     */
    private fun sendMessageWithRetry(
        messageType: Int,
        configureMessage: ((Message) -> Unit)? = null,
        maxRetries: Int = 3,
        onFailure: ((Exception) -> Unit)? = null
    ) {
        var lastException: Exception? = null

        for (attempt in 0 until maxRetries) {
            if (!_isBound.value) {
                Log.w(tag, "Cannot send message $messageType - not bound")
                lastException = IllegalStateException("Service not bound")
                break
            }

            try {
                val msg = Message.obtain(null, messageType)
                msg.replyTo = clientMessenger
                configureMessage?.invoke(msg)
                serviceMessenger?.send(msg)
                return // Success
            } catch (e: RemoteException) {
                Log.w(tag, "Failed to send message $messageType (attempt ${attempt + 1}/$maxRetries): ${e.message}")
                lastException = e

                if (attempt < maxRetries - 1) {
                    // Small delay before retry
                    Thread.sleep(100L * (attempt + 1))
                }
            } catch (e: Exception) {
                Log.e(tag, "Unexpected error sending message $messageType: ${e.message}", e)
                lastException = e
                break // Don't retry on unexpected errors
            }
        }

        // All retries exhausted
        Log.e(tag, "Failed to send message $messageType after $maxRetries attempts")
        onFailure?.invoke(lastException ?: Exception("Unknown error"))
    }

    /**
     * Request current state from the service.
     */
    fun requestState() {
        Log.d(tag, "requestState() called, isBound=${_isBound.value}")
        if (!_isBound.value) {
            Log.w(tag, "requestState() - not bound, skipping")
            return
        }

        try {
            // Re-register first. The service drops a client whose Binder transaction fails, and
            // registration otherwise only happens in onServiceConnected(), so without this a
            // dropped client stayed silent until the process restarted. Registering twice is a
            // no-op on the service side.
            val register = Message.obtain(null, ScanningServiceIpc.MSG_REGISTER_CLIENT)
            register.replyTo = clientMessenger
            serviceMessenger?.send(register)

            val msg = Message.obtain(null, ScanningServiceIpc.MSG_REQUEST_STATE)
            msg.replyTo = clientMessenger
            // Names the in-memory detection list held here, so it is only sent again if it changed
            msg.data = Bundle().apply { ephemeralSync.describeHeld(this) }
            Log.d(tag, "Sending MSG_REQUEST_STATE, replyTo=$clientMessenger")
            serviceMessenger?.send(msg)
            Log.d(tag, "MSG_REQUEST_STATE sent successfully")
        } catch (e: RemoteException) {
            Log.e(tag, "Failed to request state", e)
        }
    }

    /**
     * Send start scanning command to the service.
     */
    fun startScanning() {
        try {
            val msg = Message.obtain(null, ScanningServiceIpc.MSG_START_SCANNING)
            serviceMessenger?.send(msg)
        } catch (e: RemoteException) {
            Log.e(tag, "Failed to send start command", e)
        }
    }

    /**
     * Send stop scanning command to the service.
     */
    fun stopScanning() {
        try {
            val msg = Message.obtain(null, ScanningServiceIpc.MSG_STOP_SCANNING)
            serviceMessenger?.send(msg)
        } catch (e: RemoteException) {
            Log.e(tag, "Failed to send stop command", e)
        }
    }

    /**
     * Send clear seen devices command to the service.
     */
    fun clearSeenDevices() {
        try {
            val msg = Message.obtain(null, ScanningServiceIpc.MSG_CLEAR_SEEN_DEVICES)
            serviceMessenger?.send(msg)
        } catch (e: RemoteException) {
            Log.e(tag, "Failed to send clear seen devices command", e)
        }
        // Also clear local state immediately for responsive UI
        com.flockyou.locate.TagIdentityMemory.clear()
        _seenBleDevices.update { emptyList() }
        _seenWifiNetworks.update { emptyList() }
    }

    /**
     * Reset detection count to 0 and clear last detection.
     */
    fun resetDetectionCount() {
        try {
            val msg = Message.obtain(null, ScanningServiceIpc.MSG_RESET_DETECTION_COUNT)
            serviceMessenger?.send(msg)
        } catch (e: RemoteException) {
            Log.e(tag, "Failed to send reset detection count command", e)
        }
        // Also clear local state immediately for responsive UI
        _detectionCount.update { 0 }
        _lastDetection.update { null }
    }

    /**
     * Clear cellular monitoring history.
     */
    fun clearCellularHistory() {
        try {
            val msg = Message.obtain(null, ScanningServiceIpc.MSG_CLEAR_CELLULAR_HISTORY)
            serviceMessenger?.send(msg)
        } catch (e: RemoteException) {
            Log.e(tag, "Failed to send clear cellular history command", e)
        }
        // Also clear local state immediately for responsive UI
        _seenCellTowers.update { emptyList() }
        _cellularEvents.update { emptyList() }
        _cellularAnomalies.update { emptyList() }
        // Service side clears these with the history (ScanningServiceState.clearCellularSnapshots)
        _cellInfoReport.update { null }
        _shannonAnomalies.update { emptyList() }
        _shannonStatistics.update { null }
    }

    /**
     * Clear satellite monitoring history.
     */
    fun clearSatelliteHistory() {
        try {
            val msg = Message.obtain(null, ScanningServiceIpc.MSG_CLEAR_SATELLITE_HISTORY)
            serviceMessenger?.send(msg)
        } catch (e: RemoteException) {
            Log.e(tag, "Failed to send clear satellite history command", e)
        }
        // Also clear local state immediately for responsive UI
        _satelliteHistory.update { emptyList() }
        _satelliteAnomalies.update { emptyList() }
    }

    /**
     * Clear scan errors.
     */
    fun clearErrors() {
        try {
            val msg = Message.obtain(null, ScanningServiceIpc.MSG_CLEAR_ERRORS)
            serviceMessenger?.send(msg)
        } catch (e: RemoteException) {
            Log.e(tag, "Failed to send clear errors command", e)
        }
    }

    /**
     * Clear learned device signatures.
     */
    fun clearLearnedSignatures() {
        try {
            val msg = Message.obtain(null, ScanningServiceIpc.MSG_CLEAR_LEARNED_SIGNATURES)
            serviceMessenger?.send(msg)
        } catch (e: RemoteException) {
            Log.e(tag, "Failed to send clear learned signatures command", e)
        }
    }

    /**
     * Request threading monitor data from the service.
     */
    fun requestThreadingData() {
        if (!_isBound.value) return
        try {
            val msg = Message.obtain(null, ScanningServiceIpc.MSG_REQUEST_THREADING_DATA)
            msg.replyTo = clientMessenger
            serviceMessenger?.send(msg)
        } catch (e: RemoteException) {
            Log.e(tag, "Failed to request threading data", e)
        }
    }

    /**
     * Update scan settings in the service process via IPC.
     */
    fun updateScanSettings(
        wifiIntervalSeconds: Int,
        bleDurationSeconds: Int,
        enableBle: Boolean,
        enableWifi: Boolean,
        enableCellular: Boolean,
        trackSeenDevices: Boolean
    ) {
        try {
            val msg = Message.obtain(null, ScanningServiceIpc.MSG_UPDATE_SCAN_SETTINGS)
            msg.data = Bundle().apply {
                putInt(ScanningServiceIpc.KEY_WIFI_INTERVAL, wifiIntervalSeconds)
                putInt(ScanningServiceIpc.KEY_BLE_DURATION, bleDurationSeconds)
                putBoolean(ScanningServiceIpc.KEY_ENABLE_BLE, enableBle)
                putBoolean(ScanningServiceIpc.KEY_ENABLE_WIFI, enableWifi)
                putBoolean(ScanningServiceIpc.KEY_ENABLE_CELLULAR, enableCellular)
                putBoolean(ScanningServiceIpc.KEY_TRACK_SEEN_DEVICES, trackSeenDevices)
            }
            serviceMessenger?.send(msg)
        } catch (e: RemoteException) {
            Log.e(tag, "Failed to send update scan settings command", e)
        }
    }

    /**
     * Notify service that Android Auto has connected - enables faster scanning.
     * Safe to call before the bind completes: it is delivered from onServiceConnected().
     */
    fun notifyAndroidAutoConnected() {
        if (androidAutoConnected) return
        androidAutoConnected = true
        val messenger = serviceMessenger ?: run {
            Log.d(tag, "Android Auto connected - will notify service once bound")
            return
        }
        try {
            messenger.send(Message.obtain(null, ScanningServiceIpc.MSG_ANDROID_AUTO_CONNECTED).apply { replyTo = clientMessenger })
            Log.d(tag, "Notified service: Android Auto connected")
        } catch (e: RemoteException) {
            Log.e(tag, "Failed to send Android Auto connected notification", e)
        }
    }

    /** Notify service that Android Auto has disconnected - returns to normal scanning */
    fun notifyAndroidAutoDisconnected() {
        if (!androidAutoConnected) return
        androidAutoConnected = false
        // Never delivered the connect (still unbound): nothing to undo on the service side
        val messenger = serviceMessenger ?: return
        try {
            messenger.send(Message.obtain(null, ScanningServiceIpc.MSG_ANDROID_AUTO_DISCONNECTED).apply { replyTo = clientMessenger })
            Log.d(tag, "Notified service: Android Auto disconnected")
        } catch (e: RemoteException) {
            Log.e(tag, "Failed to send Android Auto disconnected notification", e)
        }
    }

    /**
     * Stop the scanning service for good: clears the "service enabled" flag and every restart
     * alarm inside the service process, then stops it. Also works when not bound.
     */
    fun stopServiceCompletely() {
        val messenger = serviceMessenger
        if (messenger != null) {
            try {
                messenger.send(Message.obtain(null, ScanningServiceIpc.MSG_STOP_SERVICE_COMPLETELY))
                _isScanning.update { false }
                return
            } catch (e: RemoteException) {
                Log.e(tag, "Failed to send stop-completely command, falling back to intent", e)
            }
        }
        ScanningServiceState.forceStop(context)
        _isScanning.update { false }
    }

    /** Wipe the service-side in-memory (ephemeral) detection list. */
    fun clearEphemeralDetections() {
        try {
            serviceMessenger?.send(Message.obtain(null, ScanningServiceIpc.MSG_CLEAR_EPHEMERAL_DETECTIONS))
        } catch (e: RemoteException) {
            Log.e(tag, "Failed to send clear ephemeral detections command", e)
        }
        // Also clear local state immediately for responsive UI
        _ephemeralDetections.update { emptyList() }
        _ephemeralEvictedCount.update { 0 }
    }

    /** "Allow USB access" for the aircraft receiver: the service shows the USB permission dialog. */
    fun requestAdsbUsbPermission() {
        try {
            serviceMessenger?.send(Message.obtain(null, ScanningServiceIpc.MSG_ADSB_REQUEST_USB_PERMISSION))
        } catch (e: RemoteException) {
            Log.e(tag, "Failed to send ADS-B USB permission request", e)
        }
    }

    /** Wipe the service-side WiFi / RF anomaly and event lists (SSIDs, BSSIDs, locations). */
    fun clearWifiRfAnomalies() {
        try {
            serviceMessenger?.send(Message.obtain(null, ScanningServiceIpc.MSG_CLEAR_WIFI_RF_ANOMALIES))
        } catch (e: RemoteException) {
            Log.e(tag, "Failed to send clear WiFi/RF anomalies command", e)
        }
        _rogueWifiAnomalies.update { emptyList() }
        _suspiciousNetworks.update { emptyList() }
        _rfAnomalies.update { emptyList() }
        _detectedDrones.update { emptyList() }
        _rogueWifiEvents.update { emptyList() }
        _rfEvents.update { emptyList() }
    }

    /**
     * Add a detection made in this process (Flipper Zero, TPMS) to the service-side in-memory
     * list, which is the list shown in ephemeral mode. The service merges it with a row it
     * already has for the same device and sends the list back.
     *
     * @return false when the service is not connected (nothing was sent)
     */
    fun addEphemeralDetection(detection: com.flockyou.data.model.Detection): Boolean =
        sendDetectionCommand(ScanningServiceIpc.MSG_ADD_EPHEMERAL_DETECTION) {
            putString(ScanningServiceIpc.KEY_DETECTION_JSON, ScanningServiceIpc.gson.toJson(detection))
        }

    /** Replace one service-side in-memory detection (review / false-positive / note edits). */
    /**
     * The service applies the user-editable fields of [detection] to its current row
     * ([mergeUserEdit]); the copy here is changed the same way until the service's row arrives.
     *
     * @return true when the edit was sent to the service
     */
    fun updateEphemeralDetection(detection: com.flockyou.data.model.Detection): Boolean {
        val sent = sendDetectionCommand(ScanningServiceIpc.MSG_UPDATE_EPHEMERAL_DETECTION) {
            putString(ScanningServiceIpc.KEY_DETECTION_JSON, ScanningServiceIpc.gson.toJson(detection))
        }
        if (sent) _ephemeralDetections.update { list -> list.map { if (it.id == detection.id) mergeUserEdit(it, detection) else it } }
        return sent
    }

    /** Delete one service-side in-memory detection. */
    fun deleteEphemeralDetection(id: String) {
        val sent = sendDetectionCommand(ScanningServiceIpc.MSG_DELETE_EPHEMERAL_DETECTION) {
            putString(ScanningServiceIpc.KEY_DETECTION_ID, id)
        }
        if (sent) _ephemeralDetections.update { list -> list.filterNot { it.id == id } }
    }

    /** Ask the service to learn the signature of a detection so the device is flagged again. */
    fun learnDeviceSignature(detectionId: String): Boolean =
        sendDetectionCommand(ScanningServiceIpc.MSG_LEARN_DEVICE_SIGNATURE) {
            putString(ScanningServiceIpc.KEY_DETECTION_ID, detectionId)
        }

    // ---- Flipper Zero detections processed by the service (FlipperIngest.kt) ----

    private val flipperIngests = FlipperIngestExchange(clock = { android.os.SystemClock.elapsedRealtime() })

    /**
     * Send a detection made from Flipper data to the service's detection processing and wait
     * for its answer (protocol: [FlipperIngestExchange]). Waits up to
     * [FlipperIngestExchange.BIND_WAIT_MS] for a bind under way. Null when the service is not
     * connected, did not take the request in time (it then never processes it), or took it
     * and never answered (logged): in every case the caller stores the detection itself.
     */
    suspend fun ingestFlipperDetection(detectionJson: String): FlipperIngestReply? {
        if (serviceMessenger == null && bindPending) {
            kotlinx.coroutines.withTimeoutOrNull(FlipperIngestExchange.BIND_WAIT_MS) {
                isBound.first { it }
            }
        }
        return flipperIngests.exchange(
            send = { requestId, deadline ->
                sendDetectionCommand(ScanningServiceIpc.MSG_INGEST_FLIPPER_DETECTION, withReply = true) {
                    putString(FlipperIngestWire.KEY_REQUEST_ID, requestId)
                    putLong(FlipperIngestWire.KEY_DEADLINE_ELAPSED, deadline)
                    putString(ScanningServiceIpc.KEY_DETECTION_JSON, detectionJson)
                }
            },
            onUnanswered = { requestId ->
                Log.w(tag, "Scanning service accepted Flipper detection $requestId but never answered: storing it here")
            }
        )
    }

    /** MSG_FLIPPER_DETECTION_RESULT: read here, the message is recycled when the handler returns. */
    internal fun deliverFlipperIngestReply(data: Bundle?) {
        val requestId = data?.getString(FlipperIngestWire.KEY_REQUEST_ID) ?: return
        flipperIngests.deliver(
            requestId,
            FlipperIngestReply(
                status = data.getInt(FlipperIngestWire.KEY_STATUS, FlipperIngestWire.STATUS_FAILED),
                storedId = data.getString(FlipperIngestWire.KEY_STORED_ID),
                isNew = data.getBoolean(FlipperIngestWire.KEY_IS_NEW, false)
            )
        )
    }

    private fun sendDetectionCommand(what: Int, withReply: Boolean = false, fill: Bundle.() -> Unit): Boolean {
        val messenger = serviceMessenger ?: return false
        return try {
            messenger.send(
                Message.obtain(null, what).apply {
                    data = Bundle().apply(fill)
                    if (withReply) replyTo = clientMessenger
                }
            )
            true
        } catch (e: Exception) {
            // RemoteException, or TransactionTooLargeException for an oversized detection
            Log.e(tag, "Failed to send detection command $what", e)
            false
        }
    }

    /**
     * Fetch the enriched detector data the service cached for a detection (cellular / GNSS /
     * ultrasonic / WiFi analysis etc.). The cache lives in the service process, so the UI
     * process cannot read EnrichedDataCache directly.
     *
     * The callback is invoked exactly once, on a background thread, with null when the data
     * is missing, expired, could not be transferred, or the service did not answer in time.
     */
    fun getEnrichedData(detectionId: String, callback: (com.flockyou.ai.EnrichedDetectorData?) -> Unit) {
        val messenger = serviceMessenger
        if (messenger == null) {
            callback(null)
            return
        }
        val callbacks = pendingEnrichedDataCallbacks.getOrPut(detectionId) {
            java.util.Collections.synchronizedList(mutableListOf())
        }
        callbacks.add(callback)
        try {
            val msg = Message.obtain(null, ScanningServiceIpc.MSG_REQUEST_ENRICHED_DATA)
            msg.replyTo = clientMessenger
            msg.data = Bundle().apply { putString(ScanningServiceIpc.KEY_DETECTION_ID, detectionId) }
            messenger.send(msg)
        } catch (e: RemoteException) {
            Log.e(tag, "Failed to request enriched data", e)
            completeEnrichedData(detectionId, null)
            return
        }
        // Do not leave the caller hanging if the service never answers
        connectionScope.launch(Dispatchers.Default) {
            kotlinx.coroutines.delay(3000L)
            if (callbacks.remove(callback)) {
                callback(null)
            }
        }
    }

    private fun completeEnrichedData(detectionId: String, data: com.flockyou.ai.EnrichedDetectorData?) {
        val callbacks = pendingEnrichedDataCallbacks.remove(detectionId) ?: return
        val snapshot = synchronized(callbacks) { callbacks.toList().also { callbacks.clear() } }
        snapshot.forEach { cb ->
            try {
                cb(data)
            } catch (e: Exception) {
                Log.e(tag, "Enriched data callback failed", e)
            }
        }
    }

    internal fun deliverEnrichedData(detectionId: String?, json: String?, className: String?) {
        if (detectionId == null) return
        val data = if (json != null && className != null) {
            try {
                val clazz = Class.forName(className)
                if (com.flockyou.ai.EnrichedDetectorData::class.java.isAssignableFrom(clazz)) {
                    ScanningServiceIpc.gson.fromJson(json, clazz) as? com.flockyou.ai.EnrichedDetectorData
                } else null
            } catch (e: Exception) {
                Log.e(tag, "Failed to parse enriched data for $detectionId", e)
                null
            }
        } else null
        completeEnrichedData(detectionId, data)
    }

    internal fun updateBatteryState(state: ScanningServiceIpc.BatteryState) {
        _batteryState.update { state }
    }

    internal fun updateServiceFlags(flags: ServiceFlags) {
        _serviceFlags.value = flags
    }

    internal fun updateCorrelatedThreats(json: String?) {
        if (json == null) return // older-format message without the threat list
        try {
            val type = object : TypeToken<List<com.flockyou.ai.correlation.CorrelatedThreat>>() {}.type
            val threats: List<com.flockyou.ai.correlation.CorrelatedThreat> = ScanningServiceIpc.gson.fromJson(json, type)
            _correlatedThreats.update { threats }
        } catch (e: Exception) {
            Log.e(tag, "Failed to parse correlated threats JSON", e)
        }
    }

    /**
     * One chunk of an in-memory detection list transfer (MSG_EPHEMERAL_SYNC). The list is
     * replaced only when a whole transaction arrived and fits what is held here; otherwise the
     * service is asked for a snapshot.
     */
    internal fun onEphemeralSyncChunk(data: Bundle?) {
        when (val outcome = ephemeralSync.onChunk(data)) {
            is EphemeralSyncClient.Outcome.Publish -> {
                _ephemeralDetections.update { outcome.detections }
                _ephemeralEvictedCount.update { outcome.evicted }
            }
            EphemeralSyncClient.Outcome.RequestSnapshot -> sendDetectionCommand(ScanningServiceIpc.MSG_REQUEST_EPHEMERAL_SNAPSHOT) {
                ephemeralSync.describeHeld(this)
            }
            EphemeralSyncClient.Outcome.Nothing -> Unit
        }
    }

    /**
     * The sightings the service holds in memory for one detection (detail screen timeline and
     * track). [callback] runs exactly once, on a background thread: with the reply, or with
     * null when the service is not connected or did not answer.
     */
    fun getSightingSeries(detectionId: String, callback: (SightingSeriesReply?) -> Unit) {
        sightingSeriesRequests.add(detectionId, callback)
        val sent = sendDetectionCommand(ScanningServiceIpc.MSG_REQUEST_SIGHTING_SERIES, withReply = true) {
            putString(ScanningServiceIpc.KEY_DETECTION_ID, detectionId)
        }
        if (!sent) {
            sightingSeriesRequests.expire(detectionId, callback)
            return
        }
        connectionScope.launch(Dispatchers.Default) {
            kotlinx.coroutines.delay(3000L)
            sightingSeriesRequests.expire(detectionId, callback)
        }
    }

    internal fun deliverSightingSeries(data: Bundle?) {
        val id = data?.getString(ScanningServiceIpc.KEY_DETECTION_ID) ?: return
        sightingSeriesRequests.complete(id, SightingSeriesWire.fromBundle(data))
    }

    /**
     * Tell the service whether the app has anything on screen. Hidden: the service stops
     * pushing to this client (IpcClientVisibility.kt). Visible again: register and ask for the
     * full state, which also covers a client the service dropped in the meantime.
     */
    fun setAppVisible(visible: Boolean) {
        if (visible) {
            requestState()
        } else {
            sendDetectionCommand(ScanningServiceIpc.MSG_CLIENT_VISIBILITY, withReply = true) {
                putBoolean(ScanningServiceIpc.KEY_CLIENT_VISIBLE, false)
            }
        }
    }

    /** Follow the app's activities and report its visibility to the service ([setAppVisible]). */
    fun followAppVisibility(application: android.app.Application) {
        application.registerActivityLifecycleCallbacks(
            AppVisibilityTracker(onVisible = { setAppVisible(true) }, onHidden = { setAppVisible(false) })
        )
    }

    // Internal state update methods called by the handler
    internal fun updateState(
        isScanning: Boolean,
        detectionCount: Int,
        scanStatus: String,
        bleStatus: String,
        wifiStatus: String,
        locationStatus: String,
        cellularStatus: String,
        satelliteStatus: String,
        gnssMonitorStatus: String? = null
    ) {
        _isScanning.update { isScanning }
        _detectionCount.update { detectionCount }
        _scanStatus.update { scanStatus }
        _bleStatus.update { bleStatus }
        _wifiStatus.update { wifiStatus }
        _locationStatus.update { locationStatus }
        _cellularStatus.update { cellularStatus }
        _satelliteStatus.update { satelliteStatus }
        gnssMonitorStatus?.let { _gnssMonitorStatus.value = SubsystemStatus.fromIpcString(it) }
    }

    internal fun updateScanning(isScanning: Boolean) {
        _isScanning.update { isScanning }
    }

    internal fun updateDetectionCount(count: Int) {
        _detectionCount.update { count }
    }

    internal fun updateSubsystemStatus(
        bleStatus: String?,
        wifiStatus: String?,
        locationStatus: String?,
        cellularStatus: String?,
        satelliteStatus: String?,
        gnssMonitorStatus: String? = null
    ) {
        bleStatus?.let { status -> _bleStatus.update { status } }
        wifiStatus?.let { status -> _wifiStatus.update { status } }
        locationStatus?.let { status -> _locationStatus.update { status } }
        cellularStatus?.let { status -> _cellularStatus.update { status } }
        satelliteStatus?.let { status -> _satelliteStatus.update { status } }
        gnssMonitorStatus?.let { _gnssMonitorStatus.value = SubsystemStatus.fromIpcString(it) }
    }

    /** A missing or unreadable value leaves the last known status in place. */
    internal fun updateShannonStatus(ipcValue: String?) {
        val report = com.flockyou.shannon.ShannonStatusReport.fromIpcString(ipcValue) ?: return
        _shannonStatus.update { report }
    }

    internal fun updateSeenBleDevices(json: String?) {
        if (json == null) return
        try {
            val type = object : TypeToken<List<SeenDevice>>() {}.type
            val devices: List<SeenDevice> = ScanningServiceIpc.gson.fromJson(json, type)
            _seenBleDevices.update { devices }
        } catch (e: Exception) {
            Log.e(tag, "Failed to parse seen BLE devices JSON", e)
        }
    }

    internal fun updateSeenWifiNetworks(json: String?) {
        if (json == null) return
        try {
            val type = object : TypeToken<List<SeenDevice>>() {}.type
            val networks: List<SeenDevice> = ScanningServiceIpc.gson.fromJson(json, type)
            _seenWifiNetworks.update { networks }
        } catch (e: Exception) {
            Log.e(tag, "Failed to parse seen WiFi networks JSON", e)
        }
    }

    internal fun updateCellularData(
        cellStatusJson: String?,
        seenTowersJson: String?,
        anomaliesJson: String?,
        eventsJson: String?,
        cellInfoReportJson: String? = null
    ) {
        try {
            cellInfoReportJson?.let {
                // JSON "null" (no report / purged) parses to null and clears the copy
                val report = ScanningServiceIpc.gson.fromJson(it, com.flockyou.service.cellinfo.CellInfoReport::class.java)
                _cellInfoReport.value = report
            }
            cellStatusJson?.let {
                val status = ScanningServiceIpc.gson.fromJson(it, CellularMonitor.CellStatus::class.java)
                _cellStatus.update { status }
            }
            seenTowersJson?.let {
                val type = object : TypeToken<List<CellularMonitor.SeenCellTower>>() {}.type
                val towers: List<CellularMonitor.SeenCellTower> = ScanningServiceIpc.gson.fromJson(it, type)
                _seenCellTowers.update { towers }
            }
            anomaliesJson?.let {
                val type = object : TypeToken<List<CellularMonitor.CellularAnomaly>>() {}.type
                val anomalies: List<CellularMonitor.CellularAnomaly> = ScanningServiceIpc.gson.fromJson(it, type)
                _cellularAnomalies.update { anomalies }
            }
            eventsJson?.let {
                val type = object : TypeToken<List<CellularMonitor.CellularEvent>>() {}.type
                val events: List<CellularMonitor.CellularEvent> = ScanningServiceIpc.gson.fromJson(it, type)
                _cellularEvents.update { events }
            }
        } catch (e: Exception) {
            Log.e(tag, "Failed to parse cellular data JSON", e)
        }
    }

    internal fun updateSatelliteData(
        stateJson: String?,
        anomaliesJson: String?,
        historyJson: String?
    ) {
        try {
            stateJson?.let {
                val state = ScanningServiceIpc.gson.fromJson(it, com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState::class.java)
                _satelliteState.update { state }
            }
            anomaliesJson?.let {
                val type = object : TypeToken<List<com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly>>() {}.type
                val anomalies: List<com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly> = ScanningServiceIpc.gson.fromJson(it, type)
                _satelliteAnomalies.update { anomalies }
            }
            historyJson?.let {
                val type = object : TypeToken<List<com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionEvent>>() {}.type
                val history: List<com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionEvent> = ScanningServiceIpc.gson.fromJson(it, type)
                _satelliteHistory.update { history }
            }
        } catch (e: Exception) {
            Log.e(tag, "Failed to parse satellite data JSON", e)
        }
    }

    internal fun updateRogueWifiData(
        statusJson: String?,
        anomaliesJson: String?,
        suspiciousJson: String?,
        eventsJson: String? = null
    ) {
        try {
            statusJson?.let {
                val status = ScanningServiceIpc.gson.fromJson(it, RogueWifiMonitor.WifiEnvironmentStatus::class.java)
                _rogueWifiStatus.update { status }
            }
            anomaliesJson?.let {
                val type = object : TypeToken<List<RogueWifiMonitor.WifiAnomaly>>() {}.type
                val anomalies: List<RogueWifiMonitor.WifiAnomaly> = ScanningServiceIpc.gson.fromJson(it, type)
                _rogueWifiAnomalies.update { anomalies }
            }
            suspiciousJson?.let {
                val type = object : TypeToken<List<RogueWifiMonitor.SuspiciousNetwork>>() {}.type
                val networks: List<RogueWifiMonitor.SuspiciousNetwork> = ScanningServiceIpc.gson.fromJson(it, type)
                _suspiciousNetworks.update { networks }
            }
            eventsJson?.let {
                val type = object : TypeToken<List<RogueWifiMonitor.WifiEvent>>() {}.type
                val events: List<RogueWifiMonitor.WifiEvent> = ScanningServiceIpc.gson.fromJson(it, type)
                _rogueWifiEvents.update { events }
            }
        } catch (e: Exception) {
            Log.e(tag, "Failed to parse rogue WiFi data JSON", e)
        }
    }

    internal fun updateRfData(
        statusJson: String?,
        anomaliesJson: String?,
        dronesJson: String?,
        eventsJson: String? = null
    ) {
        try {
            statusJson?.let {
                val status = ScanningServiceIpc.gson.fromJson(it, RfSignalAnalyzer.RfEnvironmentStatus::class.java)
                _rfStatus.update { status }
            }
            anomaliesJson?.let {
                val type = object : TypeToken<List<RfSignalAnalyzer.RfAnomaly>>() {}.type
                val anomalies: List<RfSignalAnalyzer.RfAnomaly> = ScanningServiceIpc.gson.fromJson(it, type)
                _rfAnomalies.update { anomalies }
            }
            dronesJson?.let {
                val type = object : TypeToken<List<RfSignalAnalyzer.DroneInfo>>() {}.type
                val drones: List<RfSignalAnalyzer.DroneInfo> = ScanningServiceIpc.gson.fromJson(it, type)
                _detectedDrones.update { drones }
            }
            eventsJson?.let {
                val type = object : TypeToken<List<RfSignalAnalyzer.RfEvent>>() {}.type
                val events: List<RfSignalAnalyzer.RfEvent> = ScanningServiceIpc.gson.fromJson(it, type)
                _rfEvents.update { events }
            }
        } catch (e: Exception) {
            Log.e(tag, "Failed to parse RF data JSON", e)
        }
    }

    internal fun updateUltrasonicData(
        statusJson: String?,
        anomaliesJson: String?,
        beaconsJson: String?,
        eventsJson: String? = null
    ) {
        try {
            statusJson?.let {
                val status = ScanningServiceIpc.gson.fromJson(it, UltrasonicDetector.UltrasonicStatus::class.java)
                _ultrasonicStatus.update { status }
            }
            anomaliesJson?.let {
                val type = object : TypeToken<List<UltrasonicDetector.UltrasonicAnomaly>>() {}.type
                val anomalies: List<UltrasonicDetector.UltrasonicAnomaly> = ScanningServiceIpc.gson.fromJson(it, type)
                _ultrasonicAnomalies.update { anomalies }
            }
            beaconsJson?.let {
                val type = object : TypeToken<List<UltrasonicDetector.BeaconDetection>>() {}.type
                val beacons: List<UltrasonicDetector.BeaconDetection> = ScanningServiceIpc.gson.fromJson(it, type)
                _ultrasonicBeacons.update { beacons }
            }
            eventsJson?.let {
                val type = object : TypeToken<List<UltrasonicDetector.UltrasonicEvent>>() {}.type
                val events: List<UltrasonicDetector.UltrasonicEvent> = ScanningServiceIpc.gson.fromJson(it, type)
                _ultrasonicEvents.update { events }
            }
        } catch (e: Exception) {
            Log.e(tag, "Failed to parse ultrasonic data JSON", e)
        }
    }

    internal fun updateAdsbData(snapshotJson: String?) {
        try {
            val snapshot = snapshotJson?.let {
                ScanningServiceIpc.gson.fromJson(it, com.flockyou.adsb.live.AdsbLiveSnapshot::class.java)
            }
            _adsbLive.value = com.flockyou.adsb.live.AdsbIpc.sanitised(snapshot)
        } catch (e: Exception) {
            Log.e(tag, "Failed to parse aircraft data JSON", e)
        }
    }

    internal fun updateShannonData(anomaliesJson: String?, statisticsJson: String?) {
        try {
            anomaliesJson?.let {
                val type = object : TypeToken<List<com.flockyou.shannon.ShannonAnomaly>>() {}.type
                val anomalies: List<com.flockyou.shannon.ShannonAnomaly> = ScanningServiceIpc.gson.fromJson(it, type)
                _shannonAnomalies.update { anomalies }
            }
            statisticsJson?.let {
                // JSON "null" (monitor stopped / purged) parses to null and clears the copy
                val stats = ScanningServiceIpc.gson.fromJson(it, com.flockyou.shannon.ShannonDiagStatistics::class.java)
                _shannonStatistics.value = stats
            }
        } catch (e: Exception) {
            Log.e(tag, "Failed to parse Shannon data JSON", e)
        }
    }

    internal fun updateLastDetection(json: String?) {
        if (json == null) {
            _lastDetection.update { null }
            return
        }
        try {
            val detection = ScanningServiceIpc.gson.fromJson(json, com.flockyou.data.model.Detection::class.java)
            _lastDetection.update { detection }
        } catch (e: Exception) {
            Log.e(tag, "Failed to parse last detection JSON", e)
        }
    }

    internal fun updateActiveDetections(json: String?) {
        if (json == null) {
            _activeDetections.update { emptyList() }
            return
        }
        try {
            val type = object : TypeToken<List<com.flockyou.data.model.Detection>>() {}.type
            val detections: List<com.flockyou.data.model.Detection> = ScanningServiceIpc.gson.fromJson(json, type)
            _activeDetections.update { detections }
        } catch (e: Exception) {
            Log.e(tag, "Failed to parse active detections JSON", e)
        }
    }

    internal fun updateGnssData(
        statusJson: String?,
        satellitesJson: String?,
        anomaliesJson: String?,
        eventsJson: String?,
        measurementsJson: String?
    ) {
        try {
            statusJson?.let {
                val status = ScanningServiceIpc.gson.fromJson(it, com.flockyou.monitoring.GnssSatelliteMonitor.GnssEnvironmentStatus::class.java)
                _gnssStatus.update { status }
            }
            satellitesJson?.let {
                val type = object : TypeToken<List<com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo>>() {}.type
                val satellites: List<com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo> = ScanningServiceIpc.gson.fromJson(it, type)
                _gnssSatellites.update { satellites }
            }
            anomaliesJson?.let {
                val type = object : TypeToken<List<com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomaly>>() {}.type
                val anomalies: List<com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomaly> = ScanningServiceIpc.gson.fromJson(it, type)
                _gnssAnomalies.update { anomalies }
            }
            eventsJson?.let {
                val type = object : TypeToken<List<com.flockyou.monitoring.GnssSatelliteMonitor.GnssEvent>>() {}.type
                val events: List<com.flockyou.monitoring.GnssSatelliteMonitor.GnssEvent> = ScanningServiceIpc.gson.fromJson(it, type)
                _gnssEvents.update { events }
            }
            measurementsJson?.let {
                val measurements = ScanningServiceIpc.gson.fromJson(it, com.flockyou.monitoring.GnssSatelliteMonitor.GnssMeasurementData::class.java)
                _gnssMeasurements.update { measurements }
            }
        } catch (e: Exception) {
            Log.e(tag, "Failed to parse GNSS data JSON", e)
        }
    }

    internal fun updateDetectorHealth(json: String?) {
        if (json == null) {
            Log.w(tag, "Received null detector health JSON")
            return
        }
        try {
            Log.d(tag, "Received detector health JSON (${json.length} chars)")
            val type = object : TypeToken<Map<String, DetectorHealthStatus>>() {}.type
            val health: Map<String, DetectorHealthStatus> = ScanningServiceIpc.gson.fromJson(json, type)
            Log.d(tag, "Parsed detector health: ${health.size} detectors, running=${health.values.count { it.isRunning }}")
            Log.d(tag, "Current _detectorHealth value before update: ${_detectorHealth.value.size} detectors")
            _detectorHealth.update { health }
            Log.d(tag, "_detectorHealth value after update: ${_detectorHealth.value.size} detectors")
        } catch (e: Exception) {
            Log.e(tag, "Failed to parse detector health JSON: $json", e)
        }
    }

    internal fun updateErrorLog(json: String?) {
        if (json == null) return
        try {
            val type = object : TypeToken<List<ScanError>>() {}.type
            val errors: List<ScanError> = ScanningServiceIpc.gson.fromJson(json, type)
            _errorLog.update { errors }
        } catch (e: Exception) {
            Log.e(tag, "Failed to parse error log JSON", e)
        }
    }

    internal fun notifyDetectionRefresh() {
        _detectionRefreshEvent.tryEmit(Unit)
    }

    internal fun updateScanStats(json: String?) {
        if (json == null) return
        try {
            val stats: ScanStatistics = ScanningServiceIpc.gson.fromJson(json, ScanStatistics::class.java)
            _scanStats.update { stats }
        } catch (e: Exception) {
            Log.e(tag, "Failed to parse scan stats JSON", e)
        }
    }

    internal fun updateLearningModeEnabled(enabled: Boolean) {
        _learningModeEnabled.value = enabled
    }

    internal fun updateLiveScanConfig(json: String?) {
        if (json == null) return
        try {
            _liveScanConfig.value = ScanningServiceIpc.gson.fromJson(json, ScanConfig::class.java)
        } catch (e: Exception) {
            Log.e(tag, "Failed to parse scan config JSON", e)
        }
    }

    internal fun updateThreadingData(
        systemStateJson: String?,
        scannerStatesJson: String?,
        alertsJson: String?
    ) {
        try {
            systemStateJson?.let {
                val state = ScanningServiceIpc.gson.fromJson(
                    it,
                    com.flockyou.monitoring.ScannerThreadingMonitor.SystemThreadingState::class.java
                )
                _threadingSystemState.update { state }
            }
            scannerStatesJson?.let {
                val type = object : TypeToken<Map<String, com.flockyou.monitoring.ScannerThreadingMonitor.ScannerThreadState>>() {}.type
                val states: Map<String, com.flockyou.monitoring.ScannerThreadingMonitor.ScannerThreadState> = ScanningServiceIpc.gson.fromJson(it, type)
                _threadingScannerStates.update { states }
            }
            alertsJson?.let {
                val type = object : TypeToken<List<com.flockyou.monitoring.ScannerThreadingMonitor.ThreadingAlert>>() {}.type
                val alerts: List<com.flockyou.monitoring.ScannerThreadingMonitor.ThreadingAlert> = ScanningServiceIpc.gson.fromJson(it, type)
                _threadingAlerts.update { alerts }
            }
        } catch (e: Exception) {
            Log.e(tag, "Failed to parse threading data JSON", e)
        }
    }
}
