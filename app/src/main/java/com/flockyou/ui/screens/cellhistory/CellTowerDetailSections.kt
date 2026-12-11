package com.flockyou.ui.screens.cellhistory

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOff
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.VpnLock
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.flockyou.config.OemFeatureFlags
import com.flockyou.service.CellSighting
import com.flockyou.service.CellularMonitor
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.sensor.MapPoint
import com.flockyou.ui.components.sensor.ObservationMap
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import java.util.Locale

/** Load the next page when the last visible row is within this many rows of the end. */
private const val TOWER_LOAD_MORE_THRESHOLD = 10

/** Height of the small sightings map on the Overview tab. */
private val OVERVIEW_MAP_HEIGHT = 200.dp

private const val UNKNOWN = "Unknown"
private const val CONTENT_TYPE_SIGHTING = "tower_sighting"
private const val CONTENT_TYPE_FOOTER = "tower_footer"

/** Note shown under every tower map: positions are the user's, never a looked-up tower position. */
internal const val TOWER_LOCATION_NOTE =
    "Locations are where your phone was when it saw this tower, not where the tower stands. No online lookups."

/** Trust state of a tower, as on the timeline chips: New (seen once), Known (seen again), Trusted. */
internal enum class TowerTrust(val label: String, val tone: StatusTone, val explanation: String) {
    NEW("New", StatusTone.WARNING, "Seen for the first time. A tower becomes trusted after repeated sightings."),
    KNOWN("Known", StatusTone.INFO, "Seen before but not yet trusted."),
    TRUSTED("Trusted", StatusTone.ACTIVE, "Seen often enough to be trusted.");

    companion object {
        fun of(tower: CellularMonitor.SeenCellTower): TowerTrust = when {
            tower.isTrusted -> TRUSTED
            tower.seenCount <= 1 -> NEW
            else -> KNOWN
        }
    }
}

/** One row of the Sightings list: [id] matches the [MapPoint.id] of its marker. */
@Immutable
data class TowerSightingUi(val id: String, val sighting: CellSighting)

/**
 * Calls [onLoadMore] when the last visible row comes within [TOWER_LOAD_MORE_THRESHOLD] of the end, outside
 * composition (snapshotFlow on the list layout), and only while [canLoadMore].
 */
@Composable
internal fun TowerPagingEffect(listState: LazyListState, canLoadMore: Boolean, onLoadMore: () -> Unit) {
    val canLoad by rememberUpdatedState(canLoadMore)
    val load by rememberUpdatedState(onLoadMore)
    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            canLoad && info.totalItemsCount > 0 && last >= info.totalItemsCount - 1 - TOWER_LOAD_MORE_THRESHOLD
        }
            .distinctUntilChanged()
            .filter { it }
            .collect { load() }
    }
}

@Composable
internal fun TowerEphemeralBanner(modifier: Modifier = Modifier) {
    Surface(
        shape = FlockTheme.shapes.sm,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = modifier.semantics(mergeDescendants = true) {}
    ) {
        Row(
            modifier = Modifier.padding(FlockTheme.spacing.md),
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Filled.VpnLock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(FlockTheme.sizes.iconSm)
            )
            Text(
                text = "Private mode: only this session's sightings and events are shown and nothing is saved.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun TowerCard(title: String, content: @Composable () -> Unit) {
    Surface(
        shape = FlockTheme.shapes.md,
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() }
            )
            content()
        }
    }
}

private fun formatTime(epochMillis: Long, advanced: Boolean): String =
    UiTimeFormat.format(epochMillis, if (advanced) "yyyy-MM-dd HH:mm:ss" else "MMM d, HH:mm")

private fun formatLocation(lat: Double?, lon: Double?): String? =
    if (lat != null && lon != null) String.format(Locale.ROOT, "%.5f, %.5f", lat, lon) else null

private fun dbm(value: Int?): String? = value?.let { "$it dBm" }

private fun orUnknown(value: String?): String = value?.takeIf { it.isNotBlank() } ?: UNKNOWN

/** "EARFCN 1850", or just the number when the numbering is not known. */
private fun arfcnText(tower: CellularMonitor.SeenCellTower): String? =
    tower.arfcn?.let { number -> tower.arfcnKind?.let { "$it $number" } ?: number.toString() }

/** "PCI 123" for LTE / NR, "PSC 45" for WCDMA, both when both are stored. */
private fun pciPscText(tower: CellularMonitor.SeenCellTower): String? =
    listOfNotNull(tower.pci?.let { "PCI $it" }, tower.psc?.let { "PSC $it" }).joinToString(" / ").ifEmpty { null }

private fun mccMncText(mcc: String?, mnc: String?): String? =
    if (mcc == null && mnc == null) null else "${mcc ?: "?"}-${mnc ?: "?"}"

// region Overview

/** Summary of what the screen currently holds, for the advanced Technical details. */
@Immutable
internal data class TowerLoadState(
    val sightingsLoaded: Int,
    val sightingCount: Int,
    val sightingsLoading: Boolean,
    val sightingsEndReached: Boolean,
    val eventsLoaded: Int,
    val eventCount: Int,
    val eventsLoading: Boolean,
    val eventsEndReached: Boolean,
    val mapPoints: Int,
    val selectedSightingId: String?,
    val ephemeral: Boolean
)

/**
 * Overview tab: trust badge, readable metadata, the remaining radio identifiers in Technical details (every stored
 * column in advanced mode through [RawFieldsSection]), and a small sightings map.
 */
@Composable
internal fun TowerOverviewTab(
    tower: CellularMonitor.SeenCellTower,
    sightingPoints: List<MapPoint>,
    selectedSightingId: String?,
    loadState: TowerLoadState,
    ephemeral: Boolean,
    listState: LazyListState,
    onSelectMapPoint: (String) -> Unit
) {
    val advanced = LocalAdvancedMode.current
    val trust = remember(tower.isTrusted, tower.seenCount) { TowerTrust.of(tower) }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(
            start = FlockTheme.spacing.lg,
            end = FlockTheme.spacing.lg,
            top = FlockTheme.spacing.sm,
            bottom = FlockTheme.spacing.xxl
        ),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        if (ephemeral) {
            item(key = "overview_ephemeral", contentType = "banner") { TowerEphemeralBanner(Modifier.fillMaxWidth()) }
        }
        item(key = "overview_trust", contentType = "trust") { TowerTrustRow(trust, tower, advanced) }
        item(key = "overview_summary", contentType = "card") { TowerSummaryCard(tower, advanced) }
        if (OemFeatureFlags.MAP_ENABLED) {
            item(key = "overview_map", contentType = "map") {
                // One node: the map's own description ("Map with N locations ...") followed by the location note.
                Column(
                    modifier = Modifier.semantics(mergeDescendants = true) {},
                    verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
                ) {
                    ObservationMap(
                        points = sightingPoints,
                        selectedId = selectedSightingId,
                        onSelect = onSelectMapPoint,
                        modifier = Modifier.fillMaxWidth().height(OVERVIEW_MAP_HEIGHT),
                        emptyText = "No sighting locations recorded"
                    )
                    TowerLocationNote()
                }
            }
        } else {
            item(key = "overview_note", contentType = "note") { TowerLocationNote() }
        }
        item(key = "overview_technical", contentType = "technical") {
            TowerTechnicalDetails(tower = tower, loadState = loadState)
        }
    }
}

@Composable
internal fun TowerLocationNote(modifier: Modifier = Modifier) {
    Text(
        text = TOWER_LOCATION_NOTE,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
    )
}

/**
 * Trust badge (upper case, as the timeline's badges) with the design's one-line summary, e.g.
 * "Seen 212× · trusted since 3 Nov" or "Seen 3× · first 13:58 · never before", and the plain explanation.
 */
@Composable
private fun TowerTrustRow(trust: TowerTrust, tower: CellularMonitor.SeenCellTower, advanced: Boolean) {
    // One node: the trust word (the chip's colour is not the only cue), the summary and the plain explanation.
    val spoken = remember(trust, tower, advanced) { towerTrustSpoken(trust, tower, advanced) }
    Row(
        modifier = Modifier.clearAndSetSemantics { contentDescription = spoken },
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        StatusChip(label = trust.label.uppercase(), tone = trust.tone)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
        ) {
            Text(
                text = trustSummary(trust, tower, advanced),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = trust.explanation,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** "Tower trust: Trusted. Seen 212 times, trusted, first Nov 3, 09:12. Seen often enough to be trusted." Pure. */
internal fun towerTrustSpoken(trust: TowerTrust, tower: CellularMonitor.SeenCellTower, advanced: Boolean): String =
    "Tower trust: ${trust.label}. " +
        trustSummary(trust, tower, advanced).replace("${tower.seenCount}×", seenTimesSpoken(tower.seenCount))
            .replace(" · ", ", ") +
        ". ${trust.explanation}"

private fun seenTimesSpoken(count: Int): String = if (count == 1) "once" else "$count times"

private fun trustSummary(trust: TowerTrust, tower: CellularMonitor.SeenCellTower, advanced: Boolean): String {
    val first = formatTime(tower.firstSeen, advanced)
    return when (trust) {
        TowerTrust.NEW -> "Seen ${tower.seenCount}× · first $first · never before"
        TowerTrust.KNOWN -> "Seen ${tower.seenCount}× · first $first · not trusted yet"
        TowerTrust.TRUSTED -> "Seen ${tower.seenCount}× · trusted · first $first"
    }
}

/** The readable subset, shown in both modes. */
@Composable
private fun TowerSummaryCard(tower: CellularMonitor.SeenCellTower, advanced: Boolean) {
    TowerCard(title = "Tower") {
        KeyValueRow("Generation", orUnknown(tower.networkGeneration), mono = false)
        KeyValueRow("Network type", orUnknown(tower.networkType), mono = false)
        KeyValueRow("Operator", orUnknown(tower.operator), mono = false)
        KeyValueRow("Cell ID", orUnknown(tower.cellId))
        KeyValueRow("First seen", formatTime(tower.firstSeen, advanced))
        KeyValueRow("Last seen", formatTime(tower.lastSeen, advanced))
        KeyValueRow("Seen", "${tower.seenCount}×", mono = false)
        KeyValueRow("Last signal", "${tower.lastSignal} dBm")
        KeyValueRow("Signal range", "${tower.minSignal} to ${tower.maxSignal} dBm")
    }
}

/**
 * Every other stored identifier (collapsed in simple mode, expanded in advanced mode), plus in advanced mode every
 * column of the tower through [RawFieldsSection] and what the screen has loaded.
 */
@Composable
private fun TowerTechnicalDetails(tower: CellularMonitor.SeenCellTower, loadState: TowerLoadState) {
    TechnicalDetailsSection { advanced ->
        KeyValueRow("Radio technology (RAT)", orUnknown(tower.rat))
        KeyValueRow("MCC-MNC", orUnknown(mccMncText(tower.mcc, tower.mnc)))
        KeyValueRow("LAC", orUnknown(tower.lac?.toString()))
        KeyValueRow("TAC", orUnknown(tower.tac?.toString()))
        KeyValueRow("PCI / PSC", orUnknown(pciPscText(tower)))
        KeyValueRow("ARFCN", orUnknown(arfcnText(tower)))
        KeyValueRow("Bands", orUnknown(tower.bands))
        KeyValueRow("Bandwidth", orUnknown(tower.bandwidthKhz?.let { "$it kHz" }))
        KeyValueRow("SIM slot", orUnknown(tower.simSlot?.let(::simLabel)))
        KeyValueRow("Encryption", orUnknown(tower.encryption), mono = false)
        KeyValueRow("Last RSRP", orUnknown(dbm(tower.lastRsrp)))
        KeyValueRow("Last RSRQ", orUnknown(tower.lastRsrq?.let { "$it dB" }))
        KeyValueRow("Last SINR", orUnknown(tower.lastSinr?.let { "$it dB" }))
        KeyValueRow("Last timing advance", orUnknown(tower.lastTimingAdvance?.toString()))
        if (advanced) {
            KeyValueRow("Subscription ID", orUnknown(tower.subscriptionId?.toString()))
            KeyValueRow("Last location (your phone)", orUnknown(formatLocation(tower.latitude, tower.longitude)))
            KeyValueRow("Sightings loaded", "${loadState.sightingsLoaded} of ${loadState.sightingCount}")
            KeyValueRow("Sightings loading", loadState.sightingsLoading.toString())
            KeyValueRow("All sightings loaded", loadState.sightingsEndReached.toString())
            KeyValueRow("Events loaded", "${loadState.eventsLoaded} of ${loadState.eventCount}")
            KeyValueRow("Events loading", loadState.eventsLoading.toString())
            KeyValueRow("All events loaded", loadState.eventsEndReached.toString())
            KeyValueRow("Map points", loadState.mapPoints.toString())
            KeyValueRow("Selected sighting", loadState.selectedSightingId)
            KeyValueRow("Private mode (not saved)", loadState.ephemeral.toString())
            RawFieldsSection(obj = tower, title = "All stored fields")
        }
    }
}

// endregion

// region Sightings

/**
 * Sightings map: the selected sighting's marker is highlighted and centred by [ObservationMap]. Renders nothing when
 * the map feature is compiled out.
 */
@Composable
internal fun TowerSightingsMap(
    points: List<MapPoint>,
    selectedSightingId: String?,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (!OemFeatureFlags.MAP_ENABLED) return
    Column(
        modifier = modifier.padding(horizontal = FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
    ) {
        ObservationMap(
            points = points,
            selectedId = selectedSightingId,
            onSelect = onSelect,
            modifier = Modifier.fillMaxWidth().weight(1f),
            emptyText = "No sighting locations recorded"
        )
        TowerLocationNote()
    }
}

/** Paged sightings list. Rows come in order from the ViewModel; item index == row index (footer after). */
@Composable
internal fun TowerSightingsList(
    sightings: List<TowerSightingUi>,
    selectedSightingId: String?,
    isLoadingMore: Boolean,
    endReached: Boolean,
    listState: LazyListState,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(state = listState, modifier = modifier) {
        items(items = sightings, key = { it.id }, contentType = { CONTENT_TYPE_SIGHTING }) { row ->
            SightingRow(row = row, selected = row.id == selectedSightingId, onSelect = onSelect)
        }
        if (isLoadingMore || (endReached && sightings.isNotEmpty())) {
            item(key = "sightings_footer", contentType = CONTENT_TYPE_FOOTER) {
                TowerListFooter(loading = isLoadingMore, loadingText = "Loading older sightings", endText = "First sighting")
            }
        }
    }
}

@Composable
internal fun TowerListFooter(loading: Boolean, loadingText: String, endText: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = FlockTheme.sizes.rowMinHeight)
            .padding(FlockTheme.spacing.md),
        contentAlignment = Alignment.Center
    ) {
        if (loading) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(modifier = Modifier.size(FlockTheme.sizes.iconSm))
                Text(loadingText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            Text(endText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SightingRow(row: TowerSightingUi, selected: Boolean, onSelect: (String) -> Unit) {
    val s = row.sighting
    val advanced = LocalAdvancedMode.current
    val location = remember(s.latitude, s.longitude) { formatLocation(s.latitude, s.longitude) }
    val background = if (selected) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.background
    Column(modifier = Modifier.fillMaxWidth().background(background)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .clickable(role = Role.Button, onClickLabel = "Show on map") { onSelect(row.id) }
                .semantics {
                    this.selected = selected
                    // Announced when a tap selects the sighting: the map centres its marker
                    if (selected) stateDescription = "Selected, shown on map"
                }
        ) {
            Box(
                modifier = Modifier
                    .width(FlockTheme.sizes.severityStripe)
                    .fillMaxHeight()
                    .background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)
            )
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = FlockTheme.sizes.rowMinHeight)
                    .padding(horizontal = FlockTheme.spacing.md, vertical = FlockTheme.spacing.sm),
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
                verticalAlignment = Alignment.Top
            ) {
                Icon(
                    imageVector = if (location != null) Icons.Filled.LocationOn else Icons.Filled.LocationOff,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = FlockTheme.spacing.xxs).size(FlockTheme.sizes.iconMd)
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = formatTime(s.timestamp, advanced),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "${s.dbm} dBm",
                            style = FlockTheme.typography.dataSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Text(
                        text = location ?: "No location",
                        style = FlockTheme.typography.dataSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (advanced) SightingChips(s)
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

/** Every other field of the sighting, as mono chips (absent values are listed as unknown, never dropped). */
private fun sightingChipTexts(s: CellSighting): List<String> = buildList {
    add("RSRP ${s.rsrp?.let { "$it dBm" } ?: UNKNOWN}")
    add("RSRQ ${s.rsrq?.let { "$it dB" } ?: UNKNOWN}")
    add("SINR ${s.sinr?.let { "$it dB" } ?: UNKNOWN}")
    add("TA ${s.timingAdvance ?: UNKNOWN}")
    add("Accuracy ${s.accuracyM?.let { "±${it.toInt()} m" } ?: UNKNOWN}")
    add(s.networkType.ifBlank { "Network $UNKNOWN" })
    add(s.networkGeneration.ifBlank { "Generation $UNKNOWN" })
    add(s.simSlot?.let(::simLabel) ?: "SIM $UNKNOWN")
    add("PCI ${s.pci ?: UNKNOWN}")
    add("ARFCN ${s.arfcn ?: UNKNOWN}")
    add("CID ${s.cellId}")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SightingChips(s: CellSighting) {
    val chips = remember(s) { sightingChipTexts(s) }
    FlowRow(
        modifier = Modifier.padding(top = FlockTheme.spacing.xxs),
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
    ) {
        chips.forEach { text ->
            Surface(shape = FlockTheme.shapes.xs, color = MaterialTheme.colorScheme.surfaceVariant) {
                Text(
                    text = text,
                    style = FlockTheme.typography.dataSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = FlockTheme.spacing.xs, vertical = FlockTheme.spacing.xxs)
                )
            }
        }
    }
}

// endregion
