package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.monitoring.ScannerThreadingMonitor
import com.flockyou.service.DetectorHealthStatus
import com.flockyou.service.RogueWifiMonitor
import com.flockyou.service.ScanError
import com.flockyou.service.ScanStatistics
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.RawField
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.color
import com.flockyou.ui.components.flattenRawFields
import com.flockyou.ui.components.sensor.SensorDiagnosticsSection
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/*
 * Screen-level technical details of the Wi-Fi sensor screen (Wifi.dc.html "advanced" tweak):
 * - Technical details (simple: one collapsed row; advanced: expanded): design summary rows, scan throttle counters
 *   and device-idle notice, network analysis and channel congestion, Service health link; advanced adds every field
 *   of the rogue-WiFi environment status and of the scan statistics and the debug-export rogue-WiFi summary.
 * - Wi-Fi sensor diagnostics (advanced only): detector health, threading, errors.
 */

private const val TOP_CHANNELS = 5
private const val CHANNEL_BUSY = 10
private const val CHANNEL_MODERATE = 5

/** Pure: "privileged · throttle bypass" / the throttle state of the scan path. */
internal fun wifiScanPathLabel(stats: ScanStatistics): String = when {
    stats.wifiThrottleBypassActive -> "privileged · throttle bypass"
    else -> "standard · throttle ${wifiThrottleLabel(stats.wifiScanThrottleEnabled, false).lowercase()}"
}

/** Pure: the deep-idle policy of the scan path. */
internal fun wifiIdlePolicyLabel(stats: ScanStatistics): String = buildString {
    append(if (stats.wifiIdlePrivilegedScan) "scans in deep idle (privileged)" else "paused in deep idle")
    if (stats.wifiDeviceIdleSinceMs != null) append(" · idle now")
}

/**
 * The one "Technical details" section of the Wi-Fi screen (Wifi.dc.html): a collapsed row in simple mode ("Advanced
 * mode shows all"), expanded with an ADVANCED badge in advanced mode.
 *
 * Both modes: the summary rows of the design (scan path, scans, idle policy, monitor mode, networks, deauth threats,
 * strongest signal, channels), the scan throttle section (every counter and the device-idle notice), the network
 * analysis rows and channel congestion (top 5; every channel in advanced mode) and a link to Service health.
 * Advanced adds every field of the environment status and of the scan statistics, and the debug-export rogue-WiFi
 * summary.
 */
@Composable
internal fun WifiTechnicalDetailsSection(
    model: WifiScreenModel,
    monitorModeAvailable: Boolean,
    monitorModeOn: Boolean?,
    wifiDetectionsTotal: Int,
    onOpenServiceHealth: () -> Unit
) {
    val advanced = LocalAdvancedMode.current
    val state = model.state
    val stats = state.scanStats
    val env = state.rogueWifiStatus
    val deauthThreats = remember(model.anomalies) {
        model.anomalies.count { it.type == RogueWifiMonitor.WifiAnomalyType.DEAUTH_ATTACK }
    }
    val channelList = remember(model.channelsByCount) {
        model.channelsByCount.map { it.first }.sorted().joinToString(" ").ifEmpty { null }
    }
    TechnicalDetailsSection(
        title = "Technical details",
        subtitle = if (advanced) null else "Advanced mode shows all",
        badge = if (advanced) "ADVANCED" else null
    ) { adv ->
        KeyValueRow(label = "Scan path", value = wifiScanPathLabel(stats))
        KeyValueRow(
            label = "Scans",
            value = "${stats.totalWifiScans} requested · ${stats.successfulWifiScans} ok · " +
                "${stats.failedWifiScans} failed · ${stats.throttledWifiScans} throttled"
        )
        KeyValueRow(label = "Idle policy", value = wifiIdlePolicyLabel(stats))
        if (monitorModeAvailable) {
            KeyValueRow(
                label = "Monitor mode",
                value = when (monitorModeOn) {
                    true -> "On"
                    false -> "Off"
                    null -> null
                }
            )
        }
        KeyValueRow(
            label = "Networks seen",
            value = env?.let { "${it.totalNetworks} · ${it.hiddenNetworks} hidden SSIDs" }
        )
        KeyValueRow(label = "Networks seen (all scans)", value = stats.wifiNetworksSeen.toString())
        KeyValueRow(label = "Deauth threats", value = deauthThreats.toString())
        KeyValueRow(label = "Strongest signal", value = env?.strongestSignal?.let { "$it dBm" })
        KeyValueRow(
            label = "Channels",
            value = channelList
        )
        KeyValueRow(label = "Wi-Fi detections (24 h)", value = wifiDetectionsTotal.toString())

        WifiThrottleStatusSection(scanStats = stats)
        if (env != null) WifiNetworkDetailRows(env = env, channelsByCount = model.channelsByCount, advanced = adv)

        TextButton(
            onClick = onOpenServiceHealth,
            modifier = Modifier.heightIn(min = FlockTheme.sizes.touchTarget)
        ) {
            Icon(
                imageVector = Icons.Filled.MonitorHeart,
                contentDescription = null,
                modifier = Modifier
                    .padding(end = FlockTheme.spacing.xs)
                    .size(FlockTheme.sizes.iconSm)
            )
            Text("Service health")
        }

        if (adv) WifiAdvancedTechnicalRows(model = model)
    }
}

/** Network analysis rows (incl. strongest signal) and channel congestion. */
@Composable
private fun WifiNetworkDetailRows(
    env: RogueWifiMonitor.WifiEnvironmentStatus,
    channelsByCount: List<Pair<Int, Int>>,
    advanced: Boolean
) {
    Text(
        text = "Network analysis",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(top = FlockTheme.spacing.sm)
            .semantics { heading() }
    )
    KeyValueRow(label = "Total networks", value = env.totalNetworks.toString())
    KeyValueRow(label = "Open networks", value = env.openNetworks.toString())
    KeyValueRow(label = "Hidden networks", value = env.hiddenNetworks.toString())
    KeyValueRow(label = "Potential evil twins", value = env.potentialEvilTwins.toString())
    KeyValueRow(label = "Suspicious networks", value = env.suspiciousNetworks.toString())
    KeyValueRow(label = "Strongest signal", value = env.strongestSignal?.let { "$it dBm" })
    KeyValueRow(label = "Last scan", value = UiTimeFormat.format(env.lastScanTime, WIFI_TIME_PATTERN))

    Text(
        text = "Channel congestion",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(top = FlockTheme.spacing.sm)
            .semantics { heading() }
    )
    val most = channelsByCount.firstOrNull()
    Text(
        text = if (most != null) {
            "Most congested: Channel ${most.first} (${most.second} networks)"
        } else {
            "No channel data yet"
        },
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface
    )
    val shown = if (advanced) channelsByCount else channelsByCount.take(TOP_CHANNELS)
    val maxCount = shown.maxOfOrNull { it.second }?.coerceAtLeast(1) ?: 1
    shown.forEach { (channel, count) -> WifiChannelBar(channel = channel, count = count, maxCount = maxCount) }
}

@Composable
private fun WifiChannelBar(channel: Int, count: Int, maxCount: Int) {
    val fraction = count.toFloat() / maxCount
    val tone = when {
        count > CHANNEL_BUSY -> StatusTone.ERROR
        count > CHANNEL_MODERATE -> StatusTone.WARNING
        else -> StatusTone.ACTIVE
    }
    // The bar colour is not the only cue: the congestion word is spoken with the count.
    val congestion = when {
        count > CHANNEL_BUSY -> "busy"
        count > CHANNEL_MODERATE -> "moderate"
        else -> "light"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = FlockTheme.spacing.xxs)
            .semantics(mergeDescendants = true) { contentDescription = "Channel $channel: $count networks, $congestion" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        Text(
            text = "Ch $channel",
            style = FlockTheme.typography.dataSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.width(FlockTheme.sizes.touchTarget)
        )
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier
                .weight(1f)
                .height(FlockTheme.spacing.sm)
                .clip(FlockTheme.shapes.xs),
            color = tone.color(),
            trackColor = MaterialTheme.colorScheme.surfaceVariant
        )
        Text(
            text = count.toString(),
            style = FlockTheme.typography.dataSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.width(FlockTheme.sizes.iconLg)
        )
    }
}

/**
 * Advanced-only rows: every field of the environment status and scan statistics, and the rogue-WiFi summary of the
 * debug export (status, suspicious networks, anomalies, timeline size), and the per-BSSID network history and
 * following sightings of RogueWifiMonitor (manifest 15f).
 */
@Composable
private fun WifiAdvancedTechnicalRows(model: WifiScreenModel) {
    val state = model.state
    val stats = state.scanStats
    KeyValueRow(label = "Scanning", value = if (state.isScanning) "Yes" else "No")
    KeyValueRow(label = "Subsystem status", value = state.wifiStatus.toIpcString())
    KeyValueRow(label = "Successful scans", value = stats.successfulWifiScans.toString())
    KeyValueRow(label = "Networks seen", value = stats.wifiNetworksSeen.toString())
    KeyValueRow(
        label = "Last successful scan",
        value = stats.lastWifiSuccessTime?.let { UiTimeFormat.format(it, WIFI_DATE_TIME_PATTERN) } ?: "never"
    )
    KeyValueRow(
        label = "Device idle since",
        value = stats.wifiDeviceIdleSinceMs?.let { UiTimeFormat.format(it, WIFI_DATE_TIME_PATTERN) }
    )
    KeyValueRow(label = "Idle scans privileged", value = if (stats.wifiIdlePrivilegedScan) "Yes" else "No")
    KeyValueRow(
        label = "Last idle end",
        value = stats.wifiLastIdleEndMs?.let { UiTimeFormat.format(it, WIFI_DATE_TIME_PATTERN) }
    )
    KeyValueRow(label = "Last idle duration", value = "${stats.wifiLastIdleDurationMs / 1000} s")
    KeyValueRow(label = "Last idle paused scanning", value = if (stats.wifiLastIdlePaused) "Yes" else "No")

    // Debug export: rogue WiFi status / suspicious networks / anomalies
    KeyValueRow(label = "Threats (shown)", value = state.anomalies.size.toString())
    KeyValueRow(label = "Suspicious networks (reported)", value = state.suspiciousNetworks.size.toString())
    KeyValueRow(label = "Suspicious networks (unique BSSID)", value = model.networks.size.toString())
    KeyValueRow(label = "Timeline events (retained)", value = model.eventsAll.size.toString())
    KeyValueRow(label = "History buckets", value = state.history24h.size.toString())

    if (state.rogueWifiStatus != null) {
        RawFieldsSection(obj = state.rogueWifiStatus, title = "Wi-Fi environment · all fields")
    } else {
        KeyValueRow(label = "Rogue Wi-Fi status", value = "No rogue WiFi status available", mono = false)
    }
    RawFieldsSection(obj = stats, title = "Scan statistics · all fields")
    RawFieldsSection(obj = state.history24h, title = "Last 24 hours · buckets")

    WifiNetworkHistorySections(
        networkHistory = state.networkHistory,
        networkSightings = state.networkSightings
    )
}

/** Flattened rows of the per-BSSID history and the following sightings; null while flattening. */
@Immutable
private data class WifiNetworkHistoryRows(
    val history: List<RawField>,
    val sightings: List<RawField>
)

/**
 * Pure: flattens RogueWifiMonitor's per-BSSID network history (incl. every signal sample and location) and the
 * following-network sightings, BSSIDs in sorted order. Nothing is filtered. Call off the main thread.
 */
internal fun flattenWifiNetworkHistory(
    networkHistory: Map<String, RogueWifiMonitor.NetworkHistory>,
    networkSightings: Map<String, List<RogueWifiMonitor.NetworkSighting>>
): Pair<List<RawField>, List<RawField>> {
    val history = networkHistory.entries.sortedBy { it.key }.flatMap { (bssid, h) -> flattenRawFields(h, bssid) }
    val sightings = networkSightings.entries.sortedBy { it.key }.flatMap { (bssid, list) ->
        flattenRawFields(list, bssid)
    }
    return history to sightings
}

/**
 * Advanced-only (manifest 15f): "Network history · all fields" (per-BSSID first/last seen, seen count, signal
 * samples, locations, capabilities, frequency, channel width) and "Following sightings" (per-BSSID sightings with
 * the user's location and fix time). Rows are flattened on Dispatchers.Default, keyed on the snapshot maps.
 */
@Composable
private fun WifiNetworkHistorySections(
    networkHistory: Map<String, RogueWifiMonitor.NetworkHistory>,
    networkSightings: Map<String, List<RogueWifiMonitor.NetworkSighting>>
) {
    val rows by produceState<WifiNetworkHistoryRows?>(null, networkHistory, networkSightings) {
        value = withContext(Dispatchers.Default) {
            val (history, sightings) = flattenWifiNetworkHistory(networkHistory, networkSightings)
            WifiNetworkHistoryRows(history = history, sightings = sightings)
        }
    }
    KeyValueRow(label = "Tracked networks (history)", value = networkHistory.size.toString())
    KeyValueRow(label = "Following candidates (sightings)", value = networkSightings.size.toString())
    val current = rows
    if (current == null) {
        KeyValueRow(label = "Network history", value = "Loading…", mono = false)
        return
    }
    RawFieldsSection(fields = current.history, title = "Network history · all fields")
    RawFieldsSection(fields = current.sightings, title = "Following sightings")
}

/** The Wi-Fi slice of the sensor health state, derived off the main thread. */
@Immutable
private data class WifiHealthSlice(
    val wifiDetector: DetectorHealthStatus?,
    val rogueDetector: DetectorHealthStatus?,
    val wifiScanner: ScannerThreadingMonitor.ScannerThreadState?,
    val rogueScanner: ScannerThreadingMonitor.ScannerThreadState?,
    val errors: List<ScanError>,
    val alerts: List<ScannerThreadingMonitor.ThreadingAlert>
)

private fun isWifiName(name: String): Boolean = name.contains("wifi", ignoreCase = true)

/**
 * Advanced-only Wi-Fi sensor diagnostics: subsystem status (incl. the Paused reason), the WiFi and rogue-WiFi
 * detectors, the WiFi scanner and rogue-WiFi detector threads, and recent Wi-Fi errors / threading alerts.
 * Collects [MainViewModel.sensorHealthState] only in advanced mode.
 */
@Composable
internal fun WifiDiagnosticsSection(viewModel: MainViewModel, wifiStatus: SubsystemStatus) {
    if (!LocalAdvancedMode.current) return
    val sliceFlow = remember(viewModel) {
        viewModel.sensorHealthState
            .map { h ->
                WifiHealthSlice(
                    wifiDetector = h.detectorHealth[DetectorHealthStatus.DETECTOR_WIFI],
                    rogueDetector = h.detectorHealth[DetectorHealthStatus.DETECTOR_ROGUE_WIFI],
                    wifiScanner = h.threadingScannerStates[ScannerThreadingMonitor.SCANNER_WIFI],
                    rogueScanner = h.threadingScannerStates[ScannerThreadingMonitor.DETECTOR_ROGUE_WIFI],
                    errors = h.recentErrors.filter { isWifiName(it.subsystem) },
                    alerts = h.threadingAlerts.filter { isWifiName(it.scannerId) }
                )
            }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
    }
    val slice by sliceFlow.collectAsStateWithLifecycle(initialValue = null)
    val current = slice
    Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)) {
        SensorDiagnosticsSection(
            subsystemStatus = wifiStatus,
            detectorHealth = current?.wifiDetector,
            scannerState = current?.wifiScanner,
            extra = current?.errors.orEmpty().mapIndexed { i, e ->
                RawField(
                    "Error ${i + 1}",
                    "${UiTimeFormat.format(e.timestamp, WIFI_TIME_PATTERN)} ${e.subsystem} (code ${e.code}" +
                        "${if (e.recoverable) ", recoverable" else ""}): ${e.message}"
                )
            }
        )
        if (current != null && (current.rogueDetector != null || current.rogueScanner != null || current.alerts.isNotEmpty())) {
            SensorDiagnosticsSection(
                subsystemStatus = null,
                detectorHealth = current.rogueDetector,
                scannerState = current.rogueScanner,
                extra = current.alerts.mapIndexed { i, a ->
                    RawField("Threading alert ${i + 1}", "${a.severity} · ${a.title}: ${a.message} (${UiTimeFormat.format(a.timestamp, WIFI_TIME_PATTERN)})")
                }
            )
        }
    }
}
