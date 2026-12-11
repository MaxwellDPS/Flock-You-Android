package com.flockyou.ui.screens.cellhistory

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.FilterAltOff
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VpnLock
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.config.OemFeatureFlags
import com.flockyou.ui.components.EmptyStateView
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter

/** Load the next page when the last visible row is within this many rows of the end. */
private const val LOAD_MORE_THRESHOLD = 10

/** Map share of the height in the stacked (portrait / narrow) layout, and of the width side by side. */
private const val MAP_HEIGHT_FRACTION = 0.4f
private const val MAP_WIDTH_WEIGHT = 0.45f
private const val LIST_WIDTH_WEIGHT = 0.55f

/** Window width from which map and list sit side by side (Material "medium" window class). */
private val WIDE_LAYOUT_MIN_WIDTH = 600.dp

/**
 * Cell tower timeline destination, laid out as docs/ui-rework/designs/CellTimeline.dc.html: search pill + filter
 * chips, a map of where the phone observed each tower (synced with the list), a day-grouped, paged list of cell
 * events (handover, new tower, generation change, signal jump, anomaly, LAC/TAC change) with severity / trust
 * badges, then "Towers in view" and, in advanced mode, Technical details. Tapping an event selects it (the map
 * centres its marker); the tower action, a long press or a "Towers in view" row opens Tower detail through
 * [onOpenTower].
 *
 * One ViewModel at screen level. Filtering, grouping and paging all happen in [CellHistoryViewModel]. The map is
 * left out entirely when [OemFeatureFlags.MAP_ENABLED] is false.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun CellTimelineScreen(
    onNavigateBack: () -> Unit,
    onOpenTower: (String) -> Unit,
    viewModel: CellHistoryViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    var mapHidden by rememberSaveable { mutableStateOf(false) }
    val showMap = OemFeatureFlags.MAP_ENABLED && !mapHidden

    // The ViewModel asks for a scroll when a map marker is tapped.
    LaunchedEffect(viewModel, listState) {
        viewModel.scrollToIndex.collect { index -> listState.animateScrollToItem(index) }
    }
    TimelinePaging(
        listState = listState,
        canLoadMore = !state.endReached && !state.isLoadingMore,
        onLoadMore = viewModel::loadMore
    )

    val vmFilter = state.filter
    val filterUi = remember(vmFilter) {
        CellTimelineFilterUi(
            text = vmFilter.text,
            generations = vmFilter.generations,
            trust = vmFilter.trust.mapNotNullTo(LinkedHashSet()) { selected ->
                TimelineTrustChip.entries.firstOrNull { it.name == selected.name }
            },
            anomaliesOnly = vmFilter.anomaliesOnly,
            sims = vmFilter.sims,
            dateFromMillis = vmFilter.dateFrom,
            dateToMillis = vmFilter.dateTo,
            categories = vmFilter.categories
        )
    }
    val actions = remember(viewModel) {
        CellTimelineFilterActions(
            onText = viewModel::setText,
            onToggleGeneration = viewModel::toggleGeneration,
            onToggleTrust = { chip -> viewModel.toggleTrust(CellTrustFilter.valueOf(chip.name)) },
            onAnomaliesOnly = viewModel::setAnomaliesOnly,
            onToggleSim = viewModel::toggleSim,
            onDateRange = viewModel::setDateRange,
            onToggleCategory = viewModel::toggleCategory,
            onClear = viewModel::clearFilters
        )
    }
    val counts = remember(state.items) { TimelineCounts.of(state.items) }
    val towers = remember(state.items) { towersInView(state.items, TOWERS_IN_VIEW_MAX) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            FlockTopBar(
                title = "Tower timeline",
                onBack = onNavigateBack,
                hue = FlockTheme.colors.protocolCellular,
                actions = {
                    if (OemFeatureFlags.MAP_ENABLED) {
                        IconButton(onClick = { mapHidden = !mapHidden }) {
                            Icon(
                                imageVector = if (mapHidden) Icons.Filled.Map else Icons.Filled.VisibilityOff,
                                contentDescription = if (mapHidden) "Show map" else "Hide map"
                            )
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            CellTimelineFilterBar(filter = filterUi, availableSims = state.availableSims, actions = actions)
            if (state.ephemeral) EphemeralBanner()

            BoxWithConstraints(modifier = Modifier.fillMaxWidth().weight(1f)) {
                val wide = maxWidth >= WIDE_LAYOUT_MIN_WIDTH
                val list: @Composable (Modifier) -> Unit = { mod ->
                    TimelineListOrEmpty(
                        state = state,
                        counts = counts,
                        towers = towers,
                        filterActive = filterUi.isActive,
                        listState = listState,
                        onSelect = viewModel::selectEvent,
                        onOpenTower = onOpenTower,
                        onClearFilters = viewModel::clearFilters,
                        modifier = mod
                    )
                }
                val map: @Composable (Modifier) -> Unit = { mod ->
                    CellTimelineMapPane(
                        points = state.mapPoints,
                        selectedEventId = state.selectedEventId,
                        selectedCellId = state.selectedCellId,
                        onSelect = viewModel::selectMapPoint,
                        modifier = mod
                    )
                }
                if (showMap && wide) {
                    Row(modifier = Modifier.fillMaxSize()) {
                        map(Modifier.weight(MAP_WIDTH_WEIGHT).fillMaxHeight().padding(bottom = FlockTheme.spacing.sm))
                        list(Modifier.weight(LIST_WIDTH_WEIGHT).fillMaxHeight())
                    }
                } else {
                    val mapHeight = maxHeight * MAP_HEIGHT_FRACTION
                    Column(modifier = Modifier.fillMaxSize()) {
                        if (showMap) {
                            map(Modifier.fillMaxWidth().height(mapHeight).padding(bottom = FlockTheme.spacing.sm))
                        }
                        list(Modifier.fillMaxWidth().weight(1f))
                    }
                }
            }
        }
    }
}

/**
 * Calls [onLoadMore] when the last visible row comes within [LOAD_MORE_THRESHOLD] of the end, outside composition
 * (snapshotFlow on the list layout), and only while [canLoadMore].
 */
@Composable
private fun TimelinePaging(listState: LazyListState, canLoadMore: Boolean, onLoadMore: () -> Unit) {
    val canLoad by rememberUpdatedState(canLoadMore)
    val load by rememberUpdatedState(onLoadMore)
    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            canLoad && info.totalItemsCount > 0 && last >= info.totalItemsCount - 1 - LOAD_MORE_THRESHOLD
        }
            .distinctUntilChanged()
            .filter { it }
            .collect { load() }
    }
}

/** Counts for the advanced Technical details, computed once per items list (not per frame). */
private data class TimelineCounts(val events: Int, val days: Int, val towers: Int) {
    companion object {
        fun of(items: List<TimelineItem>): TimelineCounts {
            var events = 0
            var days = 0
            val towers = HashSet<String>()
            for (item in items) {
                when (item) {
                    is TimelineItem.DayHeader -> days++
                    is TimelineItem.Event -> {
                        events++
                        item.row.event.cellId?.let(towers::add)
                    }
                }
            }
            return TimelineCounts(events = events, days = days, towers = towers.size)
        }
    }
}

@Composable
private fun TimelineListOrEmpty(
    state: CellHistoryUiState,
    counts: TimelineCounts,
    towers: List<TowerInViewUi>,
    filterActive: Boolean,
    listState: LazyListState,
    onSelect: (String) -> Unit,
    onOpenTower: (String) -> Unit,
    onClearFilters: () -> Unit,
    modifier: Modifier
) {
    if (state.items.isEmpty() && !state.isLoadingMore) {
        if (filterActive) {
            EmptyStateView(
                icon = Icons.Filled.FilterAltOff,
                title = "No events match",
                message = "Nothing in the cell history matches this search and these filters.",
                actionLabel = "Clear filters",
                onAction = onClearFilters,
                modifier = modifier.padding(FlockTheme.spacing.lg)
            )
        } else {
            EmptyStateView(
                icon = Icons.Filled.CellTower,
                title = "No cell events yet",
                message = if (state.ephemeral) {
                    "Events from this session appear here while cellular monitoring runs."
                } else {
                    "Handovers, new towers, network changes and anomalies appear here while cellular monitoring runs."
                },
                modifier = modifier.padding(FlockTheme.spacing.lg)
            )
        }
        return
    }
    CellTimelineList(
        items = state.items,
        selectedEventId = state.selectedEventId,
        isLoadingMore = state.isLoadingMore,
        endReached = state.endReached,
        listState = listState,
        onSelect = onSelect,
        onOpenTower = onOpenTower,
        modifier = modifier,
        filterActive = filterActive
    ) {
        // Design order: events, then "Towers in view", then (advanced) Technical details.
        if (towers.isNotEmpty()) {
            item(key = "towers_in_view_header", contentType = "towers_header") { TowersInViewHeader() }
            item(key = "towers_in_view", contentType = "towers_card") {
                TowersInViewCard(towers = towers, onOpenTower = onOpenTower)
            }
        }
        item(key = "timeline_technical", contentType = "technical") {
            TimelineTechnicalDetails(state = state, counts = counts, towers = towers)
        }
    }
}

/**
 * What the list and map currently hold, and the active filter field by field. Simple mode: a collapsed row;
 * advanced mode: expanded.
 */
@Composable
private fun TimelineTechnicalDetails(state: CellHistoryUiState, counts: TimelineCounts, towers: List<TowerInViewUi>) {
    TechnicalDetailsSection(
        modifier = Modifier.padding(FlockTheme.spacing.lg)
    ) {
        KeyValueRow("Events shown", counts.events.toString())
        KeyValueRow("Day groups", counts.days.toString())
        KeyValueRow("Towers in list", counts.towers.toString())
        KeyValueRow("Towers in view card", "${towers.size} (max $TOWERS_IN_VIEW_MAX)")
        KeyValueRow("Map points", state.mapPoints.size.toString())
        KeyValueRow("Selected event", state.selectedEventId)
        KeyValueRow("Selected cell", state.selectedCellId)
        KeyValueRow("Loading more", state.isLoadingMore.toString())
        KeyValueRow("End of history reached", state.endReached.toString())
        KeyValueRow("Private mode (not saved)", state.ephemeral.toString())
        KeyValueRow("SIM slots", state.availableSims.joinToString { simLabel(it) }.ifEmpty { null })
        RawFieldsSection(obj = state.filter, title = "Active filter")
    }
}

@Composable
private fun EphemeralBanner() {
    Surface(
        shape = FlockTheme.shapes.sm,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = FlockTheme.spacing.lg)
            .semantics(mergeDescendants = true) {}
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
                text = "Private mode: only this session's events are shown and nothing is saved.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
