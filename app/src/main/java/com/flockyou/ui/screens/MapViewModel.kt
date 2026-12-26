package com.flockyou.ui.screens

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.data.PrivacySettingsRepository
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.data.QuietTrackerPolicy
import com.flockyou.data.quietedTrackerTypes
import com.flockyou.service.ScanningServiceConnection
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.lastSeenAt
import dagger.hilt.android.lifecycle.HiltViewModel
import com.flockyou.detection.remoteid.RemoteIdSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

@Immutable
data class MapUiState(
    val allDetectionsWithLocation: List<Detection> = emptyList(),
    val showHeatmap: Boolean = false,
    // Filter state (same as MainUiState)
    val filterThreatLevels: Set<ThreatLevel> = emptySet(),
    val filterDeviceTypes: Set<DeviceType> = emptySet(),
    val filterMatchAll: Boolean = true,
    val filterProtocols: Set<DetectionProtocol> = emptySet(),
    val filterTimeRange: TimeRange = TimeRange.ALL_TIME,
    val filterCustomStartTime: Long? = null,
    val filterCustomEndTime: Long? = null,
    val filterSignalStrength: Set<SignalStrength> = emptySet(),
    val filterActiveOnly: Boolean = false
)

/** Location status chip on the map. */
enum class MapGpsStatus {
    /** The scanning service has a position fix. */
    ACTIVE,
    /** Scanning, no fix yet. */
    SEARCHING,
    /** No location permission, location switched off, or no provider. */
    DISABLED,
    /** Not scanning, so nothing asks for a position. */
    NOT_SCANNING
}

/**
 * Chip state from the location status the scanning service reports, not from the rows on the map: stored
 * detections have positions while location is off, and a new install has none with a good fix.
 */
internal fun mapGpsStatus(location: SubsystemStatus, scanning: Boolean): MapGpsStatus = when (location) {
    is SubsystemStatus.PermissionDenied, is SubsystemStatus.Error, SubsystemStatus.Disabled -> MapGpsStatus.DISABLED
    SubsystemStatus.Active -> if (scanning) MapGpsStatus.ACTIVE else MapGpsStatus.NOT_SCANNING
    SubsystemStatus.Idle, is SubsystemStatus.Paused ->
        if (scanning) MapGpsStatus.SEARCHING else MapGpsStatus.NOT_SCANNING
}

/**
 * Everything the map chrome (count, empty states) needs, computed
 * off the main thread so the screen does no list work in composition.
 */
@Immutable
data class MapLocationSummary(
    /** Filtered detections (with or without a position). */
    val filteredCount: Int = 0,
    /** Filtered detections that have a position ("N locations"). */
    val locationCount: Int = 0,
    /** Detections before filtering; non-zero with [filteredCount] 0 means filters hide all. */
    val unfilteredCount: Int = 0,
    /** Position of the most recent filtered detection. */
    val latestLatitude: Double? = null,
    val latestLongitude: Double? = null,
    // map-accuracy fix: no accuracy figure. It used to be derived from the detected device's signal strength,
    // which says nothing about this phone's position fix, and Detection stores no fix accuracy.
    /** Most severe threat level among the placed detections (bottom sheet badge). */
    val highestThreat: ThreatLevel? = null,
    /** Most severe placed detection, latest first among equals (bottom sheet row). */
    val topDetection: Detection? = null
) {
    val hasLocationData: Boolean get() = locationCount > 0
}

/** Why the map has nothing to show; picks the text and button of the empty state. */
enum class MapEmptyKind {
    /** "Store location with detections" is off (the OEM default): detections get no position. */
    LOCATION_NOT_SAVED,
    /** Detections exist, none has a position. */
    NO_POSITIONS,
    /** Scanning, nothing found yet. */
    SCANNING,
    /** Not scanning and nothing found. */
    NOT_SCANNING
}

/**
 * The empty state to show when no detection can be placed on the map. The location setting comes
 * first: while it is off no detection is stored with a position, so neither scanning nor the
 * location permission would ever fill the map.
 */
internal fun mapEmptyKind(storeLocation: Boolean, hasDetections: Boolean, scanning: Boolean): MapEmptyKind =
    when {
        !storeLocation -> MapEmptyKind.LOCATION_NOT_SAVED
        hasDetections -> MapEmptyKind.NO_POSITIONS
        scanning -> MapEmptyKind.SCANNING
        else -> MapEmptyKind.NOT_SCANNING
    }

/** Sheet order: most severe first (by [ThreatLevel.severity]), then latest first. */
internal val mapSheetOrder: Comparator<Detection> =
    compareByDescending<Detection> { it.threatLevel.severity }.thenByDescending { it.lastSeenAt() }

/**
 * Quiet trackers on the map (rule: [QuietTrackerPolicy]).
 *
 * @property hiddenCount detections the switches quiet among the filtered ones (the same whether
 *   they are shown or not); the map overlay shows a "Show" row while it is above 0
 * @property showing the user tapped "Show": quieted trackers are on the map
 * @property quietedShownIds ids of quieted detections drawn while [showing]; their sheet is
 *   marked "Quieted" in advanced mode
 */
@Immutable
data class MapQuietState(
    val hiddenCount: Int = 0,
    val showing: Boolean = false,
    val quietedShownIds: Set<String> = emptySet()
)

/** The filtered detections split by the quiet-tracker switches. */
internal data class MapQuietSplit(
    val visible: List<Detection>,
    val state: MapQuietState
)

/**
 * Applies the quiet-tracker switches to the map's filtered detections: quieted trackers are
 * removed unless [showHidden]; order is kept. Pure, runs on Dispatchers.Default.
 */
internal fun mapQuietSplit(
    detections: List<Detection>,
    quietedTypes: Set<DeviceType>,
    correlatedIds: Set<String>,
    showHidden: Boolean
): MapQuietSplit {
    if (quietedTypes.isEmpty()) return MapQuietSplit(detections, MapQuietState(showing = showHidden))
    val quieted = HashSet<String>()
    for (d in detections) if (QuietTrackerPolicy.isQuietedTracker(d, quietedTypes, correlatedIds)) quieted.add(d.id)
    if (quieted.isEmpty()) return MapQuietSplit(detections, MapQuietState(showing = showHidden))
    return if (showHidden) {
        MapQuietSplit(detections, MapQuietState(quieted.size, true, quieted))
    } else {
        MapQuietSplit(detections.filterNot { it.id in quieted }, MapQuietState(quieted.size, false))
    }
}

/** Initial map zoom (the whole USA); also the "not yet fitted" marker for the first auto-fit. */
internal const val MAP_INITIAL_ZOOM = 4.0

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class MapViewModel @Inject constructor(
    private val repository: DetectionRepository,
    private val privacySettingsRepository: PrivacySettingsRepository,
    private val serviceConnection: ScanningServiceConnection,
    // Quiet-tracker switches; nullable with a default so callers that build the view model by hand
    // (instrumented tests) keep compiling: null = no tracker is quieted
    private val detectionSettingsRepository: DetectionSettingsRepository? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(MapUiState())
    val uiState: StateFlow<MapUiState> = _uiState.asStateFlow()

    /** Detections that pass the user's filters, before the quiet-tracker switches. */
    private val userFilteredDetections: Flow<List<Detection>> = _uiState
        .map { state -> getFilteredDetections(state) }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)

    /** "Show" on the quiet-tracker row. UI state only: hidden again when the map is reopened. */
    private val showQuietedTrackers = MutableStateFlow(false)

    /** The brands switched to quiet and the ids a correlation keeps loud. */
    private val quietRules: Flow<Pair<Set<DeviceType>, Set<String>>> = combine(
        detectionSettingsRepository?.settings
            ?.map { it.quietedTrackerTypes() }
            ?.distinctUntilChanged()
            ?: flowOf(emptySet()),
        serviceConnection.correlatedThreats
            .map { QuietTrackerPolicy.correlatedIds(it) }
            .distinctUntilChanged()
    ) { types, correlated -> types to correlated }

    private val quietSplit: StateFlow<MapQuietSplit> = combine(
        userFilteredDetections,
        quietRules,
        showQuietedTrackers
    ) { detections, (types, correlated), show ->
        mapQuietSplit(detections, types, correlated, show)
    }
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = MapQuietSplit(emptyList(), MapQuietState())
        )

    /**
     * Flow of filtered detections with location: the user's filters, then the quiet-tracker
     * switches (quieted trackers are left out unless shown).
     */
    val detectionsWithLocation: StateFlow<List<Detection>> = quietSplit
        .map { it.visible }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    /** Quiet-tracker row of the map overlay and the "Quieted" mark of the sheet. */
    val quietState: StateFlow<MapQuietState> = quietSplit
        .map { it.state }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), MapQuietState())

    /** Show / hide the quieted trackers on the map. */
    fun toggleShowQuietedTrackers() {
        showQuietedTrackers.update { !it }
    }

    /** True when [id] is a quieted tracker drawn because "Show" is on (sheet "Quieted" mark). */
    fun isQuietedShown(id: String): Boolean = id in quietState.value.quietedShownIds

    /** Map zoom quantised to whole levels; written by the map listener, never Compose state. */
    private val zoomLevel = MutableStateFlow(MAP_INITIAL_ZOOM.toInt())

    /** Called by the MapView zoom listener (any thread, any frequency). */
    fun onZoomChanged(zoom: Double) {
        zoomLevel.value = kotlin.math.floor(zoom).toInt()
    }

    /**
     * Detection markers, clustered for the current zoom on [Dispatchers.Default]. Zoom changes
     * are debounced (a pinch emits many) and collapsed to the side of the clustering threshold,
     * because the grid does not change size with zoom.
     */
    val clusters: StateFlow<List<MapCluster>> = combine(
        detectionsWithLocation,
        zoomLevel
            .debounce(ZOOM_DEBOUNCE_MS)
            .map { effectiveClusterZoom(it) }
            .distinctUntilChanged()
    ) { detections, zoom ->
        clusterMarkers(detections.mapNotNull { it.toMapPoint() }, zoom)
    }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    /**
     * TalkBack description of the map container: detections and markers on the map, groups among
     * them, quieted trackers hidden ([mapViewContentDescription]). Built here on
     * [Dispatchers.Default] and changed only when the markers or the quiet state change, never per
     * pan frame.
     */
    val mapContentDescription: StateFlow<String> = combine(clusters, quietState) { markers, quiet ->
        mapViewContentDescription(markers, quiet.hiddenCount, quiet.showing)
    }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = MAP_VIEW_NAME
        )

    /** Location status chip ([mapGpsStatus]). */
    val gpsStatus: StateFlow<MapGpsStatus> = combine(
        serviceConnection.locationStatus,
        serviceConnection.isScanning
    ) { location, scanning -> mapGpsStatus(SubsystemStatus.fromIpcString(location), scanning) }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = MapGpsStatus.NOT_SCANNING
        )

    /** Count and empty states inputs. */
    val locationSummary: StateFlow<MapLocationSummary> = combine(
        detectionsWithLocation,
        _uiState.map { it.allDetectionsWithLocation.size }.distinctUntilChanged()
    ) { filtered, unfilteredCount ->
        summarise(filtered, unfilteredCount)
    }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = MapLocationSummary()
        )

    /**
     * Filtered detections that carry a Remote ID snapshot (drone / operator overlays). Parsed on
     * [Dispatchers.Default] so the map only touches its Remote ID overlays when these change.
     */
    val remoteIdDetections: StateFlow<List<Detection>> = detectionsWithLocation
        .map { list -> list.filter { RemoteIdSnapshot.fromRawData(it.rawData) != null } }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    /** Which empty state applies while nothing can be placed on the map ([mapEmptyKind]). */
    val emptyKind: StateFlow<MapEmptyKind> = combine(
        privacySettingsRepository.settings,
        repository.totalDetectionCount,
        serviceConnection.ephemeralDetections.map { it.isNotEmpty() }.distinctUntilChanged(),
        serviceConnection.isScanning
    ) { privacy, stored, inMemory, scanning ->
        // In ephemeral mode the database is empty by design; the service's memory list counts
        val hasDetections = inMemory || (!privacy.ephemeralModeEnabled && stored > 0)
        mapEmptyKind(privacy.storeLocationWithDetections, hasDetections, scanning)
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), MapEmptyKind.SCANNING)

    /** "Save locations" on the empty state: the user switches the privacy setting on. */
    fun enableStoreLocation() {
        viewModelScope.launch { privacySettingsRepository.setStoreLocationWithDetections(true) }
    }

    /** Selected time range (the floating title "Map · last 24h"). */
    val timeRange: StateFlow<TimeRange> = _uiState
        .map { it.filterTimeRange }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), TimeRange.ALL_TIME)

    /** Number of active filters (top bar badge). */
    val activeFilterCount: StateFlow<Int> = _uiState
        .map { countActiveFilters(it) }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    /** The detection behind a tapped marker (searched on tap only). */
    fun findDetection(id: String): Detection? =
        detectionsWithLocation.value.firstOrNull { it.id == id }
            ?: _uiState.value.allDetectionsWithLocation.firstOrNull { it.id == id }

    /**
     * The detections behind a tapped cluster, most severe first and latest first among equals.
     * One pass over the list, on tap only.
     */
    fun findDetections(ids: Collection<String>): List<Detection> {
        val wanted = ids.toHashSet()
        val found = LinkedHashMap<String, Detection>(wanted.size)
        for (d in detectionsWithLocation.value) if (d.id in wanted) found[d.id] = d
        if (found.size < wanted.size) {
            for (d in _uiState.value.allDetectionsWithLocation) if (d.id in wanted) found.putIfAbsent(d.id, d)
        }
        return found.values.sortedWith(mapSheetOrder)
    }

    init {
        viewModelScope.launch {
            // In ephemeral mode detections are held in the scanning service's memory and
            // arrive over IPC; Room is empty by design.
            privacySettingsRepository.settings
                .map { it.ephemeralModeEnabled }
                .distinctUntilChanged()
                .flatMapLatest { ephemeral ->
                    if (ephemeral) {
                        serviceConnection.ephemeralDetections.map { list ->
                            list.filter { it.latitude != null && it.longitude != null }
                        }
                    } else {
                        // Plus what the service holds in memory although the mode is off
                        // (database unavailable); its list is empty otherwise
                        combine(repository.detectionsWithLocation, serviceConnection.ephemeralDetections) { stored, memory ->
                            mergeDetectionStores(stored, memory.filter { it.latitude != null && it.longitude != null })
                        }
                    }
                }
                .collect { detections ->
                    _uiState.update { it.copy(allDetectionsWithLocation = detections) }
                }
        }

        // The scanning service writes detections from another process; reload when it reports
        // new data so the map does not stay at its values from when the screen opened.
        viewModelScope.launch {
            serviceConnection.detectionRefreshEvent.collect {
                try {
                    if (!privacySettingsRepository.settings.first().ephemeralModeEnabled) {
                        val detections = repository.detectionsWithLocation.first()
                        _uiState.update { it.copy(allDetectionsWithLocation = detections) }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("MapViewModel", "Error refreshing map detections", e)
                }
            }
        }
    }

    private fun getFilteredDetections(state: MapUiState): List<Detection> {
        return state.allDetectionsWithLocation.filter { detection ->
            // 1. Threat Level filter
            val threatPass = state.filterThreatLevels.isEmpty() || detection.threatLevel in state.filterThreatLevels

            // 2. Device Type filter
            val typePass = if (state.filterDeviceTypes.isEmpty()) {
                true
            } else {
                detection.deviceType in state.filterDeviceTypes
            }

            // 3. Protocol filter
            val protocolPass = if (state.filterProtocols.isEmpty()) {
                true
            } else {
                detection.protocol in state.filterProtocols
            }

            // 4. Time Range filter
            val timePass = when (state.filterTimeRange) {
                TimeRange.ALL_TIME -> true
                TimeRange.CUSTOM -> {
                    val start = state.filterCustomStartTime ?: 0L
                    val end = state.filterCustomEndTime ?: Long.MAX_VALUE
                    // Seen at any time inside the range (first seen to last seen overlaps it)
                    detection.timestamp <= end && detection.lastSeenTimestamp >= start
                }
                else -> {
                    // By last seen, as the list does: a device first seen earlier and seen
                    // again inside the range belongs on the map
                    val cutoff = System.currentTimeMillis() - (state.filterTimeRange.durationMs ?: 0L)
                    maxOf(detection.timestamp, detection.lastSeenTimestamp) >= cutoff
                }
            }

            // 5. Signal Strength filter
            val signalPass = if (state.filterSignalStrength.isEmpty()) {
                true
            } else {
                detection.signalStrength in state.filterSignalStrength
            }

            // 6. Active Only filter
            val activePass = !state.filterActiveOnly || detection.isActive

            // Combine threat+type with AND/OR logic
            val threatTypePass = if (state.filterMatchAll) {
                threatPass && typePass
            } else {
                if (state.filterThreatLevels.isNotEmpty() && state.filterDeviceTypes.isNotEmpty()) {
                    threatPass || typePass
                } else {
                    threatPass && typePass
                }
            }

            threatTypePass && protocolPass && timePass && signalPass && activePass
        }
    }

    fun toggleHeatmap() {
        _uiState.update { it.copy(showHeatmap = !it.showHeatmap) }
    }

    // Filter setter methods
    /** Show only [threatLevel] (null clears the threat filter). */
    fun setThreatFilter(threatLevel: ThreatLevel?) {
        _uiState.update { it.copy(filterThreatLevels = setOfNotNull(threatLevel)) }
    }

    /** Adds or removes one threat level; several can be chosen at once. */
    fun toggleThreatLevelFilter(level: ThreatLevel) {
        _uiState.update { state ->
            val levels = state.filterThreatLevels
            state.copy(filterThreatLevels = if (level in levels) levels - level else levels + level)
        }
    }

    fun toggleDeviceTypeFilter(deviceType: DeviceType) {
        _uiState.update { state ->
            if (deviceType in state.filterDeviceTypes) {
                state.copy(filterDeviceTypes = state.filterDeviceTypes - deviceType)
            } else {
                state.copy(filterDeviceTypes = state.filterDeviceTypes + deviceType)
            }
        }
    }

    fun setFilterMatchAll(matchAll: Boolean) {
        _uiState.update { it.copy(filterMatchAll = matchAll) }
    }

    fun toggleProtocolFilter(protocol: DetectionProtocol) {
        _uiState.update { state ->
            if (protocol in state.filterProtocols) {
                state.copy(filterProtocols = state.filterProtocols - protocol)
            } else {
                state.copy(filterProtocols = state.filterProtocols + protocol)
            }
        }
    }

    fun setTimeRange(range: TimeRange) {
        _uiState.update {
            if (range != TimeRange.CUSTOM) {
                it.copy(
                    filterTimeRange = range,
                    filterCustomStartTime = null,
                    filterCustomEndTime = null
                )
            } else {
                it.copy(filterTimeRange = range)
            }
        }
    }

    fun setCustomTimeRange(start: Long, end: Long) {
        _uiState.update {
            it.copy(
                filterTimeRange = TimeRange.CUSTOM,
                filterCustomStartTime = start,
                filterCustomEndTime = end
            )
        }
    }

    fun toggleSignalStrengthFilter(strength: SignalStrength) {
        _uiState.update { state ->
            if (strength in state.filterSignalStrength) {
                state.copy(filterSignalStrength = state.filterSignalStrength - strength)
            } else {
                state.copy(filterSignalStrength = state.filterSignalStrength + strength)
            }
        }
    }

    fun setActiveOnly(activeOnly: Boolean) {
        _uiState.update { it.copy(filterActiveOnly = activeOnly) }
    }

    fun clearFilters() {
        _uiState.update {
            it.copy(
                filterThreatLevels = emptySet(),
                filterDeviceTypes = emptySet(),
                filterProtocols = emptySet(),
                filterTimeRange = TimeRange.ALL_TIME,
                filterCustomStartTime = null,
                filterCustomEndTime = null,
                filterSignalStrength = emptySet(),
                filterActiveOnly = false
            )
        }
    }

    fun getActiveFilterCount(): Int = countActiveFilters(_uiState.value)

    private fun countActiveFilters(state: MapUiState): Int {
        var count = 0
        count += state.filterThreatLevels.size
        if (state.filterDeviceTypes.isNotEmpty()) count += state.filterDeviceTypes.size
        if (state.filterProtocols.isNotEmpty()) count += state.filterProtocols.size
        if (state.filterTimeRange != TimeRange.ALL_TIME) count++
        if (state.filterSignalStrength.isNotEmpty()) count += state.filterSignalStrength.size
        if (state.filterActiveOnly) count++
        return count
    }

    private fun summarise(filtered: List<Detection>, unfilteredCount: Int): MapLocationSummary {
        var locationCount = 0
        var latest: Detection? = null
        var top: Detection? = null
        for (d in filtered) {
            if (d.latitude != null && d.longitude != null) {
                locationCount++
                // Latest by last seen: where the most recent sighting was, not the newest row
                if (latest == null || d.lastSeenAt() > latest.lastSeenAt()) latest = d
                if (top == null || mapSheetOrder.compare(d, top) < 0) top = d
            }
        }
        return MapLocationSummary(
            filteredCount = filtered.size,
            locationCount = locationCount,
            unfilteredCount = unfilteredCount,
            latestLatitude = latest?.latitude,
            latestLongitude = latest?.longitude,
            highestThreat = top?.threatLevel,
            topDetection = top
        )
    }

    private companion object {
        const val ZOOM_DEBOUNCE_MS = 100L
    }
}
