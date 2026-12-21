package com.flockyou.ui.screens

import com.flockyou.ai.EnrichmentStatus
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.attentionTime
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.service.ScanningServiceIpc
import com.flockyou.service.ServiceFlags
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.buildDetectionRowModel
import com.flockyou.ui.components.lastSeenAt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.time.Instant
import java.time.ZoneId

// Home screen derivation (HomeFeatureState.kt). buildHomeUiState is pure: the clock, the zone
// and the build's optional sensors are parameters, so it is tested without Android.

/**
 * The Home state flow: [state] + [serviceFlags] + [battery] + [llmEngineActive], throttled to one
 * value per second (the first at once), derived on [dispatcher], emitted only when it changes.
 *
 * The live analysis activity of the "Needs attention" rows (manifest 2b: "Analyzing..." /
 * "Queued") is overlaid on the built state, like the Detections list does: the detection being
 * analysed ([MainUiState.analyzingDetectionId]) and the prioritized ids from [queuedIds]. The
 * overlay runs in the same off-main-thread chain and keeps unchanged rows' instances.
 *
 * @param queuedIds supplies `MainViewModel.prioritizedEnrichmentIds`. A provider, read only when
 *   the flow is first collected, so the ViewModel may declare that flow after this one.
 * @param llmEngineActive `EnrichmentStatus.llmEngineActive`, for the rows' Prioritize action
 */
internal fun homeUiStateFlow(
    scope: CoroutineScope,
    state: StateFlow<MainUiState>,
    serviceFlags: Flow<ServiceFlags>,
    battery: Flow<ScanningServiceIpc.BatteryState?>,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    now: () -> Long = { System.currentTimeMillis() },
    zone: () -> ZoneId = { ZoneId.systemDefault() },
    features: HomeSensorFeatures = HomeSensorFeatures.fromBuild(),
    queuedIds: () -> Flow<Set<String>> = { flowOf(emptySet()) },
    llmEngineActive: Flow<Boolean> = EnrichmentStatus.llmEngineActive
): StateFlow<HomeUiState> {
    val base: Flow<HomeUiState> =
        combine(state, serviceFlags, battery, llmEngineActive.distinctUntilChanged()) { s, flags, b, engine ->
            HomeInputs(s, flags, b, engine)
        }
            .throttleLatest(MainFeatureFlows.THROTTLE_MS)
            .map { (s, flags, b, engine) ->
                buildHomeUiState(s, flags, b, now(), zone(), features, llmEngineActive = engine)
            }
            .distinctUntilChanged()
    val activity: Flow<Pair<String?, Set<String>>> = combine(
        state.map { it.analyzingDetectionId }.distinctUntilChanged(),
        flow { emitAll(queuedIds()) }.distinctUntilChanged()
    ) { analyzingId, queued -> analyzingId to queued }
    return combine(base, activity) { home, (analyzingId, queued) ->
        home.withAnalysisActivity(analyzingId, queued)
    }
        .distinctUntilChanged()
        .flowOn(dispatcher)
        .stateIn(scope, SharingStarted.WhileSubscribed(MainFeatureFlows.STOP_TIMEOUT_MS), HomeUiState())
}

private data class HomeInputs(
    val state: MainUiState,
    val flags: ServiceFlags,
    val battery: ScanningServiceIpc.BatteryState?,
    val llmEngineActive: Boolean
)

/**
 * Applies the live analysis state to the "Needs attention" rows. Returns `this` when no row
 * changes, so the Home list is not recomposed. Pure.
 */
internal fun HomeUiState.withAnalysisActivity(
    analyzingDetectionId: String?,
    queuedIds: Set<String>
): HomeUiState {
    var changed = false
    val items = needsAttention.map { item ->
        val model = item.model.withAnalysisActivity(analyzingDetectionId, queuedIds)
        if (model === item.model) item else {
            changed = true
            item.copy(model = model)
        }
    }
    return if (changed) copy(needsAttention = items) else this
}

/** The Detections nav badge: [HomeUiState.needsAttentionTotal], distinct. */
internal fun detectionsBadgeCountFlow(scope: CoroutineScope, home: StateFlow<HomeUiState>): StateFlow<Int> =
    home.map { it.needsAttentionTotal }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.WhileSubscribed(MainFeatureFlows.STOP_TIMEOUT_MS), 0)

/**
 * Builds the Home state. Pure.
 *
 * @param now wall clock (ms) for the 24 h window, the row time labels and "today"
 * @param zone time zone that decides where "today" starts (local midnight)
 * @param features which optional sensors (ultrasonic, Flipper) this build has
 * @param queuedIds `MainViewModel.prioritizedEnrichmentIds`, for the rows' "Queued" state
 * @param llmEngineActive `EnrichmentStatus.llmEngineActive`, for the rows' Prioritize action
 */
fun buildHomeUiState(
    state: MainUiState,
    flags: ServiceFlags,
    battery: ScanningServiceIpc.BatteryState?,
    now: Long,
    zone: ZoneId,
    features: HomeSensorFeatures = HomeSensorFeatures.fromBuild(),
    queuedIds: Set<String> = emptySet(),
    llmEngineActive: Boolean = false
): HomeUiState {
    val attention = needsAttentionDetections(state, now)
    val (sensorsOn, sensorsTotal) = homeSensorCounts(state, features)
    val lastPass = listOfNotNull(state.scanStats.lastBleSuccessTime, state.scanStats.lastWifiSuccessTime)
        .maxOrNull()
    return HomeUiState(
        isScanning = state.isScanning,
        scanStatus = state.scanStatus,
        bleStatus = state.bleStatus,
        wifiStatus = state.wifiStatus,
        locationStatus = state.locationStatus,
        cellularStatus = state.cellularStatus,
        satelliteStatus = state.satelliteStatus,
        shannonDiagStatus = flags.shannonDiagStatus,
        sensorsOn = sensorsOn,
        sensorsTotal = sensorsTotal,
        lastPassAt = lastPass,
        needsAttention = attention.map { d ->
            HomeAttentionItem(
                model = buildDetectionRowModel(
                    detection = d,
                    now = now,
                    relatedCount = state.relatedDetectionCounts[d.id] ?: 0,
                    analyzingDetectionId = state.analyzingDetectionId,
                    queuedIds = queuedIds,
                    llmEngineActive = llmEngineActive
                ),
                detection = d
            )
        },
        // Counted in groups (attentionGroupCount): one burst or one network name is one item.
        // The list still holds every row.
        needsAttentionTotal = attentionGroupCount(attention),
        // Without quieted trackers, like every list: a brand the user switched to quiet must not
        // fill "today" with the trackers of passers-by
        countsToday = severityCountsSince(state.detectionsWithoutQuietedTrackers(showHidden = false), startOfLocalDay(now, zone)),
        worstByProtocol = worstByProtocol(attention),
        totalCount = state.totalCount,
        highThreatCount = state.highThreatCount,
        lastDetection = state.lastDetection,
        recentErrors = state.recentErrors,
        cellularAnomalyCount = filteredCellularAnomalies(state).size,
        rogueWifiAnomalyCount = filteredRogueWifiAnomalies(state).size,
        rfAnomalyCount = modeFilteredRfAnomalies(state).size,
        ultrasonicBeaconCount = state.ultrasonicBeacons.size,
        satelliteAnomalyCount = filteredSatelliteAnomalies(state).size,
        satelliteConnected = state.satelliteState?.isConnected == true,
        satelliteProvider = satelliteProviderName(state),
        gnssAnomalyCount = filteredGnssAnomalies(state).size,
        bleDeviceCount = state.seenBleDevices.size,
        wifiNetworkCount = state.seenWifiNetworks.size,
        flipperConnectionState = state.flipperConnectionState,
        detectorIssueCount = state.detectorHealth.values.count { !it.isHealthy },
        batteryState = battery,
        serviceFlags = flags,
        advancedMode = state.advancedMode
    )
}

/**
 * Every detection that needs the user's attention, worst first (severity desc, then last seen
 * desc, then id): severity MEDIUM or above, no user verdict, not hidden as a false positive
 * under the effective FP filter, not a quieted tracker, and ASSESSED within the last 24 h
 * ([attentionTime]: inserted, escalated, or its behavioural method fired again). Pure.
 *
 * Why not "seen within 24 h": levels never go down, so a row raised days ago (e.g. home routers
 * reported as following after a location jump) came back as new each time the phone merely
 * passed the device again. A device that is still doing what raised it fires its method again
 * and is assessed again, so it does come back.
 *
 * Quieted trackers (QuietTrackerPolicy) are left out whatever the "Show" switch of the history
 * list says: the user said those do not need attention, and "Show" only opens that one list.
 * A tracker the policy keeps loud (following, HIGH or above, confirmed) is not quieted, so it
 * is still here. Without this the tab, the Home count and the nav badge listed every ordinary
 * AirTag of the last 24 h (they are MEDIUM when first seen) although the list hid them.
 */
internal fun needsAttentionDetections(state: MainUiState, now: Long): List<Detection> {
    val hideFp = state.effectiveHideFalsePositives
    val cutoff = now - HOME_ATTENTION_WINDOW_MS
    return state.detectionsWithoutQuietedTrackers(showHidden = false)
        .filter { d ->
            d.threatLevel.severity >= ThreatLevel.MEDIUM.severity &&
                !EnrichmentStatus.hasUserVerdict(d.fpCategory) &&
                !(hideFp && d.isHiddenAsFalsePositive(state.fpFilterThreshold)) &&
                d.attentionTime() >= cutoff
        }
        .sortedWith(
            compareByDescending<Detection> { it.threatLevel.severity }
                .thenByDescending { it.lastSeenAt() }
                .thenBy { it.id }
        )
}

/** Rows of one method first assessed within this window form a burst ([attentionGroupKeys]). */
internal const val ATTENTION_BURST_WINDOW_MS = 2 * 60 * 1000L

/** Rows of one method in one window needed to count as one burst. */
internal const val ATTENTION_BURST_MIN_ROWS = 5

/**
 * Group key of every row of [attention] (by id), for counting "Needs attention" in items rather
 * than rows. Pure. Nothing is hidden: the list keeps every row; only the count is grouped.
 *  - A Bluetooth tracker (or any TRACKER_FOLLOWING row) is always its own item: each one is a
 *    device that may be on the user, and several at once must read as several.
 *  - WiFi rows with a network name: one item per (method, name), e.g. 30 access points of one
 *    hotspot network reported at once.
 *  - Other rows: [ATTENTION_BURST_MIN_ROWS] or more of one method assessed in the same
 *    [ATTENTION_BURST_WINDOW_MS] window are one item (a location jump, a scan of a crowded
 *    place); fewer stay single items.
 */
internal fun attentionGroupKeys(attention: List<Detection>): Map<String, String> {
    val keys = HashMap<String, String>()
    val rest = mutableListOf<Detection>()
    for (d in attention) {
        val tracker = d.detectionMethod == com.flockyou.data.model.DetectionMethod.TRACKER_FOLLOWING ||
            (d.protocol == DetectionProtocol.BLUETOOTH_LE &&
                d.deviceType in com.flockyou.data.repository.OwnDeviceMatcher.trackerDeviceTypes)
        val ssid = d.ssid?.trim()?.takeIf { it.isNotEmpty() }
        when {
            tracker -> keys[d.id] = "row|${d.id}"
            d.protocol == DetectionProtocol.WIFI && ssid != null -> keys[d.id] = "ssid|${d.detectionMethod.name}|$ssid"
            else -> rest += d
        }
    }
    rest.groupBy { it.detectionMethod to it.attentionTime() / ATTENTION_BURST_WINDOW_MS }
        .forEach { (bucket, rows) ->
            val burst = rows.size >= ATTENTION_BURST_MIN_ROWS
            rows.forEach { d -> keys[d.id] = if (burst) "burst|${bucket.first.name}|${bucket.second}" else "row|${d.id}" }
        }
    return keys
}

/** Number of items in [attention] ([attentionGroupKeys]). Pure. */
internal fun attentionGroupCount(attention: List<Detection>): Int =
    attentionGroupKeys(attention).values.toSet().size

/** Worst level (by severity) and count per protocol. Pure. */
internal fun worstByProtocol(detections: List<Detection>): Map<DetectionProtocol, ProtocolAttention> =
    detections.groupBy { it.protocol }.mapValues { (_, rows) ->
        ProtocolAttention(
            level = rows.maxBy { it.threatLevel.severity }.threatLevel,
            count = rows.size
        )
    }

/** Start of the local day containing [now], in epoch ms. */
internal fun startOfLocalDay(now: Long, zone: ZoneId): Long =
    Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()

/** Detections last seen at or after [since], counted by severity. Pure. */
internal fun severityCountsSince(detections: List<Detection>, since: Long): SeverityCounts {
    var critical = 0
    var high = 0
    var medium = 0
    var low = 0
    var info = 0
    for (d in detections) {
        if (d.lastSeenAt() < since) continue
        when (d.threatLevel.severity) {
            ThreatLevel.CRITICAL.severity -> critical++
            ThreatLevel.HIGH.severity -> high++
            ThreatLevel.MEDIUM.severity -> medium++
            ThreatLevel.LOW.severity -> low++
            else -> info++
        }
    }
    return SeverityCounts(critical, high, medium, low, info)
}

/**
 * (on, total) sensors. The five IPC subsystems (BLE, Wi-Fi, location, cellular, satellite)
 * always exist; ultrasonic and the Flipper (RF) exist when their OEM flag is on. A subsystem is
 * on when it is Active or Paused (held back by the system but working as designed); ultrasonic
 * is on while it reports scanning, the Flipper while connected.
 */
internal fun homeSensorCounts(state: MainUiState, features: HomeSensorFeatures): Pair<Int, Int> {
    val ipc = listOf(
        state.bleStatus, state.wifiStatus, state.locationStatus, state.cellularStatus, state.satelliteStatus
    )
    var on = ipc.count { it.countsAsOn() }
    var total = ipc.size
    if (features.ultrasonicEnabled) {
        total++
        if (state.ultrasonicStatus?.isScanning == true) on++
    }
    if (features.flipperEnabled) {
        total++
        if (state.flipperConnectionState == FlipperConnectionState.READY ||
            state.flipperConnectionState == FlipperConnectionState.CONNECTED
        ) on++
    }
    return on to total
}

private fun SubsystemStatus.countsAsOn(): Boolean =
    this is SubsystemStatus.Active || this is SubsystemStatus.Paused

/** Operator / network name, else the provider enum, of a connected satellite link. */
private fun satelliteProviderName(state: MainUiState): String? {
    val sat = state.satelliteState ?: return null
    return sat.operatorName?.takeIf { it.isNotBlank() }
        ?: sat.networkName?.takeIf { it.isNotBlank() }
        ?: sat.provider.takeIf { it != com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider.UNKNOWN }?.name
}
