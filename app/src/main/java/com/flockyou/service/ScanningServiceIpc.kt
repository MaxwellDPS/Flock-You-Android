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
    /** [com.flockyou.shannon.ShannonStatusReport.toIpcString]; in MSG_STATE_UPDATE and MSG_SUBSYSTEM_STATUS */
    const val KEY_SHANNON_STATUS = "shannon_status"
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
    /** The service's live ScanConfig (ScanningServiceState.currentSettings), sent with MSG_SCAN_STATS. */
    const val KEY_SCAN_CONFIG_JSON = "scan_config_json"
    /** ScanningServiceState.learningModeEnabled, sent with MSG_SCAN_STATS. */
    const val KEY_LEARNING_MODE_ENABLED = "learning_mode_enabled"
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
    // Client -> service: add a detection made in the UI process (Flipper Zero, TPMS) to the
    // service's in-memory list, the one the app shows in ephemeral mode (KEY_DETECTION_JSON).
    // Ignored unless the service is storing in memory.
    const val MSG_ADD_EPHEMERAL_DETECTION = 21
    // Client -> service: wipe the in-memory WiFi / RF anomaly and event lists (quick wipe)
    const val MSG_CLEAR_WIFI_RF_ANOMALIES = 40
    const val KEY_DETECTION_JSON = "detection_json"
    // 136 was MSG_EPHEMERAL_DETECTIONS: the whole in-memory list in one capped message.
    // Replaced by MSG_EPHEMERAL_SYNC; the number is not reused.
    // Service -> client: one chunk of an in-memory detection list transfer (ephemeral mode /
    // database unavailable). Snapshots and deltas, see EphemeralSync.kt; keys in EphemeralSyncWire.
    const val MSG_EPHEMERAL_SYNC = 170
    // Client -> service: send the in-memory list again as a snapshot (a transfer was damaged).
    // Carries EphemeralSyncWire.KEY_HELD_EPOCH / KEY_HELD_REVISION, as MSG_REQUEST_STATE does.
    const val MSG_REQUEST_EPHEMERAL_SNAPSHOT = 70
    // Client -> service: the client has nothing on screen (KEY_CLIENT_VISIBLE false) and wants no
    // pushes until it asks for the state again (IpcClientVisibility.kt).
    const val MSG_CLIENT_VISIBILITY = 71
    const val KEY_CLIENT_VISIBLE = "client_visible"
    // Client -> service: the sightings held in memory for one detection (KEY_DETECTION_ID);
    // answered with MSG_SIGHTING_SERIES (keys in SightingSeriesWire).
    const val MSG_REQUEST_SIGHTING_SERIES = 72
    const val MSG_SIGHTING_SERIES = 171
    // Client -> service: a detection made from Flipper Zero data in the main process, to be run
    // through the service's detection processing (KEY_DETECTION_JSON + FlipperIngestWire keys);
    // answered with MSG_FLIPPER_DETECTION_RESULT. See FlipperIngest.kt.
    const val MSG_INGEST_FLIPPER_DETECTION = 80
    const val MSG_FLIPPER_DETECTION_RESULT = 180
    // Service -> client: reply to MSG_REQUEST_ENRICHED_DATA
    const val MSG_ENRICHED_DATA = 137
    // Service -> client: Home flags (mic FGS refused, DB available, high-activity devices,
    // Shannon diag status). Payload keys are ServiceFlagsCodec.KEY_*; codec in ServiceFlags.kt.
    const val MSG_SERVICE_FLAGS = 138
    const val KEY_SERVICE_FLAGS_MIC_REFUSED = ServiceFlagsCodec.KEY_MIC_FOREGROUND_REFUSED
    const val KEY_SERVICE_FLAGS_DATABASE_AVAILABLE = ServiceFlagsCodec.KEY_DATABASE_AVAILABLE
    const val KEY_SERVICE_FLAGS_HIGH_ACTIVITY = ServiceFlagsCodec.KEY_HIGH_ACTIVITY_DEVICES
    const val KEY_SERVICE_FLAGS_SHANNON_STATUS = ServiceFlagsCodec.KEY_SHANNON_DIAG_STATUS
    // Service -> client: Shannon SDM anomalies (bounded, newest first) + decoder statistics
    const val MSG_SHANNON_DATA = 139
    const val KEY_SHANNON_ANOMALIES_JSON = "shannon_anomalies_json"
    const val KEY_SHANNON_STATISTICS_JSON = "shannon_statistics_json"
    // Service -> client: aircraft receiver snapshot (state, counters, bounded aircraft list)
    const val MSG_ADSB_DATA = 140
    // Client -> service: "Allow USB access" for the aircraft receiver's RTL-SDR stick; the
    // service shows Android's USB permission dialog (AdsbSubsystem.requestAdsbUsbPermission)
    const val MSG_ADSB_REQUEST_USB_PERMISSION = 81
    const val KEY_ADSB_SNAPSHOT_JSON = "adsb_snapshot_json"

    // Sensor streams added for the sensor pages (advanced-data manifest 15f-15i). Each list is
    // bounded (IpcPayloadLimits) and newest first; carried in the existing per-sensor messages.
    /** In MSG_CELLULAR_DATA: per-SIM CellInfoReport; JSON "null" when there is none (cleared). */
    const val KEY_CELL_INFO_REPORT_JSON = "cell_info_report_json"
    /** In MSG_ROGUE_WIFI_DATA: RogueWifiMonitor.WifiEvent list. */
    const val KEY_ROGUE_WIFI_EVENTS_JSON = "rogue_wifi_events_json"
    /** In MSG_RF_DATA: RfSignalAnalyzer.RfEvent list. */
    const val KEY_RF_EVENTS_JSON = "rf_events_json"
    /** In MSG_ULTRASONIC_DATA: UltrasonicDetector.UltrasonicEvent list. */
    const val KEY_ULTRASONIC_EVENTS_JSON = "ultrasonic_events_json"
    /** In MSG_STATE_UPDATE / MSG_SUBSYSTEM_STATUS: GNSS monitor SubsystemStatus.toIpcString(). */
    const val KEY_GNSS_MONITOR_STATUS = "gnss_monitor_status"

    // Optional extra fields for MSG_UPDATE_SCAN_SETTINGS
    const val KEY_INACTIVE_TIMEOUT = "inactive_timeout"          // seconds
    const val KEY_SEEN_DEVICE_TIMEOUT = "seen_device_timeout"    // minutes

    const val KEY_DETECTION_ID = "detection_id"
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
                            satelliteStatus = bundle.getString(KEY_SATELLITE_STATUS, "Idle"),
                            gnssMonitorStatus = bundle.getString(KEY_GNSS_MONITOR_STATUS)
                        )
                        connection.updateShannonStatus(bundle.getString(KEY_SHANNON_STATUS))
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
                            satelliteStatus = bundle.getString(KEY_SATELLITE_STATUS),
                            gnssMonitorStatus = bundle.getString(KEY_GNSS_MONITOR_STATUS)
                        )
                        connection.updateShannonStatus(bundle.getString(KEY_SHANNON_STATUS))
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
                            eventsJson = bundle?.getString(KEY_CELLULAR_EVENTS_JSON),
                            cellInfoReportJson = bundle?.getString(KEY_CELL_INFO_REPORT_JSON)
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
                            suspiciousJson = bundle?.getString(KEY_SUSPICIOUS_NETWORKS_JSON),
                            eventsJson = bundle?.getString(KEY_ROGUE_WIFI_EVENTS_JSON)
                        )
                    }
                    MSG_RF_DATA -> {
                        val bundle = msg.data
                        connection.updateRfData(
                            statusJson = bundle?.getString(KEY_RF_STATUS_JSON),
                            anomaliesJson = bundle?.getString(KEY_RF_ANOMALIES_JSON),
                            dronesJson = bundle?.getString(KEY_DETECTED_DRONES_JSON),
                            eventsJson = bundle?.getString(KEY_RF_EVENTS_JSON)
                        )
                    }
                    MSG_ULTRASONIC_DATA -> {
                        val bundle = msg.data
                        connection.updateUltrasonicData(
                            statusJson = bundle?.getString(KEY_ULTRASONIC_STATUS_JSON),
                            anomaliesJson = bundle?.getString(KEY_ULTRASONIC_ANOMALIES_JSON),
                            beaconsJson = bundle?.getString(KEY_ULTRASONIC_BEACONS_JSON),
                            eventsJson = bundle?.getString(KEY_ULTRASONIC_EVENTS_JSON)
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
                        connection.updateLiveScanConfig(msg.data?.getString(KEY_SCAN_CONFIG_JSON))
                        msg.data?.takeIf { it.containsKey(KEY_LEARNING_MODE_ENABLED) }?.let {
                            connection.updateLearningModeEnabled(it.getBoolean(KEY_LEARNING_MODE_ENABLED))
                        }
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
                    MSG_EPHEMERAL_SYNC -> {
                        connection.onEphemeralSyncChunk(msg.data)
                    }
                    MSG_SIGHTING_SERIES -> {
                        connection.deliverSightingSeries(msg.data)
                    }
                    MSG_FLIPPER_DETECTION_RESULT -> {
                        connection.deliverFlipperIngestReply(msg.data)
                    }
                    MSG_ENRICHED_DATA -> {
                        val bundle = msg.data ?: return
                        connection.deliverEnrichedData(
                            detectionId = bundle.getString(KEY_DETECTION_ID),
                            json = bundle.getString(KEY_ENRICHED_DATA_JSON),
                            className = bundle.getString(KEY_ENRICHED_DATA_CLASS)
                        )
                    }
                    MSG_SHANNON_DATA -> {
                        val bundle = msg.data
                        connection.updateShannonData(
                            anomaliesJson = bundle?.getString(KEY_SHANNON_ANOMALIES_JSON),
                            statisticsJson = bundle?.getString(KEY_SHANNON_STATISTICS_JSON)
                        )
                    }
                    MSG_ADSB_DATA -> {
                        connection.updateAdsbData(msg.data?.getString(KEY_ADSB_SNAPSHOT_JSON))
                    }
                    MSG_SERVICE_FLAGS -> {
                        // Decoded here on the handler thread, like the other messages
                        connection.updateServiceFlags(ServiceFlagsCodec.fromBundle(msg.data))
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
