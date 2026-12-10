package com.flockyou.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.*
import android.util.Log
import com.google.gson.Gson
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
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * IPC constants for communication between main process and scanning service process.
 */
object ScanningServiceIpc {
    private const val TAG = "ScanningServiceIpc"

    // Gson instance for JSON serialization (thread-safe)
    val gson: Gson = Gson()

    // Message types from client to service
    const val MSG_REGISTER_CLIENT = 1
    const val MSG_UNREGISTER_CLIENT = 2
    const val MSG_REQUEST_STATE = 3
    const val MSG_START_SCANNING = 4
    const val MSG_STOP_SCANNING = 5
    const val MSG_CLEAR_SEEN_DEVICES = 6
    const val MSG_RESET_DETECTION_COUNT = 7
    const val MSG_CLEAR_CELLULAR_HISTORY = 8
    const val MSG_CLEAR_SATELLITE_HISTORY = 9
    const val MSG_CLEAR_ERRORS = 10
    const val MSG_CLEAR_LEARNED_SIGNATURES = 11
    const val MSG_REQUEST_THREADING_DATA = 12

    // Message types from service to client
    const val MSG_STATE_UPDATE = 100
    const val MSG_SCANNING_STARTED = 101
    const val MSG_SCANNING_STOPPED = 102
    const val MSG_DETECTION_COUNT = 103
    const val MSG_ERROR = 104
    const val MSG_SUBSYSTEM_STATUS = 105
    const val MSG_SEEN_BLE_DEVICES = 106
    const val MSG_SEEN_WIFI_NETWORKS = 107
    const val MSG_CELLULAR_DATA = 108
    const val MSG_SATELLITE_DATA = 109
    const val MSG_ROGUE_WIFI_DATA = 110
    const val MSG_RF_DATA = 111
    const val MSG_ULTRASONIC_DATA = 112
    const val MSG_LAST_DETECTION = 113
    const val MSG_GNSS_DATA = 114
    const val MSG_DETECTOR_HEALTH = 115
    const val MSG_ERROR_LOG = 116
    const val MSG_DETECTION_REFRESH = 117
    const val MSG_SCAN_STATS = 118
    const val MSG_THREADING_DATA = 119
    const val MSG_ACTIVE_DETECTIONS = 120

    /** Message to notify service that Android Auto is connected - enables boost mode */
    const val MSG_ANDROID_AUTO_CONNECTED = 130

    /** Message to notify service that Android Auto is disconnected - disables boost mode */
    const val MSG_ANDROID_AUTO_DISCONNECTED = 131

    /** Message to request current boost mode status */
    const val MSG_REQUEST_BOOST_STATUS = 132

    /** Message sent from service with boost mode status */
    const val MSG_BOOST_STATUS = 133

    /** Message sent from service with battery-adaptive mode state */
    const val MSG_BATTERY_STATE = 134

    /** Message sent from service with cross-domain correlation analysis results */
    const val MSG_CORRELATION_RESULTS = 135

    /** Message to update scan settings (wifi interval, BLE duration, protocol enables) */
    const val MSG_UPDATE_SCAN_SETTINGS = 14

    // Bundle keys for state data
    const val KEY_IS_SCANNING = "is_scanning"
    const val KEY_DETECTION_COUNT = "detection_count"
    const val KEY_HIGH_THREAT_COUNT = "high_threat_count"
    const val KEY_SCAN_STATUS = "scan_status"
    const val KEY_BLE_STATUS = "ble_status"
    const val KEY_WIFI_STATUS = "wifi_status"
    const val KEY_LOCATION_STATUS = "location_status"
    const val KEY_CELLULAR_STATUS = "cellular_status"
    const val KEY_SATELLITE_STATUS = "satellite_status"
    const val KEY_ERROR_MESSAGE = "error_message"

    // Bundle keys for scan settings
    const val KEY_WIFI_INTERVAL = "wifi_interval"
    const val KEY_BLE_DURATION = "ble_duration"
    const val KEY_ENABLE_BLE = "enable_ble"
    const val KEY_ENABLE_WIFI = "enable_wifi"
    const val KEY_ENABLE_CELLULAR = "enable_cellular"
    const val KEY_TRACK_SEEN_DEVICES = "track_seen_devices"

    // Bundle keys for complex JSON data
    const val KEY_JSON_DATA = "json_data"
    const val KEY_CELL_STATUS_JSON = "cell_status_json"
    const val KEY_SEEN_TOWERS_JSON = "seen_towers_json"
    const val KEY_CELLULAR_ANOMALIES_JSON = "cellular_anomalies_json"
    const val KEY_CELLULAR_EVENTS_JSON = "cellular_events_json"
    const val KEY_SATELLITE_STATE_JSON = "satellite_state_json"
    const val KEY_SATELLITE_ANOMALIES_JSON = "satellite_anomalies_json"
    const val KEY_SATELLITE_HISTORY_JSON = "satellite_history_json"
    const val KEY_ROGUE_WIFI_STATUS_JSON = "rogue_wifi_status_json"
    const val KEY_ROGUE_WIFI_ANOMALIES_JSON = "rogue_wifi_anomalies_json"
    const val KEY_SUSPICIOUS_NETWORKS_JSON = "suspicious_networks_json"
    const val KEY_RF_STATUS_JSON = "rf_status_json"
    const val KEY_RF_ANOMALIES_JSON = "rf_anomalies_json"
    const val KEY_DETECTED_DRONES_JSON = "detected_drones_json"
    const val KEY_ULTRASONIC_STATUS_JSON = "ultrasonic_status_json"
    const val KEY_ULTRASONIC_ANOMALIES_JSON = "ultrasonic_anomalies_json"
    const val KEY_ULTRASONIC_BEACONS_JSON = "ultrasonic_beacons_json"
    const val KEY_LAST_DETECTION_JSON = "last_detection_json"
    const val KEY_GNSS_STATUS_JSON = "gnss_status_json"
    const val KEY_GNSS_SATELLITES_JSON = "gnss_satellites_json"
    const val KEY_GNSS_ANOMALIES_JSON = "gnss_anomalies_json"
    const val KEY_GNSS_EVENTS_JSON = "gnss_events_json"
    const val KEY_GNSS_MEASUREMENTS_JSON = "gnss_measurements_json"
    const val KEY_DETECTOR_HEALTH_JSON = "detector_health_json"
    const val KEY_ERROR_LOG_JSON = "error_log_json"
    const val KEY_SCAN_STATS_JSON = "scan_stats_json"
    const val KEY_THREADING_SYSTEM_STATE_JSON = "threading_system_state_json"
    const val KEY_THREADING_SCANNER_STATES_JSON = "threading_scanner_states_json"
    const val KEY_THREADING_ALERTS_JSON = "threading_alerts_json"
    const val KEY_ACTIVE_DETECTIONS_JSON = "active_detections_json"
    const val KEY_BOOST_MODE_ACTIVE = "boost_mode_active"

    // Client -> service: stop the service for good (clears enabled flag + restart alarms)
    const val MSG_STOP_SERVICE_COMPLETELY = 15
    // Client -> service: wipe the service-side in-memory (ephemeral) detection list
    const val MSG_CLEAR_EPHEMERAL_DETECTIONS = 16
    // Client -> service: request enriched detector data for one detection (KEY_DETECTION_ID)
    const val MSG_REQUEST_ENRICHED_DATA = 17
    // Client -> service: replace one in-memory detection (KEY_DETECTION_JSON)
    const val MSG_UPDATE_EPHEMERAL_DETECTION = 18
    // Client -> service: delete one in-memory detection (KEY_DETECTION_ID)
    const val MSG_DELETE_EPHEMERAL_DETECTION = 19
    // Client -> service: learn the signature of a stored detection (KEY_DETECTION_ID)
    const val MSG_LEARN_DEVICE_SIGNATURE = 20
    // Client -> service: wipe the in-memory WiFi / RF anomaly and event lists (quick wipe)
    const val MSG_CLEAR_WIFI_RF_ANOMALIES = 40
    const val KEY_DETECTION_JSON = "detection_json"
    // Service -> client: in-memory detections (ephemeral mode / database unavailable)
    const val MSG_EPHEMERAL_DETECTIONS = 136
    // Service -> client: reply to MSG_REQUEST_ENRICHED_DATA
    const val MSG_ENRICHED_DATA = 137

    // Optional extra fields for MSG_UPDATE_SCAN_SETTINGS
    const val KEY_INACTIVE_TIMEOUT = "inactive_timeout"          // seconds
    const val KEY_SEEN_DEVICE_TIMEOUT = "seen_device_timeout"    // minutes

    const val KEY_DETECTION_ID = "detection_id"
    const val KEY_EPHEMERAL_DETECTIONS_JSON = "ephemeral_detections_json"
    const val KEY_CORRELATED_THREATS_JSON = "correlated_threats_json"
    const val KEY_ENRICHED_DATA_JSON = "enriched_data_json"
    const val KEY_ENRICHED_DATA_CLASS = "enriched_data_class"

    // MSG_BATTERY_STATE bundle keys
    const val KEY_BATTERY_MODE = "mode"
    const val KEY_BATTERY_MODE_NAME = "modeName"
    const val KEY_BATTERY_PERCENT = "batteryPercent"
    const val KEY_BATTERY_CHARGING = "isCharging"

    /** Battery-adaptive scanning state as reported by the service process. */
    data class BatteryState(
        val modeId: String,
        val modeName: String,
        val batteryPercent: Int,
        val isCharging: Boolean
    )

    /**
     * Handler for incoming messages from the scanning service.
     * Uses a background HandlerThread to process messages and deserialize JSON
     * off the main thread, then updates StateFlows (which are thread-safe).
     *
     * All message handling is wrapped in try-catch to prevent the handler thread
     * from dying due to unexpected exceptions (robust error handling).
     */
    class IncomingHandler(
        private val connection: ScanningServiceConnection,
        looper: Looper
    ) : Handler(looper) {
        override fun handleMessage(msg: Message) {
            Log.d(TAG, "IncomingHandler received message: ${msg.what}")
            try {
                when (msg.what) {
                    MSG_STATE_UPDATE -> {
                        Log.d(TAG, "Processing MSG_STATE_UPDATE")
                        val bundle = msg.data
                        val isScanning = bundle.getBoolean(KEY_IS_SCANNING, false)
                        val scanStatus = bundle.getString(KEY_SCAN_STATUS, "Idle")
                        Log.d(TAG, "State update: isScanning=$isScanning, scanStatus=$scanStatus")
                        connection.updateState(
                            isScanning = isScanning,
                            detectionCount = bundle.getInt(KEY_DETECTION_COUNT, 0),
                            scanStatus = scanStatus,
                            bleStatus = bundle.getString(KEY_BLE_STATUS, "Idle"),
                            wifiStatus = bundle.getString(KEY_WIFI_STATUS, "Idle"),
                            locationStatus = bundle.getString(KEY_LOCATION_STATUS, "Idle"),
                            cellularStatus = bundle.getString(KEY_CELLULAR_STATUS, "Idle"),
                            satelliteStatus = bundle.getString(KEY_SATELLITE_STATUS, "Idle")
                        )
                    }
                    MSG_SCANNING_STARTED -> {
                        connection.updateScanning(true)
                    }
                    MSG_SCANNING_STOPPED -> {
                        connection.updateScanning(false)
                    }
                    MSG_DETECTION_COUNT -> {
                        connection.updateDetectionCount(msg.arg1)
                    }
                    MSG_ERROR -> {
                        val errorMsg = msg.data?.getString(KEY_ERROR_MESSAGE) ?: "Unknown error"
                        Log.e(TAG, "Service error: $errorMsg")
                    }
                    MSG_SUBSYSTEM_STATUS -> {
                        val bundle = msg.data
                        connection.updateSubsystemStatus(
                            bleStatus = bundle.getString(KEY_BLE_STATUS),
                            wifiStatus = bundle.getString(KEY_WIFI_STATUS),
                            locationStatus = bundle.getString(KEY_LOCATION_STATUS),
                            cellularStatus = bundle.getString(KEY_CELLULAR_STATUS),
                            satelliteStatus = bundle.getString(KEY_SATELLITE_STATUS)
                        )
                    }
                    MSG_SEEN_BLE_DEVICES -> {
                        val json = msg.data?.getString(KEY_JSON_DATA)
                        connection.updateSeenBleDevices(json)
                    }
                    MSG_SEEN_WIFI_NETWORKS -> {
                        val json = msg.data?.getString(KEY_JSON_DATA)
                        connection.updateSeenWifiNetworks(json)
                    }
                    MSG_CELLULAR_DATA -> {
                        val bundle = msg.data
                        connection.updateCellularData(
                            cellStatusJson = bundle?.getString(KEY_CELL_STATUS_JSON),
                            seenTowersJson = bundle?.getString(KEY_SEEN_TOWERS_JSON),
                            anomaliesJson = bundle?.getString(KEY_CELLULAR_ANOMALIES_JSON),
                            eventsJson = bundle?.getString(KEY_CELLULAR_EVENTS_JSON)
                        )
                    }
                    MSG_SATELLITE_DATA -> {
                        val bundle = msg.data
                        connection.updateSatelliteData(
                            stateJson = bundle?.getString(KEY_SATELLITE_STATE_JSON),
                            anomaliesJson = bundle?.getString(KEY_SATELLITE_ANOMALIES_JSON),
                            historyJson = bundle?.getString(KEY_SATELLITE_HISTORY_JSON)
                        )
                    }
                    MSG_ROGUE_WIFI_DATA -> {
                        val bundle = msg.data
                        connection.updateRogueWifiData(
                            statusJson = bundle?.getString(KEY_ROGUE_WIFI_STATUS_JSON),
                            anomaliesJson = bundle?.getString(KEY_ROGUE_WIFI_ANOMALIES_JSON),
                            suspiciousJson = bundle?.getString(KEY_SUSPICIOUS_NETWORKS_JSON)
                        )
                    }
                    MSG_RF_DATA -> {
                        val bundle = msg.data
                        connection.updateRfData(
                            statusJson = bundle?.getString(KEY_RF_STATUS_JSON),
                            anomaliesJson = bundle?.getString(KEY_RF_ANOMALIES_JSON),
                            dronesJson = bundle?.getString(KEY_DETECTED_DRONES_JSON)
                        )
                    }
                    MSG_ULTRASONIC_DATA -> {
                        val bundle = msg.data
                        connection.updateUltrasonicData(
                            statusJson = bundle?.getString(KEY_ULTRASONIC_STATUS_JSON),
                            anomaliesJson = bundle?.getString(KEY_ULTRASONIC_ANOMALIES_JSON),
                            beaconsJson = bundle?.getString(KEY_ULTRASONIC_BEACONS_JSON)
                        )
                    }
                    MSG_LAST_DETECTION -> {
                        val json = msg.data?.getString(KEY_LAST_DETECTION_JSON)
                        connection.updateLastDetection(json)
                    }
                    MSG_GNSS_DATA -> {
                        val bundle = msg.data
                        connection.updateGnssData(
                            statusJson = bundle?.getString(KEY_GNSS_STATUS_JSON),
                            satellitesJson = bundle?.getString(KEY_GNSS_SATELLITES_JSON),
                            anomaliesJson = bundle?.getString(KEY_GNSS_ANOMALIES_JSON),
                            eventsJson = bundle?.getString(KEY_GNSS_EVENTS_JSON),
                            measurementsJson = bundle?.getString(KEY_GNSS_MEASUREMENTS_JSON)
                        )
                    }
                    MSG_DETECTOR_HEALTH -> {
                        Log.d(TAG, "Processing MSG_DETECTOR_HEALTH")
                        val json = msg.data?.getString(KEY_DETECTOR_HEALTH_JSON)
                        Log.d(TAG, "Detector health JSON length: ${json?.length ?: 0}")
                        connection.updateDetectorHealth(json)
                    }
                    MSG_ERROR_LOG -> {
                        val json = msg.data?.getString(KEY_ERROR_LOG_JSON)
                        connection.updateErrorLog(json)
                    }
                    MSG_DETECTION_REFRESH -> {
                        connection.notifyDetectionRefresh()
                    }
                    MSG_SCAN_STATS -> {
                        val json = msg.data?.getString(KEY_SCAN_STATS_JSON)
                        connection.updateScanStats(json)
                    }
                    MSG_THREADING_DATA -> {
                        val bundle = msg.data
                        connection.updateThreadingData(
                            systemStateJson = bundle?.getString(KEY_THREADING_SYSTEM_STATE_JSON),
                            scannerStatesJson = bundle?.getString(KEY_THREADING_SCANNER_STATES_JSON),
                            alertsJson = bundle?.getString(KEY_THREADING_ALERTS_JSON)
                        )
                    }
                    MSG_ACTIVE_DETECTIONS -> {
                        val json = msg.data?.getString(KEY_ACTIVE_DETECTIONS_JSON)
                        connection.updateActiveDetections(json)
                    }
                    MSG_BOOST_STATUS -> {
                        val isActive = msg.data?.getBoolean(KEY_BOOST_MODE_ACTIVE, false) ?: false
                        connection._isBoostModeActive.update { isActive }
                        Log.d(TAG, "Boost mode status: $isActive")
                    }
                    MSG_BATTERY_STATE -> {
                        val bundle = msg.data ?: return
                        connection.updateBatteryState(
                            BatteryState(
                                modeId = bundle.getString(KEY_BATTERY_MODE, ""),
                                modeName = bundle.getString(KEY_BATTERY_MODE_NAME, ""),
                                batteryPercent = bundle.getInt(KEY_BATTERY_PERCENT, -1),
                                isCharging = bundle.getBoolean(KEY_BATTERY_CHARGING, false)
                            )
                        )
                    }
                    MSG_CORRELATION_RESULTS -> {
                        connection.updateCorrelatedThreats(msg.data?.getString(KEY_CORRELATED_THREATS_JSON))
                    }
                    MSG_EPHEMERAL_DETECTIONS -> {
                        connection.updateEphemeralDetections(msg.data?.getString(KEY_EPHEMERAL_DETECTIONS_JSON))
                    }
                    MSG_ENRICHED_DATA -> {
                        val bundle = msg.data ?: return
                        connection.deliverEnrichedData(
                            detectionId = bundle.getString(KEY_DETECTION_ID),
                            json = bundle.getString(KEY_ENRICHED_DATA_JSON),
                            className = bundle.getString(KEY_ENRICHED_DATA_CLASS)
                        )
                    }
                    else -> super.handleMessage(msg)
                }
            } catch (e: Exception) {
                // Log the error but don't let it crash the handler thread
                Log.e(TAG, "Error handling IPC message ${msg.what}: ${e.message}", e)
            }
        }
    }
}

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

    // RF signal analysis data (mirrored from service process)
    private val _rfStatus = MutableStateFlow<RfSignalAnalyzer.RfEnvironmentStatus?>(null)
    val rfStatus: StateFlow<RfSignalAnalyzer.RfEnvironmentStatus?> = _rfStatus.asStateFlow()

    private val _rfAnomalies = MutableStateFlow<List<RfSignalAnalyzer.RfAnomaly>>(emptyList())
    val rfAnomalies: StateFlow<List<RfSignalAnalyzer.RfAnomaly>> = _rfAnomalies.asStateFlow()

    private val _detectedDrones = MutableStateFlow<List<RfSignalAnalyzer.DroneInfo>>(emptyList())
    val detectedDrones: StateFlow<List<RfSignalAnalyzer.DroneInfo>> = _detectedDrones.asStateFlow()

    // Ultrasonic detection data (mirrored from service process)
    private val _ultrasonicStatus = MutableStateFlow<UltrasonicDetector.UltrasonicStatus?>(null)
    val ultrasonicStatus: StateFlow<UltrasonicDetector.UltrasonicStatus?> = _ultrasonicStatus.asStateFlow()

    private val _ultrasonicAnomalies = MutableStateFlow<List<UltrasonicDetector.UltrasonicAnomaly>>(emptyList())
    val ultrasonicAnomalies: StateFlow<List<UltrasonicDetector.UltrasonicAnomaly>> = _ultrasonicAnomalies.asStateFlow()

    private val _ultrasonicBeacons = MutableStateFlow<List<UltrasonicDetector.BeaconDetection>>(emptyList())
    val ultrasonicBeacons: StateFlow<List<UltrasonicDetector.BeaconDetection>> = _ultrasonicBeacons.asStateFlow()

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

    // Detector health status (mirrored from service process)
    private val _detectorHealth = MutableStateFlow<Map<String, DetectorHealthStatus>>(emptyMap())
    val detectorHealth: StateFlow<Map<String, DetectorHealthStatus>> = _detectorHealth.asStateFlow()

    // Error log (mirrored from service process)
    private val _errorLog = MutableStateFlow<List<ScanError>>(emptyList())
    val errorLog: StateFlow<List<ScanError>> = _errorLog.asStateFlow()

    // Scan statistics (mirrored from service process)
    private val _scanStats = MutableStateFlow(ScanStatistics())
    val scanStats: StateFlow<ScanStatistics> = _scanStats.asStateFlow()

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

    /** Cross-domain correlated threats computed in the service process. */
    private val _correlatedThreats = MutableStateFlow<List<com.flockyou.ai.correlation.CorrelatedThreat>>(emptyList())
    val correlatedThreats: StateFlow<List<com.flockyou.ai.correlation.CorrelatedThreat>> = _correlatedThreats.asStateFlow()

    /**
     * Detections held only in the service's memory (ephemeral mode, or database unavailable).
     * Empty in normal persistent mode - read the database for those.
     */
    private val _ephemeralDetections = MutableStateFlow<List<com.flockyou.data.model.Detection>>(emptyList())
    val ephemeralDetections: StateFlow<List<com.flockyou.data.model.Detection>> = _ephemeralDetections.asStateFlow()

    // Set by unbind(): this connection object is finished (thread and scope are gone)
    @Volatile
    private var released = false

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
            _isBound.update { false }
            _lastConnectionError.update { "Service disconnected" }

            // Attempt to reconnect automatically
            scheduleReconnect()
        }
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
    }

    /** Replace one service-side in-memory detection (review / false-positive / note edits). */
    fun updateEphemeralDetection(detection: com.flockyou.data.model.Detection) {
        val sent = sendDetectionCommand(ScanningServiceIpc.MSG_UPDATE_EPHEMERAL_DETECTION) {
            putString(ScanningServiceIpc.KEY_DETECTION_JSON, ScanningServiceIpc.gson.toJson(detection))
        }
        if (sent) _ephemeralDetections.update { list -> list.map { if (it.id == detection.id) detection else it } }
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

    private fun sendDetectionCommand(what: Int, fill: Bundle.() -> Unit): Boolean {
        val messenger = serviceMessenger ?: return false
        return try {
            messenger.send(Message.obtain(null, what).apply { data = Bundle().apply(fill) })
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

    internal fun updateEphemeralDetections(json: String?) {
        if (json == null) {
            _ephemeralDetections.update { emptyList() }
            return
        }
        try {
            val type = object : TypeToken<List<com.flockyou.data.model.Detection>>() {}.type
            val detections: List<com.flockyou.data.model.Detection> = ScanningServiceIpc.gson.fromJson(json, type)
            _ephemeralDetections.update { detections }
        } catch (e: Exception) {
            Log.e(tag, "Failed to parse ephemeral detections JSON", e)
        }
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
        satelliteStatus: String
    ) {
        _isScanning.update { isScanning }
        _detectionCount.update { detectionCount }
        _scanStatus.update { scanStatus }
        _bleStatus.update { bleStatus }
        _wifiStatus.update { wifiStatus }
        _locationStatus.update { locationStatus }
        _cellularStatus.update { cellularStatus }
        _satelliteStatus.update { satelliteStatus }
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
        satelliteStatus: String?
    ) {
        bleStatus?.let { status -> _bleStatus.update { status } }
        wifiStatus?.let { status -> _wifiStatus.update { status } }
        locationStatus?.let { status -> _locationStatus.update { status } }
        cellularStatus?.let { status -> _cellularStatus.update { status } }
        satelliteStatus?.let { status -> _satelliteStatus.update { status } }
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
        eventsJson: String?
    ) {
        try {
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
        suspiciousJson: String?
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
        } catch (e: Exception) {
            Log.e(tag, "Failed to parse rogue WiFi data JSON", e)
        }
    }

    internal fun updateRfData(
        statusJson: String?,
        anomaliesJson: String?,
        dronesJson: String?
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
        } catch (e: Exception) {
            Log.e(tag, "Failed to parse RF data JSON", e)
        }
    }

    internal fun updateUltrasonicData(
        statusJson: String?,
        anomaliesJson: String?,
        beaconsJson: String?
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
        } catch (e: Exception) {
            Log.e(tag, "Failed to parse ultrasonic data JSON", e)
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
