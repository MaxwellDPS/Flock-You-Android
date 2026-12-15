package com.flockyou.ui.screens

import android.app.Application
import android.content.Intent
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.data.FlipperUiSettings
import com.flockyou.data.FlipperUiSettingsRepository
import com.flockyou.data.quietedTrackerTypes
import com.flockyou.data.PrivacySettingsRepository
import com.flockyou.data.model.*
import com.flockyou.data.repository.EphemeralDetectionRepository
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.scanner.flipper.FlipperClient
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.scanner.flipper.FlipperOnboardingRepository
import com.flockyou.scanner.flipper.FlipperOnboardingSettings
import com.flockyou.scanner.flipper.FlipperScannerManager
import com.flockyou.scanner.flipper.FlipperSettings
import com.flockyou.scanner.flipper.FlipperSettingsRepository
import com.flockyou.scanner.flipper.FlipperStatusResponse
import com.flockyou.service.CellularMonitor
import com.flockyou.service.ScanningService
import com.flockyou.service.ScanningServiceConnection
import android.util.Log
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import javax.inject.Inject

/**
 * View mode for detection list display
 */
enum class DetectionViewMode(val label: String) {
    TIMELINE("Timeline"),
    INCIDENTS("Incidents")
}

/**
 * Sort order options for detection history list
 */
enum class SortOrder(val label: String) {
    NEWEST_FIRST("Newest First"),
    OLDEST_FIRST("Oldest First"),
    THREAT_SCORE_DESC("Highest Threat"),
    SIGNAL_STRENGTH_DESC("Strongest Signal"),
    SEEN_COUNT_DESC("Most Seen")
}

/**
 * Time range presets for filtering detections
 */
enum class TimeRange(val label: String, val durationMs: Long?) {
    LAST_HOUR("Last hour", 3_600_000L),
    LAST_24H("Last 24h", 86_400_000L),
    LAST_7D("Last 7 days", 604_800_000L),
    LAST_30D("Last 30 days", 2_592_000_000L),
    ALL_TIME("All time", null),
    CUSTOM("Custom", null)
}

data class MainUiState(
    val isScanning: Boolean = false,
    val isLoading: Boolean = true,
    val detections: List<Detection> = emptyList(),
    val totalCount: Int = 0,
    val highThreatCount: Int = 0,
    val lastDetection: Detection? = null,
    val selectedTab: Int = 0,
    val filterThreatLevel: ThreatLevel? = null,
    val filterDeviceTypes: Set<DeviceType> = emptySet(), // Multiple device types now
    val filterMatchAll: Boolean = true, // true = AND, false = OR
    // FP hiding. The user's own choice, null = the default for the mode: hidden in simple mode,
    // shown in advanced mode (nothing is hidden by a default filter there). Read the result
    // through [effectiveHideFalsePositives], never these fields directly.
    val hideFalsePositivesOverride: Boolean? = null,
    // Legacy explicit value (older callers and tests); same meaning as the override, which wins.
    val hideFalsePositives: Boolean? = null,
    val fpFilterThreshold: Float = 0.6f, // FP score threshold for filtering (MEDIUM_CONFIDENCE)
    // Place profiles: hide detections that are baseline at a saved place (MainViewModelPlaces.kt)
    val hideBaseline: Boolean = false,
    // detection id -> where it stands at a saved place; only tagged detections are present
    val placeTags: Map<String, com.flockyou.baseline.BaselineAssessment> = emptyMap(),
    // Quiet trackers (MainViewModelQuietTrackers.kt): the brands switched to quiet (persisted
    // in DetectionSettings), and whether the hidden ones are shown right now (UI state only,
    // hidden again after a restart)
    val quietedTrackerTypes: Set<DeviceType> = emptySet(),
    val showQuietedTrackers: Boolean = false,
    // New unified filters
    val filterProtocols: Set<DetectionProtocol> = emptySet(), // Empty = all protocols
    val filterTimeRange: TimeRange = TimeRange.ALL_TIME,
    val filterCustomStartTime: Long? = null,
    val filterCustomEndTime: Long? = null,
    val filterSignalStrength: Set<SignalStrength> = emptySet(), // Empty = all signal strengths
    val filterActiveOnly: Boolean = false,
    // Only detections without a user verdict that are not hidden false positives
    val filterNeedsReview: Boolean = false,
    // Minimum severity (compared by ThreatLevel.severity); null = any
    val filterMinThreatLevel: ThreatLevel? = null,
    // Sort and search
    val sortOrder: SortOrder = SortOrder.NEWEST_FIRST,
    val searchQuery: String = "",
    // Status information
    val scanStatus: com.flockyou.service.ScanStatus = com.flockyou.service.ScanStatus.Idle,
    val bleStatus: com.flockyou.service.SubsystemStatus = com.flockyou.service.SubsystemStatus.Idle,
    val wifiStatus: com.flockyou.service.SubsystemStatus = com.flockyou.service.SubsystemStatus.Idle,
    val locationStatus: com.flockyou.service.SubsystemStatus = com.flockyou.service.SubsystemStatus.Idle,
    val cellularStatus: com.flockyou.service.SubsystemStatus = com.flockyou.service.SubsystemStatus.Idle,
    val satelliteStatus: com.flockyou.service.SubsystemStatus = com.flockyou.service.SubsystemStatus.Idle,
    val shannonStatus: com.flockyou.shannon.ShannonStatusReport = com.flockyou.shannon.ShannonStatusReport.initial(com.flockyou.config.OemFeatureFlags.SHANNON_DIAG_ENABLED), // audit fix
    val recentErrors: List<com.flockyou.service.ScanError> = emptyList(),
    // Seen devices (from IPC)
    val seenBleDevices: List<com.flockyou.service.SeenDevice> = emptyList(),
    val seenWifiNetworks: List<com.flockyou.service.SeenDevice> = emptyList(),
    // Cellular monitoring
    val cellStatus: CellularMonitor.CellStatus? = null,
    val cellularAnomalies: List<CellularMonitor.CellularAnomaly> = emptyList(),
    val seenCellTowers: List<CellularMonitor.SeenCellTower> = emptyList(),
    val cellularEvents: List<CellularMonitor.CellularEvent> = emptyList(),
    // Satellite monitoring
    val satelliteState: com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState? = null,
    val satelliteAnomalies: List<com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly> = emptyList(),
    val satelliteHistory: List<com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionEvent> = emptyList(),
    // Rogue WiFi monitoring
    val rogueWifiStatus: com.flockyou.service.RogueWifiMonitor.WifiEnvironmentStatus? = null,
    val rogueWifiAnomalies: List<com.flockyou.service.RogueWifiMonitor.WifiAnomaly> = emptyList(),
    val suspiciousNetworks: List<com.flockyou.service.RogueWifiMonitor.SuspiciousNetwork> = emptyList(),
    // RF signal analysis
    val rfStatus: com.flockyou.service.RfSignalAnalyzer.RfEnvironmentStatus? = null,
    val rfAnomalies: List<com.flockyou.service.RfSignalAnalyzer.RfAnomaly> = emptyList(),
    val detectedDrones: List<com.flockyou.service.RfSignalAnalyzer.DroneInfo> = emptyList(),
    // Ultrasonic detection
    val ultrasonicStatus: com.flockyou.service.UltrasonicDetector.UltrasonicStatus? = null,
    val ultrasonicAnomalies: List<com.flockyou.service.UltrasonicDetector.UltrasonicAnomaly> = emptyList(),
    val ultrasonicBeacons: List<com.flockyou.service.UltrasonicDetector.BeaconDetection> = emptyList(),
    // GNSS satellite monitoring
    val gnssStatus: com.flockyou.monitoring.GnssSatelliteMonitor.GnssEnvironmentStatus? = null,
    val gnssSatellites: List<com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo> = emptyList(),
    val gnssAnomalies: List<com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomaly> = emptyList(),
    val gnssEvents: List<com.flockyou.monitoring.GnssSatelliteMonitor.GnssEvent> = emptyList(),
    val gnssMeasurements: com.flockyou.monitoring.GnssSatelliteMonitor.GnssMeasurementData? = null,
    // Phase 3 sensor streams (collected in MainViewModelSensors.kt)
    val gnssMonitorStatus: com.flockyou.service.SubsystemStatus = com.flockyou.service.SubsystemStatus.Idle,
    val cellInfoReport: com.flockyou.service.cellinfo.CellInfoReport? = null,
    val wifiEvents: List<com.flockyou.service.RogueWifiMonitor.WifiEvent> = emptyList(),
    val rfEvents: List<com.flockyou.service.RfSignalAnalyzer.RfEvent> = emptyList(),
    val ultrasonicEvents: List<com.flockyou.service.UltrasonicDetector.UltrasonicEvent> = emptyList(),
    val shannonAnomalies: List<com.flockyou.shannon.ShannonAnomaly> = emptyList(),
    val shannonStatistics: com.flockyou.shannon.ShannonDiagStatistics? = null,
    val serviceFlags: com.flockyou.service.ServiceFlags = com.flockyou.service.ServiceFlags(),
    // Detector health status
    val detectorHealth: Map<String, com.flockyou.service.DetectorHealthStatus> = emptyMap(),
    // Scan statistics
    val scanStats: com.flockyou.service.ScanStatistics = com.flockyou.service.ScanStatistics(),
    // Threading monitor
    val threadingSystemState: com.flockyou.monitoring.ScannerThreadingMonitor.SystemThreadingState? = null,
    val threadingScannerStates: Map<String, com.flockyou.monitoring.ScannerThreadingMonitor.ScannerThreadState> = emptyMap(),
    val threadingAlerts: List<com.flockyou.monitoring.ScannerThreadingMonitor.ThreadingAlert> = emptyList(),
    // Cross-detection pattern alerts
    val correlatedThreats: List<com.flockyou.ai.correlation.CorrelatedThreat> = emptyList(),
    val dismissedCorrelationIds: Set<String> = emptySet(),
    // Related detection counts (detectionId -> count of related)
    val relatedDetectionCounts: Map<String, Int> = emptyMap(),
    // View mode
    val viewMode: DetectionViewMode = DetectionViewMode.TIMELINE,
    // UI settings
    val advancedMode: Boolean = false,
    // AI Analysis
    val analyzingDetectionId: String? = null,
    val analysisResult: com.flockyou.data.AiAnalysisResult? = null,
    val isAiAnalysisAvailable: Boolean = false,
    // Flipper Zero
    val flipperConnectionState: FlipperConnectionState = FlipperConnectionState.DISCONNECTED,
    val flipperConnectionType: FlipperClient.ConnectionType = FlipperClient.ConnectionType.NONE,
    val flipperStatus: FlipperStatusResponse? = null,
    val flipperIsScanning: Boolean = false,
    val flipperDetectionCount: Int = 0,
    val flipperWipsAlertCount: Int = 0,
    val flipperLastError: String? = null,
    val flipperScanSchedulerStatus: com.flockyou.scanner.flipper.ScanSchedulerStatus = com.flockyou.scanner.flipper.ScanSchedulerStatus(),
    // Flipper UX improvements
    val flipperAutoReconnectState: com.flockyou.scanner.flipper.AutoReconnectState = com.flockyou.scanner.flipper.AutoReconnectState(),
    val flipperDiscoveredDevices: List<com.flockyou.scanner.flipper.DiscoveredFlipperDevice> = emptyList(),
    val flipperRecentDevices: List<com.flockyou.scanner.flipper.RecentFlipperDevice> = emptyList(),
    val flipperIsScanningForDevices: Boolean = false,
    val flipperConnectionRssi: Int? = null,
    val flipperShowDevicePicker: Boolean = false
) {
    /** Whether false positives are hidden: the user's choice, else hidden only in simple mode. */
    val effectiveHideFalsePositives: Boolean
        get() = hideFalsePositivesOverride ?: hideFalsePositives ?: !advancedMode
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class MainViewModel @Inject constructor(
    internal val application: Application,
    internal val repository: DetectionRepository,
    internal val ephemeralRepository: EphemeralDetectionRepository,
    internal val settingsRepository: DetectionSettingsRepository,
    // Ephemeral mode decides which store the list and edits use
    internal val privacySettingsRepository: PrivacySettingsRepository,
    internal val detectionAnalyzer: com.flockyou.ai.DetectionAnalyzer,
    internal val crossDomainAnalyzer: com.flockyou.ai.correlation.CrossDomainAnalyzer,
    internal val serviceConnection: ScanningServiceConnection,  // Injected singleton
    internal val flipperScannerManager: FlipperScannerManager,  // Flipper Zero integration
    internal val flipperUiSettingsRepository: FlipperUiSettingsRepository,  // Flipper UI settings
    internal val flipperOnboardingRepository: FlipperOnboardingRepository,  // Flipper onboarding
    internal val flipperSettingsRepository: FlipperSettingsRepository,  // Flipper settings (scan modules, WIPS, etc.)
    internal val enrichedDataCache: com.flockyou.ai.EnrichedDataCache,  // Enriched detector data cache
    internal val ownDeviceRepository: com.flockyou.data.repository.OwnDeviceRepository,  // "This is my device" list
    internal val placeBaselineRepository: com.flockyou.data.PlaceBaselineRepository  // Place profiles / baselines
) : AndroidViewModel(application) {

    /** Match keys of devices the user marked as their own (see MainViewModelOwnDevices.kt). */
    val ownDeviceKeys: StateFlow<Set<String>> = ownDeviceRepository.ownDevices
        .map { com.flockyou.data.repository.OwnDeviceMatcher.keySet(it) }
        // Database locked / wiped: show "no own devices" for now and keep retrying, so one
        // transient error does not empty the list for the rest of the session
        .retryWhen { cause, attempt ->
            if (cause is kotlinx.coroutines.CancellationException) return@retryWhen false
            Log.w("MainViewModel", "Own-device list failed (attempt $attempt): ${cause.message}")
            emit(emptySet())
            delay(minOf(30_000L, 1_000L shl attempt.coerceAtMost(5).toInt()))
            true
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    internal val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    // Feature slices of uiState (MainFeatureFlows.kt / MainFeatureState.kt): screens collect only
    // the slice they show; filtering, sorting and grouping run on Dispatchers.Default.
    internal val featureFlows = MainFeatureFlows(viewModelScope, _uiState, ownDeviceKeys, { d, keys -> isOwnDevice(d, keys) })
    val scanStatusState: StateFlow<ScanStatusUiState> get() = featureFlows.scanStatus
    val homeModuleCounts: StateFlow<HomeModuleCounts> get() = featureFlows.homeModuleCounts
    val topBarState: StateFlow<TopBarUiState> get() = featureFlows.topBar
    val detectionFilterState: StateFlow<DetectionFilterUiState> get() = featureFlows.detectionFilter
    val detectionListState: StateFlow<DetectionListUiState> get() = featureFlows.detectionList
    val aiAnalysisState: StateFlow<AiAnalysisUiState> get() = featureFlows.aiAnalysis
    val cellularState: StateFlow<CellularUiState> get() = featureFlows.cellular
    val satelliteState: StateFlow<SatelliteUiState> get() = featureFlows.satellite
    val gnssState: StateFlow<GnssUiState> get() = featureFlows.gnss
    val wifiSecurityState: StateFlow<WifiSecurityUiState> get() = featureFlows.wifiSecurity
    val rfState: StateFlow<RfUiState> get() = featureFlows.rf
    val ultrasonicState: StateFlow<UltrasonicUiState> get() = featureFlows.ultrasonic
    val nearbyState: StateFlow<NearbyUiState> get() = featureFlows.nearby
    val serviceHealthState: StateFlow<ServiceHealthUiState> get() = featureFlows.serviceHealth
    val flipperState: StateFlow<FlipperUiState> get() = featureFlows.flipper
    val bluetoothState: StateFlow<BluetoothSensorUiState> get() = featureFlows.bluetooth
    val sensorHealthState: StateFlow<SensorHealthUiState> get() = featureFlows.sensorHealth
    /** Named Shannon modem-diagnostics state (Service health "Modem diagnostics" row). */
    val shannonStatus: StateFlow<com.flockyou.shannon.ShannonStatusReport> get() = serviceConnection.shannonStatus

    /** Sensor on/off switches of the SensorScreen header (MainViewModelSensors.kt). */
    internal val sensorSwitches = SensorSwitches(viewModelScope, application, settingsRepository, privacySettingsRepository)
    val sensorEnabledState: StateFlow<Map<DetectionProtocol, Boolean>> get() = sensorSwitches.enabled

    /** Home screen state (HomeFeatureFlows.kt): 1 Hz, derived on Dispatchers.Default. */
    val homeState: StateFlow<HomeUiState> = homeUiStateFlow(
        viewModelScope, _uiState, serviceConnection.serviceFlags, serviceConnection.batteryState
    )

    /**
     * ESP32 sniffer and Wi-Fi monitor status (MainFeatureFlows.kt). Not part of MainUiState or
     * any other slice: only the screens that show it collect it (service health, ESP32 settings,
     * the Wi-Fi / BLE / RF sensor screens, Nearby), so sniffer ticks recompose nothing else.
     */
    val hardwareState: StateFlow<HardwareState> = hardwareStateFlow(serviceConnection.serviceFlags)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), HardwareState())

    private val _detectionsTab = kotlinx.coroutines.flow.MutableStateFlow(DetectionsTab.ALL)
    /** Selected Detections tab; Home's review button opens [DetectionsTab.NEEDS_ATTENTION]. */
    val detectionsTab: StateFlow<DetectionsTab> = _detectionsTab

    fun selectDetectionsTab(tab: DetectionsTab) {
        _detectionsTab.value = tab
    }

    /** Badge of the Detections destination: detections that need the user's attention. */
    val detectionsBadgeCount: StateFlow<Int> = detectionsBadgeCountFlow(viewModelScope, homeState)

    /** The app-wide advanced mode switch, for composables that only need the mode. */
    val advancedMode: StateFlow<Boolean> = settingsRepository.settings
        .map { it.advancedMode }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    /** Put the history list back in sorted order (see StableListOrder.kt). */
    fun requestListReorder() = featureFlows.requestReorder()

    /** The live version of one detection, for the detail sheet. */
    fun observeDetection(id: String): Flow<Detection?> = featureFlows.observeDetection(id)

    // True while a pull-to-refresh is running (see requestRefresh)
    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    // Privilege mode for feasibility-aware UI
    val privilegeMode: com.flockyou.privilege.PrivilegeMode =
        com.flockyou.privilege.PrivilegeModeDetector.detect(application)

    // Expose the service connection bound state for debugging
    val serviceConnectionBound: StateFlow<Boolean> = serviceConnection.isBound

    /**
     * Detections the scanning service dropped from its in-memory list because the list was
     * full (ephemeral mode only); the Detections screen says "showing N of M".
     */
    val memoryDroppedDetections: StateFlow<Int> = serviceConnection.ephemeralEvictedCount

    /** Rows of the in-memory list right now (read when [memoryDroppedDetections] changes). */
    fun memoryHeldDetections(): Int = serviceConnection.ephemeralDetections.value.size

    // OUI, network (Tor), broadcast, privacy and detection-settings state lives in
    // SettingsViewModel; this ViewModel only reads advancedMode and the ephemeral flag.

    // Flipper UI Settings
    val flipperUiSettings: StateFlow<FlipperUiSettings> = flipperUiSettingsRepository.settings
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = FlipperUiSettings()
        )

    // Flipper Onboarding Settings
    val flipperOnboardingSettings: StateFlow<FlipperOnboardingSettings> = flipperOnboardingRepository.settings
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = FlipperOnboardingSettings()
        )

    // Flipper Settings (scan modules, WIPS, connection preferences)
    val flipperSettings: StateFlow<FlipperSettings> = flipperSettingsRepository.settings
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = FlipperSettings()
        )

    // Flipper FAP installation state
    internal val _flipperIsInstalling = MutableStateFlow(false)
    val flipperIsInstalling: StateFlow<Boolean> = _flipperIsInstalling.asStateFlow()

    internal val _flipperInstallProgress = MutableStateFlow<String?>(null)
    val flipperInstallProgress: StateFlow<String?> = _flipperInstallProgress.asStateFlow()
    // Tracked install job (incl. its progress-clear timer); see installFapToFlipper()
    internal var flipperInstallJob: kotlinx.coroutines.Job? = null

    // Flipper Sub-GHz scan status from FlipperScannerManager
    val flipperSubGhzScanStatus = flipperScannerManager.subGhzScanStatus

    // Flipper Setup Wizard state
    internal val _showFlipperSetupWizard = MutableStateFlow(false)
    val showFlipperSetupWizard: StateFlow<Boolean> = _showFlipperSetupWizard.asStateFlow()

    // Related detections for the currently selected detection
    private val _relatedDetections = MutableStateFlow<List<Detection>>(emptyList())
    val relatedDetections: StateFlow<List<Detection>> = _relatedDetections.asStateFlow()

    // Currently selected detection (for tracking which detection's related items are shown)
    private val _selectedDetectionId = MutableStateFlow<String?>(null)

    // Job for loading related detections (to cancel previous loads)
    private var loadRelatedJob: Job? = null

    // Job that reconciles the optimistic isScanning flag with the service's real state
    private var scanStateReconcileJob: Job? = null

    // True while ephemeral mode is on: detections then live only in the scanning service's
    // memory and reach the UI over IPC, not through Room.
    @Volatile
    internal var ephemeralModeActive: Boolean = false

    // One-off messages for the main screen's snackbar (e.g. an edit that could not be applied)
    private val _userMessages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val userMessages: SharedFlow<String> = _userMessages.asSharedFlow()

    // Where user edits go: Room normally, the scanning service's in-memory list in ephemeral mode
    internal val detectionStore = DetectionStoreRouter(
        isEphemeral = {
            try {
                privacySettingsRepository.settings.first().ephemeralModeEnabled
            } catch (e: Exception) {
                ephemeralModeActive
            }
        },
        room = object : DetectionStore {
            override suspend fun get(id: String) = repository.getDetectionById(id)
            override suspend fun update(detection: Detection): Boolean {
                repository.updateDetection(detection)
                return true
            }
            override suspend fun delete(detection: Detection): Boolean {
                repository.deleteDetection(detection)
                return true
            }
        },
        ephemeral = object : DetectionStore {
            override suspend fun get(id: String) =
                serviceConnection.ephemeralDetections.value.firstOrNull { it.id == id }
            // The IPC calls update the local copy only when the message was actually sent
            // Sent is applied: the service merges the edit into its current row, which can be
            // newer than the copy that was edited here, so the copies are not compared
            override suspend fun update(detection: Detection): Boolean =
                serviceConnection.updateEphemeralDetection(detection)
            override suspend fun delete(detection: Detection): Boolean {
                serviceConnection.deleteEphemeralDetection(detection.id)
                return serviceConnection.ephemeralDetections.value.none { it.id == detection.id }
            }
        }
    )

    /** Apply an edit to the right store; tell the user if it did not stick. */
    private suspend fun storeUpdate(detection: Detection): Boolean {
        val ok = try {
            detectionStore.update(detection)
        } catch (e: Exception) {
            Log.e("MainViewModel", "Failed to update detection ${detection.id}", e)
            false
        }
        if (!ok) _userMessages.tryEmit("Could not save the change. Please try again.")
        return ok
    }

    // Track detection IDs that have been prioritized for enrichment
    internal val _prioritizedEnrichmentIds = MutableStateFlow<Set<String>>(emptySet())
    val prioritizedEnrichmentIds: StateFlow<Set<String>> = _prioritizedEnrichmentIds.asStateFlow()

    init {
        // Place profiles: keep the "baseline at / new at <place>" tags current (MainViewModelPlaces.kt)
        startPlaceTagUpdates()

        // The serviceConnection is now a singleton injected via Hilt
        // It is automatically bound when created by the provider

        // Consolidated IPC state collection - combines all service connection flows into a single collection
        // This reduces context switching overhead and makes state updates more atomic
        viewModelScope.launch {
            combine(
                serviceConnection.isScanning,
                serviceConnection.scanStatus,
                serviceConnection.bleStatus,
                serviceConnection.wifiStatus,
                serviceConnection.locationStatus,
                serviceConnection.cellularStatus,
                serviceConnection.satelliteStatus,
                serviceConnection.lastDetection
            ) { values ->
                IpcStateUpdate(
                    isScanning = values[0] as Boolean,
                    scanStatus = values[1] as String,
                    bleStatus = values[2] as String,
                    wifiStatus = values[3] as String,
                    locationStatus = values[4] as String,
                    cellularStatus = values[5] as String,
                    satelliteStatus = values[6] as String,
                    lastDetection = values[7] as? Detection
                )
            }.collect { update ->
                _uiState.update {
                    it.copy(
                        isScanning = update.isScanning,
                        scanStatus = com.flockyou.service.ScanStatus.fromIpcString(update.scanStatus),
                        bleStatus = com.flockyou.service.SubsystemStatus.fromIpcString(update.bleStatus),
                        wifiStatus = com.flockyou.service.SubsystemStatus.fromIpcString(update.wifiStatus),
                        locationStatus = com.flockyou.service.SubsystemStatus.fromIpcString(update.locationStatus),
                        cellularStatus = com.flockyou.service.SubsystemStatus.fromIpcString(update.cellularStatus),
                        satelliteStatus = com.flockyou.service.SubsystemStatus.fromIpcString(update.satelliteStatus),
                        lastDetection = update.lastDetection
                    )
                }
            }
        }

        viewModelScope.launch { serviceConnection.shannonStatus.collect { report -> _uiState.update { it.copy(shannonStatus = report) } } } // audit fix

        // Consolidated device/network data collection
        viewModelScope.launch {
            combine(
                serviceConnection.seenBleDevices,
                serviceConnection.seenWifiNetworks
            ) { bleDevices, wifiNetworks ->
                Pair(bleDevices, wifiNetworks)
            }.collect { (bleDevices, wifiNetworks) ->
                _uiState.update {
                    it.copy(
                        seenBleDevices = bleDevices,
                        seenWifiNetworks = wifiNetworks
                    )
                }
            }
        }

        // Consolidated cellular data collection
        viewModelScope.launch {
            combine(
                serviceConnection.cellStatus,
                serviceConnection.seenCellTowers,
                serviceConnection.cellularAnomalies,
                serviceConnection.cellularEvents
            ) { cellStatus, towers, anomalies, events ->
                CellularDataUpdate(cellStatus, towers, anomalies, events)
            }.collect { update ->
                _uiState.update {
                    it.copy(
                        cellStatus = update.cellStatus,
                        seenCellTowers = update.seenCellTowers,
                        cellularAnomalies = update.cellularAnomalies,
                        cellularEvents = update.cellularEvents
                    )
                }
            }
        }

        // Consolidated satellite data collection
        viewModelScope.launch {
            combine(
                serviceConnection.satelliteState,
                serviceConnection.satelliteAnomalies,
                serviceConnection.satelliteHistory
            ) { state, anomalies, history ->
                Triple(state, anomalies, history)
            }.collect { (state, anomalies, history) ->
                _uiState.update {
                    it.copy(
                        satelliteState = state,
                        satelliteAnomalies = anomalies,
                        satelliteHistory = history
                    )
                }
            }
        }

        // Consolidated rogue WiFi data collection
        viewModelScope.launch {
            combine(
                serviceConnection.rogueWifiStatus,
                serviceConnection.rogueWifiAnomalies,
                serviceConnection.suspiciousNetworks
            ) { status, anomalies, suspicious ->
                Triple(status, anomalies, suspicious)
            }.collect { (status, anomalies, suspicious) ->
                _uiState.update {
                    it.copy(
                        rogueWifiStatus = status,
                        rogueWifiAnomalies = anomalies,
                        suspiciousNetworks = suspicious
                    )
                }
            }
        }

        // Consolidated RF data collection
        viewModelScope.launch {
            combine(
                serviceConnection.rfStatus,
                serviceConnection.rfAnomalies,
                serviceConnection.detectedDrones
            ) { status, anomalies, drones ->
                Triple(status, anomalies, drones)
            }.collect { (status, anomalies, drones) ->
                _uiState.update {
                    it.copy(
                        rfStatus = status,
                        rfAnomalies = anomalies,
                        detectedDrones = drones
                    )
                }
            }
        }

        // Consolidated ultrasonic data collection
        viewModelScope.launch {
            combine(
                serviceConnection.ultrasonicStatus,
                serviceConnection.ultrasonicAnomalies,
                serviceConnection.ultrasonicBeacons
            ) { status, anomalies, beacons ->
                Triple(status, anomalies, beacons)
            }.collect { (status, anomalies, beacons) ->
                _uiState.update {
                    it.copy(
                        ultrasonicStatus = status,
                        ultrasonicAnomalies = anomalies,
                        ultrasonicBeacons = beacons
                    )
                }
            }
        }

        // Consolidated GNSS satellite data collection
        viewModelScope.launch {
            combine(
                serviceConnection.gnssStatus,
                serviceConnection.gnssSatellites,
                serviceConnection.gnssAnomalies,
                serviceConnection.gnssEvents,
                serviceConnection.gnssMeasurements
            ) { status, satellites, anomalies, events, measurements ->
                GnssDataUpdate(status, satellites, anomalies, events, measurements)
            }.collect { update ->
                _uiState.update {
                    it.copy(
                        gnssStatus = update.status,
                        gnssSatellites = update.satellites,
                        gnssAnomalies = update.anomalies,
                        gnssEvents = update.events,
                        gnssMeasurements = update.measurements
                    )
                }
            }
        }

        // Detector health status collection
        viewModelScope.launch {
            serviceConnection.detectorHealth.collect { health ->
                Log.d("MainViewModel", "Received detector health update: ${health.size} detectors, running=${health.values.count { it.isRunning }}")
                _uiState.update { it.copy(detectorHealth = health) }
            }
        }

        // Scan statistics collection
        viewModelScope.launch {
            serviceConnection.scanStats.collect { stats ->
                Log.d("MainViewModel", "Received scan stats update: totalBleScans=${stats.totalBleScans}, totalWifiScans=${stats.totalWifiScans}")
                _uiState.update { it.copy(scanStats = stats) }
            }
        }

        // Threading monitor data collection
        viewModelScope.launch {
            serviceConnection.threadingSystemState.collect { state ->
                _uiState.update { it.copy(threadingSystemState = state) }
            }
        }

        viewModelScope.launch {
            serviceConnection.threadingScannerStates.collect { states ->
                _uiState.update { it.copy(threadingScannerStates = states) }
            }
        }

        viewModelScope.launch {
            serviceConnection.threadingAlerts.collect { alerts ->
                _uiState.update { it.copy(threadingAlerts = alerts) }
            }
        }

        // Detection list collection - consolidated.
        // Normal mode reads Room; ephemeral mode reads the service's in-memory list over IPC
        // (the Room tables are empty by design in that mode).
        viewModelScope.launch {
            privacySettingsRepository.settings
                .map { it.ephemeralModeEnabled }
                .distinctUntilChanged()
                .flatMapLatest { ephemeral ->
                    ephemeralModeActive = ephemeral
                    if (ephemeral) {
                        // O(n) count: run it on Default, not in the Main collector
                        serviceConnection.ephemeralDetections.map { detections ->
                            Triple(detections, detections.size, countHighThreat(detections))
                        }.flowOn(Dispatchers.Default)
                    } else {
                        combine(
                            repository.allDetections,
                            repository.totalDetectionCount,
                            repository.highThreatCount,
                            // Not empty only while the service stores in memory although the mode
                            // is off (database unavailable): those rows are shown too
                            serviceConnection.ephemeralDetections
                        ) { detections, totalCount, highThreatCount, memory ->
                            if (memory.isEmpty()) {
                                Triple(detections, totalCount, highThreatCount)
                            } else {
                                val merged = mergeDetectionStores(detections, memory)
                                Triple(merged, maxOf(totalCount, merged.size), countHighThreat(merged))
                            }
                        }.flowOn(Dispatchers.Default)
                    }
                }.collect { (detections, totalCount, highThreatCount) ->
                _uiState.update {
                    it.copy(
                        detections = detections,
                        totalCount = totalCount,
                        highThreatCount = highThreatCount,
                        isLoading = false
                    )
                }
            }
        }

        // The service process went away with detections it held in memory only
        viewModelScope.launch {
            serviceConnection.memoryDetectionsLost.collect { lost ->
                _userMessages.tryEmit(memoryDetectionsLostMessage(lost))
            }
        }

        // Observe detection refresh events from service via IPC (cross-process notification)
        viewModelScope.launch {
            serviceConnection.detectionRefreshEvent.collect {
                refreshDetections()
            }
        }

        // Observe cross-domain correlated threats. Correlation runs in the scanning service's
        // process, so the results come over IPC (the UI-process analyzer is never fed).
        viewModelScope.launch {
            serviceConnection.correlatedThreats.collect { threats ->
                _uiState.update { it.copy(correlatedThreats = threats) }
            }
        }

        // Compute related detection counts whenever the displayed list changes (Room emission,
        // manual refresh or ephemeral list), off the main thread.
        viewModelScope.launch {
            _uiState
                .map { it.detections }
                .distinctUntilChanged { old, new -> old === new }
                .mapLatest { detections ->
                    withContext(Dispatchers.Default) { computeRelatedCounts(detections) }
                }
                .collect { counts ->
                    _uiState.update { it.copy(relatedDetectionCounts = counts) }
                }
        }

        // Observe advanced mode and the quiet-tracker brands (only re-copy the state when
        // one of them changes)
        viewModelScope.launch {
            settingsRepository.settings
                .map { it.advancedMode to it.quietedTrackerTypes() }
                .distinctUntilChanged()
                .collect { (advanced, quieted) ->
                    _uiState.update { it.copy(advancedMode = advanced, quietedTrackerTypes = quieted) }
                }
        }

        // Ephemeral mode: Flipper / TPMS detections of this process join the shown list
        startEphemeralForwarding()

        // Sync ephemeral mode to FlipperScannerManager when privacy settings change
        viewModelScope.launch {
            privacySettingsRepository.settings
                .map { it.ephemeralModeEnabled }
                .distinctUntilChanged()
                .collect { ephemeral -> flipperScannerManager.setEphemeralMode(ephemeral) }
        }

        // Observe error log from service via IPC
        viewModelScope.launch {
            serviceConnection.errorLog.collect { errors ->
                _uiState.update { it.copy(recentErrors = errors) }
            }
        }

        // Observe Flipper Zero state
        viewModelScope.launch {
            combine(
                flipperScannerManager.connectionState,
                flipperScannerManager.connectionType,
                flipperScannerManager.flipperStatus,
                flipperScannerManager.isRunning,
                flipperScannerManager.detectionCount,
                flipperScannerManager.wipsAlertCount,
                flipperScannerManager.lastError
            ) { values ->
                @Suppress("UNCHECKED_CAST")
                FlipperStateUpdate(
                    connectionState = values[0] as FlipperConnectionState,
                    connectionType = values[1] as FlipperClient.ConnectionType,
                    status = values[2] as? FlipperStatusResponse,
                    isScanning = values[3] as Boolean,
                    detectionCount = values[4] as Int,
                    wipsAlertCount = values[5] as Int,
                    lastError = values[6] as? String
                )
            }.collect { update ->
                if (update.status != null) {
                    Log.d("MainViewModel", "Flipper status received in ViewModel: battery=${update.status.batteryPercent}%")
                }
                _uiState.update {
                    it.copy(
                        flipperConnectionState = update.connectionState,
                        flipperConnectionType = update.connectionType,
                        flipperStatus = update.status,
                        flipperIsScanning = update.isScanning,
                        flipperDetectionCount = update.detectionCount,
                        flipperWipsAlertCount = update.wipsAlertCount,
                        flipperLastError = update.lastError
                    )
                }
            }
        }

        // Observe Flipper scan scheduler status
        viewModelScope.launch {
            flipperScannerManager.scanSchedulerStatus.collect { status ->
                _uiState.update { it.copy(flipperScanSchedulerStatus = status) }
            }
        }

        // Observe Flipper auto-reconnect state
        viewModelScope.launch {
            flipperScannerManager.autoReconnectState.collect { state ->
                _uiState.update { it.copy(flipperAutoReconnectState = state) }
            }
        }

        // Observe Flipper discovered devices (Bluetooth scanning)
        viewModelScope.launch {
            flipperScannerManager.discoveredDevices.collect { devices ->
                _uiState.update { it.copy(flipperDiscoveredDevices = devices) }
            }
        }

        // Observe Flipper device scanning state
        viewModelScope.launch {
            flipperScannerManager.isScanningForDevices.collect { isScanning ->
                _uiState.update { it.copy(flipperIsScanningForDevices = isScanning) }
            }
        }

        // Observe Flipper recent devices from history
        viewModelScope.launch {
            flipperScannerManager.recentDevices.collect { devices ->
                _uiState.update { it.copy(flipperRecentDevices = devices) }
            }
        }

        // Observe Flipper connection RSSI
        viewModelScope.launch {
            flipperScannerManager.connectionRssi.collect { rssi ->
                _uiState.update { it.copy(flipperConnectionRssi = rssi) }
            }
        }

        // Flipper onboarding bookkeeping + one-time auto-connect (MainViewModelFlipper.kt)
        initFlipperIntegration()

        // Phase 3 sensor streams: events, cell info report, Shannon, GNSS monitor status, flags
        startSensorCollectors()

        // Request the current state after all collectors are set up
        // This ensures state updates will be properly received
        serviceConnection.requestState()
    }

    // Data classes for consolidated state updates
    private data class IpcStateUpdate(
        val isScanning: Boolean,
        val scanStatus: String,
        val bleStatus: String,
        val wifiStatus: String,
        val locationStatus: String,
        val cellularStatus: String,
        val satelliteStatus: String,
        val lastDetection: Detection?
    )

    private data class CellularDataUpdate(
        val cellStatus: CellularMonitor.CellStatus?,
        val seenCellTowers: List<CellularMonitor.SeenCellTower>,
        val cellularAnomalies: List<CellularMonitor.CellularAnomaly>,
        val cellularEvents: List<CellularMonitor.CellularEvent>
    )

    private data class GnssDataUpdate(
        val status: com.flockyou.monitoring.GnssSatelliteMonitor.GnssEnvironmentStatus?,
        val satellites: List<com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo>,
        val anomalies: List<com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomaly>,
        val events: List<com.flockyou.monitoring.GnssSatelliteMonitor.GnssEvent>,
        val measurements: com.flockyou.monitoring.GnssSatelliteMonitor.GnssMeasurementData?
    )

    private data class FlipperStateUpdate(
        val connectionState: FlipperConnectionState,
        val connectionType: FlipperClient.ConnectionType,
        val status: FlipperStatusResponse?,
        val isScanning: Boolean,
        val detectionCount: Int,
        val wipsAlertCount: Int,
        val lastError: String?
    )

    companion object {
        internal const val FAP_ASSET_PATH = "flipper/flock_bridge.fap"
        internal const val FAP_DEST_PATH = "/ext/apps/Tools/flock_bridge.fap"
    }

    // --- Cross-detection pattern alerts ---

    fun dismissCorrelation(correlationId: String) {
        _uiState.update {
            it.copy(dismissedCorrelationIds = it.dismissedCorrelationIds + correlationId)
        }
    }

    fun getVisibleCorrelatedThreats(): List<com.flockyou.ai.correlation.CorrelatedThreat> {
        val state = _uiState.value
        return state.correlatedThreats.filter { it.id !in state.dismissedCorrelationIds }.distinctBy { it.id }
    }

    // --- View mode ---

    fun setViewMode(mode: DetectionViewMode) {
        _uiState.update { it.copy(viewMode = mode) }
    }

    // --- Related detection count computation ---

    private fun countHighThreat(detections: List<Detection>): Int =
        detections.count { it.threatLevel.severity >= ThreatLevel.HIGH.severity }

    /**
     * For each detection, the number of other detections that share its MAC address or share its
     * device type and protocol within 10 minutes. O(n log n): grouped and counted with a sliding
     * window instead of comparing every pair.
     */
    private fun computeRelatedCounts(detections: List<Detection>): Map<String, Int> {
        if (detections.size < 2) return emptyMap()
        val windowMs = 600_000L

        // For every detection in the group: how many others in the group are within the window
        fun neighboursWithinWindow(group: List<Detection>, into: MutableMap<String, Int>) {
            if (group.size < 2) return
            val sorted = group.sortedBy { it.timestamp }
            var lo = 0
            var hi = 0
            for (i in sorted.indices) {
                val ts = sorted[i].timestamp
                while (ts - sorted[lo].timestamp >= windowMs) lo++
                if (hi < i) hi = i
                while (hi + 1 < sorted.size && sorted[hi + 1].timestamp - ts < windowMs) hi++
                val count = hi - lo
                if (count > 0) into[sorted[i].id] = count
            }
        }

        val withMac = detections.filter { it.macAddress != null }
        val macGroupSizes = withMac.groupingBy { it.macAddress }.eachCount()

        val typeNeighbours = HashMap<String, Int>()
        detections.groupBy { it.deviceType to it.protocol }
            .values.forEach { neighboursWithinWindow(it, typeNeighbours) }

        // Detections matching on both MAC and type/time would otherwise be counted twice
        val bothNeighbours = HashMap<String, Int>()
        withMac.groupBy { Triple(it.macAddress, it.deviceType, it.protocol) }
            .values.forEach { neighboursWithinWindow(it, bothNeighbours) }

        val counts = HashMap<String, Int>()
        for (detection in detections) {
            val macMatches = detection.macAddress?.let { (macGroupSizes[it] ?: 1) - 1 } ?: 0
            val related = macMatches +
                (typeNeighbours[detection.id] ?: 0) -
                (bothNeighbours[detection.id] ?: 0)
            if (related > 0) {
                counts[detection.id] = related
            }
        }
        return counts
    }

    // --- Enriched data access ---

    // Enriched data for the detection whose detail sheet is open (detection id -> data).
    // The cache that holds it lives in the scanning service's process, so it is fetched over IPC.
    private val _selectedEnrichedData =
        MutableStateFlow<Pair<String, com.flockyou.ai.EnrichedDetectorData>?>(null)
    val selectedEnrichedData: StateFlow<Pair<String, com.flockyou.ai.EnrichedDetectorData>?> =
        _selectedEnrichedData.asStateFlow()

    /**
     * Retrieve enriched detector data for a detection: the local cache first (same-process
     * producers such as test mode), then whatever was fetched from the service for the
     * currently selected detection.
     */
    fun getEnrichedData(detectionId: String): com.flockyou.ai.EnrichedDetectorData? {
        return enrichedDataCache.get(detectionId)
            ?: _selectedEnrichedData.value?.takeIf { it.first == detectionId }?.second
    }

    private fun requestEnrichedData(detectionId: String) {
        if (enrichedDataCache.get(detectionId) != null) return
        serviceConnection.getEnrichedData(detectionId) { data ->
            // Invoked on a background thread; MutableStateFlow is thread-safe
            if (data != null && _selectedDetectionId.value == detectionId) {
                _selectedEnrichedData.value = detectionId to data
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        // The serviceConnection is a singleton - do not unbind here
        // It will remain bound for the lifetime of the application
    }

    fun startScanning() {
        // Optimistically update UI state immediately for responsive feedback
        // The actual IPC state sync will confirm or correct this
        _uiState.update { it.copy(isScanning = true, scanStatus = com.flockyou.service.ScanStatus.Starting) }

        // First, start the service (required for foreground service)
        val intent = Intent(application, ScanningService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            application.startForegroundService(intent)
        } else {
            application.startService(intent)
        }
        // Also send IPC command (service will receive both, but IPC ensures state sync)
        serviceConnection.startScanning()

        // Request state after a short delay to ensure we get the actual service state
        // This handles the race condition where IPC client isn't registered yet
        reconcileScanningState()
    }

    /**
     * The isScanning flag is set optimistically. If the service never changes state (it failed
     * to start, or the stop message was dropped because the binder was not connected) its flow
     * does not re-emit, so copy the real value back explicitly.
     */
    private fun reconcileScanningState() {
        scanStateReconcileJob?.cancel()
        scanStateReconcileJob = viewModelScope.launch {
            delay(500)
            serviceConnection.requestState()
            delay(2500)
            val actual = serviceConnection.isScanning.value
            _uiState.update { state ->
                if (state.isScanning != actual) {
                    state.copy(
                        isScanning = actual,
                        scanStatus = com.flockyou.service.ScanStatus.fromIpcString(serviceConnection.scanStatus.value)
                    )
                } else {
                    state
                }
            }
        }
    }

    fun stopScanning() {
        // Optimistically update UI state immediately for responsive feedback
        _uiState.update { it.copy(isScanning = false, scanStatus = com.flockyou.service.ScanStatus.Idle) }

        // Send IPC command to stop scanning
        serviceConnection.stopScanning()
        // Also stop the service
        val intent = Intent(application, ScanningService::class.java)
        application.stopService(intent)

        reconcileScanningState()
    }

    fun toggleScanning() {
        if (_uiState.value.isScanning) {
            stopScanning()
        } else {
            startScanning()
        }
    }

    fun selectTab(index: Int) {
        _uiState.update { it.copy(selectedTab = index) }
    }

    fun deleteDetection(detection: Detection) {
        viewModelScope.launch {
            val ok = try {
                detectionStore.delete(detection)
            } catch (e: Exception) {
                Log.e("MainViewModel", "Failed to delete detection ${detection.id}", e)
                false
            }
            if (!ok) _userMessages.tryEmit("Could not delete the detection. Please try again.")
        }
    }

    /**
     * The row as it is stored right now. Detail sheets and cards hold snapshots that go stale
     * while the service keeps updating the row (seen count, RSSI, FP analysis) or the user adds
     * a note, so every edit starts from the live row instead of overwriting it with old values.
     */
    private suspend fun liveRow(detection: Detection): Detection =
        try {
            detectionStore.get(detection.id) ?: detection
        } catch (e: Exception) {
            detection
        }

    /**
     * Mark a detection as reviewed/dismissed.
     * This updates the detection to have a lower threat score indicating it was manually reviewed.
     */
    fun markAsReviewed(detection: Detection) {
        viewModelScope.launch {
            // Mark as reviewed - preserve existing fpScore if set, don't artificially increase it
            // "Reviewed" means user looked at it and dismissed, NOT that it's a false positive
            val updatedDetection = liveRow(detection).copy(
                fpCategory = "USER_REVIEWED",
                fpReason = "Manually reviewed and dismissed by user",
                analyzedAt = System.currentTimeMillis()
            )
            storeUpdate(updatedDetection)
        }
    }

    /**
     * Mark a detection as a false positive.
     * This sets a high FP score so it will be filtered out by default.
     */
    fun markAsFalsePositive(detection: Detection) {
        viewModelScope.launch {
            val updatedDetection = liveRow(detection).copy(
                confirmedThreat = false, // A false positive is not a confirmed threat
                fpScore = 0.9f, // High FP score - user confirmed false positive
                fpCategory = "USER_MARKED_FP",
                fpReason = "Manually marked as false positive by user",
                analyzedAt = System.currentTimeMillis()
            )
            storeUpdate(updatedDetection)
        }
    }

    /**
     * Undo a swipe "reviewed" / "false positive" mark.
     *
     * @param detection the detection as it was BEFORE it was marked (the snackbar keeps that
     * snapshot). Its FP fields are restored onto the stored row.
     */
    fun undoMarkDetection(detection: Detection) {
        viewModelScope.launch {
            val live = liveRow(detection)
            // Only undo a user mark
            if (live.fpCategory == "USER_REVIEWED" || live.fpCategory == "USER_MARKED_FP") {
                val snapshotWasUserMarked =
                    detection.fpCategory == "USER_REVIEWED" || detection.fpCategory == "USER_MARKED_FP"
                val updatedDetection = if (snapshotWasUserMarked) {
                    // Caller passed the already-marked row: nothing to restore, clear the mark
                    live.copy(fpScore = null, fpCategory = null, fpReason = null, analyzedAt = null)
                } else {
                    live.copy(
                        fpScore = detection.fpScore,
                        fpCategory = detection.fpCategory,
                        fpReason = detection.fpReason,
                        analyzedAt = detection.analyzedAt
                    )
                }
                storeUpdate(updatedDetection)
            }
        }
    }

    /**
     * Mark a detection as a confirmed threat.
     * This clears any false positive marking and sets the confirmedThreat flag.
     */
    fun markAsConfirmedThreat(detection: Detection) {
        viewModelScope.launch {
            val updatedDetection = liveRow(detection).copy(
                confirmedThreat = true,
                fpScore = 0.0f, // Low FP score - user confirmed it's a real threat
                fpCategory = "USER_CONFIRMED_THREAT",
                fpReason = "Manually confirmed as threat by user",
                analyzedAt = System.currentTimeMillis()
            )
            storeUpdate(updatedDetection)
            // A confirmed threat is never "normal" at a saved place again
            placeBaselineRepository.excludeDetection(updatedDetection)
        }
    }

    /**
     * Update or add a user note to a detection.
     * @param detection The detection to update
     * @param note The note text (null to clear the note)
     */
    fun updateUserNote(detection: Detection, note: String?) {
        viewModelScope.launch {
            val updatedDetection = liveRow(detection).copy(
                userNote = note?.takeIf { it.isNotBlank() }
            )
            storeUpdate(updatedDetection)
        }
    }

    fun clearErrors() {
        serviceConnection.clearErrors()
    }

    fun updateScanSettings(
        wifiIntervalSeconds: Int,
        bleDurationSeconds: Int,
        enableBle: Boolean,
        enableWifi: Boolean,
        enableCellular: Boolean,
        trackSeenDevices: Boolean
    ) {
        serviceConnection.updateScanSettings(
            wifiIntervalSeconds = wifiIntervalSeconds,
            bleDurationSeconds = bleDurationSeconds,
            enableBle = enableBle,
            enableWifi = enableWifi,
            enableCellular = enableCellular,
            trackSeenDevices = trackSeenDevices
        )
    }

    /**
     * Request refresh of all service data via IPC.
     * This triggers the service to send all current state to the UI.
     */
    fun requestRefresh() {
        // One refresh at a time: a pull made while one is running is ignored
        if (!_isRefreshing.compareAndSet(expect = false, update = true)) return
        val countBefore = _uiState.value.totalCount
        serviceConnection.requestState()
        viewModelScope.launch {
            try {
                refreshDetections()
                requestListReorder()
            } finally {
                _isRefreshing.value = false
            }
            _userMessages.tryEmit(refreshResultMessage(_uiState.value.totalCount - countBefore))
        }
    }

    /**
     * Manually refresh detections from database.
     * Called when detection refresh events are received to ensure UI stays in sync
     * even if Room's Flow emissions don't trigger properly with SQLCipher.
     */
    private suspend fun refreshDetections() {
        // In ephemeral mode the list comes from the service over IPC, not from Room
        if (ephemeralModeActive) return
        try {
            val detections = repository.getAllDetectionsSnapshot()
            val totalCount = repository.getTotalDetectionCount()
            val highThreatCount = withContext(Dispatchers.Default) { countHighThreat(detections) }
            if (ephemeralModeActive) return
            _uiState.update {
                it.copy(
                    detections = detections,
                    totalCount = totalCount,
                    highThreatCount = highThreatCount
                )
            }
        } catch (e: Exception) {
            // Log error but don't crash - Room Flow should still work as backup
            android.util.Log.e("MainViewModel", "Error refreshing detections: ${e.message}", e)
        }
    }

    /**
     * Load related detections for a given detection.
     * Cancels any previous load operation and queries for related items.
     * Results are stored in the relatedDetections StateFlow.
     *
     * @param detection The detection to find related items for
     */
    fun loadRelatedDetections(detection: Detection) {
        // Skip if we're already showing related for this detection
        if (_selectedDetectionId.value == detection.id) {
            return
        }

        // Cancel previous load job
        loadRelatedJob?.cancel()
        _selectedDetectionId.value = detection.id
        _selectedEnrichedData.value = null
        requestEnrichedData(detection.id)

        loadRelatedJob = viewModelScope.launch {
            try {
                val related = repository.getRelatedDetections(detection, limit = 10)
                _relatedDetections.value = related
                Log.d("MainViewModel", "Loaded ${related.size} related detections for ${detection.id}")
            } catch (e: Exception) {
                Log.e("MainViewModel", "Error loading related detections: ${e.message}", e)
                _relatedDetections.value = emptyList()
            }
        }
    }

    /**
     * Clear related detections when the detail sheet is dismissed.
     */
    fun clearRelatedDetections() {
        loadRelatedJob?.cancel()
        _selectedDetectionId.value = null
        _selectedEnrichedData.value = null
        _relatedDetections.value = emptyList()
    }

    /**
     * Called when a related detection is clicked.
     * Loads the related detections for the newly selected detection.
     *
     * @param detection The newly selected detection
     */
    fun onRelatedDetectionSelected(detection: Detection) {
        // Load related detections for the newly selected item
        loadRelatedDetections(detection)
    }

    internal fun getAppVersion(): String {
        return try {
            val packageInfo = application.packageManager.getPackageInfo(application.packageName, 0)
            "${packageInfo.versionName} (${androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(packageInfo)})"
        } catch (e: Exception) {
            "unknown"
        }
    }
}
