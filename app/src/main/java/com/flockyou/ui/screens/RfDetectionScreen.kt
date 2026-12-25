package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.toColor
import com.flockyou.ui.components.sensor.SensorEmptyState
import com.flockyou.ui.components.sensor.SensorHardwareRadio
import com.flockyou.ui.components.sensor.SensorHeaderStatus
import com.flockyou.ui.components.sensor.SensorHistoryStrip
import com.flockyou.ui.components.sensor.SensorHourBucket
import com.flockyou.ui.components.sensor.SensorLinkRow
import com.flockyou.ui.components.sensor.SensorScreen
import com.flockyou.ui.components.sensor.rememberSensorHardwareVisible
import com.flockyou.ui.components.sensor.sensorHardwareSection
import com.flockyou.ui.components.sensor.sensorSection
import com.flockyou.ui.components.sensor.sensorSectionHeader
import com.flockyou.ui.navigation.Route
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAB_ANALYSIS = "analysis"
private const val TAB_FLIPPER = "flipper"

/**
 * RF sensor screen on the shared [SensorScreen] template, laid out as Rf.dc.html: one list, no tabs.
 *
 * Order: alert banners (not scanning, possible jammer); "Flipper Zero" connection card with its connecting / error /
 * disconnected and FAP cards; "Sub-GHz activity" bars; "Flagged signals" (RF anomalies, then drones, each a
 * severity row that opens in place); "Hardware" (ESP32 boards on sub-GHz / 2.4 GHz energy, ESP32 builds only);
 * "Flipper scans" (device status and scheduler, while connected) and tyre
 * sensors; "Radio environment" (Wi-Fi based risk hero, last 24 hours, RF events); "What this sensor watches";
 * links; the screen-level "Technical details" (collapsed by default in both modes); and in
 * advanced mode the raw Flipper state dumps and the RF sensor diagnostics.
 *
 * Without [OemFeatureFlags.FLIPPER_ZERO_ENABLED] every Flipper section is left out and the title is "RF".
 * [initialTab] "flipper" (the Route.Flipper entry) opens the same page (the Flipper section is first) and counts a
 * Flipper visit, which may open the setup wizard on a first visit; "analysis" (Route.RfDetection) does not.
 *
 * Collects [MainViewModel.rfState], the sensor switch and, with the flag on, the Flipper slices; the sensor health
 * flow only inside the advanced diagnostics item.
 */
@Composable
fun RfDetectionScreen(
    viewModel: MainViewModel,
    onNavigateBack: () -> Unit,
    initialTab: String = TAB_ANALYSIS,
    onNavigate: (Route) -> Unit = {},
    onNavigateToActiveProbes: () -> Unit = {},
    onNavigateToFlipperSettings: () -> Unit = {}
) {
    val flipperEnabled = OemFeatureFlags.FLIPPER_ZERO_ENABLED
    val advanced = LocalAdvancedMode.current
    val context = LocalContext.current

    val sensorEnabled by viewModel.sensorEnabledState.collectAsStateWithLifecycle()
    val rfEnabled = sensorEnabled[DetectionProtocol.RF] ?: false

    val rfState by viewModel.rfState.collectAsStateWithLifecycle()
    val flipperState: FlipperSensorTabState? = if (flipperEnabled) {
        rememberFlipperSensorTabState(viewModel, countVisit = initialTab == TAB_FLIPPER)
    } else {
        null
    }

    // Hardware card (ESP32 boards): the screen collects only whether it shows; the card collects the rest.
    val hardwareVisible = rememberSensorHardwareVisible(viewModel.hardwareState)

    // Request fresh data when the screen opens
    LaunchedEffect(Unit) { viewModel.requestRefresh() }

    // Derived once per new state on Dispatchers.Default (de-duplication and sorting never run in composition per
    // tick). The first value is built once on entry so the list does not flash empty.
    val initialLists = remember { rfAnalysisLists(viewModel.rfState.value, advanced, System.currentTimeMillis()) }
    val lists by produceState(initialLists, rfState, advanced) {
        val source = rfState
        value = withContext(Dispatchers.Default) { rfAnalysisLists(source, advanced, System.currentTimeMillis()) }
    }

    val status = when {
        !rfEnabled -> SensorHeaderStatus("Off", StatusTone.DISABLED)
        rfState.isScanning -> SensorHeaderStatus("Scanning", StatusTone.ACTIVE)
        else -> SensorHeaderStatus("Idle", StatusTone.INACTIVE)
    }

    SensorScreen(
        title = if (flipperEnabled) "RF (Flipper Zero)" else "RF",
        onNavigateBack = onNavigateBack,
        status = status,
        enabled = rfEnabled,
        onEnabledChange = { viewModel.setSensorEnabled(DetectionProtocol.RF, it) },
        hue = DetectionProtocol.RF.toColor(),
        actions = {
            if (advanced) RfOverflowMenu(onExport = { shareRfDebugExport(context, viewModel) })
        },
        overlay = {
            if (flipperState != null) FlipperSensorDialogs(flipperState, viewModel)
        }
    ) {
        rfBannerItems(rfState)
        if (flipperState != null) {
            flipperConnectionItems(flipperState, onManage = onNavigateToFlipperSettings)
            flipperSubGhzItems(flipperState)
        }
        rfFlaggedItems(lists, rfState.isScanning)
        sensorHardwareSection(
            visible = hardwareVisible,
            hardware = viewModel.hardwareState,
            initial = viewModel.hardwareState.value,
            radio = SensorHardwareRadio.SUB_GHZ_NRF24,
            key = "rf-hardware"
        )
        if (flipperState != null) flipperDeviceItems(flipperState, advanced)
        rfEnvironmentItems(rfState, lists, advanced)

        sensorSection(key = "rf-explainer", contentType = "rf-explainer") { RfExplainer(flipperEnabled) }
        sensorSection(key = "rf-links", contentType = "rf-link") {
            Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                SensorLinkRow(
                    icon = Icons.Filled.Tune,
                    title = "RF detection settings",
                    subtitle = "Patterns and thresholds",
                    onClick = { onNavigate(Route.DetectionSettings) }
                )
                if (flipperState != null) FlipperLinks(onNavigateToActiveProbes, onNavigateToFlipperSettings)
            }
        }
        sensorSection(key = "rf-technical", contentType = "rf-technical") {
            RfScreenTechnicalDetails(
                rfStatus = rfState.rfStatus,
                flipper = flipperState,
                snapshots = rfState.snapshots
            )
        }
        if (advanced) {
            if (flipperState != null) flipperTechnicalItems(flipperState)
            sensorSection(key = "rf-diagnostics", contentType = "rf-diagnostics") {
                RfDiagnosticsItem(healthFlow = viewModel.sensorHealthState, lists = lists, rfState = rfState)
            }
        }
    }
}

/** Advanced-only overflow: "Export debug info" (moves to Settings > System > Developer in Phase 4). */
@Composable
private fun RfOverflowMenu(onExport: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Filled.MoreVert, contentDescription = "Show more options")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text("Export debug info") },
                leadingIcon = { Icon(Icons.Filled.Share, contentDescription = null) },
                onClick = {
                    open = false
                    onExport()
                }
            )
        }
    }
}

/** Not-scanning and possible-jammer banners. */
private fun LazyListScope.rfBannerItems(rfState: RfUiState) {
    if (!rfState.isScanning) {
        sensorSection(key = "rf-not-scanning", contentType = "rf-banner") { RfNotScanningBanner() }
    }
    if (rfState.rfStatus?.jammerSuspected == true) {
        sensorSection(key = "rf-jammer", contentType = "rf-banner") { RfJammerBanner() }
    }
}

/** "Flagged signals": RF anomalies (simple: filtered; advanced: all), then detected drones. */
private fun LazyListScope.rfFlaggedItems(lists: RfAnalysisLists, isScanning: Boolean) {
    val count = lists.anomalies.size + lists.drones.size
    sensorSectionHeader(
        key = "rf-flagged-header",
        title = if (lists.advancedOnlyCount > 0) {
            "Flagged signals ($count, ${lists.advancedOnlyCount} advanced only)"
        } else {
            "Flagged signals ($count)"
        }
    )
    if (count == 0) {
        sensorSection(key = "rf-flagged-empty", contentType = "rf-empty") {
            SensorEmptyState(
                icon = Icons.Filled.VerifiedUser,
                title = if (isScanning) "Nothing flagged" else "Not scanning",
                body = rfNothingFlaggedText(lists, isScanning)
            )
        }
        rfHiddenSignalsItem(lists)
        return
    }
    items(items = lists.anomalies, key = { "rf-anomaly-${it.id}" }, contentType = { "rf-flagged" }) { anomaly ->
        RfFlaggedAnomalyRow(anomaly)
    }
    items(items = lists.drones, key = { "rf-drone-${it.bssid}" }, contentType = { "rf-flagged" }) { drone ->
        RfFlaggedDroneRow(drone)
    }
    rfHiddenSignalsItem(lists)
}

/** Simple mode: how many low-confidence signals the list leaves out. */
private fun LazyListScope.rfHiddenSignalsItem(lists: RfAnalysisLists) {
    val text = rfHiddenSignalsText(lists) ?: return
    sensorSection(key = "rf-flagged-hidden", contentType = "rf-hidden") {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** "Radio environment": Wi-Fi based risk hero, last 24 hours strip and the RF event timeline. */
private fun LazyListScope.rfEnvironmentItems(rfState: RfUiState, lists: RfAnalysisLists, advanced: Boolean) {
    sensorSectionHeader(key = "rf-environment-header", title = "Radio environment")
    sensorSection(key = "rf-hero", contentType = "rf-hero") {
        RfHeroCard(
            rfStatus = rfState.rfStatus,
            isScanning = rfState.isScanning,
            signalsHidden = lists.hiddenLowConfidence > 0
        )
    }
    sensorSection(key = "rf-history", contentType = "rf-history") {
        if (rfState.history24h.isEmpty()) {
            SensorEmptyState(
                icon = Icons.Filled.Timeline,
                title = "No RF activity in the last 24 hours",
                body = "Scans and findings will show here."
            )
        } else {
            SensorHistoryStrip(
                buckets = rfState.history24h,
                legend = rfHistoryLegend(),
                summary = "${lists.events.size} events · ${lists.anomalies.size} findings",
                colorFor = { bucket -> rfBucketColor(bucket) },
                onSeeAll = null
            )
        }
    }
    sensorSectionHeader(
        key = "rf-events-header",
        title = if (advanced) "RF events (${lists.events.size})" else "RF events, last 24 hours (${lists.events.size})"
    )
    if (lists.events.isEmpty()) {
        sensorSection(key = "rf-events-empty", contentType = "rf-empty") {
            SensorEmptyState(
                icon = Icons.Filled.Timeline,
                title = "No RF events",
                body = "Events appear once RF analysis has scanned."
            )
        }
    } else {
        items(items = lists.events, key = { "rf-event-${it.id}" }, contentType = { "rf-event" }) { event ->
            RfEventRow(event)
        }
    }
}

@Composable
private fun rfHistoryLegend(): List<Pair<String, Color>> = listOf(
    "Scans" to FlockTheme.colors.protocolRf,
    "Medium" to FlockTheme.colors.threat(ThreatLevel.MEDIUM).accent,
    "High" to FlockTheme.colors.threat(ThreatLevel.HIGH).accent,
    "Critical" to FlockTheme.colors.threat(ThreatLevel.CRITICAL).accent
)

@Composable
private fun rfBucketColor(bucket: SensorHourBucket): Color {
    val severity = bucket.severity
    if (severity == null || severity <= ThreatLevel.INFO.severity) return FlockTheme.colors.protocolRf
    val level = ThreatLevel.entries.firstOrNull { it.severity == severity } ?: ThreatLevel.INFO
    return FlockTheme.colors.threat(level).accent
}
