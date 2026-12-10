@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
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
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val SEG_BLE = "ble"
private const val SEG_WIFI = "wifi"
private const val SEG_CELL = "cell"
private const val SEG_GNSS = "gnss"
private const val SEG_AUDIO = "audio"
private const val SEG_SAT = "sat"

/**
 * Nearby (bottom-bar tab; design docs/ui-rework/designs/Nearby.dc.html): live Bluetooth / Wi-Fi /
 * Cell lists in first-seen order with a "Hold list" freeze. In advanced mode the GNSS, Audio and
 * Sat content stays reachable as extra segments until Phase 3 moves it to the sensor screens.
 *
 * @param onNavigateBack shows a back arrow when not null (null as a tab)
 */
@Composable
fun NearbyDevicesScreen(
    viewModel: MainViewModel = hiltViewModel(),
    onNavigateBack: (() -> Unit)? = null,
    onLocateTracker: (LocateTarget) -> Unit = {},
    modifier: Modifier = Modifier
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
    val newCount by produceState(0, frozen, live) {
        value = if (frozen == null) 0 else withContext(Dispatchers.Default) { countNewRows(frozen, live) }
    }

    // Expanded state of each device row, by stable row key; survives scrolling and segment switches.
    val expandedDevices = remember { mutableStateMapOf<String, Boolean>() }
    var showClearConfirm by remember { mutableStateOf(false) }

    val segments = buildList {
        add(CountSegment(SEG_BLE, "Bluetooth", rows.bleRows.size))
        add(CountSegment(SEG_WIFI, "Wi-Fi", rows.wifiRows.size))
        add(CountSegment(SEG_CELL, "Cell", state.seenCellTowers.size))
        if (advanced) {
            add(CountSegment(SEG_GNSS, "GNSS", state.gnssSatellites.size))
            if (OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED) {
                add(CountSegment(SEG_AUDIO, "Audio", state.ultrasonicBeacons.size))
            }
            add(CountSegment(SEG_SAT, "Sat", state.satelliteAnomalies.size))
        }
    }
    var selectedSegment by rememberSaveable { mutableStateOf(SEG_BLE) }
    // An advanced-only segment falls back to Bluetooth when advanced mode is switched off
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
                        deviceCount = rows.deviceCount,
                        lastUpdate = lastUpdate
                    )
                },
                actions = {
                    FilterChip(
                        selected = held,
                        onClick = {
                            if (!held) heldRows = liveRows
                            held = !held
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

            when (segment) {
                SEG_BLE, SEG_WIFI -> {
                    val isBle = segment == SEG_BLE
                    DeviceList(
                        isBle = isBle,
                        deviceRows = if (isBle) rows.bleRows else rows.wifiRows,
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
                    onClearCellularHistory = { viewModel.clearCellularHistory() }
                )
                SEG_GNSS -> GnssStatusContent(
                    gnssStatus = state.gnssStatus,
                    gnssSatellites = state.gnssSatellites,
                    gnssAnomalies = state.gnssAnomalies,
                    satelliteRows = liveRows.gnssSatelliteRows,
                    gnssAnomalyRows = liveRows.gnssAnomalyRows,
                    isScanning = state.isScanning
                )
                SEG_AUDIO -> UltrasonicStatusContent(
                    ultrasonicStatus = state.ultrasonicStatus,
                    ultrasonicBeacons = state.ultrasonicBeacons,
                    ultrasonicAnomalies = state.ultrasonicAnomalies,
                    beaconRows = liveRows.beaconRows,
                    anomalyRows = liveRows.ultrasonicAnomalyRows,
                    isScanning = state.isScanning
                )
                SEG_SAT -> SatelliteStatusContent(
                    satelliteState = state.satelliteState,
                    satelliteStatus = state.satelliteStatus,
                    satelliteAnomalies = state.satelliteAnomalies,
                    satelliteAnomalyRows = liveRows.satelliteAnomalyRows,
                    isScanning = state.isScanning,
                    onClearSatelliteHistory = { viewModel.clearSatelliteHistory() }
                )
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

@Composable
private fun NotScanningBanner() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.tertiaryContainer
    ) {
        Row(
            modifier = Modifier.padding(FlockTheme.spacing.md),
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
    deviceRows: List<NearbyDeviceRowModel>,
    namedCount: Int,
    knownMfrCount: Int,
    isScanning: Boolean,
    expandedDevices: MutableMap<String, Boolean>,
    onLocateTracker: (LocateTarget) -> Unit,
    ouiResults: State<Map<String, String?>>,
    onRequestOui: (String) -> Unit
) {
    if (deviceRows.isEmpty()) {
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
        item(key = "summary", contentType = "summary") {
            Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)) {
                Text(
                    text = "Total seen ${deviceRows.size} · With names $namedCount · Known mfr $knownMfrCount",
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
            NearbyDeviceRow(
                row = row,
                expanded = expandedDevices[rowKey] == true,
                onToggleExpanded = { expandedDevices[rowKey] = expandedDevices[rowKey] != true },
                onLocate = onLocateTracker,
                ouiResults = ouiResults,
                onRequestOui = onRequestOui
            )
        }

        item(key = "bottom_spacer", contentType = "spacer") {
            Spacer(modifier = Modifier.height(FlockTheme.spacing.lg))
        }
    }
}
