package com.flockyou.ui.screens

import com.flockyou.ai.EnrichmentStatus
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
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
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.time.Instant
import java.time.ZoneId

// Home screen derivation (HomeFeatureState.kt). buildHomeUiState is pure: the clock, the zone
// and the build's optional sensors are parameters, so it is tested without Android.

/**
 * The Home state flow: [state] + [serviceFlags] + [battery], throttled to one value per second
 * (the first at once), derived on [dispatcher], emitted only when it changes.
 */
internal fun homeUiStateFlow(
    scope: CoroutineScope,
    state: StateFlow<MainUiState>,
    serviceFlags: Flow<ServiceFlags>,
    battery: Flow<ScanningServiceIpc.BatteryState?>,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    now: () -> Long = { System.currentTimeMillis() },
    zone: () -> ZoneId = { ZoneId.systemDefault() },
    features: HomeSensorFeatures = HomeSensorFeatures.fromBuild()
): StateFlow<HomeUiState> =
    combine(state, serviceFlags, battery) { s, flags, b -> Triple(s, flags, b) }
        .throttleLatest(MainFeatureFlows.THROTTLE_MS)
        .map { (s, flags, b) -> buildHomeUiState(s, flags, b, now(), zone(), features) }
        .distinctUntilChanged()
        .flowOn(dispatcher)
        .stateIn(scope, SharingStarted.WhileSubscribed(MainFeatureFlows.STOP_TIMEOUT_MS), HomeUiState())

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
 */
fun buildHomeUiState(
    state: MainUiState,
    flags: ServiceFlags,
    battery: ScanningServiceIpc.BatteryState?,
    now: Long,
    zone: ZoneId,
    features: HomeSensorFeatures = HomeSensorFeatures.fromBuild()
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
        needsAttention = attention.take(HOME_ATTENTION_CAP).map { d ->
            HomeAttentionItem(
                model = buildDetectionRowModel(d, now, state.relatedDetectionCounts[d.id] ?: 0),
                detection = d
            )
        },
        needsAttentionTotal = attention.size,
        countsToday = severityCountsSince(state.detections, startOfLocalDay(now, zone)),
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
 * under the effective FP filter, and seen within the last 24 h. Pure.
 */
internal fun needsAttentionDetections(state: MainUiState, now: Long): List<Detection> {
    val hideFp = state.effectiveHideFalsePositives
    val cutoff = now - HOME_ATTENTION_WINDOW_MS
    return state.detections
        .filter { d ->
            d.threatLevel.severity >= ThreatLevel.MEDIUM.severity &&
                !EnrichmentStatus.hasUserVerdict(d.fpCategory) &&
                !(hideFp && (d.fpScore ?: 0f) >= state.fpFilterThreshold) &&
                d.lastSeenAt() >= cutoff
        }
        .sortedWith(
            compareByDescending<Detection> { it.threatLevel.severity }
                .thenByDescending { it.lastSeenAt() }
                .thenBy { it.id }
        )
}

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
