@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.flockyou.config.OemFeatureFlags
import com.flockyou.locate.LocateTarget
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.CountSegment
import com.flockyou.ui.components.CountSegmentedRow
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.OuiLookupViewModel
import com.flockyou.ui.components.QuietTrackersHiddenRow
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.countContentDescription
import com.flockyou.ui.navigation.Route
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val SEG_BLE = "ble"
private const val SEG_WIFI = "wifi"
private const val SEG_CELL = "cell"
private const val SEG_ZIGBEE = "zigbee"

/** Alpha of a quieted tracker row drawn while "Show" is on (advanced mode). */
private const val QUIETED_ROW_ALPHA = 0.6f

/**
 * Spoken state of the "Hold list" switch: "Off, list is live", "On, list is held" or
 * "On, list is held, 3 new rows". Pure.
 */
internal fun holdListStateText(held: Boolean, newCount: Int): String = when {
    !held -> "Off, list is live"
    newCount > 0 -> "On, list is held, ${countContentDescription(newCount, "new row", "new rows")}"
    else -> "On, list is held"
}

/** Spoken label of the "N new" chip that resumes the live list: "Resume live list, 3 new rows". Pure. */
internal fun nearbyNewRowsDescription(newCount: Int): String =
    "Resume live list, ${countContentDescription(newCount, "new row", "new rows")}"

/**
 * Nearby (bottom-bar tab; design docs/ui-rework/designs/Nearby.dc.html): live Bluetooth / Wi-Fi /
 * Cell lists in first-seen order with a "Hold list" freeze. The GNSS, Audio and Sat segments moved
 * to the Satellite and Ultrasonic sensor screens; in advanced mode a link row above the list points
 * there.
 *
 * Quiet trackers: rows of a brand switched to quiet are hidden unless a detection of the same address
 * keeps them loud (see [nearbyQuietResult]); the affected list starts with a [QuietTrackersHiddenRow]
 * (count + Show). With ESP32 sniffer support a "Zigbee / Thread" segment lists the 802.15.4 devices
 * heard ([ZigbeeDeviceList]).
 *
 * @param onNavigateBack shows a back arrow when not null (null as a tab)
 * @param onNavigate opens another destination (the sensor screens the old segments moved to)
 */
@Composable
fun NearbyDevicesScreen(
    viewModel: MainViewModel = hiltViewModel(),
    onNavigateBack: (() -> Unit)? = null,
    onLocateTracker: (LocateTarget) -> Unit = {},
    modifier: Modifier = Modifier,
    onNavigate: (Route) -> Unit = {}
) {
    // Only the Nearby slice, sampled to 1 Hz by the ViewModel, and the own-device keys for "Yours".
    val state by viewModel.nearbyState.collectAsStateWithLifecycle()
    val ownKeys by viewModel.ownDeviceKeys.collectAsStateWithLifecycle()
    val advanced = LocalAdvancedMode.current

    // One OUI view model per screen (never per row); rows read the results lazily.
    val ouiViewModel = hiltViewModel<OuiLookupViewModel>()
    val ouiResults = ouiViewModel.lookupResults.collectAsStateWithLifecycle()
    val requestOui: (String) -> Unit = remember(ouiViewModel) { { id -> ouiViewModel.lookupManufacturer(id) } }

    // Ordering, keying, tags and counts, derived off the main thread (Dispatchers.Default) once
    // per 1 Hz tick, never in composition. The first frame is derived once synchronously so rows
    // and counts are never blank on entry.
    val initialRows = remember { state.toNearbyRows(ownKeys) }
    val snapshot = state
    val keys = ownKeys
    val liveRows by produceState(initialValue = initialRows, snapshot, keys) {
        value = withContext(Dispatchers.Default) { snapshot.toNearbyRows(keys) }
    }

    // Arrival time of the last nearbyState change, for "updated X s ago".
    val lastUpdate = remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(snapshot) { lastUpdate.longValue = System.currentTimeMillis() }

    // Hold list: a frozen snapshot of the rows; the live rows keep updating underneath.
    var held by rememberSaveable { mutableStateOf(false) }
    var heldRows by remember { mutableStateOf<NearbyRows?>(null) }
    LaunchedEffect(held) {
        // Re-take the snapshot after recreation (the flag is saved, the rows are not)
        if (held && heldRows == null) heldRows = liveRows
        if (!held) heldRows = null
    }
    val rows = heldOrLive(held, heldRows, liveRows)
    val frozen = heldRows
    val live = liveRows

    // Quiet trackers (QuietTrackerPolicy via MainViewModelQuietTrackers.kt): quieted tracker rows
    // are removed (or marked, while shown) off the main thread; the hidden row offers "Show".
    val quietInputsFlow = remember(viewModel) { viewModel.nearbyQuietInputsFlow() }
    val initialQuietInputs = remember(viewModel) { viewModel.uiState.value.nearbyQuietInputs() }
    val quietInputs by quietInputsFlow.collectAsStateWithLifecycle(initialValue = initialQuietInputs)

    // "N new" counts only rows the list would show (hidden quiet trackers are not new rows)
    val newCount by produceState(0, frozen, live, quietInputs) {
        value = if (frozen == null) {
            0
        } else {
            withContext(Dispatchers.Default) {
                countNewRows(frozen.withoutQuietedTrackers(quietInputs), live.withoutQuietedTrackers(quietInputs))
            }
        }
    }
    val initialQuietView = remember { nearbyQuietView(rows, initialQuietInputs) }
    val quietView by produceState(initialValue = initialQuietView, rows, quietInputs) {
        value = withContext(Dispatchers.Default) { nearbyQuietView(rows, quietInputs) }
    }
    val toggleQuiet: () -> Unit = remember(viewModel) { { viewModel.toggleShowQuietedTrackers() } }

    // Zigbee / Thread devices from the ESP32 sniffer (only collected in builds that have it)
    val zigbee = rememberZigbeeSnapshot(viewModel)

    // Expanded state of each device row, by stable row key; survives scrolling and segment switches.
    val expandedDevices = remember { mutableStateMapOf<String, Boolean>() }
    var showClearConfirm by remember { mutableStateOf(false) }

    val segments = buildList {
        add(CountSegment(SEG_BLE, "Bluetooth", quietView.ble.rows.size, countSingular = "device", countPlural = "devices"))
        add(CountSegment(SEG_WIFI, "Wi-Fi", quietView.wifi.rows.size, countSingular = "network", countPlural = "networks"))
        add(CountSegment(SEG_CELL, "Cell", state.seenCellTowers.size, countSingular = "tower", countPlural = "towers"))
        if (OemFeatureFlags.ESP32_SNIFFER_ENABLED && zigbee.offered) {
            add(CountSegment(SEG_ZIGBEE, "Zigbee / Thread", maxOf(zigbee.totalCount, zigbee.keys.size), countSingular = "device", countPlural = "devices"))
        }
    }
    var selectedSegment by rememberSaveable { mutableStateOf(SEG_BLE) }
    // A key saved before the GNSS / Audio / Sat segments moved to the sensor screens (or any key that
    // is no longer offered) falls back to Bluetooth.
    val segment = if (segments.any { it.key == selectedSegment }) selectedSegment else SEG_BLE

    Scaffold(
        modifier = modifier,
        topBar = {
            FlockTopBar(
                title = "Nearby",
                onBack = onNavigateBack,
                subtitle = {
                    NearbyLiveSubtitle(
                        isScanning = state.isScanning,
                        held = held,
                        // Quieted trackers that are hidden are not counted (their row says how many)
                        deviceCount = quietView.ble.rows.size + quietView.wifi.rows.size + rows.cellTowerCount,
                        lastUpdate = lastUpdate
                    )
                },
                actions = {
                    val holdState = holdListStateText(held, newCount)
                    FilterChip(
                        selected = held,
                        onClick = {
                            if (!held) heldRows = liveRows
                            held = !held
                        },
                        // Spoken as a switch with its state and the new-row count; outer semantics
                        // win over the chip's own role.
                        modifier = Modifier.semantics {
                            role = Role.Switch
                            toggleableState = ToggleableState(held)
                            stateDescription = holdState
                        },
                        label = { Text("Hold list") },
                        leadingIcon = {
                            Icon(
                                imageVector = if (held) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(FlockTheme.sizes.iconXs)
                            )
                        }
                    )
                    IconButton(onClick = { showClearConfirm = true }) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = "Clear nearby devices")
                    }
                }
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = FlockTheme.spacing.lg),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (held && newCount > 0) {
                        AssistChip(
                            onClick = { held = false },
                            label = { Text("$newCount new") },
                            modifier = Modifier.semantics { contentDescription = nearbyNewRowsDescription(newCount) },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(FlockTheme.sizes.iconXs)
                                )
                            }
                        )
                    }
                }
                CountSegmentedRow(
                    segments = segments,
                    selectedKey = segment,
                    onSelect = { selectedSegment = it }
                )
            }
            Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))

            if (!state.isScanning) NotScanningBanner()

            if (advanced) {
                MovedSegmentLinks(onNavigate = onNavigate)
            }

            when (segment) {
                SEG_BLE, SEG_WIFI -> {
                    val isBle = segment == SEG_BLE
                    DeviceList(
                        isBle = isBle,
                        quiet = if (isBle) quietView.ble else quietView.wifi,
                        quietShowing = quietView.showing,
                        onToggleQuiet = toggleQuiet,
                        namedCount = if (isBle) rows.bleNamedCount else rows.wifiNamedCount,
                        knownMfrCount = if (isBle) rows.bleKnownMfrCount else rows.wifiKnownMfrCount,
                        isScanning = state.isScanning,
                        expandedDevices = expandedDevices,
                        onLocateTracker = onLocateTracker,
                        ouiResults = ouiResults,
                        onRequestOui = requestOui
                    )
                }
                SEG_CELL -> CellularStatusContent(
                    cellStatus = state.cellStatus,
                    cellularStatus = state.cellularStatus,
                    seenCellTowers = state.seenCellTowers,
                    cellularAnomalies = state.cellularAnomalies,
                    isScanning = state.isScanning,
                    onClearCellularHistory = { viewModel.clearCellularHistory() },
                    onNavigate = onNavigate
                )
                SEG_ZIGBEE -> ZigbeeDeviceList(snapshot = zigbee)
            }
        }
    }

    if (showClearConfirm) {
        ConfirmDialog(
            title = "Clear nearby devices?",
            message = "This clears the Bluetooth and Wi-Fi devices seen so far. They reappear when they are scanned again.",
            confirmLabel = "Clear",
            onConfirm = {
                showClearConfirm = false
                viewModel.clearSeenDevices()
            },
            onDismiss = { showClearConfirm = false },
            destructive = true,
            icon = Icons.Default.DeleteSweep
        )
    }
}

/**
 * "Live · 67 devices · updated 2 s ago". Only this text reads the clock: it ticks once per second
 * while the screen is at least STARTED, without recomposing the rows.
 */
@Composable
private fun NearbyLiveSubtitle(
    isScanning: Boolean,
    held: Boolean,
    deviceCount: Int,
    lastUpdate: State<Long>,
    modifier: Modifier = Modifier
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now by produceState(System.currentTimeMillis(), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = System.currentTimeMillis()
                delay(1_000)
            }
        }
    }
    val ago = ((now - lastUpdate.value) / 1_000).coerceAtLeast(0)
    val status = when {
        held -> "Held"
        isScanning -> "Live"
        else -> "Not scanning"
    }
    val devices = if (deviceCount == 1) "1 device" else "$deviceCount devices"
    Text(
        text = "$status · $devices · updated $ago s ago",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
    )
}

/**
 * Advanced mode: one link row per segment that moved off Nearby. Ultrasonic is offered only when
 * the build includes it (OEM feature flag).
 */
@Composable
private fun MovedSegmentLinks(onNavigate: (Route) -> Unit) {
    Column(modifier = Modifier.padding(horizontal = FlockTheme.spacing.lg)) {
        MovedSegmentLink(
            icon = Icons.Default.SatelliteAlt,
            text = "GNSS and satellite moved to the Satellite sensor",
            onClick = { onNavigate(Route.SatelliteDetection) }
        )
        if (OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED) {
            MovedSegmentLink(
                icon = Icons.Default.GraphicEq,
                text = "Ultrasonic moved to the Ultrasonic sensor",
                onClick = { onNavigate(Route.UltrasonicDetection) }
            )
        }
    }
}

@Composable
private fun MovedSegmentLink(icon: ImageVector, text: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = FlockTheme.sizes.touchTarget)
            .clickable(role = Role.Button, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(FlockTheme.sizes.iconSm)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f)
        )
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(FlockTheme.sizes.iconSm)
        )
    }
}

@Composable
private fun NotScanningBanner() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.tertiaryContainer
    ) {
        Row(
            modifier = Modifier
                .padding(FlockTheme.spacing.md)
                .semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.size(FlockTheme.sizes.iconSm)
            )
            Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
            Text(
                text = "Start scanning to discover nearby devices",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer
            )
        }
    }
}

@Composable
private fun DeviceList(
    isBle: Boolean,
    quiet: NearbyQuietResult,
    quietShowing: Boolean,
    onToggleQuiet: () -> Unit,
    namedCount: Int,
    knownMfrCount: Int,
    isScanning: Boolean,
    expandedDevices: MutableMap<String, Boolean>,
    onLocateTracker: (LocateTarget) -> Unit,
    ouiResults: State<Map<String, String?>>,
    onRequestOui: (String) -> Unit
) {
    val deviceRows = quiet.rows
    val advanced = LocalAdvancedMode.current
    // Rows hidden by the quiet-tracker switches keep the list (and its "Show" row) on screen
    if (deviceRows.isEmpty() && quiet.hiddenCount == 0) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(FlockTheme.spacing.xxl),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = if (isBle) Icons.Default.Bluetooth else Icons.Default.Wifi,
                    contentDescription = null,
                    modifier = Modifier.size(FlockTheme.sizes.iconXl),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(FlockTheme.spacing.lg))
                Text(
                    text = if (isScanning) "Scanning..." else "No devices seen yet",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "Devices that don't match surveillance patterns will appear here",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        return
    }

    val keyPrefix = if (isBle) "ble:" else "wifi:"
    LazyColumn(
        contentPadding = PaddingValues(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.sm),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        if (quiet.hiddenCount > 0) {
            item(key = "quiet_trackers", contentType = "quiet_trackers") {
                QuietTrackersHiddenRow(
                    count = quiet.hiddenCount,
                    showing = quietShowing,
                    onToggle = onToggleQuiet,
                    // "Double-tap to show quiet trackers" rather than the generic wording
                    modifier = Modifier.semantics {
                        onClick(label = if (quietShowing) "hide quiet trackers" else "show quiet trackers") {
                            onToggleQuiet()
                            true
                        }
                    }
                )
            }
        }

        item(key = "summary", contentType = "summary") {
            Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)) {
                val quietedPart = if (advanced && quiet.hiddenCount > 0) " · Quieted ${quiet.hiddenCount}" else ""
                Text(
                    text = "Total seen ${deviceRows.size} · With names $namedCount · Known mfr $knownMfrCount$quietedPart",
                    style = FlockTheme.typography.dataSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "Listed in the order they appeared, newest first, so rows stay put while you read.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        items(
            items = deviceRows,
            key = { keyPrefix + it.key },
            contentType = { "nearby_device" }
        ) { row ->
            val rowKey = keyPrefix + row.key
            // Advanced mode: a quieted tracker that is shown (Show on) is dimmed and tagged
            val quietedShown = advanced && row.key in quiet.quietedKeys
            Column(
                modifier = if (quietedShown) Modifier.graphicsLayer { alpha = QUIETED_ROW_ALPHA } else Modifier,
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
            ) {
                if (quietedShown) {
                    StatusChip(label = "Quieted", tone = StatusTone.INACTIVE, icon = Icons.Default.VisibilityOff)
                }
                NearbyDeviceRow(
                    row = row,
                    expanded = expandedDevices[rowKey] == true,
                    onToggleExpanded = { expandedDevices[rowKey] = expandedDevices[rowKey] != true },
                    onLocate = onLocateTracker,
                    ouiResults = ouiResults,
                    onRequestOui = onRequestOui
                )
            }
        }

        item(key = "bottom_spacer", contentType = "spacer") {
            Spacer(modifier = Modifier.height(FlockTheme.spacing.lg))
        }
    }
}
