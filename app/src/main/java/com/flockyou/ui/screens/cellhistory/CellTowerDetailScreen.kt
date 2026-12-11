package com.flockyou.ui.screens.cellhistory

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.config.OemFeatureFlags
import com.flockyou.service.CellularMonitor
import com.flockyou.ui.components.EmptyStateView
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.sensor.MapPoint
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull

private const val TAB_OVERVIEW = "overview"
private const val TAB_SIGHTINGS = "sightings"
private const val TAB_EVENTS = "events"

/** Map share of the height in the stacked (portrait / narrow) layout, and of the width side by side. */
private const val MAP_HEIGHT_FRACTION = 0.45f
private const val MAP_WIDTH_WEIGHT = 0.45f
private const val LIST_WIDTH_WEIGHT = 0.55f

/** Window width from which map and list sit side by side (Material "medium" window class). */
private val WIDE_LAYOUT_MIN_WIDTH = 600.dp

/**
 * Everything the Tower detail page draws, mapped once from the ViewModel state. Keeping the composables on this
 * holder means only [CellTowerDetailScreen] reads ViewModel names.
 */
@Immutable
internal data class TowerDetailUi(
    val cellId: String,
    val tower: CellularMonitor.SeenCellTower?,
    val isLoading: Boolean,
    val sightings: List<TowerSightingUi>,
    val sightingCount: Int,
    val sightingPoints: List<MapPoint>,
    val selectedSightingId: String?,
    val sightingsLoading: Boolean,
    val sightingsEndReached: Boolean,
    val events: List<TimelineItem>,
    val eventCount: Int,
    val eventsLoading: Boolean,
    val eventsEndReached: Boolean,
    val ephemeral: Boolean
)

/**
 * Tower detail destination (Route.CellTower), opened from the tower timeline, the Cellular screen or Cell info.
 *
 * Tabs: Overview (trust badge, metadata, small sightings map, Technical details with every stored column in
 * advanced mode), Sightings (map + paged list, selection synced both ways) and Events (this tower's day-grouped,
 * paged event timeline, same rows as the tower timeline). Retention and private (ephemeral) mode are applied by
 * [CellTowerDetailViewModel]; the page only shows what it is given. Maps are left out when
 * [OemFeatureFlags.MAP_ENABLED] is false.
 *
 * [onOpenTower] opens another tower (e.g. from an event that names a different cell).
 */
@Composable
fun CellTowerDetailScreen(
    onNavigateBack: () -> Unit,
    onOpenTower: (String) -> Unit = {},
    viewModel: CellTowerDetailViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val sightingRows = remember(state.sightings) {
        state.sightings.map { TowerSightingUi(id = it.id, sighting = it.sighting) }
    }
    val ui = TowerDetailUi(
        cellId = state.cellId,
        tower = state.tower,
        isLoading = state.isLoading,
        sightings = sightingRows,
        sightingCount = state.sightingCount,
        sightingPoints = state.sightingPoints,
        selectedSightingId = state.selectedSightingId,
        sightingsLoading = state.isLoadingMoreSightings,
        sightingsEndReached = state.sightingsEndReached,
        events = state.events,
        eventCount = state.eventCount,
        eventsLoading = state.isLoadingMoreEvents,
        eventsEndReached = state.eventsEndReached,
        ephemeral = state.ephemeral
    )
    CellTowerDetailContent(
        ui = ui,
        onNavigateBack = onNavigateBack,
        onOpenTower = onOpenTower,
        onSelectSighting = viewModel::selectSighting,
        onSelectMapPoint = viewModel::selectMapPoint,
        onLoadMoreSightings = viewModel::loadMoreSightings,
        onLoadMoreEvents = viewModel::loadMoreEvents
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CellTowerDetailContent(
    ui: TowerDetailUi,
    onNavigateBack: () -> Unit,
    onOpenTower: (String) -> Unit,
    onSelectSighting: (String) -> Unit,
    onSelectMapPoint: (String) -> Unit,
    onLoadMoreSightings: () -> Unit,
    onLoadMoreEvents: () -> Unit
) {
    var selectedTab by rememberSaveable { mutableStateOf(TAB_OVERVIEW) }
    val overviewState = rememberLazyListState()
    val sightingsState = rememberLazyListState()
    val eventsState = rememberLazyListState()
    val tower = ui.tower
    val eventsLoaded = remember(ui.events) { countEvents(ui.events) }
    val subtitle = tower?.let { t ->
        listOfNotNull(t.operator?.takeIf { it.isNotBlank() }, t.networkGeneration.takeIf { it.isNotBlank() })
            .joinToString(" · ")
            .ifEmpty { null }
    }
    val tabs = listOf(
        TAB_OVERVIEW to ("Overview" to Icons.Filled.Info),
        TAB_SIGHTINGS to ("Sightings (${ui.sightingCount})" to Icons.Filled.LocationOn),
        TAB_EVENTS to ("Events (${ui.eventCount})" to Icons.Filled.History)
    )

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column {
                FlockTopBar(
                    title = "Tower ${ui.cellId}",
                    onBack = onNavigateBack,
                    hue = FlockTheme.colors.protocolCellular,
                    subtitle = subtitle?.let { text ->
                        {
                            Text(
                                text = text,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                )
                if (tower != null) {
                    val selectedIndex = tabs.indexOfFirst { it.first == selectedTab }.coerceAtLeast(0)
                    PrimaryScrollableTabRow(
                        selectedTabIndex = selectedIndex,
                        containerColor = MaterialTheme.colorScheme.background,
                        contentColor = MaterialTheme.colorScheme.onBackground,
                        edgePadding = FlockTheme.spacing.lg
                    ) {
                        tabs.forEach { (id, labelIcon) ->
                            Tab(
                                selected = id == selectedTab,
                                onClick = { selectedTab = id },
                                selectedContentColor = MaterialTheme.colorScheme.primary,
                                unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.heightIn(min = FlockTheme.sizes.touchTarget),
                                text = { Text(text = labelIcon.first, maxLines = 1) },
                                icon = {
                                    Icon(
                                        labelIcon.second,
                                        contentDescription = null,
                                        modifier = Modifier.size(FlockTheme.sizes.iconSm)
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when {
                tower == null && ui.isLoading -> LoadingTower()
                tower == null -> TowerNotFound(ui.cellId, ui.ephemeral)
                else -> when (selectedTab) {
                    TAB_SIGHTINGS -> TowerSightingsTab(
                        ui = ui,
                        listState = sightingsState,
                        onSelectSighting = onSelectSighting,
                        onSelectMapPoint = onSelectMapPoint,
                        onLoadMore = onLoadMoreSightings
                    )
                    TAB_EVENTS -> TowerEventsTab(
                        ui = ui,
                        eventsLoaded = eventsLoaded,
                        listState = eventsState,
                        onOpenTower = { id -> if (id == ui.cellId) selectedTab = TAB_OVERVIEW else onOpenTower(id) },
                        onLoadMore = onLoadMoreEvents
                    )
                    else -> TowerOverviewTab(
                        tower = tower,
                        sightingPoints = ui.sightingPoints,
                        selectedSightingId = ui.selectedSightingId,
                        loadState = TowerLoadState(
                            sightingsLoaded = ui.sightings.size,
                            sightingCount = ui.sightingCount,
                            sightingsLoading = ui.sightingsLoading,
                            sightingsEndReached = ui.sightingsEndReached,
                            eventsLoaded = eventsLoaded,
                            eventCount = ui.eventCount,
                            eventsLoading = ui.eventsLoading,
                            eventsEndReached = ui.eventsEndReached,
                            mapPoints = ui.sightingPoints.size,
                            selectedSightingId = ui.selectedSightingId,
                            ephemeral = ui.ephemeral
                        ),
                        ephemeral = ui.ephemeral,
                        listState = overviewState,
                        onSelectMapPoint = { id ->
                            // A marker tap on the overview map opens that sighting in the Sightings tab
                            onSelectMapPoint(id)
                            selectedTab = TAB_SIGHTINGS
                        }
                    )
                }
            }
        }
    }
}

/** Events loaded so far (day headers excluded); remembered per page list. */
private fun countEvents(items: List<TimelineItem>): Int = items.count { it is TimelineItem.Event }

@Composable
private fun LoadingTower() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(modifier = Modifier.size(FlockTheme.sizes.iconLg))
    }
}

@Composable
private fun TowerNotFound(cellId: String, ephemeral: Boolean) {
    EmptyStateView(
        icon = Icons.Filled.SearchOff,
        title = "Tower not found",
        message = if (ephemeral) {
            "Tower $cellId was not seen in this private session. Nothing is saved in private mode."
        } else {
            "Tower $cellId is no longer in the cell history. It may have been removed by your data retention setting."
        },
        modifier = Modifier
            .fillMaxSize()
            .padding(FlockTheme.spacing.lg)
    )
}

/**
 * Map + paged list. Tapping a row selects it (the map centres its marker); tapping a marker selects the row and
 * scrolls it into view.
 */
@Composable
private fun TowerSightingsTab(
    ui: TowerDetailUi,
    listState: LazyListState,
    onSelectSighting: (String) -> Unit,
    onSelectMapPoint: (String) -> Unit,
    onLoadMore: () -> Unit
) {
    TowerPagingEffect(
        listState = listState,
        canLoadMore = !ui.sightingsEndReached && !ui.sightingsLoading,
        onLoadMore = onLoadMore
    )
    ScrollSelectedIntoView(listState = listState, selectedId = ui.selectedSightingId, rows = ui.sightings)

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        if (ui.ephemeral) {
            TowerEphemeralBanner(
                Modifier
                    .fillMaxWidth()
                    .padding(start = FlockTheme.spacing.lg, end = FlockTheme.spacing.lg, top = FlockTheme.spacing.sm)
            )
        }
        BoxWithConstraints(modifier = Modifier.fillMaxWidth().weight(1f)) {
            val wide = maxWidth >= WIDE_LAYOUT_MIN_WIDTH
            val showMap = OemFeatureFlags.MAP_ENABLED
            val list: @Composable (Modifier) -> Unit = { mod ->
                if (ui.sightings.isEmpty() && !ui.sightingsLoading) {
                    EmptyStateView(
                        icon = Icons.Filled.LocationOn,
                        title = "No sightings yet",
                        message = if (ui.ephemeral) {
                            "Sightings from this session appear here while cellular monitoring runs."
                        } else {
                            "Each time your phone uses this tower (or moves while on it) a sighting is recorded here."
                        },
                        modifier = mod.padding(FlockTheme.spacing.lg)
                    )
                } else {
                    TowerSightingsList(
                        sightings = ui.sightings,
                        selectedSightingId = ui.selectedSightingId,
                        isLoadingMore = ui.sightingsLoading,
                        endReached = ui.sightingsEndReached,
                        listState = listState,
                        onSelect = onSelectSighting,
                        modifier = mod
                    )
                }
            }
            val map: @Composable (Modifier) -> Unit = { mod ->
                TowerSightingsMap(
                    points = ui.sightingPoints,
                    selectedSightingId = ui.selectedSightingId,
                    onSelect = onSelectMapPoint,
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
                    } else {
                        TowerLocationNote(Modifier.padding(horizontal = FlockTheme.spacing.lg))
                    }
                    list(Modifier.fillMaxWidth().weight(1f))
                }
            }
        }
    }
}

/**
 * When the selection changes (e.g. a marker tap) and the selected row is off screen, scroll it into view. The
 * index lookup runs in the effect, not in composition.
 */
@Composable
private fun ScrollSelectedIntoView(listState: LazyListState, selectedId: String?, rows: List<TowerSightingUi>) {
    val currentRows by rememberUpdatedState(rows)
    val currentSelected by rememberUpdatedState(selectedId)
    LaunchedEffect(listState) {
        snapshotFlow { currentSelected }
            .distinctUntilChanged()
            .filterNotNull()
            .collect { id ->
                val index = currentRows.indexOfFirst { it.id == id }
                if (index < 0) return@collect
                val shown = listState.layoutInfo.visibleItemsInfo.any { it.index == index }
                if (!shown) listState.animateScrollToItem(index)
            }
    }
}

/** This tower's own event timeline: day headers (sticky), the timeline's rows, paged. */
@Composable
private fun TowerEventsTab(
    ui: TowerDetailUi,
    eventsLoaded: Int,
    listState: LazyListState,
    onOpenTower: (String) -> Unit,
    onLoadMore: () -> Unit
) {
    var selectedEventId by rememberSaveable { mutableStateOf<String?>(null) }
    TowerPagingEffect(
        listState = listState,
        canLoadMore = !ui.eventsEndReached && !ui.eventsLoading,
        onLoadMore = onLoadMore
    )
    Column(modifier = Modifier.fillMaxSize()) {
        if (ui.ephemeral) {
            TowerEphemeralBanner(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.sm)
            )
        }
        if (ui.events.isEmpty() && !ui.eventsLoading) {
            EmptyStateView(
                icon = Icons.Filled.CellTower,
                title = "No events for this tower",
                message = "Handovers to and from this tower, network changes and anomalies on it appear here.",
                modifier = Modifier
                    .fillMaxSize()
                    .padding(FlockTheme.spacing.lg)
            )
            return@Column
        }
        CellTimelineList(
            items = ui.events,
            selectedEventId = selectedEventId,
            isLoadingMore = ui.eventsLoading,
            endReached = ui.eventsEndReached,
            listState = listState,
            onSelect = { id -> selectedEventId = if (selectedEventId == id) null else id },
            onOpenTower = onOpenTower,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            item(key = "tower_events_technical", contentType = "technical") {
                TechnicalDetailsSection(
                    modifier = Modifier.padding(FlockTheme.spacing.lg)
                ) {
                    KeyValueRow("Events loaded", "$eventsLoaded of ${ui.eventCount}")
                    KeyValueRow("Loading more", ui.eventsLoading.toString())
                    KeyValueRow("End of history reached", ui.eventsEndReached.toString())
                    KeyValueRow("Selected event", selectedEventId)
                    KeyValueRow("Private mode (not saved)", ui.ephemeral.toString())
                }
            }
        }
    }
}
