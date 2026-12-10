package com.flockyou.ui.screens

import com.flockyou.ui.theme.FlockTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.CellularMonitor
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.PrivateMapGate
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.createPrivateMapView
import com.flockyou.ui.components.toColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import java.util.Calendar
import java.util.Locale

private typealias Tower = CellularMonitor.SeenCellTower
private typealias CellEvent = CellularMonitor.CellularEvent

/** Search input settles for this long before the lists are filtered again. */
private const val SEARCH_DEBOUNCE_MS = 150L

/** Filtered, de-duplicated timeline content; computed off the main thread. */
private data class TimelineFilterResult(
    val events: List<CellEvent>,
    val towers: List<Tower>,
    /** The subset of [towers] with a recorded position, for the map. */
    val locatedTowers: List<Tower>
)

/**
 * Timeline view of cellular network events and seen cell towers: searchable by cell metadata
 * (cell id, MCC/MNC, LAC/TAC, operator, network type, event title) and with a map of the tower
 * positions (map builds only, tiles through [PrivateMapGate]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CellularTimelineScreen(
    events: List<CellularMonitor.CellularEvent>,
    seenTowers: List<CellularMonitor.SeenCellTower>,
    cellStatus: CellularMonitor.CellStatus?,
    onClearHistory: () -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = remember {
        buildList {
            add("Timeline")
            add("Seen Towers")
            if (OemFeatureFlags.MAP_ENABLED) add("Map")
        }
    }
    var showClearConfirm by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }

    // Search and de-duplication run on Dispatchers.Default, never in composition.
    // Null until the first result is ready, so no "no matches" state flashes on open.
    val filtered by produceState<TimelineFilterResult?>(initialValue = null, events, seenTowers, query) {
        if (query.isNotBlank()) delay(SEARCH_DEBOUNCE_MS)
        value = withContext(Dispatchers.Default) { filterTimeline(events, seenTowers, query) }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            icon = { Icon(Icons.Default.DeleteSweep, contentDescription = null) },
            title = { Text("Clear cellular history?") },
            text = {
                Text(
                    "This removes the cellular event timeline, recorded cellular anomalies and the " +
                        "list of seen cell towers. " +
                        "Towers will have to be learned again before they are trusted. This cannot be undone."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showClearConfirm = false
                    onClearHistory()
                }) {
                    Text("Clear", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text("Cancel") }
            }
        )
    }

    Column(modifier = modifier.fillMaxSize()) {
        CellularStatusHeader(cellStatus)

        TabRow(selectedTabIndex = selectedTab.coerceIn(0, tabs.lastIndex), modifier = Modifier.fillMaxWidth()) {
            tabs.forEachIndexed { index, title ->
                val result = filtered
                val count = when (index) {
                    0 -> (result?.events?.size ?: events.size) to events.size
                    1 -> (result?.towers?.size ?: seenTowers.size) to seenTowers.size
                    else -> (result?.locatedTowers?.size ?: 0) to seenTowers.size
                }
                Tab(
                    selected = selectedTab == index,
                    onClick = { selectedTab = index },
                    text = {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(title)
                            if (count.second > 0) {
                                Badge {
                                    Text(if (query.isBlank()) "${count.first}" else "${count.first}/${count.second}")
                                }
                            }
                        }
                    }
                )
            }
        }

        // Search + toolbar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                placeholder = { Text("Search cell id, MCC/MNC, LAC/TAC, operator…") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear search")
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search)
            )
            IconButton(onClick = { showClearConfirm = true }) {
                Icon(Icons.Default.DeleteSweep, contentDescription = "Clear history")
            }
        }

        val result = filtered
        when {
            result == null -> Box(Modifier.fillMaxSize())
            selectedTab == 0 -> TimelineContent(result.events, hasAny = events.isNotEmpty())
            selectedTab == 1 -> SeenTowersContent(result.towers, hasAny = seenTowers.isNotEmpty())
            else -> TowerMapContent(result.locatedTowers, totalTowers = result.towers.size)
        }
    }
}

/**
 * De-duplicates [events] / [towers] (keeping order) and keeps the entries matching [query].
 * An event also matches through the metadata of its tower (MCC/MNC, LAC/TAC, operator).
 * Blocking; call off the main thread.
 */
private fun filterTimeline(events: List<CellEvent>, towers: List<Tower>, query: String): TimelineFilterResult {
    val uniqueEvents = events.distinctBy { it.id }
    val uniqueTowers = towers.distinctBy { timelineTowerKey(it) }
    val terms = query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
    val matchedTowers: List<Tower>
    val matchedEvents: List<CellEvent>
    if (terms.isEmpty()) {
        matchedTowers = uniqueTowers
        matchedEvents = uniqueEvents
    } else {
        val towerText = HashMap<String, String>(uniqueTowers.size * 2)
        uniqueTowers.forEach { tower ->
            val text = towerSearchText(tower)
            towerText[tower.cellId] = towerText[tower.cellId]?.let { "$it $text" } ?: text
        }
        fun matches(text: String) = terms.all { text.contains(it) }
        matchedTowers = uniqueTowers.filter { matches(towerSearchText(it)) }
        matchedEvents = uniqueEvents.filter { event ->
            val text = listOfNotNull(
                event.title, event.description, event.type.displayName, event.type.name,
                event.cellId, event.networkType, event.signalStrength?.toString(),
                event.threatLevel.displayName, event.cellId?.let { towerText[it] }
            ).joinToString(" ").lowercase(Locale.ROOT)
            matches(text)
        }
    }
    return TimelineFilterResult(
        events = matchedEvents,
        towers = matchedTowers,
        locatedTowers = matchedTowers.filter { it.latitude != null && it.longitude != null }
    )
}

private fun towerSearchText(t: Tower): String = listOfNotNull(
    t.cellId, t.mcc, t.mnc, if (t.mcc != null && t.mnc != null) "${t.mcc}-${t.mnc}" else null,
    t.lac?.let { "lac $it $it" }, t.tac?.let { "tac $it $it" }, t.operator, t.networkType,
    t.networkGeneration, if (t.isTrusted) "trusted" else "untrusted learning"
).joinToString(" ").lowercase(Locale.ROOT)

@Composable
private fun EmptyState(icon: ImageVector, title: String, message: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(64.dp), tint = MaterialTheme.colorScheme.outline)
            Text(text = title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.outline)
            Text(text = message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.outline)
        }
    }
}

@Composable
private fun TimelineContent(events: List<CellEvent>, hasAny: Boolean) {
    when {
        !hasAny -> EmptyState(
            Icons.Default.Timeline, "No cellular events yet",
            "Events will appear here as cell tower changes occur"
        )
        events.isEmpty() -> EmptyState(Icons.Default.SearchOff, "No matching events", "Try a different search")
        else -> LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            items(items = events, key = { "event-${it.id}" }, contentType = { "event" }) { event ->
                TimelineEventItem(event = event)
            }
        }
    }
}

@Composable
private fun SeenTowersContent(towers: List<Tower>, hasAny: Boolean) {
    when {
        !hasAny -> EmptyState(
            Icons.Default.CellTower, "No cell towers seen yet",
            "Cell towers will appear here as your device connects to them"
        )
        towers.isEmpty() -> EmptyState(Icons.Default.SearchOff, "No matching towers", "Try a different search")
        else -> LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // cellId alone is not unique across networks; key on the full tower identity.
            items(items = towers, key = { "tower-${timelineTowerKey(it)}" }, contentType = { "tower" }) { tower ->
                SeenTowerItem(tower = tower)
            }
        }
    }
}

/** Marker bookkeeping of the tower map; lives as long as its MapView. */
private class TowerMapState {
    var shown: List<Tower>? = null
    var fittedKeys: Set<String> = emptySet()
}

/** OSMDroid map of the (filtered) towers that have a recorded position. */
@Composable
private fun TowerMapContent(located: List<Tower>, totalTowers: Int) {
    if (located.isEmpty()) {
        EmptyState(
            Icons.Default.LocationOff, "No tower positions",
            if (totalTowers == 0) "No matching towers" else "None of the $totalTowers towers has a recorded position yet"
        )
        return
    }
    val trustedArgb = FlockTheme.colors.statusActive.toArgb()
    val otherArgb = MaterialTheme.colorScheme.primary.toArgb()
    val outlineArgb = FlockTheme.colors.mapMarkerOutline.toArgb()
    Column(modifier = Modifier.fillMaxSize()) {
        if (located.size < totalTowers) {
            Text(
                text = "${located.size} of $totalTowers towers have a recorded position",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp)
                .clip(RoundedCornerShape(12.dp))
        ) {
            PrivateMapGate(modifier = Modifier.fillMaxSize()) { client ->
                key(client, trustedArgb, otherArgb, outlineArgb) {
                    val state = remember { TowerMapState() }
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            createPrivateMapView(ctx, client, DETAIL_SHEET_TILE_SOURCE).apply {
                                setMultiTouchControls(true)
                                controller.setZoom(3.0)
                            }
                        },
                        update = { map ->
                            if (state.shown !== located) {
                                state.shown = located
                                renderTowerMarkers(map, located, state, trustedArgb, otherArgb, outlineArgb)
                            }
                        },
                        onRelease = { map -> map.onDetach() }
                    )
                }
            }
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp),
                shape = RoundedCornerShape(4.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = FlockTheme.opacity.scrim)
            ) {
                Text(
                    text = "© OpenStreetMap",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** Replaces the tower markers on [map]; re-fits the view only when the set of towers changed. */
private fun renderTowerMarkers(
    map: MapView,
    towers: List<Tower>,
    state: TowerMapState,
    trustedArgb: Int,
    otherArgb: Int,
    outlineArgb: Int
) {
    map.overlays.filterIsInstance<Marker>().forEach { it.closeInfoWindow() }
    map.overlays.removeAll { it is Marker }
    val points = ArrayList<GeoPoint>(towers.size)
    towers.forEach { tower ->
        val point = GeoPoint(tower.latitude ?: return@forEach, tower.longitude ?: return@forEach)
        points.add(point)
        map.overlays.add(Marker(map).apply {
            position = point
            title = "Cell ${tower.cellId}" + if (tower.isTrusted) " (trusted)" else ""
            snippet = listOfNotNull(
                tower.operator, tower.networkType,
                if (tower.mcc != null && tower.mnc != null) "MCC/MNC ${tower.mcc}-${tower.mnc}" else null,
                tower.lac?.let { "LAC $it" }, tower.tac?.let { "TAC $it" },
                "Seen ${tower.seenCount}x", coordinatesText(point.latitude, point.longitude)
            ).joinToString("\n")
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            icon = createDetailMapMarkerDrawable(if (tower.isTrusted) trustedArgb else otherArgb, outlineArgb)
        })
    }
    val keys = towers.mapTo(HashSet()) { timelineTowerKey(it) }
    if (keys != state.fittedKeys && points.isNotEmpty()) {
        state.fittedKeys = keys
        if (points.size == 1) {
            map.controller.setZoom(15.0)
            map.controller.setCenter(points.first())
        } else {
            val box = BoundingBox.fromGeoPoints(points)
            map.post { map.zoomToBoundingBox(box.increaseByScale(1.3f), false, 48) }
        }
    }
    map.invalidate()
}

@Composable
private fun LabeledValue(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    mono: Boolean = false,
    bold: Boolean = false,
    alignEnd: Boolean = false
) {
    Column(modifier = modifier, horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start) {
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = if (mono) FontFamily.Monospace else null,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium
        )
    }
}

@Composable
private fun SeenTowerItem(tower: Tower) {
    val advanced = LocalAdvancedMode.current
    val isToday = remember(tower.lastSeen) { isSameDayAsToday(tower.lastSeen) }
    val pattern = if (isToday) TIME_PATTERN else FULL_DATE_PATTERN
    val lastSeenString = remember(tower.lastSeen, pattern) { UiTimeFormat.format(tower.lastSeen, pattern) }
    val firstSeenString = remember(tower.firstSeen, pattern) { UiTimeFormat.format(tower.firstSeen, pattern) }
    val generationColor = when (tower.networkGeneration) {
        "5G" -> FlockTheme.colors.network5G
        "4G" -> FlockTheme.colors.network4G
        "3G" -> FlockTheme.colors.network3G
        else -> FlockTheme.colors.statusError
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (tower.isTrusted) {
                FlockTheme.colors.statusActive.copy(alpha = 0.1f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            }
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            // Header row with cell ID and trust status
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.CellTower,
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                        tint = if (tower.isTrusted) FlockTheme.colors.statusActive else MaterialTheme.colorScheme.primary
                    )
                    Column {
                        Text(
                            text = "Cell ${tower.cellId}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            text = tower.operator ?: "Unknown Operator",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (tower.isTrusted) {
                    StatusPill(Icons.Default.VerifiedUser, "Trusted", FlockTheme.colors.statusActive)
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                LabeledValue("Network", tower.networkType)
                Column {
                    Text(text = "Generation", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                    Surface(shape = RoundedCornerShape(4.dp), color = generationColor.copy(alpha = 0.2f)) {
                        Text(
                            text = tower.networkGeneration,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                            color = generationColor,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
                if (tower.mcc != null && tower.mnc != null) {
                    LabeledValue("MCC/MNC", "${tower.mcc}-${tower.mnc}", mono = true)
                }
                // Advanced mode: list rows also show RSSI
                if (advanced) LabeledValue("Last signal", "${tower.lastSignal} dBm", mono = true)
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                LabeledValue("Signal Range", "${tower.minSignal} to ${tower.maxSignal} dBm", mono = true)
                LabeledValue("Seen", "${tower.seenCount}x", bold = true, alignEnd = true)
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(text = "First: $firstSeenString", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                Text(text = "Last: $lastSeenString", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
            }

            // Advanced only: every tower field, incl. LAC/TAC and the recorded position.
            TechnicalDetailsSection(visibleInSimpleMode = false, modifier = Modifier.padding(top = 8.dp)) {
                KeyValueRow("Cell ID", tower.cellId)
                KeyValueRow("LAC", tower.lac?.toString())
                KeyValueRow("TAC", tower.tac?.toString())
                KeyValueRow("MCC", tower.mcc)
                KeyValueRow("MNC", tower.mnc)
                KeyValueRow("Latitude", tower.latitude?.let { "%.6f".format(Locale.US, it) })
                KeyValueRow("Longitude", tower.longitude?.let { "%.6f".format(Locale.US, it) })
                KeyValueRow("Last signal", "${tower.lastSignal} dBm")
                KeyValueRow("Trusted", tower.isTrusted.toString())
                RawFieldsSection(
                    obj = tower,
                    excludeKeys = setOf("cellId", "lac", "tac", "mcc", "mnc", "latitude", "longitude", "lastSignal", "isTrusted")
                )
            }
        }
    }
}

@Composable
private fun StatusPill(icon: ImageVector, text: String, color: Color) {
    Surface(shape = RoundedCornerShape(12.dp), color = color.copy(alpha = 0.2f)) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp), tint = color)
            Text(text = text, style = MaterialTheme.typography.labelSmall, color = color, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun CellularStatusHeader(cellStatus: CellularMonitor.CellStatus?) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
        )
    ) {
        if (cellStatus == null) {
            Box(modifier = Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                Text(
                    text = "Cellular monitoring not active",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.outline
                )
            }
            return@Card
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SignalBarsIcon(cellStatus.signalBars)
                Column {
                    Text(
                        text = cellStatus.operator ?: "Unknown Operator",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = cellStatus.networkType,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    val (icon, label, color) = if (cellStatus.isTrustedCell) {
                        Triple(Icons.Default.VerifiedUser, "Trusted", FlockTheme.colors.statusActive)
                    } else {
                        Triple(Icons.Default.NewReleases, "Learning", MaterialTheme.colorScheme.tertiary)
                    }
                    Icon(icon, contentDescription = label, tint = color, modifier = Modifier.size(16.dp))
                    Text(text = label, style = MaterialTheme.typography.labelSmall, color = color)
                }
                Text(
                    text = "Cell: ${cellStatus.cellId}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SignalBarsIcon(bars: Int) {
    val iconVector = when (bars) {
        4 -> Icons.Default.SignalCellular4Bar
        3 -> Icons.Default.SignalCellularAlt
        2 -> Icons.Default.NetworkCell
        1 -> Icons.Default.SignalCellularConnectedNoInternet0Bar
        else -> Icons.Default.SignalCellularOff
    }
    Icon(
        iconVector,
        contentDescription = "$bars bars",
        modifier = Modifier.size(24.dp),
        tint = when (bars) {
            4 -> FlockTheme.colors.statusActive
            3 -> FlockTheme.colors.signalGood
            2 -> FlockTheme.colors.statusDisabled
            1 -> FlockTheme.colors.statusWarning
            else -> FlockTheme.colors.statusError
        }
    )
}

@Composable
private fun TimelineEventItem(event: CellEvent) {
    val timeString = remember(event.timestamp) {
        val pattern = if (isSameDayAsToday(event.timestamp)) TIME_PATTERN else FULL_DATE_PATTERN
        UiTimeFormat.format(event.timestamp, pattern)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Timeline indicator: dot + connecting line
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(40.dp)) {
            Box(
                modifier = Modifier
                    .size(if (event.isAnomaly) 14.dp else 10.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            event.isAnomaly -> event.threatLevel.toColor()
                            event.type == CellularMonitor.CellularEventType.RETURNED_TO_TRUSTED -> FlockTheme.colors.statusActive
                            event.type == CellularMonitor.CellularEventType.NEW_CELL_DISCOVERED -> MaterialTheme.colorScheme.tertiary
                            else -> MaterialTheme.colorScheme.outline
                        }
                    )
            )
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .height(40.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant)
            )
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = when {
                    event.isAnomaly -> event.threatLevel.toColor().copy(alpha = 0.1f)
                    event.type == CellularMonitor.CellularEventType.RETURNED_TO_TRUSTED ->
                        FlockTheme.colors.statusActive.copy(alpha = 0.1f)
                    else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                }
            ),
            shape = RoundedCornerShape(8.dp)
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f, fill = false),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(text = event.type.emoji, style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = event.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = if (event.isAnomaly) FontWeight.Bold else FontWeight.Medium,
                            color = if (event.isAnomaly) event.threatLevel.toColor() else MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Text(text = timeString, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                }

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = event.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (event.cellId != null || event.networkType != null || event.signalStrength != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        event.cellId?.let { DetailChip(icon = Icons.Default.CellTower, text = it) }
                        event.networkType?.let { DetailChip(icon = Icons.Default.NetworkCell, text = it) }
                        event.signalStrength?.let { DetailChip(icon = Icons.Default.SignalCellularAlt, text = "$it dBm") }
                    }
                }

                // Threat level badge for anomalies
                if (event.isAnomaly && event.threatLevel.severity > ThreatLevel.INFO.severity) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(shape = RoundedCornerShape(4.dp), color = event.threatLevel.toColor().copy(alpha = 0.2f)) {
                        Text(
                            text = "⚠️ ${event.threatLevel.displayName}",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = event.threatLevel.toColor(),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                // Advanced only: every event field, incl. its recorded position.
                TechnicalDetailsSection(visibleInSimpleMode = false, modifier = Modifier.padding(top = 8.dp)) {
                    KeyValueRow("Event ID", event.id)
                    KeyValueRow("Type", event.type.name)
                    KeyValueRow("Threat level", event.threatLevel.name)
                    KeyValueRow("Timestamp", event.timestamp.toString())
                    KeyValueRow(
                        "Position",
                        if (event.latitude != null && event.longitude != null) {
                            coordinatesText(event.latitude, event.longitude)
                        } else null
                    )
                    RawFieldsSection(
                        obj = event,
                        excludeKeys = setOf("id", "type", "threatLevel", "timestamp", "latitude", "longitude")
                    )
                }
            }
        }
    }
}

@Composable
private fun DetailChip(icon: ImageVector, text: String) {
    Surface(shape = RoundedCornerShape(4.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(12.dp), tint = MaterialTheme.colorScheme.outline)
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private const val TIME_PATTERN = "HH:mm:ss"
private const val FULL_DATE_PATTERN = "MMM dd, HH:mm:ss"

private fun coordinatesText(latitude: Double, longitude: Double): String =
    "%.6f, %.6f".format(Locale.US, latitude, longitude)

private fun isSameDayAsToday(epochMillis: Long): Boolean {
    val today = Calendar.getInstance()
    val other = Calendar.getInstance().apply { timeInMillis = epochMillis }
    return today.get(Calendar.DAY_OF_YEAR) == other.get(Calendar.DAY_OF_YEAR) &&
        today.get(Calendar.YEAR) == other.get(Calendar.YEAR)
}

/** Stable identity of a tower row: does not change when its signal or counters update. */
private fun timelineTowerKey(tower: Tower): String =
    "${tower.mcc}-${tower.mnc}-${tower.lac}-${tower.tac}-${tower.cellId}-${tower.networkType}"
