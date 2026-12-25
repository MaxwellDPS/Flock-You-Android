package com.flockyou.ui.screens

import com.flockyou.ai.EnrichmentStatus
import com.flockyou.data.QuietTrackerPolicy
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.ServiceFlags
import com.flockyou.ui.components.DetectionRowModel
import com.flockyou.ui.components.lastSeenAt
import com.flockyou.ui.components.buildDetectionRowModel
import com.flockyou.ui.components.withAnalysisActivity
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
import kotlinx.coroutines.flow.flowOf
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
 * @param queuedIds supplies `MainViewModel.prioritizedEnrichmentIds` (ids whose enrichment the
 *   user prioritized). A provider, read only when [detectionList] is first collected, so the
 *   ViewModel may declare that flow after this object. Drives the "Queued" row label (manifest 2b).
 * @param llmEngineActive `EnrichmentStatus.llmEngineActive`, for the rows' Prioritize action
 */
@OptIn(FlowPreview::class)
internal class MainFeatureFlows(
    private val scope: CoroutineScope,
    private val state: StateFlow<MainUiState>,
    private val ownDeviceKeys: StateFlow<Set<String>>,
    private val isOwnDevice: (Detection, Set<String>) -> Boolean,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val queuedIds: () -> Flow<Set<String>> = { flowOf(emptySet()) },
    private val llmEngineActive: Flow<Boolean> = EnrichmentStatus.llmEngineActive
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

    // ---- Sensor slices (with a 24 h history, so they also re-derive at each hour boundary) ----

    /** Emits at once, then just after each hour boundary of [now], so 24 h histories roll over. */
    private val hourTick: Flow<Unit> = flow {
        while (true) {
            emit(Unit)
            val clock = now()
            delay(SENSOR_HOUR_MS - Math.floorMod(clock, SENSOR_HOUR_MS) + 1)
        }
    }

    private fun <T> timedSlice(initial: T, transform: (MainUiState, Long) -> T): StateFlow<T> =
        combine(state, hourTick) { s, _ -> transform(s, now()) }
            .distinctUntilChanged()
            .flowOn(defaultDispatcher)
            .stateIn(scope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), initial)

    private fun <T> throttledTimedSlice(initial: T, transform: (MainUiState, Long) -> T): StateFlow<T> =
        combine(state.throttleLatest(THROTTLE_MS), hourTick) { s, _ -> transform(s, now()) }
            .distinctUntilChanged()
            .flowOn(defaultDispatcher)
            .stateIn(scope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), initial)

    // Open cellular detections walk every detection: keyed on their inputs, not on IPC ticks
    private val openCellular: Flow<List<Detection>> = combine(
        state.map { OpenInputs(it.detections, it.effectiveHideFalsePositives, it.fpFilterThreshold) }
            .distinctUntilChanged(),
        hourTick
    ) { inputs, _ ->
        openCellularDetections(
            MainUiState(
                detections = inputs.detections,
                hideFalsePositivesOverride = inputs.hideFalsePositives,
                fpFilterThreshold = inputs.fpFilterThreshold
            ),
            now()
        )
    }.distinctUntilChanged()

    val cellular: StateFlow<CellularUiState> = combine(state, openCellular) { s, open ->
        s.toCellularUiState(now(), open)
    }
        .distinctUntilChanged()
        .flowOn(defaultDispatcher)
        .stateIn(scope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), CellularUiState())
    val satellite: StateFlow<SatelliteUiState> = timedSlice(SatelliteUiState()) { s, t -> s.toSatelliteUiState(t) }
    val gnss: StateFlow<GnssUiState> = timedSlice(GnssUiState()) { s, t -> s.toGnssUiState(t) }
    val wifiSecurity: StateFlow<WifiSecurityUiState> = timedSlice(WifiSecurityUiState()) { s, t -> s.toWifiSecurityUiState(t) }
    val rf: StateFlow<RfUiState> = timedSlice(RfUiState()) { s, t -> s.toRfUiState(t) }
    val ultrasonic: StateFlow<UltrasonicUiState> = timedSlice(UltrasonicUiState()) { s, t -> s.toUltrasonicUiState(t) }
    val bluetooth: StateFlow<BluetoothSensorUiState> =
        throttledTimedSlice(BluetoothSensorUiState()) { s, t -> s.toBluetoothSensorUiState(t) }
    val sensorHealth: StateFlow<SensorHealthUiState> = throttledSlice(SensorHealthUiState()) { it.toSensorHealthUiState() }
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

    // The LLM-engine flag changes rarely (engine switch), so it re-derives the list; it decides
    // each row's canPrioritize together with the detection's enrichment state.
    private val ownKeysAndEngine: Flow<Pair<Set<String>, Boolean>> =
        combine(ownDeviceKeys, llmEngineActive.distinctUntilChanged()) { keys, engine -> keys to engine }

    private val baseDetectionList: Flow<DetectionListUiState> = combine(
        detectionInputs,
        filterInputs,
        debouncedQuery,
        reorderEpoch,
        ownKeysAndEngine
    ) { inputs, filters, query, epoch, (ownKeys, engine) ->
        ListRequest(inputs, filters, query, epoch, ownKeys, engine)
    }
        // map runs sequentially in this one collector, so listOrder is never used concurrently
        .map { buildDetectionList(it) }
        .distinctUntilChanged()

    /**
     * Live analysis activity of the rows (manifest 2b): the detection being analysed right now
     * and the prioritized (queued) ids. Overlaid on the built list instead of rebuilding it, so
     * starting or finishing an analysis does not re-filter or re-sort, and rows whose state did
     * not change keep their instance.
     */
    private val analysisActivity: Flow<AnalysisActivity> = combine(
        state.map { it.analyzingDetectionId }.distinctUntilChanged(),
        flow { emitAll(queuedIds()) }.distinctUntilChanged()
    ) { analyzingId, queued -> AnalysisActivity(analyzingId, queued) }

    val detectionList: StateFlow<DetectionListUiState> =
        combine(baseDetectionList, analysisActivity) { list, activity ->
            list.withAnalysisActivity(activity.analyzingDetectionId, activity.queuedIds)
        }
            .distinctUntilChanged()
            .flowOn(defaultDispatcher)
            .stateIn(scope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), DetectionListUiState())

    private fun buildDetectionList(request: ListRequest): DetectionListUiState {
        val (inputs, filters, query, epoch, ownKeys) = request
        val engineActive = request.llmEngineActive
        val clock = now()
        val effective = filters.applyTo(
            MainUiState(
                isLoading = inputs.isLoading,
                detections = inputs.detections,
                placeTags = inputs.placeTags,
                // QuietTrackerPolicy keeps trackers that are part of a correlation listed
                correlatedThreats = inputs.correlatedThreats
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
            // Analysis activity (analyzing / queued) is overlaid later by [detectionList]
            buildDetectionRowModel(
                detection = d,
                now = clock,
                relatedCount = inputs.relatedDetectionCounts[d.id] ?: 0,
                llmEngineActive = engineActive
            )
        }
        val ownIds = items.mapNotNullTo(HashSet()) { if (isOwnDevice(it, ownKeys)) it.id else null }
        // Rows that read the same are drawn as one that opens (DetectionStacks.kt); never a
        // member of a following pattern, dismissed card or not
        val followingIds = QuietTrackerPolicy.correlatedIds(inputs.correlatedThreats)
        fun entriesOf(section: List<Detection>, sectionKey: String) =
            stackEntries(section, sectionKey, clock, ownIds, inputs.placeTags, followingIds)
        val grouped = groupDetectionsByTime(items, clock)
        val keys = timeGroupHeaderKeys(grouped)
        val groups = grouped.mapIndexed { index, (label, rows) ->
            DetectionTimeGroup(
                key = keys[index],
                label = label,
                items = rows,
                highestThreatScore = rows.maxOfOrNull { it.threatScore } ?: 0,
                rows = rows.map { rowOf(it) },
                entries = entriesOf(rows, keys[index])
            )
        }
        // Cards made only of quieted trackers are hidden while the "Show" row is on screen
        val visibleCorrelations = effective.correlationsWithoutQuietedCards(
            inputs.correlatedThreats
                .filter { it.id !in inputs.dismissedCorrelationIds }
                // ids key LazyColumn items and must be unique
                .distinctBy { it.id }
        )
        val correlatedIds = visibleCorrelations.flatMapTo(HashSet()) { threat -> threat.detections.map { it.id } }
        val uncorrelated = items.filter { it.id !in correlatedIds }
        val quietedMemberIds = effective.quietedMemberIds(visibleCorrelations)
        // The stored rows of the members: a pattern carries the rows as they were when it was found
        val memberRows = if (correlatedIds.isEmpty()) emptyMap()
            else inputs.detections.filter { it.id in correlatedIds }.associateBy { it.id }
        return DetectionListUiState(
            isLoading = inputs.isLoading,
            hasAnyDetections = inputs.detections.isNotEmpty(),
            items = items,
            groups = groups,
            reorderPending = arranged.reorderPending,
            falsePositiveCount = countFalsePositives(inputs.detections, filters.fpFilterThreshold),
            baselineCount = countBaseline(inputs.detections, inputs.placeTags),
            visibleCorrelations = visibleCorrelations,
            linkedPatterns = visibleCorrelations.sortedWith(linkedPatternOrder)
                .map { threat -> linkedPatternModel(threat, clock, quietedMemberIds) { memberRows[it] } },
            uncorrelatedItems = uncorrelated,
            uncorrelatedRows = uncorrelated.map { rowOf(it) },
            uncorrelatedEntries = entriesOf(uncorrelated, "uncorrelated"),
            ownDeviceIds = ownIds,
            placeTags = inputs.placeTags,
            relatedDetectionCounts = inputs.relatedDetectionCounts,
            quietedTrackerCount = effective.quietedTrackerCount(),
            showQuietedTrackers = effective.showQuietedTrackers,
            quietedMemberIds = quietedMemberIds,
            deviceTypeOptions = deviceTypeFilterOptions(inputs.detections, filters.filterDeviceTypes)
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

    private data class OpenInputs(
        val detections: List<Detection>,
        val hideFalsePositives: Boolean,
        val fpFilterThreshold: Float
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
        val ownKeys: Set<String>,
        val llmEngineActive: Boolean
    )

    private data class AnalysisActivity(
        val analyzingDetectionId: String?,
        val queuedIds: Set<String>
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
    val filterThreatLevels: Set<com.flockyou.data.model.ThreatLevel>,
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
    val sortOrder: SortOrder,
    // Quiet trackers (QuietTrackerPolicy): brands switched to quiet, and the "show them" toggle
    val quietedTrackerTypes: Set<com.flockyou.data.model.DeviceType> = emptySet(),
    val showQuietedTrackers: Boolean = false
) {
    fun applyTo(base: MainUiState, searchQuery: String): MainUiState = base.copy(
        hideFalsePositivesOverride = hideFalsePositives,
        fpFilterThreshold = fpFilterThreshold,
        hideBaseline = hideBaseline,
        filterThreatLevels = filterThreatLevels,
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
        quietedTrackerTypes = quietedTrackerTypes,
        showQuietedTrackers = showQuietedTrackers,
        searchQuery = searchQuery
    )

    companion object {
        fun of(s: MainUiState) = ListFilterInputs(
            hideFalsePositives = s.effectiveHideFalsePositives,
            fpFilterThreshold = s.fpFilterThreshold,
            hideBaseline = s.hideBaseline,
            filterThreatLevels = s.filterThreatLevels,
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
            sortOrder = s.sortOrder,
            quietedTrackerTypes = s.quietedTrackerTypes,
            showQuietedTrackers = s.showQuietedTrackers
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

/**
 * Applies the live analysis state ([DetectionRowModel.withAnalysisActivity]) to every row of the
 * list. Returns `this` when no row changes, and keeps the instance of each unchanged group/list,
 * so the distinct-until-changed downstream does not emit and stable rows are not recomposed. Pure.
 */
internal fun DetectionListUiState.withAnalysisActivity(
    analyzingDetectionId: String?,
    queuedIds: Set<String>
): DetectionListUiState {
    fun List<DetectionRowModel>.overlay(): List<DetectionRowModel> {
        val updated = this.withAnalysisActivity(analyzingDetectionId, queuedIds)
        return if (updated.indices.all { updated[it] === this[it] }) this else updated
    }
    var changed = false
    val newGroups = groups.map { group ->
        val rows = group.rows.overlay()
        if (rows === group.rows) group else group.copy(rows = rows).also { changed = true }
    }
    val newUncorrelated = uncorrelatedRows.overlay()
    if (newUncorrelated !== uncorrelatedRows) changed = true
    return if (!changed) this else copy(groups = newGroups, uncorrelatedRows = newUncorrelated)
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
    filterThreatLevels = filterThreatLevels,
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

/**
 * Cellular detections that need the user's attention, as on Home ([needsAttentionDetections]):
 * MEDIUM or above, no user verdict, not a hidden false positive, seen in the last 24 h. Pure.
 */
internal fun openCellularDetections(state: MainUiState, now: Long): List<Detection> =
    needsAttentionDetections(state, now).filter { it.protocol == DetectionProtocol.CELLULAR }

internal fun MainUiState.toCellularUiState(
    now: Long = System.currentTimeMillis(),
    open: List<Detection> = openCellularDetections(this, now)
): CellularUiState {
    val anomalies = filteredCellularAnomalies(this)
    return CellularUiState(
        isScanning = isScanning,
        cellStatus = cellStatus,
        cellularStatus = cellularStatus,
        anomalies = anomalies,
        seenCellTowers = seenCellTowers,
        cellularEvents = cellularEvents,
        cellInfoReport = cellInfoReport,
        shannonDiagStatus = serviceFlags.shannonDiagStatus,
        shannonStatistics = shannonStatistics,
        shannonAnomalies = shannonAnomalies,
        history24h = sensorHistoryOrEmpty(overlaySeverity(
            now,
            cellularGenerationByHour(now, cellularEvents, seenCellTowers, cellStatus),
            anomalies,
            { it.timestamp },
            { it.severity.severity }
        )),
        satelliteConnected = satelliteState?.isConnected == true,
        detectionsOpenCount = open.size,
        latestOpenDetectionId = open.maxWithOrNull(
            compareBy<Detection> { it.lastSeenAt() }.thenBy { it.id }
        )?.id
    )
}

/** [SatelliteMonitor.AnomalySeverity] on the [ThreatLevel.severity] scale (INFO = 0 .. CRITICAL = 4). */
internal fun satelliteSeveritySeverity(
    severity: com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity
): Int = when (severity) {
    com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity.INFO -> ThreatLevel.INFO.severity
    com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity.LOW -> ThreatLevel.LOW.severity
    com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity.MEDIUM -> ThreatLevel.MEDIUM.severity
    com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity.HIGH -> ThreatLevel.HIGH.severity
    com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity.CRITICAL -> ThreatLevel.CRITICAL.severity
}

internal fun MainUiState.toSatelliteUiState(now: Long = System.currentTimeMillis()): SatelliteUiState {
    val anomalies = filteredSatelliteAnomalies(this)
    return SatelliteUiState(
        isScanning = isScanning,
        satelliteState = satelliteState,
        satelliteStatus = satelliteStatus,
        anomalies = anomalies,
        history = satelliteHistory,
        history24h = sensorHistoryOrEmpty(overlaySeverity(
            now,
            bucketByHour(now, satelliteHistory, { it.timestamp }, { null }),
            anomalies,
            { it.timestamp },
            { satelliteSeveritySeverity(it.severity) }
        )),
        deviceSupported = satelliteState?.satelliteManagerSupported == true,
        recentUnexpectedCount = satelliteHistory.count { (now - it.timestamp) in 0L until SENSOR_HOUR_MS && !it.wasExpected }
    )
}

/** GNSS rows in a fixed order (constellation, then svid) so they do not jump as C/N0 changes. */
internal fun stableGnssOrder(
    satellites: List<com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo>
): List<com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo> =
    satellites.sortedWith(compareBy({ it.constellation.ordinal }, { it.svid }))

internal fun MainUiState.toGnssUiState(now: Long = System.currentTimeMillis()): GnssUiState {
    val anomalies = filteredGnssAnomalies(this)
    return GnssUiState(
        isScanning = isScanning,
        gnssStatus = gnssStatus,
        satellites = stableGnssOrder(gnssSatellites),
        anomalies = anomalies,
        events = gnssEvents,
        measurements = gnssMeasurements,
        monitorStatus = gnssMonitorStatus,
        history24h = sensorHistoryOrEmpty(overlaySeverity(
            now,
            bucketByHour(now, gnssEvents, { it.timestamp }, { if (it.isAnomaly) it.threatLevel.severity else null }),
            anomalies,
            { it.timestamp },
            { it.severity.severity }
        )),
        detectorAnalyses = gnssStatus?.detectorState
    )
}

internal fun MainUiState.toWifiSecurityUiState(now: Long = System.currentTimeMillis()): WifiSecurityUiState {
    val anomalies = filteredRogueWifiAnomalies(this)
    return WifiSecurityUiState(
        isScanning = isScanning,
        wifiStatus = wifiStatus,
        rogueWifiStatus = rogueWifiStatus,
        anomalies = anomalies,
        suspiciousNetworks = suspiciousNetworks,
        scanStats = scanStats,
        events = wifiEvents,
        history24h = sensorHistoryOrEmpty(overlaySeverity(
            now,
            bucketByHour(now, wifiEvents, { it.timestamp }, { if (it.isAnomaly) it.threatLevel.severity else null }),
            anomalies,
            { it.timestamp },
            { it.severity.severity }
        ))
    )
}

internal fun MainUiState.toRfUiState(now: Long = System.currentTimeMillis()): RfUiState {
    val anomalies = filteredRfAnomaliesWithFp(this)
    return RfUiState(
        isScanning = isScanning,
        rfStatus = rfStatus,
        anomalies = anomalies,
        detectedDrones = detectedDrones,
        advancedMode = advancedMode,
        allAnomalies = rfAnomalies,
        events = rfEvents,
        // Severity from the mode-aware list, so simple mode does not colour hours by hidden anomalies
        history24h = sensorHistoryOrEmpty(overlaySeverity(
            now,
            bucketByHour(now, rfEvents, { it.timestamp }, { if (it.isAnomaly) it.threatLevel.severity else null }),
            anomalies,
            { it.timestamp },
            { it.severity.severity }
        ))
    )
}

internal fun MainUiState.toUltrasonicUiState(now: Long = System.currentTimeMillis()): UltrasonicUiState {
    val anomalies = filteredUltrasonicAnomalies(this)
    return UltrasonicUiState(
        isScanning = isScanning,
        status = ultrasonicStatus,
        anomalies = anomalies,
        beacons = ultrasonicBeacons,
        events = ultrasonicEvents,
        history24h = sensorHistoryOrEmpty(overlaySeverity(
            now,
            bucketByHour(now, ultrasonicEvents, { it.timestamp }, { if (it.isAnomaly) it.threatLevel.severity else null }),
            anomalies,
            { it.timestamp },
            { it.severity.severity }
        )),
        microphoneRefused = serviceFlags.microphoneForegroundRefused
    )
}

/** A consumer tracker sighting or a tracker-following detection. Pure. */
internal fun isTrackerDetection(d: Detection): Boolean =
    d.deviceType in com.flockyou.data.repository.OwnDeviceMatcher.trackerDeviceTypes ||
        d.detectionMethod == com.flockyou.data.model.DetectionMethod.TRACKER_FOLLOWING ||
        d.detectionMethod == com.flockyou.data.model.DetectionMethod.UNKNOWN_TRACKER

private const val SENSOR_DAY_MS = 24 * SENSOR_HOUR_MS

internal fun MainUiState.toBluetoothSensorUiState(now: Long = System.currentTimeMillis()): BluetoothSensorUiState {
    val cutoff = now - SENSOR_DAY_MS
    val last24h = detections.filter { it.protocol == DetectionProtocol.BLUETOOTH_LE && it.lastSeenAt() >= cutoff }
    val newestFirst = last24h.sortedWith(
        compareByDescending<Detection> { it.lastSeenAt() }.thenBy { it.id }
    )
    return BluetoothSensorUiState(
        isScanning = isScanning,
        bleStatus = bleStatus,
        scanStats = scanStats,
        seenBleDevices = seenBleDevices,
        bleDetections24h = newestFirst.take(BLE_DETECTIONS_24H_CAP),
        trackerCount24h = last24h.count { isTrackerDetection(it) },
        history24h = sensorHistoryOrEmpty(bucketByHour(now, last24h, { it.lastSeenAt() }, { it.threatLevel.severity }))
    )
}

internal fun MainUiState.toSensorHealthUiState() = SensorHealthUiState(
    isScanning = isScanning,
    detectorHealth = detectorHealth,
    threadingScannerStates = threadingScannerStates,
    threadingSystemState = threadingSystemState,
    threadingAlerts = threadingAlerts,
    scanStats = scanStats,
    recentErrors = recentErrors,
    bleStatus = bleStatus,
    wifiStatus = wifiStatus,
    locationStatus = locationStatus,
    cellularStatus = cellularStatus,
    satelliteStatus = satelliteStatus,
    gnssMonitorStatus = gnssMonitorStatus,
    shannonDiagStatus = serviceFlags.shannonDiagStatus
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

/** The [HardwareState] slice of one [ServiceFlags] value. Pure. */
internal fun hardwareStateOf(flags: ServiceFlags): HardwareState = HardwareState(
    espSnifferStatus = flags.espSnifferStatus,
    wifiMonitorStatus = flags.wifiMonitorStatus
)

/**
 * [HardwareState] of each [ServiceFlags] value, emitted only when the hardware fields change
 * (a change to another flag, such as the Shannon status, does not emit). Pure: the caller
 * chooses the scope and sharing (MainViewModel.hardwareState).
 */
internal fun hardwareStateFlow(serviceFlags: Flow<ServiceFlags>): Flow<HardwareState> =
    serviceFlags.map(::hardwareStateOf).distinctUntilChanged()
