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
import com.flockyou.ui.components.DetectionRowModel

// Feature slices of MainUiState (see MainFeatureFlows.kt). Each screen collects only the slice
// it shows, so an IPC tick for one sensor does not recompose the others. Every field has a
// default so `X()` is a valid initial value. SubsystemStatus values (including Paused) pass
// through unchanged.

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
    val filterThreatLevel: ThreatLevel? = null,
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
    val rows: List<DetectionRowModel> = emptyList()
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
    /** [items] that are in none of [visibleCorrelations]. */
    val uncorrelatedItems: List<Detection> = emptyList(),
    /** Row models of [uncorrelatedItems], aligned 1:1. */
    val uncorrelatedRows: List<DetectionRowModel> = emptyList(),
    /** Ids of [items] the user marked as their own device. */
    val ownDeviceIds: Set<String> = emptySet(),
    val placeTags: Map<String, BaselineAssessment> = emptyMap(),
    val relatedDetectionCounts: Map<String, Int> = emptyMap()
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
    val cellularEvents: List<CellularMonitor.CellularEvent> = emptyList()
)

@Immutable
data class SatelliteUiState(
    val isScanning: Boolean = false,
    val satelliteState: SatelliteMonitor.SatelliteConnectionState? = null,
    val satelliteStatus: SubsystemStatus = SubsystemStatus.Idle,
    /** = getFilteredSatelliteAnomalies */
    val anomalies: List<SatelliteMonitor.SatelliteAnomaly> = emptyList(),
    val history: List<SatelliteMonitor.SatelliteConnectionEvent> = emptyList()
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
    val measurements: GnssSatelliteMonitor.GnssMeasurementData? = null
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
    val scanStats: ScanStatistics = ScanStatistics()
)

@Immutable
data class RfUiState(
    val isScanning: Boolean = false,
    val rfStatus: RfSignalAnalyzer.RfEnvironmentStatus? = null,
    /** = getFilteredRfAnomaliesWithFp (mode-aware). */
    val anomalies: List<RfSignalAnalyzer.RfAnomaly> = emptyList(),
    val detectedDrones: List<RfSignalAnalyzer.DroneInfo> = emptyList(),
    /** RfDetectionScreen reads the mode it filtered with. */
    val advancedMode: Boolean = false
)

@Immutable
data class UltrasonicUiState(
    val isScanning: Boolean = false,
    val status: UltrasonicDetector.UltrasonicStatus? = null,
    /** = getFilteredUltrasonicAnomalies */
    val anomalies: List<UltrasonicDetector.UltrasonicAnomaly> = emptyList(),
    val beacons: List<UltrasonicDetector.BeaconDetection> = emptyList()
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
