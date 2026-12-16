package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import com.flockyou.scanner.flipper.AutoReconnectState
import com.flockyou.scanner.flipper.DiscoveredFlipperDevice
import com.flockyou.scanner.flipper.RecentFlipperDevice
import com.flockyou.scanner.flipper.ScanSchedulerStatus
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.mergeFirstSeenOrder
import com.flockyou.ui.components.sensor.SensorSectionHeaderRow
import com.flockyou.ui.components.sensor.diagnosticsTime
import com.flockyou.ui.components.sensor.sensorSection
import com.flockyou.ui.components.sensor.sensorSectionHeader
import com.flockyou.ui.components.viz.TechGroupView
import com.flockyou.ui.theme.FlockTheme

// Advanced-only raw state of the Flipper section, below the screen's Technical details: every field of the
// Flipper state objects through RawFieldsSection, so nothing without a bespoke row is lost.
//
// Jank notes: FlipperUiState is re-emitted on every RSSI / advertisement update. This builder therefore reads no
// Flipper state itself (a read here would rebuild the item provider on every tick); every read happens inside an
// item. The device lists render inside one item each, keyed by address, so a re-sort by RSSI moves rows instead of
// recreating them (each row keeps its RawFieldsSection state and re-flattens only when its own device changes).

/** Keys of [FlipperUiState] that get their own section below; the rest are shown under "Connection state". */
private val FLIPPER_STATE_SECTION_KEYS = setOf(
    "status",
    "scanSchedulerStatus",
    "autoReconnectState",
    "discoveredDevices",
    "recentDevices"
)

/**
 * [FlipperUiState] with the subtrees that have their own section replaced by empty defaults, so the reflective
 * flatten under "Connection state" never walks the device lists, scheduler or reconnect state. The keys stay in
 * [FLIPPER_STATE_SECTION_KEYS] so their placeholder values are not shown.
 */
private fun FlipperUiState.withoutSectionSubtrees(): FlipperUiState = copy(
    status = null,
    scanSchedulerStatus = EMPTY_SCHEDULER_STATUS,
    autoReconnectState = EMPTY_RECONNECT_STATE,
    discoveredDevices = emptyList(),
    recentDevices = emptyList()
)

private val EMPTY_SCHEDULER_STATUS = ScanSchedulerStatus()
private val EMPTY_RECONNECT_STATE = AutoReconnectState()

/** Advanced-only raw items (keys "flipper-tech-*"). Call only in advanced mode. */
internal fun LazyListScope.flipperTechnicalItems(state: FlipperSensorTabState) {
    sensorSectionHeader(key = "flipper-tech-header", title = "Flipper raw state (advanced)")

    sensorSection(key = "flipper-tech-connection", contentType = "flipper-tech-raw") {
        // Narrowed copy, recomputed per emission but only published when a scalar field actually changed
        // (structural equality on the copy), so RSSI-only device-list updates do not re-flatten this section.
        val connection by remember(state) {
            derivedStateOf(structuralEqualityPolicy()) { state.flipper.withoutSectionSubtrees() }
        }
        RawFieldsSection(
            obj = connection,
            title = "Connection state",
            excludeKeys = FLIPPER_STATE_SECTION_KEYS,
            initiallyExpanded = false
        )
    }
    sensorSection(key = "flipper-tech-status", contentType = "flipper-tech-raw") {
        val status = state.flipper.status
        if (status == null) {
            Text(
                text = "Status response: none received yet",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            // Raw detection counts and every other field of the device's status response.
            RawFieldsSection(obj = status, title = "Status response (raw data)", initiallyExpanded = false)
        }
    }
    sensorSection(key = "flipper-tech-scheduler", contentType = "flipper-tech-raw") {
        RawFieldsSection(obj = state.flipper.scanSchedulerStatus, title = "Scan scheduler", initiallyExpanded = false)
    }
    sensorSection(key = "flipper-tech-reconnect", contentType = "flipper-tech-raw") {
        val reconnect = state.flipper.autoReconnectState
        Column {
            RawFieldsSection(obj = reconnect, title = "Auto-reconnect", initiallyExpanded = false)
            KeyValueRow(label = "Last attempt (time)", value = diagnosticsTime(reconnect.lastAttemptTimestamp))
        }
    }

    sensorSection(key = "flipper-tech-recent", contentType = "flipper-tech-device-list") {
        FlipperRecentDevicesRaw(state)
    }
    sensorSection(key = "flipper-tech-discovered", contentType = "flipper-tech-device-list") {
        FlipperDiscoveredDevicesRaw(state)
    }

    sensorSection(key = "flipper-tech-settings", contentType = "flipper-tech-raw") {
        RawFieldsSection(obj = state.settings, title = "Flipper settings", initiallyExpanded = false)
    }
    sensorSection(key = "flipper-tech-onboarding", contentType = "flipper-tech-raw") {
        RawFieldsSection(obj = state.onboardingSettings, title = "Onboarding", initiallyExpanded = false)
    }
    sensorSection(key = "flipper-tech-ui-settings", contentType = "flipper-tech-raw") {
        RawFieldsSection(obj = state.uiSettings, title = "Flipper UI settings", initiallyExpanded = false)
    }
    sensorSection(key = "flipper-tech-install", contentType = "flipper-tech-raw") {
        val isInstalling = state.isInstalling
        val progress = state.installProgress
        val group = remember(isInstalling, progress) { flipperInstallTechGroup(isInstalling, progress) }
        TechGroupView(group)
    }
}

/**
 * Every recent-device history entry. The history may hold the same address twice (the picker de-duplicates, this
 * list does not, so no entry is hidden); `key(address)` keeps duplicates apart by their order among equal keys.
 */
@Composable
private fun FlipperRecentDevicesRaw(state: FlipperSensorTabState) {
    val recent: List<RecentFlipperDevice> by remember(state) {
        derivedStateOf { state.flipper.recentDevices }
    }
    Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
        SensorSectionHeaderRow(title = "Recent devices (${recent.size})", action = null)
        recent.forEach { device ->
            key(device.address) {
                Column {
                    RawFieldsSection(obj = device, title = device.name, initiallyExpanded = false)
                    KeyValueRow(label = "Last connected (time)", value = diagnosticsTime(device.lastConnectedTimestamp))
                }
            }
        }
    }
}

/**
 * Discovered devices in first-seen order (as the device picker does via [mergeFirstSeenOrder]): the scanner re-sorts
 * by RSSI on every advertisement, so rendering its order would reshuffle the rows on every tick.
 */
@Composable
private fun FlipperDiscoveredDevicesRaw(state: FlipperSensorTabState) {
    val discovered: List<DiscoveredFlipperDevice> by remember(state) {
        derivedStateOf { state.flipper.discoveredDevices }
    }
    // Plain (non-snapshot) holder: only read and written inside the remember below.
    val firstSeenOrder = remember { mutableListOf<String>() }
    val ordered = remember(discovered) {
        val merged = mergeFirstSeenOrder(firstSeenOrder.toList(), discovered.map { it.address })
        firstSeenOrder.clear()
        firstSeenOrder.addAll(merged)
        val byAddress = discovered.associateBy { it.address }
        merged.mapNotNull { byAddress[it] }
    }
    Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
        SensorSectionHeaderRow(title = "Discovered devices (${ordered.size})", action = null)
        ordered.forEach { device ->
            key(device.address) {
                Column {
                    RawFieldsSection(obj = device, title = device.name, initiallyExpanded = false)
                    KeyValueRow(label = "Last seen (time)", value = diagnosticsTime(device.lastSeen))
                }
            }
        }
    }
}
