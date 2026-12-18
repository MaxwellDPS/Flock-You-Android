package com.flockyou.ui.screens

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.outlined.WifiFind
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.DetectionSettings
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.RogueWifiMonitor
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.ActiveProbeBanner
import com.flockyou.ui.components.DetectionRow
import com.flockyou.ui.components.DetectionRowModel
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.buildDetectionRowModel
import com.flockyou.ui.components.lastSeenAt
import com.flockyou.ui.components.presentation
import com.flockyou.ui.components.sensor.SensorEmptyState
import com.flockyou.ui.components.sensor.SensorHardwareRadio
import com.flockyou.ui.components.sensor.SensorHeaderStatus
import com.flockyou.ui.components.sensor.SensorLinkRow
import com.flockyou.ui.components.sensor.SensorScreen
import com.flockyou.ui.components.sensor.rememberSensorHardwareVisible
import com.flockyou.ui.components.sensor.sensorHardwareSection
import com.flockyou.ui.components.sensor.sensorSection
import com.flockyou.ui.components.sensor.sensorSectionHeader
import com.flockyou.ui.components.toColor
import com.flockyou.ui.navigation.ProtectionSensors
import com.flockyou.ui.navigation.Route
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/*
 * Wi-Fi sensor screen on the shared SensorScreen scaffold, laid out as Wifi.dc.html: one list, no tabs.
 *
 * Order: active-confirm banner (while active confirm is on), not-scanning banner, open-threat banner (worst Wi-Fi
 * threat, "Open detection" when it is stored), Scanning card (deep-idle Paused state, monitor-mode row with the live
 * monitor status on OEM builds), Hardware (ESP32 boards capturing Wi-Fi, ESP32 builds only), Flagged networks
 * (Wi-Fi detections of the last 24 hours + networks the rogue-AP monitor flagged), Wi-Fi threats (every WifiAnomaly), the last 24 hours strip,
 * Wi-Fi events (24 h in simple mode, the whole timeline in advanced mode), "What this sensor watches", Technical
 * details (collapsed by default in both modes) and, in advanced mode, the Wi-Fi sensor diagnostics.
 *
 * Simple mode shows the first few rows of each list with an "All" action; advanced mode shows every row.
 * Cards live in WifiSensorSections.kt / WifiSensorScanning.kt, technical details in WifiSensorTechnical.kt.
 */

private const val DAY_MS = 24 * 60 * 60 * 1000L

/** Rows of each list shown in simple mode before "All". */
private const val SIMPLE_PREVIEW = 3

/** Most Wi-Fi detections listed here; the rest are one tap away in Detections. */
private const val WIFI_DETECTIONS_CAP = 200

/**
 * The derived lists of the Wi-Fi screen, computed off the main thread once per new [WifiSecurityUiState].
 *
 * @param anomalies unique by id, newest first (the FP-filtered list the screen always showed).
 * @param networks newest first, one entry per BSSID (duplicate lazy keys throw).
 * @param eventsAll the whole retained timeline, unique by id, newest first.
 * @param events24h [eventsAll] of the last 24 hours.
 * @param channelsByCount every channel with its network count, most congested first.
 * @param topAnomaly the open-threat banner: the most severe anomaly above INFO, newest first among equals.
 */
@Immutable
internal data class WifiScreenModel(
    val state: WifiSecurityUiState,
    val anomalies: List<RogueWifiMonitor.WifiAnomaly>,
    val networks: List<RogueWifiMonitor.SuspiciousNetwork>,
    val eventsAll: List<RogueWifiMonitor.WifiEvent>,
    val events24h: List<RogueWifiMonitor.WifiEvent>,
    val channelsByCount: List<Pair<Int, Int>>,
    val anomalies24h: Int,
    val topAnomaly: RogueWifiMonitor.WifiAnomaly? = null
)

/** Pure: sorts and de-duplicates [state] for the screen. */
internal fun prepareWifiScreenModel(state: WifiSecurityUiState, now: Long): WifiScreenModel {
    val events = state.events.distinctBy { it.id }.sortedByDescending { it.timestamp }
    val anomalies = state.anomalies.distinctBy { it.id }.sortedByDescending { it.timestamp }
    return WifiScreenModel(
        state = state,
        anomalies = anomalies,
        networks = state.suspiciousNetworks.sortedByDescending { it.lastSeen }.distinctBy { it.bssid },
        eventsAll = events,
        events24h = events.filter { now - it.timestamp <= DAY_MS },
        channelsByCount = state.rogueWifiStatus?.channelCongestion
            ?.toList()
            ?.sortedWith(compareByDescending<Pair<Int, Int>> { it.second }.thenBy { it.first })
            .orEmpty(),
        anomalies24h = anomalies.count { now - it.timestamp <= DAY_MS },
        // anomalies is newest first, so maxBy keeps the newest of the most severe ones
        topAnomaly = anomalies
            .filter { it.severity.severity > ThreatLevel.INFO.severity }
            .maxByOrNull { it.severity.severity }
    )
}

/** One Wi-Fi detection row: its row model and the entity (advanced identity line). */
@Immutable
internal data class WifiDetectionItem(val model: DetectionRowModel, val detection: Detection)

/** Wi-Fi detections of the last 24 hours, newest first, at most [WIFI_DETECTIONS_CAP], with the total. */
@Immutable
internal data class WifiDetections(val items: List<WifiDetectionItem>, val total: Int, val ids: Set<String>)

/** Pure: the Wi-Fi detections of the last 24 hours, newest first. */
internal fun prepareWifiDetections(detections: List<Detection>, now: Long): WifiDetections {
    val cutoff = now - DAY_MS
    val wifi = detections
        .filter { it.protocol == DetectionProtocol.WIFI && it.lastSeenAt() >= cutoff }
        .distinctBy { it.id }
        .sortedWith(compareByDescending<Detection> { it.lastSeenAt() }.thenBy { it.id })
    return WifiDetections(
        items = wifi.take(WIFI_DETECTIONS_CAP).map { WifiDetectionItem(buildDetectionRowModel(it, now), it) },
        total = wifi.size,
        ids = detections.asSequence().filter { it.protocol == DetectionProtocol.WIFI }.map { it.id }.toSet()
    )
}

/** The status pill of the header. [SubsystemStatus.Paused] (device idle) always shows as "Paused". */
internal fun wifiHeaderStatus(status: SubsystemStatus, isScanning: Boolean): SensorHeaderStatus = when {
    status is SubsystemStatus.Paused -> SensorHeaderStatus("Paused", StatusTone.PAUSED, detail = status.reason)
    status is SubsystemStatus.Active -> SensorHeaderStatus("Scanning", StatusTone.ACTIVE)
    !isScanning && status is SubsystemStatus.Idle -> SensorHeaderStatus("Not scanning", StatusTone.INACTIVE)
    else -> status.presentation().let { SensorHeaderStatus(it.label, it.tone, detail = it.detail) }
}

/** "Show all" state of the lists in simple mode (advanced mode always shows every row). */
private class WifiListExpansion(
    val flagged: Boolean,
    val threats: Boolean,
    val events: Boolean,
    val onFlagged: () -> Unit,
    val onThreats: () -> Unit,
    val onEvents: () -> Unit
)

/**
 * WiFi Security screen: evil twin, deauth, hidden camera, surveillance van, rogue AP, following network and
 * karma detection, plus the WiFi scan throttle / device-idle state.
 */
@Composable
fun WifiSecurityScreen(
    viewModel: MainViewModel,
    onNavigateBack: () -> Unit,
    onNavigate: (Route) -> Unit = {}
) {
    // Only the Wi-Fi slice; sorting and de-duplication run on Dispatchers.Default, not in composition.
    val modelFlow = remember(viewModel) {
        viewModel.wifiSecurityState
            .map { prepareWifiScreenModel(it, System.currentTimeMillis()) }
            .flowOn(Dispatchers.Default)
    }
    val initialModel = remember(viewModel) {
        prepareWifiScreenModel(viewModel.wifiSecurityState.value, System.currentTimeMillis())
    }
    val model by modelFlow.collectAsStateWithLifecycle(initialValue = initialModel)

    // Wi-Fi detections: only the detection list (by reference) is taken from the main state, filtered off-main.
    val detectionsFlow = remember(viewModel) {
        viewModel.uiState
            .map { it.detections }
            .distinctUntilChanged { a, b -> a === b }
            .map { prepareWifiDetections(it, System.currentTimeMillis()) }
            .flowOn(Dispatchers.Default)
    }
    val detections by detectionsFlow.collectAsStateWithLifecycle(
        initialValue = WifiDetections(emptyList(), 0, emptySet())
    )

    // Monitor-mode switch (OEM builds only): read from the multi-process detection settings store.
    val monitorFlow: Flow<Boolean?> = remember(viewModel) {
        viewModel.settingsRepository.settings.map<DetectionSettings, Boolean?> { it.enableWifiMonitorMode }
            .distinctUntilChanged()
    }
    val monitorModeOn by if (OemFeatureFlags.WIFI_MONITOR_ENABLED) {
        monitorFlow.collectAsStateWithLifecycle(initialValue = null)
    } else {
        remember { mutableStateOf<Boolean?>(null) }
    }

    val enabledMap by viewModel.sensorEnabledState.collectAsStateWithLifecycle()
    val advanced = LocalAdvancedMode.current

    // active-confirm wiring: the banner is the first item while active confirm is on. Visibility is collected here
    // (builds without monitor mode never create the view model) so no empty item leaves a gap in the list.
    val activeConfirmOn by if (OemFeatureFlags.WIFI_MONITOR_ENABLED) {
        val activeConfirm: ActiveConfirmViewModel = hiltViewModel()
        activeConfirm.bannerVisible.collectAsStateWithLifecycle()
    } else {
        remember { mutableStateOf(false) }
    }

    // Live Wi-Fi monitor status for the monitor-mode row: only that field of hardwareState, collected in its item.
    val monitorStatusFlow = remember(viewModel) {
        viewModel.hardwareState.map { it.wifiMonitorStatus }.distinctUntilChanged()
    }
    // Raw WiFi capture by USB sniffer boards, for the Scanning card
    val espRawFlow = remember(viewModel) {
        viewModel.hardwareState.map { espRawCaptureText(it.espSnifferStatus) }.distinctUntilChanged()
    }
    // Hardware card (ESP32 boards): the screen collects only whether it shows; the card collects the rest.
    val hardwareVisible = rememberSensorHardwareVisible(viewModel.hardwareState)

    var showAllFlagged by rememberSaveable { mutableStateOf(false) }
    var showAllThreats by rememberSaveable { mutableStateOf(false) }
    var showAllEvents by rememberSaveable { mutableStateOf(false) }
    // Remembered toggles: the section headers get the same lambda instances on every recomposition.
    val onToggleFlagged = remember { { showAllFlagged = !showAllFlagged } }
    val onToggleThreats = remember { { showAllThreats = !showAllThreats } }
    val onShowAllEvents = remember { { showAllEvents = true } }
    val expansion = WifiListExpansion(
        flagged = advanced || showAllFlagged,
        threats = advanced || showAllThreats,
        events = advanced || showAllEvents,
        onFlagged = onToggleFlagged,
        onThreats = onToggleThreats,
        onEvents = onShowAllEvents
    )

    val state = model.state
    val onEnabledChange = remember(viewModel) {
        { on: Boolean -> viewModel.setSensorEnabled(DetectionProtocol.WIFI, on); Unit }
    }
    val onOpenDetection = remember(onNavigate) { { id: String -> onNavigate(Route.DetectionDetail(id)) } }
    val onOpenMonitorSettings = remember(onNavigate) { { onNavigate(Route.ProtectionSensor(ProtectionSensors.WIFI)) } }
    val onOpenAllDetections = remember(onNavigate) { { onNavigate(Route.Detections) } }
    val onOpenServiceHealth = remember(onNavigate) { { onNavigate(Route.ServiceHealth) } }

    SensorScreen(
        title = "Wi-Fi",
        onNavigateBack = onNavigateBack,
        status = wifiHeaderStatus(state.wifiStatus, state.isScanning),
        enabled = enabledMap[DetectionProtocol.WIFI],
        onEnabledChange = onEnabledChange,
        hue = DetectionProtocol.WIFI.toColor()
    ) {
        if (activeConfirmOn) {
            sensorSection(key = "active-probe-banner", contentType = "wifi-active-probe") {
                // Already one merged node with a polite live region: read once, announced when it appears.
                ActiveProbeBanner(visible = true)
            }
        }
        wifiBanners(model = model, storedIds = detections.ids, onOpenDetection = onOpenDetection)
        sensorSectionHeader(key = "scanning-header", title = "Scanning")
        sensorSection(key = "scanning", contentType = "wifi-scanning") {
            val env = state.rogueWifiStatus
            val environment = remember(env) { wifiEnvironmentSummary(env) }
            val monitorStatus by if (OemFeatureFlags.WIFI_MONITOR_ENABLED) {
                monitorStatusFlow.collectAsStateWithLifecycle(
                    initialValue = remember(viewModel) { viewModel.hardwareState.value.wifiMonitorStatus }
                )
            } else {
                remember { mutableStateOf<SubsystemStatus>(SubsystemStatus.Idle) }
            }
            val espRaw by espRawFlow.collectAsStateWithLifecycle(initialValue = null)
            WifiScanningCard(
                status = state.wifiStatus,
                isScanning = state.isScanning,
                scanStats = state.scanStats,
                networks = env?.totalNetworks,
                environment = environment,
                monitorModeAvailable = OemFeatureFlags.WIFI_MONITOR_ENABLED,
                monitorModeOn = monitorModeOn,
                monitorStatus = monitorStatus,
                onOpenMonitorSettings = onOpenMonitorSettings,
                espRawCapture = espRaw
            )
        }
        sensorHardwareSection(
            visible = hardwareVisible,
            hardware = viewModel.hardwareState,
            initial = viewModel.hardwareState.value,
            radio = SensorHardwareRadio.WIFI
        )
        wifiFlagged(
            model = model,
            detections = detections,
            showAll = expansion.flagged,
            advanced = advanced,
            onToggle = expansion.onFlagged,
            onOpenDetection = onOpenDetection,
            onOpenAllDetections = onOpenAllDetections
        )
        wifiThreats(
            model = model,
            storedIds = detections.ids,
            showAll = expansion.threats,
            advanced = advanced,
            onToggle = expansion.onThreats,
            onOpenDetection = onOpenDetection
        )
        sensorSection(key = "history", contentType = "wifi-history") {
            WifiHistoryCard(
                buckets = state.history24h,
                events24h = model.events24h.size,
                anomalies24h = model.anomalies24h,
                onSeeAll = expansion.onEvents
            )
        }
        wifiEvents(model = model, advanced = advanced, showAll = expansion.events, onShowAll = expansion.onEvents)
        sensorSection(key = "about", contentType = "wifi-explainer") { WifiAboutCard() }
        sensorSection(key = "technical", contentType = "wifi-technical") {
            WifiTechnicalDetailsSection(
                model = model,
                monitorModeAvailable = OemFeatureFlags.WIFI_MONITOR_ENABLED,
                monitorModeOn = monitorModeOn,
                wifiDetectionsTotal = detections.total,
                onOpenServiceHealth = onOpenServiceHealth
            )
        }
        sensorSection(key = "diagnostics", contentType = "wifi-diagnostics") {
            WifiDiagnosticsSection(viewModel = viewModel, wifiStatus = state.wifiStatus)
        }
    }
}

/** Not-scanning banner, the open-threat banner, and the evil-twin banner when no threat banner is shown. */
private fun LazyListScope.wifiBanners(
    model: WifiScreenModel,
    storedIds: Set<String>,
    onOpenDetection: (String) -> Unit
) {
    val state = model.state
    val env = state.rogueWifiStatus
    if (!state.isScanning && state.wifiStatus !is SubsystemStatus.Paused) {
        sensorSection(key = "not-scanning", contentType = "wifi-banner") { WifiNotScanningBanner() }
    }
    val top = model.topAnomaly
    if (top != null) {
        val stored = top.id in storedIds
        sensorSection(key = "threat-banner", contentType = "wifi-banner") {
            val open = remember(top.id, stored, onOpenDetection) {
                if (stored) ({ onOpenDetection(top.id) }) else null
            }
            WifiThreatBanner(anomaly = top, openCount = model.anomalies.size, onOpen = open)
        }
    } else if (env != null && env.potentialEvilTwins > 0) {
        sensorSection(key = "evil-twin-banner", contentType = "wifi-banner") {
            WifiEvilTwinBanner(evilTwins = env.potentialEvilTwins)
        }
    }
}

/** "Flagged networks": Wi-Fi detections of the last 24 hours, then the networks the rogue-AP monitor flagged. */
private fun LazyListScope.wifiFlagged(
    model: WifiScreenModel,
    detections: WifiDetections,
    showAll: Boolean,
    advanced: Boolean,
    onToggle: () -> Unit,
    onOpenDetection: (String) -> Unit,
    onOpenAllDetections: () -> Unit
) {
    val total = detections.items.size + model.networks.size
    val canToggle = !advanced && total > SIMPLE_PREVIEW * 2
    sensorSectionHeader(
        key = "flagged-header",
        title = "Flagged networks",
        action = if (canToggle) (if (showAll) "Fewer" else "All ($total)") to onToggle else null
    )
    if (total == 0) {
        sensorSection(key = "flagged-empty", contentType = "wifi-empty") {
            SensorEmptyState(
                icon = Icons.Outlined.WifiFind,
                title = "No flagged networks",
                body = "All detected networks appear normal"
            )
        }
        return
    }
    val shownDetections = if (showAll || !canToggle) detections.items else detections.items.take(SIMPLE_PREVIEW)
    shownDetections.forEach { item ->
        sensorSection(key = "wifi-detection-${item.model.id}", contentType = "wifi-detection") {
            val id = item.model.id
            val onClick = remember(id, onOpenDetection) { { onOpenDetection(id) } }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = FlockTheme.shapes.md,
                color = MaterialTheme.colorScheme.surface
            ) {
                DetectionRow(model = item.model, onClick = onClick, detection = item.detection)
            }
        }
    }
    if ((showAll || !canToggle) && detections.total > detections.items.size) {
        sensorSection(key = "flagged-all-detections", contentType = "wifi-link") {
            SensorLinkRow(
                icon = Icons.AutoMirrored.Filled.List,
                title = "All Wi-Fi detections",
                subtitle = "${detections.total - detections.items.size} more in Detections",
                trailing = detections.total.toString(),
                onClick = onOpenAllDetections
            )
        }
    }
    val shownNetworks = if (showAll || !canToggle) model.networks else model.networks.take(SIMPLE_PREVIEW)
    shownNetworks.forEach { network ->
        sensorSection(key = "wifi-network-${network.bssid}", contentType = "wifi-network") {
            WifiSuspiciousNetworkItem(network = network)
        }
    }
}

/** "Wi-Fi threats": every WifiAnomaly (the first few in simple mode until "All"). */
private fun LazyListScope.wifiThreats(
    model: WifiScreenModel,
    storedIds: Set<String>,
    showAll: Boolean,
    advanced: Boolean,
    onToggle: () -> Unit,
    onOpenDetection: (String) -> Unit
) {
    if (model.anomalies.isEmpty()) return
    val canToggle = !advanced && model.anomalies.size > SIMPLE_PREVIEW
    sensorSectionHeader(
        key = "threats-header",
        title = "Wi-Fi threats (${model.state.anomalies.size})",
        action = if (canToggle) (if (showAll) "Fewer" else "All") to onToggle else null
    )
    val shown = if (showAll || !canToggle) model.anomalies else model.anomalies.take(SIMPLE_PREVIEW)
    shown.forEach { anomaly ->
        val stored = anomaly.id in storedIds
        sensorSection(key = "wifi-anomaly-${anomaly.id}", contentType = "wifi-anomaly") {
            val open = remember(anomaly.id, stored, onOpenDetection) {
                if (stored) ({ onOpenDetection(anomaly.id) }) else null
            }
            WifiAnomalyItem(anomaly = anomaly, onOpenDetection = open)
        }
    }
}

/** "Wi-Fi events": 24 h in simple mode (first few until "All"), the whole retained timeline in advanced mode. */
private fun LazyListScope.wifiEvents(
    model: WifiScreenModel,
    advanced: Boolean,
    showAll: Boolean,
    onShowAll: () -> Unit
) {
    val events = if (advanced) model.eventsAll else model.events24h
    val canExpand = !advanced && !showAll && events.size > SIMPLE_PREVIEW
    sensorSectionHeader(
        key = "events-header",
        title = if (advanced) "All Wi-Fi events (${events.size})" else "Wi-Fi events, last 24 hours (${events.size})",
        action = if (canExpand) "All" to onShowAll else null
    )
    if (events.isEmpty()) {
        sensorSection(key = "events-empty", contentType = "wifi-empty") {
            SensorEmptyState(
                icon = Icons.Filled.History,
                title = "No Wi-Fi events",
                body = if (advanced) "The Wi-Fi timeline is empty" else "Nothing happened in the last 24 hours"
            )
        }
        return
    }
    val shown = if (canExpand) events.take(SIMPLE_PREVIEW) else events
    shown.forEach { event ->
        sensorSection(key = "wifi-event-${event.id}", contentType = "wifi-event") {
            WifiEventItem(event = event)
        }
    }
}

/** Worst threat level for a [com.flockyou.ui.components.sensor.SensorHourBucket] severity, or null. */
internal fun wifiLevelForSeverity(severity: Int?): ThreatLevel? =
    severity?.let { s -> ThreatLevel.entries.firstOrNull { it.severity == s } }
