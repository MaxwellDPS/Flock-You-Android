package com.flockyou.ui.screens

import androidx.compose.runtime.Immutable
import com.flockyou.ai.correlation.CorrelatedThreat
import com.flockyou.baseline.BaselineAssessment
import com.flockyou.data.AiAnalysisResult
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.monitoring.GnssSatelliteMonitor
import com.flockyou.monitoring.SatelliteMonitor
import com.flockyou.monitoring.ScannerThreadingMonitor
import com.flockyou.scanner.esp.EspSnifferStatus
import com.flockyou.scanner.flipper.AutoReconnectState
import com.flockyou.scanner.flipper.DiscoveredFlipperDevice
import com.flockyou.scanner.flipper.FlipperClient
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.scanner.flipper.FlipperStatusResponse
import com.flockyou.scanner.flipper.RecentFlipperDevice
import com.flockyou.scanner.flipper.ScanSchedulerStatus
import com.flockyou.service.CellularMonitor
import com.flockyou.service.DetectorHealthStatus
import com.flockyou.service.RfSignalAnalyzer
import com.flockyou.service.RogueWifiMonitor
import com.flockyou.service.ScanError
import com.flockyou.service.ScanStatistics
import com.flockyou.service.ScanStatus
import com.flockyou.service.SeenDevice
import com.flockyou.service.SubsystemStatus
import com.flockyou.service.UltrasonicDetector
import com.flockyou.service.cellinfo.CellInfoReport
import com.flockyou.shannon.ShannonAnomaly
import com.flockyou.shannon.ShannonDiagStatistics
import com.flockyou.ui.components.DetectionRowModel
import com.flockyou.ui.components.sensor.SensorHourBucket

// Feature slices of MainUiState (see MainFeatureFlows.kt). Each screen collects only the slice
// it shows, so an IPC tick for one sensor does not recompose the others. Every field has a
// default so `X()` is a valid initial value. SubsystemStatus values (including Paused) pass
// through unchanged.
//
// history24h (SensorHistory.kt): 24 hourly buckets, oldest first, ending with the current hour;
// an empty list when the sensor has no data in the window (draw emptySensorHistory(now) then).

/** Scan control and per-subsystem status (status hero, status card). */
@Immutable
data class ScanStatusUiState(
    val isScanning: Boolean = false,
    val scanStatus: ScanStatus = ScanStatus.Idle,
    val bleStatus: SubsystemStatus = SubsystemStatus.Idle,
    val wifiStatus: SubsystemStatus = SubsystemStatus.Idle,
    val locationStatus: SubsystemStatus = SubsystemStatus.Idle,
    val cellularStatus: SubsystemStatus = SubsystemStatus.Idle,
    val satelliteStatus: SubsystemStatus = SubsystemStatus.Idle,
    val recentErrors: List<ScanError> = emptyList(),
    val totalCount: Int = 0,
    val highThreatCount: Int = 0,
    val lastDetection: Detection? = null
)

/** Counts shown on the Home sensor tiles / modules grid. */
@Immutable
data class HomeModuleCounts(
    val cellularAnomalyCount: Int = 0,
    val rogueWifiAnomalyCount: Int = 0,
    /** Mode-aware, as [MainViewModel.getFilteredRfAnomalies]: advanced-only anomalies count only in advanced mode. */
    val rfAnomalyCount: Int = 0,
    val ultrasonicBeaconCount: Int = 0,
    val satelliteAnomalyCount: Int = 0
)

/** Top and bottom bar of the main scaffold. */
@Immutable
data class TopBarUiState(
    val isScanning: Boolean = false,
    val activeFilterCount: Int = 0,
    val cellularAnomalyCount: Int = 0,
    val flipperConnectionState: FlipperConnectionState = FlipperConnectionState.DISCONNECTED,
    val selectedTab: Int = 0,
    val advancedMode: Boolean = false
)

/** Every filter, sort and view setting of the detection history. */
@Immutable
data class DetectionFilterUiState(
    val filterThreatLevels: Set<ThreatLevel> = emptySet(),
    val filterDeviceTypes: Set<DeviceType> = emptySet(),
    val filterMatchAll: Boolean = true,
    /** The effective value: the user's choice, else hidden in simple mode and shown in advanced mode. */
    val hideFalsePositives: Boolean = true,
    val fpFilterThreshold: Float = 0.6f,
    val hideBaseline: Boolean = false,
    val filterProtocols: Set<DetectionProtocol> = emptySet(),
    val filterTimeRange: TimeRange = TimeRange.ALL_TIME,
    val filterCustomStartTime: Long? = null,
    val filterCustomEndTime: Long? = null,
    val filterSignalStrength: Set<SignalStrength> = emptySet(),
    val filterActiveOnly: Boolean = false,
    /** Only detections without a user verdict that are not hidden false positives. */
    val filterNeedsReview: Boolean = false,
    /** Minimum severity, compared by [ThreatLevel.severity]; null = any. */
    val filterMinThreatLevel: ThreatLevel? = null,
    val sortOrder: SortOrder = SortOrder.NEWEST_FIRST,
    /** The raw text as typed (the list itself applies it debounced). */
    val searchQuery: String = "",
    val viewMode: DetectionViewMode = DetectionViewMode.TIMELINE,
    val activeFilterCount: Int = 0
)

/** One sticky-header group of the history list. */
@Immutable
data class DetectionTimeGroup(
    /** Unique LazyColumn key, from [timeGroupHeaderKeys]. */
    val key: String = "",
    val label: String = "",
    val items: List<Detection> = emptyList(),
    val highestThreatScore: Int = 0,
    /** Row models of [items], aligned 1:1 (same order, same size). */
    val rows: List<DetectionRowModel> = emptyList(),
    /** The lines to draw ([stackEntries]); null = one line per row. */
    val entries: List<DetectionListEntry>? = null
)

/** The history list, filtered, sorted, held in a stable order and grouped, off the main thread. */
@Immutable
data class DetectionListUiState(
    val isLoading: Boolean = true,
    /** Any detection at all, before filters. */
    val hasAnyDetections: Boolean = false,
    /** Filtered, sorted, stable-arranged. */
    val items: List<Detection> = emptyList(),
    val groups: List<DetectionTimeGroup> = emptyList(),
    /** The order on screen has fallen behind the sorted order ("Update order" pill). */
    val reorderPending: Boolean = false,
    val falsePositiveCount: Int = 0,
    val baselineCount: Int = 0,
    /** Correlations not dismissed, distinct by id. */
    val visibleCorrelations: List<CorrelatedThreat> = emptyList(),
    /** What the list draws for [visibleCorrelations], in [linkedPatternOrder]. */
    val linkedPatterns: List<LinkedPatternModel> = emptyList(),
    /** [items] that are in none of [visibleCorrelations]. */
    val uncorrelatedItems: List<Detection> = emptyList(),
    /** Row models of [uncorrelatedItems], aligned 1:1. */
    val uncorrelatedRows: List<DetectionRowModel> = emptyList(),
    /** The lines to draw for [uncorrelatedItems] ([stackEntries]); null = one line per row. */
    val uncorrelatedEntries: List<DetectionListEntry>? = null,
    /** Ids of [items] the user marked as their own device. */
    val ownDeviceIds: Set<String> = emptySet(),
    val placeTags: Map<String, BaselineAssessment> = emptyMap(),
    val relatedDetectionCounts: Map<String, Int> = emptyMap(),
    // Quiet trackers: how many the brand switches hide right now, and whether they are shown
    val quietedTrackerCount: Int = 0,
    val showQuietedTrackers: Boolean = false,
    /** Quieted trackers that are members of [visibleCorrelations]; the pattern pages do not list them. */
    val quietedMemberIds: Set<String> = emptySet(),
    /** Device types offered by the "Type" filter chip ([deviceTypeFilterOptions]). */
    val deviceTypeOptions: List<com.flockyou.data.model.DeviceType> = emptyList()
)

@Immutable
data class AiAnalysisUiState(
    val analyzingDetectionId: String? = null,
    val analysisResult: AiAnalysisResult? = null,
    val isAiAnalysisAvailable: Boolean = false,
    /** Distinct deviceName / ssid over all detections (literals for the result dialog). */
    val radioNames: List<String> = emptyList()
)

@Immutable
data class CellularUiState(
    val isScanning: Boolean = false,
    val cellStatus: CellularMonitor.CellStatus? = null,
    val cellularStatus: SubsystemStatus = SubsystemStatus.Idle,
    /** = getFilteredCellularAnomalies */
    val anomalies: List<CellularMonitor.CellularAnomaly> = emptyList(),
    val seenCellTowers: List<CellularMonitor.SeenCellTower> = emptyList(),
    val cellularEvents: List<CellularMonitor.CellularEvent> = emptyList(),
    /** Full serving + neighbour cell report (advanced Technical details). */
    val cellInfoReport: CellInfoReport? = null,
    /** Shannon modem diag session status (OEM only; Idle elsewhere). Payload kept as is. */
    val shannonDiagStatus: SubsystemStatus = SubsystemStatus.Idle,
    val shannonStatistics: ShannonDiagStatistics? = null,
    /** Every Shannon anomaly, unfiltered. */
    val shannonAnomalies: List<ShannonAnomaly> = emptyList(),
    /** 24 buckets, oldest first; label = lowest generation seen in the hour, severity = worst anomaly. */
    val history24h: List<SensorHourBucket> = emptyList(),
    /** On a satellite (NTN) link now, for the link row. */
    val satelliteConnected: Boolean = false,
    /** Cellular detections that need the user's attention (as on Home), for the alert banner. */
    val detectionsOpenCount: Int = 0,
    /** The most recently seen of those, null when there is none. */
    val latestOpenDetectionId: String? = null
)

@Immutable
data class SatelliteUiState(
    val isScanning: Boolean = false,
    val satelliteState: SatelliteMonitor.SatelliteConnectionState? = null,
    val satelliteStatus: SubsystemStatus = SubsystemStatus.Idle,
    /** = getFilteredSatelliteAnomalies */
    val anomalies: List<SatelliteMonitor.SatelliteAnomaly> = emptyList(),
    val history: List<SatelliteMonitor.SatelliteConnectionEvent> = emptyList(),
    /** 24 buckets of connection events, severity = worst anomaly in the hour. */
    val history24h: List<SensorHourBucket> = emptyList(),
    /** = SatelliteConnectionState.satelliteManagerSupported */
    val deviceSupported: Boolean = false,
    /**
     * Unexpected satellite connections in the last hour (as SatelliteStatusSummary.recentAnomalyCount:
     * connection events with wasExpected = false).
     */
    val recentUnexpectedCount: Int = 0
)

@Immutable
data class GnssUiState(
    val isScanning: Boolean = false,
    val gnssStatus: GnssSatelliteMonitor.GnssEnvironmentStatus? = null,
    /** Stable order: constellation, then svid. Never re-sorted by signal. */
    val satellites: List<GnssSatelliteMonitor.SatelliteInfo> = emptyList(),
    /** = getFilteredGnssAnomalies */
    val anomalies: List<GnssSatelliteMonitor.GnssAnomaly> = emptyList(),
    val events: List<GnssSatelliteMonitor.GnssEvent> = emptyList(),
    val measurements: GnssSatelliteMonitor.GnssMeasurementData? = null,
    /** GNSS monitor subsystem status (Disabled / PermissionDenied / Active / Idle...). */
    val monitorStatus: SubsystemStatus = SubsystemStatus.Idle,
    /** 24 buckets of GNSS events, severity = worst anomaly in the hour. */
    val history24h: List<SensorHourBucket> = emptyList(),
    /**
     * Advanced mode: GnssSatelliteMonitor's per-frame detector state (pending confirmations,
     * spoofing evidence, interference episode, the independent cross-checks), rendered by
     * GnssDetectorStateSection. It is [GnssSatelliteMonitor.GnssEnvironmentStatus.detectorState],
     * which arrives with the GNSS status over IPC; null until the first status (the section
     * then shows "no snapshot yet").
     */
    val detectorAnalyses: Any? = null
)

@Immutable
data class WifiSecurityUiState(
    val isScanning: Boolean = false,
    val wifiStatus: SubsystemStatus = SubsystemStatus.Idle,
    val rogueWifiStatus: RogueWifiMonitor.WifiEnvironmentStatus? = null,
    /** = getFilteredRogueWifiAnomalies */
    val anomalies: List<RogueWifiMonitor.WifiAnomaly> = emptyList(),
    val suspiciousNetworks: List<RogueWifiMonitor.SuspiciousNetwork> = emptyList(),
    /** Read by WifiThrottleStatusSection. */
    val scanStats: ScanStatistics = ScanStatistics(),
    /** Rogue-WiFi timeline, unfiltered. */
    val events: List<RogueWifiMonitor.WifiEvent> = emptyList(),
    /** 24 buckets of WiFi events, severity = worst anomaly in the hour. */
    val history24h: List<SensorHourBucket> = emptyList(),
    /**
     * Advanced mode (manifest 15f): RogueWifiMonitor's per-BSSID history (BSSID -> history),
     * including its signal samples. Must be a snapshot copy (lists copied), never the monitor's
     * live mutable objects. Flatten with RawFieldsSection off the main thread.
     */
    val networkHistory: Map<String, RogueWifiMonitor.NetworkHistory> = emptyMap(),
    /** Advanced mode (manifest 15f): following-network sightings, BSSID -> sightings, snapshot copy. */
    val networkSightings: Map<String, List<RogueWifiMonitor.NetworkSighting>> = emptyMap()
)

@Immutable
data class RfUiState(
    val isScanning: Boolean = false,
    val rfStatus: RfSignalAnalyzer.RfEnvironmentStatus? = null,
    /** = getFilteredRfAnomaliesWithFp (mode-aware). */
    val anomalies: List<RfSignalAnalyzer.RfAnomaly> = emptyList(),
    val detectedDrones: List<RfSignalAnalyzer.DroneInfo> = emptyList(),
    /** RfDetectionScreen reads the mode it filtered with. */
    val advancedMode: Boolean = false,
    /** Every RF anomaly, including isAdvancedOnly ones and FP-matched ones (advanced superset). */
    val allAnomalies: List<RfSignalAnalyzer.RfAnomaly> = emptyList(),
    /** RF timeline, unfiltered. */
    val events: List<RfSignalAnalyzer.RfEvent> = emptyList(),
    /** 24 buckets of RF events, severity = worst anomaly of [anomalies] in the hour. */
    val history24h: List<SensorHourBucket> = emptyList(),
    /**
     * Advanced mode (manifest 15i): bounded copy of RfSignalAnalyzer.signalHistory, oldest first
     * (newest last), each with its HiddenNetworkAnalysis. Shown in RfScreenTechnicalDetails
     * "Scan snapshots"; flatten off the main thread.
     */
    val snapshots: List<RfSignalAnalyzer.RfSnapshot> = emptyList()
)

@Immutable
data class UltrasonicUiState(
    val isScanning: Boolean = false,
    val status: UltrasonicDetector.UltrasonicStatus? = null,
    /** = getFilteredUltrasonicAnomalies */
    val anomalies: List<UltrasonicDetector.UltrasonicAnomaly> = emptyList(),
    val beacons: List<UltrasonicDetector.BeaconDetection> = emptyList(),
    /** Ultrasonic timeline, unfiltered. */
    val events: List<UltrasonicDetector.UltrasonicEvent> = emptyList(),
    /** 24 buckets of ultrasonic events, severity = worst anomaly in the hour. */
    val history24h: List<SensorHourBucket> = emptyList(),
    /** The system refused the microphone foreground-service type (ServiceFlags). */
    val microphoneRefused: Boolean = false
)

/**
 * Everything the Bluetooth sensor screen reads. Throttled to 1 Hz.
 *
 * @param bleDetections24h BLUETOOTH_LE detections last seen in the last 24 h, newest first,
 *   at most [BLE_DETECTIONS_24H_CAP]. Not filtered by FP or any list filter.
 * @param trackerCount24h tracker detections among all of the last 24 h (before the cap).
 * @param history24h 24 buckets of those detections, severity = worst threat level in the hour.
 */
@Immutable
data class BluetoothSensorUiState(
    val isScanning: Boolean = false,
    val bleStatus: SubsystemStatus = SubsystemStatus.Idle,
    val scanStats: ScanStatistics = ScanStatistics(),
    val seenBleDevices: List<SeenDevice> = emptyList(),
    val bleDetections24h: List<Detection> = emptyList(),
    val trackerCount24h: Int = 0,
    val history24h: List<SensorHourBucket> = emptyList()
)

/** Cap of [BluetoothSensorUiState.bleDetections24h]. */
const val BLE_DETECTIONS_24H_CAP = 200

/**
 * Detector health, threading and every subsystem status, for the advanced Technical details of
 * the sensor screens. Throttled to 1 Hz; collect it only inside those sections.
 */
@Immutable
data class SensorHealthUiState(
    val isScanning: Boolean = false,
    val detectorHealth: Map<String, DetectorHealthStatus> = emptyMap(),
    val threadingScannerStates: Map<String, ScannerThreadingMonitor.ScannerThreadState> = emptyMap(),
    val threadingSystemState: ScannerThreadingMonitor.SystemThreadingState? = null,
    val threadingAlerts: List<ScannerThreadingMonitor.ThreadingAlert> = emptyList(),
    val scanStats: ScanStatistics = ScanStatistics(),
    val recentErrors: List<ScanError> = emptyList(),
    val bleStatus: SubsystemStatus = SubsystemStatus.Idle,
    val wifiStatus: SubsystemStatus = SubsystemStatus.Idle,
    val locationStatus: SubsystemStatus = SubsystemStatus.Idle,
    val cellularStatus: SubsystemStatus = SubsystemStatus.Idle,
    val satelliteStatus: SubsystemStatus = SubsystemStatus.Idle,
    val gnssMonitorStatus: SubsystemStatus = SubsystemStatus.Idle,
    val shannonDiagStatus: SubsystemStatus = SubsystemStatus.Idle
)

/** Everything NearbyDevicesScreen reads. Throttled to 1 Hz. */
@Immutable
data class NearbyUiState(
    val isScanning: Boolean = false,
    val seenBleDevices: List<SeenDevice> = emptyList(),
    val seenWifiNetworks: List<SeenDevice> = emptyList(),
    val seenCellTowers: List<CellularMonitor.SeenCellTower> = emptyList(),
    val cellStatus: CellularMonitor.CellStatus? = null,
    val cellularStatus: SubsystemStatus = SubsystemStatus.Idle,
    val cellularAnomalies: List<CellularMonitor.CellularAnomaly> = emptyList(),
    val gnssStatus: GnssSatelliteMonitor.GnssEnvironmentStatus? = null,
    val gnssSatellites: List<GnssSatelliteMonitor.SatelliteInfo> = emptyList(),
    val gnssAnomalies: List<GnssSatelliteMonitor.GnssAnomaly> = emptyList(),
    val satelliteState: SatelliteMonitor.SatelliteConnectionState? = null,
    val satelliteStatus: SubsystemStatus = SubsystemStatus.Idle,
    val satelliteAnomalies: List<SatelliteMonitor.SatelliteAnomaly> = emptyList(),
    val ultrasonicStatus: UltrasonicDetector.UltrasonicStatus? = null,
    val ultrasonicBeacons: List<UltrasonicDetector.BeaconDetection> = emptyList(),
    val ultrasonicAnomalies: List<UltrasonicDetector.UltrasonicAnomaly> = emptyList()
)

/** Service health dashboard, detectors, diagnostics and threading. Throttled to 1 Hz. */
@Immutable
data class ServiceHealthUiState(
    val isScanning: Boolean = false,
    val scanStatus: ScanStatus = ScanStatus.Idle,
    val bleStatus: SubsystemStatus = SubsystemStatus.Idle,
    val wifiStatus: SubsystemStatus = SubsystemStatus.Idle,
    val locationStatus: SubsystemStatus = SubsystemStatus.Idle,
    val cellularStatus: SubsystemStatus = SubsystemStatus.Idle,
    val satelliteStatus: SubsystemStatus = SubsystemStatus.Idle,
    val recentErrors: List<ScanError> = emptyList(),
    val detectorHealth: Map<String, DetectorHealthStatus> = emptyMap(),
    val scanStats: ScanStatistics = ScanStatistics(),
    val threadingSystemState: ScannerThreadingMonitor.SystemThreadingState? = null,
    val threadingScannerStates: Map<String, ScannerThreadingMonitor.ScannerThreadState> = emptyMap(),
    val threadingAlerts: List<ScannerThreadingMonitor.ThreadingAlert> = emptyList(),
    val seenBleCount: Int = 0,
    val seenWifiCount: Int = 0,
    val seenCellTowerCount: Int = 0,
    val seenBleDevices: List<SeenDevice> = emptyList(),
    val seenWifiNetworks: List<SeenDevice> = emptyList(),
    val seenCellTowers: List<CellularMonitor.SeenCellTower> = emptyList()
)

/** Every flipper* field of MainUiState. */
@Immutable
data class FlipperUiState(
    val connectionState: FlipperConnectionState = FlipperConnectionState.DISCONNECTED,
    val connectionType: FlipperClient.ConnectionType = FlipperClient.ConnectionType.NONE,
    val status: FlipperStatusResponse? = null,
    val isScanning: Boolean = false,
    val detectionCount: Int = 0,
    val wipsAlertCount: Int = 0,
    val lastError: String? = null,
    val scanSchedulerStatus: ScanSchedulerStatus = ScanSchedulerStatus(),
    val autoReconnectState: AutoReconnectState = AutoReconnectState(),
    val discoveredDevices: List<DiscoveredFlipperDevice> = emptyList(),
    val recentDevices: List<RecentFlipperDevice> = emptyList(),
    val isScanningForDevices: Boolean = false,
    val connectionRssi: Int? = null,
    val showDevicePicker: Boolean = false
)

/**
 * External sniffer hardware and the Wi-Fi monitor, for the screens that show them (service
 * health, the ESP32 settings page, the Wi-Fi / BLE / RF sensor screens and Nearby).
 *
 * Kept out of [MainUiState] and every other slice so a sniffer tick recomposes only the screens
 * that collect it. Both fields come from [com.flockyou.service.ServiceFlags], delivered over IPC
 * as `ScanningServiceConnection.serviceFlags` (see [hardwareStateFlow]).
 *
 * @property espSnifferStatus `ServiceFlags.espSnifferStatus`: the ESP32 sniffer manager's
 *   status in the `:scanning` process (running, boards, USB permission wait, Zigbee/Thread
 *   devices heard).
 * @property wifiMonitorStatus `ServiceFlags.wifiMonitorStatus`: the Wi-Fi monitor subsystem
 *   status, passed through unchanged (including [SubsystemStatus.Paused]).
 */
@Immutable
data class HardwareState(
    val espSnifferStatus: EspSnifferStatus = EspSnifferStatus(),
    val wifiMonitorStatus: SubsystemStatus = SubsystemStatus.Idle
)
