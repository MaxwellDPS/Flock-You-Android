package com.flockyou.ui.screens

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothSearching
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.locate.LocateTarget
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.DetectionRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.lastSeenAt
import com.flockyou.ui.components.OuiLookupViewModel
import com.flockyou.ui.components.sensor.SensorEmptyState
import com.flockyou.ui.components.sensor.SensorHardwareRadio
import com.flockyou.ui.components.sensor.SensorLinkRow
import com.flockyou.ui.components.sensor.SensorScreen
import com.flockyou.ui.components.sensor.rememberSensorHardwareVisible
import com.flockyou.ui.components.sensor.sensorHardwareSection
import com.flockyou.ui.components.sensor.sensorSection
import com.flockyou.ui.components.sensor.sensorSectionHeader
import com.flockyou.ui.components.toColor
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/*
 * Bluetooth LE sensor screen on the shared SensorScreen scaffold, laid out as Bluetooth.dc.html. It gathers the BLE
 * data that used to be spread over Nearby, Service Health and Settings (manifest section 8).
 *
 * One list, in the design's order: banners (not scanning, tracker), Hardware (ESP32 boards capturing BLE, ESP32
 * builds only), "Trackers near you" (tracker detections of the
 * last 24 hours, then seen tracker devices with locate), "Bugs and tools" (every other BLE detection: BLE spam,
 * Flipper, body cameras...), the stats grid, a link to Nearby, "What this sensor watches" and "Technical details"
 * (collapsed in simple mode, expanded in advanced mode). Advanced mode adds the 24 h strip, the nearby device
 * preview and the BLE sensor diagnostics. When the 24 h list is cut to [BLE_DETECTIONS_24H_CAP], a link after
 * "Bugs and tools" opens the Detections tab filtered to Bluetooth LE, so every detection stays one tap away. Cards live in BluetoothSensorSections.kt and BluetoothSensorTechnical.kt.
 */

private const val CONTENT_BLE_DETECTION = "ble-detection"
private const val CONTENT_BLE_NEARBY = "ble-nearby-device"

/**
 * The Bluetooth LE sensor screen, registered as Route.Bluetooth.
 *
 * Collects only [MainViewModel.bluetoothState], the own-device keys (for the "Yours" tag) and the sensor switch;
 * [MainViewModel.sensorHealthState] is collected inside the advanced diagnostics section only.
 */
@Composable
fun BluetoothSensorScreen(
    viewModel: MainViewModel,
    onNavigateBack: () -> Unit,
    onOpenDetection: (String) -> Unit,
    onOpenNearby: () -> Unit,
    onLocateTracker: (LocateTarget) -> Unit,
    /** Opens the Detections tab (Route.Detections). The screen sets the Bluetooth LE protocol filter first. */
    onOpenDetections: (() -> Unit)? = null
) {
    // Row models, tags, grouping and radio figures are derived on Dispatchers.Default once per 1 Hz tick, never
    // in composition.
    val modelFlow = remember(viewModel) {
        combine(viewModel.bluetoothState, viewModel.ownDeviceKeys) { state, keys ->
            prepareBluetoothScreenModel(state, keys, System.currentTimeMillis())
        }.flowOn(Dispatchers.Default)
    }
    val initialModel = remember(viewModel) {
        prepareBluetoothScreenModel(
            viewModel.bluetoothState.value,
            viewModel.ownDeviceKeys.value,
            System.currentTimeMillis()
        )
    }
    val model by modelFlow.collectAsStateWithLifecycle(initialValue = initialModel)
    // Uncapped count of BLE detections of the last 24 h, for the "All Bluetooth detections" link label. Counted
    // off the main thread; composition only sees the Int.
    val totalFlow = remember(viewModel) {
        viewModel.uiState
            .map { s -> countBleDetections24h(s, System.currentTimeMillis()) }
            .distinctUntilChanged()
            .conflate()
            .flowOn(Dispatchers.Default)
    }
    val bleTotal24h by totalFlow.collectAsStateWithLifecycle(initialValue = model.state.bleDetections24h.size)
    val enabledMap by viewModel.sensorEnabledState.collectAsStateWithLifecycle()
    val advanced = LocalAdvancedMode.current

    // One settings view model and one OUI view model per screen, never per row.
    val settingsViewModel: BluetoothSensorSettingsViewModel = hiltViewModel()
    val settings by settingsViewModel.bleSettings.collectAsStateWithLifecycle()
    val ouiViewModel: OuiLookupViewModel = hiltViewModel()
    val ouiResults = ouiViewModel.lookupResults.collectAsStateWithLifecycle()
    val requestOui: (String) -> Unit = remember(ouiViewModel) { { id -> ouiViewModel.lookupManufacturer(id) } }

    // Expanded state of each nearby row, by stable row key.
    val expanded = remember { mutableStateMapOf<String, Boolean>() }
    val nearbyRows = remember(expanded, onLocateTracker, ouiResults, requestOui) {
        BleNearbyRowActions(expanded, onLocateTracker, ouiResults, requestOui)
    }

    val onEnabledChange = remember(viewModel) {
        { on: Boolean -> viewModel.setSensorEnabled(DetectionProtocol.BLUETOOTH_LE, on); Unit }
    }
    val state = model.state
    val openAllBle: (() -> Unit)? = remember(viewModel, onOpenDetections) {
        onOpenDetections?.let { open ->
            {
                viewModel._uiState.update { it.copy(filterProtocols = setOf(DetectionProtocol.BLUETOOTH_LE)) }
                open()
            }
        }
    }
    // Hardware card (ESP32 boards): the screen collects only whether it shows; the card collects the rest.
    val hardwareVisible = rememberSensorHardwareVisible(viewModel.hardwareState)

    SensorScreen(
        title = "Bluetooth LE",
        onNavigateBack = onNavigateBack,
        status = bleHeaderStatus(state.bleStatus, state.isScanning),
        enabled = enabledMap[DetectionProtocol.BLUETOOTH_LE],
        onEnabledChange = onEnabledChange,
        hue = DetectionProtocol.BLUETOOTH_LE.toColor()
    ) {
        bleBanners(model = model, onOpenDetection = onOpenDetection)
        sensorHardwareSection(
            visible = hardwareVisible,
            hardware = viewModel.hardwareState,
            initial = viewModel.hardwareState.value,
            radio = SensorHardwareRadio.BLE
        )
        bleTrackers(model = model, advanced = advanced, onOpenDetection = onOpenDetection, actions = nearbyRows)
        bleBugsAndTools(model = model, advanced = advanced, onOpenDetection = onOpenDetection)
        bleAllDetectionsLink(shown = state.bleDetections24h.size, total = bleTotal24h, onOpenAll = openAllBle)
        sensorSection(key = "stats", contentType = "ble-stats") { BleStatsCard(model = model, settings = settings) }
        if (advanced) {
            sensorSection(key = "history", contentType = "ble-history") { BleHistoryCard(state = state) }
            bleNearbyPreview(model = model, onOpenNearby = onOpenNearby, actions = nearbyRows)
        } else {
            sensorSection(key = "nearby-link", contentType = "ble-link") {
                SensorLinkRow(
                    icon = Icons.Filled.BluetoothSearching,
                    title = "All Bluetooth devices",
                    subtitle = "See every device around you in Nearby",
                    trailing = model.nearbyTotal.toString(),
                    onClick = onOpenNearby,
                    modifier = Modifier.clickActionLabel(label = "Open Nearby", onClick = onOpenNearby)
                )
            }
        }
        sensorSection(key = "explainer", contentType = "ble-explainer") { BleExplainerCard(settings = settings) }
        sensorSection(key = "technical", contentType = "ble-technical") {
            BleTechnicalDetailsSection(model = model, settings = settings)
        }
        sensorSection(key = "diagnostics", contentType = "ble-diagnostics") {
            BleDiagnosticsSection(viewModel = viewModel, bleStatus = state.bleStatus)
        }
    }
}

/** Screen-level callbacks and state shared by every NearbyDeviceRow, so no row allocates its own. */
@Stable
private class BleNearbyRowActions(
    val expanded: SnapshotStateMap<String, Boolean>,
    val onLocate: (LocateTarget) -> Unit,
    val ouiResults: State<Map<String, String?>>,
    val onRequestOui: (String) -> Unit
)

/** Not-scanning banner (unless Paused, which the header and stats card show) and the tracker banner. */
private fun LazyListScope.bleBanners(model: BluetoothScreenModel, onOpenDetection: (String) -> Unit) {
    val state = model.state
    if (!state.isScanning && state.bleStatus !is SubsystemStatus.Paused) {
        sensorSection(key = "not-scanning", contentType = "ble-banner") { BleNotScanningBanner() }
    }
    if (state.trackerCount24h > 0) {
        val trackerId = model.latestTrackerDetectionId
        sensorSection(key = "tracker-banner", contentType = "ble-banner") {
            val open = remember(trackerId, onOpenDetection) { trackerId?.let { id -> { onOpenDetection(id) } } }
            BleTrackerBanner(
                trackerCount = state.trackerCount24h,
                level = model.bannerLevel,
                body = model.bannerBody,
                onOpen = open
            )
        }
    }
}

/** "Trackers near you": tracker detections of the last 24 h, then seen tracker devices with locate. */
private fun LazyListScope.bleTrackers(
    model: BluetoothScreenModel,
    advanced: Boolean,
    onOpenDetection: (String) -> Unit,
    actions: BleNearbyRowActions
) {
    val count = model.trackerDetections.size
    sensorSectionHeader(
        key = "trackers-header",
        title = if (advanced) "Trackers near you ($count detections, 24 h)" else "Trackers near you"
    )
    if (model.trackerDetections.isEmpty() && model.trackerNearby.isEmpty()) {
        sensorSection(key = "trackers-empty", contentType = "ble-empty") {
            SensorEmptyState(
                icon = Icons.Filled.MyLocation,
                title = "No trackers near you",
                body = "No AirTag, Tile, SmartTag or other tracker was flagged in the last 24 hours."
            )
        }
        return
    }
    bleDetectionRows(model.trackerDetections, onOpenDetection)
    model.trackerNearby.forEach { row ->
        bleNearbyRow(rowKey = "ble-tracker-nearby:${row.key}", row = row, actions = actions)
    }
}

/** "Bugs and tools": every non-tracker BLE detection of the last 24 h (BLE spam, Flipper, body cameras...). */
private fun LazyListScope.bleBugsAndTools(
    model: BluetoothScreenModel,
    advanced: Boolean,
    onOpenDetection: (String) -> Unit
) {
    sensorSectionHeader(
        key = "bugs-header",
        title = if (advanced) {
            "Bugs and tools (${model.otherDetections.size} of " +
                "${bleDetectionCountLabel(model.state.bleDetections24h.size)} detections, 24 h)"
        } else {
            "Bugs and tools"
        }
    )
    if (model.otherDetections.isEmpty()) {
        sensorSection(key = "bugs-empty", contentType = "ble-empty") {
            SensorEmptyState(
                icon = Icons.Filled.Bluetooth,
                title = "No bugs or tools",
                body = "No hacking tool, BLE spam, body camera or covert bug was seen in the last 24 hours."
            )
        }
        return
    }
    bleDetectionRows(model.otherDetections, onOpenDetection)
}

/** One DetectionRow per detection, keyed by detection id (ids are unique across both groups). */
private fun LazyListScope.bleDetectionRows(items: List<BleDetectionItem>, onOpenDetection: (String) -> Unit) {
    items.forEach { item ->
        sensorSection(key = item.model.id, contentType = CONTENT_BLE_DETECTION) {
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
}

/** One NearbyDeviceRow (tags, raw fields in advanced mode, locate for trackers). */
private fun LazyListScope.bleNearbyRow(rowKey: String, row: NearbyDeviceRowModel, actions: BleNearbyRowActions) {
    sensorSection(key = rowKey, contentType = CONTENT_BLE_NEARBY) {
        val expanded = actions.expanded
        val toggle = remember(rowKey, expanded) { { expanded[rowKey] = expanded[rowKey] != true } }
        NearbyDeviceRow(
            row = row,
            expanded = expanded[rowKey] == true,
            onToggleExpanded = toggle,
            onLocate = actions.onLocate,
            ouiResults = actions.ouiResults,
            onRequestOui = actions.onRequestOui
        )
    }
}

/** Advanced: "Nearby devices", the first [BLE_NEARBY_PREVIEW] seen devices, then a link to Nearby. */
private fun LazyListScope.bleNearbyPreview(
    model: BluetoothScreenModel,
    onOpenNearby: () -> Unit,
    actions: BleNearbyRowActions
) {
    sensorSectionHeader(
        key = "nearby-header",
        title = "Nearby devices (${model.nearbyTotal})",
        action = "See all in Nearby" to onOpenNearby
    )
    if (model.nearbyPreview.isEmpty()) {
        sensorSection(key = "nearby-empty", contentType = "ble-empty") {
            SensorEmptyState(
                icon = Icons.Filled.BluetoothSearching,
                title = if (model.state.isScanning) "Scanning..." else "No devices seen yet",
                body = "Bluetooth devices around you appear here, newest first."
            )
        }
        return
    }
    model.nearbyPreview.forEach { row -> bleNearbyRow(rowKey = "ble-nearby:${row.key}", row = row, actions = actions) }
    if (model.nearbyTotal > model.nearbyPreview.size) {
        sensorSection(key = "nearby-see-all", contentType = "ble-link") {
            SensorLinkRow(
                icon = Icons.Filled.BluetoothSearching,
                title = "See all in Nearby",
                subtitle = "${model.nearbyTotal - model.nearbyPreview.size} more Bluetooth devices",
                trailing = model.nearbyTotal.toString(),
                onClick = onOpenNearby,
                modifier = Modifier.clickActionLabel(label = "Open Nearby", onClick = onOpenNearby)
            )
        }
    }
}

/** Uncapped number of BLUETOOTH_LE detections last seen in the last 24 h (same rule as toBluetoothSensorUiState). */
private fun countBleDetections24h(state: MainUiState, now: Long): Int {
    val cutoff = now - 24 * SENSOR_HOUR_MS
    return state.detections.count { it.protocol == DetectionProtocol.BLUETOOTH_LE && it.lastSeenAt() >= cutoff }
}

/**
 * "All Bluetooth detections": shown when the 24 h list was cut to [BLE_DETECTIONS_24H_CAP] (or the uncapped count is
 * above the rows shown). Opens Detections filtered to Bluetooth LE.
 */
private fun LazyListScope.bleAllDetectionsLink(shown: Int, total: Int, onOpenAll: (() -> Unit)?) {
    if (onOpenAll == null) return
    if (shown < BLE_DETECTIONS_24H_CAP && total <= shown) return
    val more = (total - shown).coerceAtLeast(0)
    sensorSection(key = "ble-all-detections", contentType = "ble-link") {
        SensorLinkRow(
            icon = Icons.AutoMirrored.Filled.List,
            title = "All Bluetooth detections",
            subtitle = if (more > 0) "$more more in Detections" else "See every Bluetooth detection in Detections",
            trailing = maxOf(total, shown).toString(),
            onClick = onOpenAll,
            modifier = Modifier.clickActionLabel(label = "Open Detections", onClick = onOpenAll)
        )
    }
}
