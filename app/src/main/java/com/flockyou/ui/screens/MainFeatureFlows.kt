package com.flockyou.ui.screens

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.ui.components.DetectionRowModel
import com.flockyou.ui.components.buildDetectionRowModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.update

/**
 * The feature slices of [MainUiState] (MainFeatureState.kt), each computed off the main
 * thread and only emitted when its own fields change.
 *
 * MainUiState is rewritten by about 25 IPC collectors; a screen that collects it whole
 * recomposes on every GNSS, scan-stats or threading tick. A screen that collects one slice
 * recomposes only when that slice differs. Filtering, sorting and grouping of the history list
 * also happen here, on [defaultDispatcher], instead of in composition.
 *
 * @param now the clock for time filters and time groups (tests pass a fixed one)
 */
@OptIn(FlowPreview::class)
internal class MainFeatureFlows(
    private val scope: CoroutineScope,
    private val state: StateFlow<MainUiState>,
    private val ownDeviceKeys: StateFlow<Set<String>>,
    private val isOwnDevice: (Detection, Set<String>) -> Boolean,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val now: () -> Long = { System.currentTimeMillis() }
) {

    private fun <T> slice(initial: T, transform: (MainUiState) -> T): StateFlow<T> =
        state.map { transform(it) }
            .distinctUntilChanged()
            .flowOn(defaultDispatcher)
            .stateIn(scope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), initial)

    /** Like [slice], for state that ticks constantly: at most one value per [THROTTLE_MS], the first at once. */
    private fun <T> throttledSlice(initial: T, transform: (MainUiState) -> T): StateFlow<T> =
        state.throttleLatest(THROTTLE_MS)
            .map { transform(it) }
            .distinctUntilChanged()
            .flowOn(defaultDispatcher)
            .stateIn(scope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), initial)

    val scanStatus: StateFlow<ScanStatusUiState> = slice(ScanStatusUiState()) { it.toScanStatusUiState() }
    val homeModuleCounts: StateFlow<HomeModuleCounts> = slice(HomeModuleCounts()) { it.toHomeModuleCounts() }
    val topBar: StateFlow<TopBarUiState> = slice(TopBarUiState()) { it.toTopBarUiState() }
    val detectionFilter: StateFlow<DetectionFilterUiState> = slice(DetectionFilterUiState()) { it.toDetectionFilterUiState() }
    // Keyed on its inputs first: radioNames walks every detection, so it is not rebuilt on IPC ticks
    val aiAnalysis: StateFlow<AiAnalysisUiState> = state
        .map { AiInputs(it.analyzingDetectionId, it.analysisResult, it.isAiAnalysisAvailable, it.detections) }
        .distinctUntilChanged()
        .map { AiAnalysisUiState(it.id, it.result, it.available, radioNamesOf(it.detections)) }
        .distinctUntilChanged()
        .flowOn(defaultDispatcher)
        .stateIn(scope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), AiAnalysisUiState())
    val cellular: StateFlow<CellularUiState> = slice(CellularUiState()) { it.toCellularUiState() }
    val satellite: StateFlow<SatelliteUiState> = slice(SatelliteUiState()) { it.toSatelliteUiState() }
    val gnss: StateFlow<GnssUiState> = slice(GnssUiState()) { it.toGnssUiState() }
    val wifiSecurity: StateFlow<WifiSecurityUiState> = slice(WifiSecurityUiState()) { it.toWifiSecurityUiState() }
    val rf: StateFlow<RfUiState> = slice(RfUiState()) { it.toRfUiState() }
    val ultrasonic: StateFlow<UltrasonicUiState> = slice(UltrasonicUiState()) { it.toUltrasonicUiState() }
    val flipper: StateFlow<FlipperUiState> = slice(FlipperUiState()) { it.toFlipperUiState() }
    val nearby: StateFlow<NearbyUiState> = throttledSlice(NearbyUiState()) { it.toNearbyUiState() }
    val serviceHealth: StateFlow<ServiceHealthUiState> = throttledSlice(ServiceHealthUiState()) { it.toServiceHealthUiState() }

    // ---- History list ----

    /** Bumped when the user asks for the sorted order (pull-to-refresh, "Update order", entering the tab). */
    private val reorderEpoch = MutableStateFlow(0)

    /** Held order of the list. Used only by the single collector of [detectionList]. */
    private val listOrder = StableListOrder()

    private val detectionInputs: Flow<DetectionInputs> = state
        .map {
            DetectionInputs(
                isLoading = it.isLoading,
                detections = it.detections,
                placeTags = it.placeTags,
                correlatedThreats = it.correlatedThreats,
                dismissedCorrelationIds = it.dismissedCorrelationIds,
                relatedDetectionCounts = it.relatedDetectionCounts
            )
        }
        .distinctUntilChanged()

    private val filterInputs: Flow<ListFilterInputs> = state
        .map { ListFilterInputs.of(it) }
        .distinctUntilChanged()

    // Only the query is debounced: typing must not re-filter on every key, while a chip or
    // sort change applies at once. The first value (and clearing the query) is not delayed.
    private val debouncedQuery: Flow<String> = flow {
        var first = true
        emitAll(
            state.map { it.searchQuery }
                .distinctUntilChanged()
                .debounce { query ->
                    if (first || query.isEmpty()) {
                        first = false
                        0L
                    } else {
                        SEARCH_DEBOUNCE_MS
                    }
                }
        )
    }

    val detectionList: StateFlow<DetectionListUiState> = combine(
        detectionInputs,
        filterInputs,
        debouncedQuery,
        reorderEpoch,
        ownDeviceKeys
    ) { inputs, filters, query, epoch, ownKeys ->
        ListRequest(inputs, filters, query, epoch, ownKeys)
    }
        // map runs sequentially in this one collector, so listOrder is never used concurrently
        .map { buildDetectionList(it) }
        .distinctUntilChanged()
        .flowOn(defaultDispatcher)
        .stateIn(scope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), DetectionListUiState())

    private fun buildDetectionList(request: ListRequest): DetectionListUiState {
        val (inputs, filters, query, epoch, ownKeys) = request
        val clock = now()
        val effective = filters.applyTo(
            MainUiState(
                isLoading = inputs.isLoading,
                detections = inputs.detections,
                placeTags = inputs.placeTags
            ),
            query
        )
        val sorted = filterAndSortDetections(effective, clock)
        val arranged = listOrder.arrange(
            sorted = sorted,
            token = effective.listOrderSettings() to epoch,
            sortOrder = effective.sortOrder,
            now = clock
        )
        val items = arranged.items
        // One row model per detection, built here off the main thread
        val rowModels = HashMap<String, DetectionRowModel>(items.size * 2)
        fun rowOf(d: Detection): DetectionRowModel = rowModels.getOrPut(d.id) {
            buildDetectionRowModel(d, clock, inputs.relatedDetectionCounts[d.id] ?: 0)
        }
        val grouped = groupDetectionsByTime(items, clock)
        val keys = timeGroupHeaderKeys(grouped)
        val groups = grouped.mapIndexed { index, (label, rows) ->
            DetectionTimeGroup(
                key = keys[index],
                label = label,
                items = rows,
                highestThreatScore = rows.maxOfOrNull { it.threatScore } ?: 0,
                rows = rows.map { rowOf(it) }
            )
        }
        val visibleCorrelations = inputs.correlatedThreats
            .filter { it.id !in inputs.dismissedCorrelationIds }
            // ids key LazyColumn items and must be unique
            .distinctBy { it.id }
        val correlatedIds = visibleCorrelations.flatMapTo(HashSet()) { threat -> threat.detections.map { it.id } }
        val uncorrelated = items.filter { it.id !in correlatedIds }
        return DetectionListUiState(
            isLoading = inputs.isLoading,
            hasAnyDetections = inputs.detections.isNotEmpty(),
            items = items,
            groups = groups,
            reorderPending = arranged.reorderPending,
            falsePositiveCount = countFalsePositives(inputs.detections, filters.fpFilterThreshold),
            baselineCount = countBaseline(inputs.detections, inputs.placeTags),
            visibleCorrelations = visibleCorrelations,
            uncorrelatedItems = uncorrelated,
            uncorrelatedRows = uncorrelated.map { rowOf(it) },
            ownDeviceIds = items.mapNotNullTo(HashSet()) { if (isOwnDevice(it, ownKeys)) it.id else null },
            placeTags = inputs.placeTags,
            relatedDetectionCounts = inputs.relatedDetectionCounts
        )
    }

    /** Apply the sorted order to the history list now. */
    fun requestReorder() {
        reorderEpoch.update { it + 1 }
    }

    /** The current version of one detection (null once it is deleted). */
    fun observeDetection(id: String): Flow<Detection?> =
        state.map { s -> s.detections.firstOrNull { it.id == id } }
            .distinctUntilChanged()
            .flowOn(defaultDispatcher)

    private data class DetectionInputs(
        val isLoading: Boolean,
        val detections: List<Detection>,
        val placeTags: Map<String, com.flockyou.baseline.BaselineAssessment>,
        val correlatedThreats: List<com.flockyou.ai.correlation.CorrelatedThreat>,
        val dismissedCorrelationIds: Set<String>,
        val relatedDetectionCounts: Map<String, Int>
    )

    private data class AiInputs(
        val id: String?,
        val result: com.flockyou.data.AiAnalysisResult?,
        val available: Boolean,
        val detections: List<Detection>
    )

    private data class ListRequest(
        val inputs: DetectionInputs,
        val filters: ListFilterInputs,
        val query: String,
        val epoch: Int,
        val ownKeys: Set<String>
    )

    internal companion object {
        const val STOP_TIMEOUT_MS = 5_000L
        const val THROTTLE_MS = 1_000L
        const val SEARCH_DEBOUNCE_MS = 150L
    }
}

/** The filter and sort fields of [MainUiState] except the search query. */
internal data class ListFilterInputs(
    /** The effective value ([MainUiState.effectiveHideFalsePositives]). */
    val hideFalsePositives: Boolean,
    val fpFilterThreshold: Float,
    val hideBaseline: Boolean,
    val filterThreatLevel: com.flockyou.data.model.ThreatLevel?,
    val filterDeviceTypes: Set<com.flockyou.data.model.DeviceType>,
    val filterMatchAll: Boolean,
    val filterProtocols: Set<DetectionProtocol>,
    val filterTimeRange: TimeRange,
    val filterCustomStartTime: Long?,
    val filterCustomEndTime: Long?,
    val filterSignalStrength: Set<com.flockyou.data.model.SignalStrength>,
    val filterActiveOnly: Boolean,
    val filterNeedsReview: Boolean,
    val filterMinThreatLevel: com.flockyou.data.model.ThreatLevel?,
    val sortOrder: SortOrder
) {
    fun applyTo(base: MainUiState, searchQuery: String): MainUiState = base.copy(
        hideFalsePositivesOverride = hideFalsePositives,
        fpFilterThreshold = fpFilterThreshold,
        hideBaseline = hideBaseline,
        filterThreatLevel = filterThreatLevel,
        filterDeviceTypes = filterDeviceTypes,
        filterMatchAll = filterMatchAll,
        filterProtocols = filterProtocols,
        filterTimeRange = filterTimeRange,
        filterCustomStartTime = filterCustomStartTime,
        filterCustomEndTime = filterCustomEndTime,
        filterSignalStrength = filterSignalStrength,
        filterActiveOnly = filterActiveOnly,
        filterNeedsReview = filterNeedsReview,
        filterMinThreatLevel = filterMinThreatLevel,
        sortOrder = sortOrder,
        searchQuery = searchQuery
    )

    companion object {
        fun of(s: MainUiState) = ListFilterInputs(
            hideFalsePositives = s.effectiveHideFalsePositives,
            fpFilterThreshold = s.fpFilterThreshold,
            hideBaseline = s.hideBaseline,
            filterThreatLevel = s.filterThreatLevel,
            filterDeviceTypes = s.filterDeviceTypes,
            filterMatchAll = s.filterMatchAll,
            filterProtocols = s.filterProtocols,
            filterTimeRange = s.filterTimeRange,
            filterCustomStartTime = s.filterCustomStartTime,
            filterCustomEndTime = s.filterCustomEndTime,
            filterSignalStrength = s.filterSignalStrength,
            filterActiveOnly = s.filterActiveOnly,
            filterNeedsReview = s.filterNeedsReview,
            filterMinThreatLevel = s.filterMinThreatLevel,
            sortOrder = s.sortOrder
        )
    }
}

/**
 * At most one value per [periodMs], the first one at once and always the latest one after
 * a quiet period (values in between are conflated, never queued).
 */
internal fun <T> Flow<T>.throttleLatest(periodMs: Long): Flow<T> =
    conflate().transform {
        emit(it)
        delay(periodMs)
    }

/** Snackbar text after a pull-to-refresh, from the change in the total detection count. */
internal fun refreshResultMessage(delta: Int): String = when {
    delta > 0 -> "Updated - $delta new detection${if (delta > 1) "s" else ""}"
    delta < 0 -> "Updated - Removed ${-delta} detection${if (-delta > 1) "s" else ""}"
    else -> "Updated - No new detections"
}

// ---- Slice mappers (pure) ----

internal fun MainUiState.toScanStatusUiState() = ScanStatusUiState(
    isScanning = isScanning,
    scanStatus = scanStatus,
    bleStatus = bleStatus,
    wifiStatus = wifiStatus,
    locationStatus = locationStatus,
    cellularStatus = cellularStatus,
    satelliteStatus = satelliteStatus,
    recentErrors = recentErrors,
    totalCount = totalCount,
    highThreatCount = highThreatCount,
    lastDetection = lastDetection
)

internal fun MainUiState.toHomeModuleCounts() = HomeModuleCounts(
    cellularAnomalyCount = filteredCellularAnomalies(this).size,
    rogueWifiAnomalyCount = filteredRogueWifiAnomalies(this).size,
    rfAnomalyCount = modeFilteredRfAnomalies(this).size,
    ultrasonicBeaconCount = ultrasonicBeacons.size,
    satelliteAnomalyCount = filteredSatelliteAnomalies(this).size
)

internal fun MainUiState.toTopBarUiState() = TopBarUiState(
    isScanning = isScanning,
    activeFilterCount = activeFilterCount(this),
    cellularAnomalyCount = filteredCellularAnomalies(this).size,
    flipperConnectionState = flipperConnectionState,
    selectedTab = selectedTab,
    advancedMode = advancedMode
)

internal fun MainUiState.toDetectionFilterUiState() = DetectionFilterUiState(
    filterThreatLevel = filterThreatLevel,
    filterDeviceTypes = filterDeviceTypes,
    filterMatchAll = filterMatchAll,
    hideFalsePositives = effectiveHideFalsePositives,
    fpFilterThreshold = fpFilterThreshold,
    hideBaseline = hideBaseline,
    filterProtocols = filterProtocols,
    filterTimeRange = filterTimeRange,
    filterCustomStartTime = filterCustomStartTime,
    filterCustomEndTime = filterCustomEndTime,
    filterSignalStrength = filterSignalStrength,
    filterActiveOnly = filterActiveOnly,
    filterNeedsReview = filterNeedsReview,
    filterMinThreatLevel = filterMinThreatLevel,
    sortOrder = sortOrder,
    searchQuery = searchQuery,
    viewMode = viewMode,
    activeFilterCount = activeFilterCount(this)
)

internal fun MainUiState.toAiAnalysisUiState() = AiAnalysisUiState(
    analyzingDetectionId = analyzingDetectionId,
    analysisResult = analysisResult,
    isAiAnalysisAvailable = isAiAnalysisAvailable,
    radioNames = radioNamesOf(detections)
)

/** Distinct device names and SSIDs over [detections] (literals the AI result dialog keeps verbatim). */
internal fun radioNamesOf(detections: List<Detection>): List<String> =
    detections.flatMap { listOfNotNull(it.deviceName, it.ssid) }.distinct()

internal fun MainUiState.toCellularUiState() = CellularUiState(
    isScanning = isScanning,
    cellStatus = cellStatus,
    cellularStatus = cellularStatus,
    anomalies = filteredCellularAnomalies(this),
    seenCellTowers = seenCellTowers,
    cellularEvents = cellularEvents
)

internal fun MainUiState.toSatelliteUiState() = SatelliteUiState(
    isScanning = isScanning,
    satelliteState = satelliteState,
    satelliteStatus = satelliteStatus,
    anomalies = filteredSatelliteAnomalies(this),
    history = satelliteHistory
)

/** GNSS rows in a fixed order (constellation, then svid) so they do not jump as C/N0 changes. */
internal fun stableGnssOrder(
    satellites: List<com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo>
): List<com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo> =
    satellites.sortedWith(compareBy({ it.constellation.ordinal }, { it.svid }))

internal fun MainUiState.toGnssUiState() = GnssUiState(
    isScanning = isScanning,
    gnssStatus = gnssStatus,
    satellites = stableGnssOrder(gnssSatellites),
    anomalies = filteredGnssAnomalies(this),
    events = gnssEvents,
    measurements = gnssMeasurements
)

internal fun MainUiState.toWifiSecurityUiState() = WifiSecurityUiState(
    isScanning = isScanning,
    wifiStatus = wifiStatus,
    rogueWifiStatus = rogueWifiStatus,
    anomalies = filteredRogueWifiAnomalies(this),
    suspiciousNetworks = suspiciousNetworks,
    scanStats = scanStats
)

internal fun MainUiState.toRfUiState() = RfUiState(
    isScanning = isScanning,
    rfStatus = rfStatus,
    anomalies = filteredRfAnomaliesWithFp(this),
    detectedDrones = detectedDrones,
    advancedMode = advancedMode
)

internal fun MainUiState.toUltrasonicUiState() = UltrasonicUiState(
    isScanning = isScanning,
    status = ultrasonicStatus,
    anomalies = filteredUltrasonicAnomalies(this),
    beacons = ultrasonicBeacons
)

internal fun MainUiState.toNearbyUiState() = NearbyUiState(
    isScanning = isScanning,
    seenBleDevices = seenBleDevices,
    seenWifiNetworks = seenWifiNetworks,
    seenCellTowers = seenCellTowers,
    cellStatus = cellStatus,
    cellularStatus = cellularStatus,
    cellularAnomalies = filteredCellularAnomalies(this),
    gnssStatus = gnssStatus,
    gnssSatellites = stableGnssOrder(gnssSatellites),
    gnssAnomalies = filteredGnssAnomalies(this),
    satelliteState = satelliteState,
    satelliteStatus = satelliteStatus,
    satelliteAnomalies = filteredSatelliteAnomalies(this),
    ultrasonicStatus = ultrasonicStatus,
    ultrasonicBeacons = ultrasonicBeacons,
    ultrasonicAnomalies = filteredUltrasonicAnomalies(this)
)

internal fun MainUiState.toServiceHealthUiState() = ServiceHealthUiState(
    isScanning = isScanning,
    scanStatus = scanStatus,
    bleStatus = bleStatus,
    wifiStatus = wifiStatus,
    locationStatus = locationStatus,
    cellularStatus = cellularStatus,
    satelliteStatus = satelliteStatus,
    recentErrors = recentErrors,
    detectorHealth = detectorHealth,
    scanStats = scanStats,
    threadingSystemState = threadingSystemState,
    threadingScannerStates = threadingScannerStates,
    threadingAlerts = threadingAlerts,
    seenBleCount = seenBleDevices.size,
    seenWifiCount = seenWifiNetworks.size,
    seenCellTowerCount = seenCellTowers.size,
    seenBleDevices = seenBleDevices,
    seenWifiNetworks = seenWifiNetworks,
    seenCellTowers = seenCellTowers
)

internal fun MainUiState.toFlipperUiState() = FlipperUiState(
    connectionState = flipperConnectionState,
    connectionType = flipperConnectionType,
    status = flipperStatus,
    isScanning = flipperIsScanning,
    detectionCount = flipperDetectionCount,
    wipsAlertCount = flipperWipsAlertCount,
    lastError = flipperLastError,
    scanSchedulerStatus = flipperScanSchedulerStatus,
    autoReconnectState = flipperAutoReconnectState,
    discoveredDevices = flipperDiscoveredDevices,
    recentDevices = flipperRecentDevices,
    isScanningForDevices = flipperIsScanningForDevices,
    connectionRssi = flipperConnectionRssi,
    showDevicePicker = flipperShowDevicePicker
)
