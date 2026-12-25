@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.FilterAltOff
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.filled.ViewTimeline
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.model.Detection
import com.flockyou.ui.components.EmptyState
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.LocalAppSnackbarHostState
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.components.rememberAppSnackbarHostState
import com.flockyou.ui.navigation.Route
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.launch

// Detections tab (docs/ui-rework/designs/Detections.dc.html), formerly the History tab
// (MainScreenHistoryTab.kt). It collects the list and filter slices (plus the refresh flag); the
// ViewModel filters, sorts and groups off the main thread.

private enum class DetectionsMarkAction { REVIEWED, FALSE_POSITIVE }

/** Snackbar text after a swipe mark. Pure. */
private fun markActionMessage(action: DetectionsMarkAction): String = when (action) {
    DetectionsMarkAction.REVIEWED -> "Marked as reviewed"
    DetectionsMarkAction.FALSE_POSITIVE -> "Marked as false positive"
}

@Composable
fun DetectionsScreen(
    viewModel: MainViewModel,
    onOpenDetection: (String) -> Unit,
    onOpenPattern: (String) -> Unit,
    onNavigate: (Route) -> Unit,
    modifier: Modifier = Modifier
) {
    val listState by viewModel.detectionListState.collectAsStateWithLifecycle()
    val filters by viewModel.detectionFilterState.collectAsStateWithLifecycle()
    // The pull-to-refresh spinner must reflect the real refresh.
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    val memoryDropped by viewModel.memoryDroppedDetections.collectAsStateWithLifecycle()
    val selectedTab by viewModel.detectionsTab.collectAsStateWithLifecycle()
    val attentionTotal by viewModel.detectionsBadgeCount.collectAsStateWithLifecycle()
    // Ephemeral mode is shown on this screen, so it is never mistaken for saved history
    val ephemeralMode = com.flockyou.ui.components.rememberEphemeralModeEnabled(
        viewModel.privacySettingsRepository, initial = viewModel.ephemeralModeActive
    )

    val snackbarHostState = rememberAppSnackbarHostState()
    val ownsSnackbarHost = LocalAppSnackbarHostState.current == null
    val coroutineScope = rememberCoroutineScope()
    val lazyListState = rememberLazyListState()

    var showFilterSheet by rememberSaveable { mutableStateOf(false) }
    var searchVisible by rememberSaveable { mutableStateOf(filters.searchQuery.isNotEmpty()) }
    LaunchedEffect(filters.searchQuery) {
        if (filters.searchQuery.isNotEmpty()) searchVisible = true
    }

    // Entering the screen puts the list back in sorted order (see StableListOrder.kt).
    LaunchedEffect(Unit) { viewModel.requestListReorder() }

    // Last swipe action, for the undo snackbar.
    var lastMarked by remember { mutableStateOf<Pair<Detection, DetectionsMarkAction>?>(null) }
    LaunchedEffect(lastMarked) {
        val (detection, action) = lastMarked ?: return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = markActionMessage(action),
            actionLabel = "Undo",
            duration = SnackbarDuration.Short
        )
        if (result == SnackbarResult.ActionPerformed) viewModel.undoMarkDetection(detection)
        lastMarked = null
    }

    val onMarkReviewed = remember<(Detection) -> Unit>(viewModel) {
        { detection ->
            viewModel.markAsReviewed(detection)
            lastMarked = detection to DetectionsMarkAction.REVIEWED
        }
    }
    val onMarkFalsePositive = remember<(Detection) -> Unit>(viewModel) {
        { detection ->
            viewModel.markAsFalsePositive(detection)
            lastMarked = detection to DetectionsMarkAction.FALSE_POSITIVE
        }
    }
    val onDismissCorrelation = rememberDismissPattern(viewModel, snackbarHostState)
    val onOpenAllPatterns: () -> Unit = remember(onNavigate) { { onNavigate(Route.LinkedPatterns) } }
    val onClearFilters: () -> Unit = {
        // As the History tab did: when only the FP filter hides everything, lift it too.
        val onlyFpFilter = !viewModel.hasActiveFilters()
        viewModel.clearFilters()
        if (onlyFpFilter && filters.hideFalsePositives) viewModel.toggleHideFalsePositives()
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        // The app scaffold already pads for the bottom bar and nav bar.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { if (ownsSnackbarHost) SnackbarHost(snackbarHostState) },
        topBar = {
            Column {
                FlockTopBar(
                    title = "Detections",
                    actions = {
                        IconButton(onClick = {
                            if (searchVisible) {
                                searchVisible = false
                                viewModel.setSearchQuery("")
                            } else {
                                searchVisible = true
                            }
                        }) {
                            Icon(
                                imageVector = if (searchVisible) Icons.Filled.Close else Icons.Filled.Search,
                                contentDescription = if (searchVisible) "Close search" else "Search detections"
                            )
                        }
                        SortAndGroupMenu(
                            sortOrder = filters.sortOrder,
                            viewMode = filters.viewMode,
                            hasCorrelations = listState.visibleCorrelations.isNotEmpty(),
                            onSortOrder = { viewModel.setSortOrder(it) },
                            onViewMode = { viewModel.setViewMode(it) }
                        )
                        DetectionsOverflowMenu(
                            activeFilterCount = filters.activeFilterCount,
                            onAllFilters = { showFilterSheet = true },
                            onClearFilters = onClearFilters,
                            onLinkedPatterns = onOpenAllPatterns,
                            onRouteSweep = { onNavigate(Route.RouteSweep) }
                        )
                    }
                )
                if (ephemeralMode) com.flockyou.ui.components.EphemeralModeBanner()
                if (searchVisible) {
                    DetectionsSearchField(
                        externalQuery = filters.searchQuery,
                        onQueryChange = { viewModel.setSearchQuery(it) },
                        modifier = Modifier.padding(
                            horizontal = FlockTheme.spacing.lg,
                            vertical = FlockTheme.spacing.xs
                        )
                    )
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            PrimaryTabRow(selectedTabIndex = selectedTab.ordinal) {
                Tab(
                    selected = selectedTab == DetectionsTab.ALL,
                    onClick = { viewModel.selectDetectionsTab(DetectionsTab.ALL) },
                    text = { Text("All") }
                )
                Tab(
                    selected = selectedTab == DetectionsTab.NEEDS_ATTENTION,
                    onClick = { viewModel.selectDetectionsTab(DetectionsTab.NEEDS_ATTENTION) },
                    text = { Text(needsAttentionTabLabel(attentionTotal)) }
                )
            }
            if (selectedTab == DetectionsTab.NEEDS_ATTENTION) {
                DetectionsAttentionTab(
                    viewModel = viewModel,
                    onOpenDetection = onOpenDetection,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                )
                return@Column
            }
            DetectionsFilterBar(
                filters = filters,
                falsePositiveCount = listState.falsePositiveCount,
                baselineCount = listState.baselineCount,
                onNeedsReviewChange = { viewModel.setNeedsReviewFilter(it) },
                onMinThreatLevelChange = { viewModel.setMinThreatLevel(it) },
                onToggleProtocol = { viewModel.toggleProtocolFilter(it) },
                onClearProtocols = { viewModel.clearProtocolFilter() },
                onTimeRangeChange = { viewModel.setTimeRange(it) },
                onToggleHideFalsePositives = { viewModel.toggleHideFalsePositives() },
                onToggleHideBaseline = { viewModel.toggleHideBaseline() },
                onToggleThreatLevel = { viewModel.toggleThreatLevelFilter(it) },
                onClearThreatLevels = { viewModel.clearThreatLevelFilter() },
                deviceTypeOptions = listState.deviceTypeOptions,
                onToggleDeviceType = { viewModel.toggleDeviceTypeFilter(it) },
                onClearDeviceTypes = { viewModel.clearDeviceTypeFilter() },
                onMatchAllChange = { viewModel.setFilterMatchAll(it) },
                onOpenAllFilters = { showFilterSheet = true },
                modifier = Modifier.padding(bottom = FlockTheme.spacing.xs),
                quietedTrackerCount = listState.quietedTrackerCount,
                showQuietedTrackers = listState.showQuietedTrackers,
                onToggleShowQuietedTrackers = { viewModel.toggleShowQuietedTrackers() },
                onFpThresholdChange = { viewModel.setFpFilterThreshold(it) }
            )
            memoryCapNote(held = viewModel.memoryHeldDetections(), dropped = memoryDropped)?.let { note ->
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.xs)
                )
            }
            PullToRefreshBox(
                isRefreshing = isRefreshing,
                onRefresh = { viewModel.requestRefresh() },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                DetectionsList(
                    listState = listState,
                    filters = filters,
                    lazyListState = lazyListState,
                    onOpenDetection = onOpenDetection,
                    onMarkReviewed = onMarkReviewed,
                    onMarkFalsePositive = onMarkFalsePositive,
                    onDismissCorrelation = onDismissCorrelation,
                    onOpenPattern = onOpenPattern,
                    onOpenAllPatterns = onOpenAllPatterns,
                    onClearFilters = onClearFilters,
                    noDetectionsContent = { DetectionsNoDetectionsState(viewModel) }
                )
                ListOrderPill(
                    visible = listState.reorderPending,
                    onClick = {
                        viewModel.requestListReorder()
                        coroutineScope.launch { lazyListState.animateScrollToItem(0) }
                    },
                    modifier = Modifier.align(Alignment.TopCenter)
                )
            }
        }
    }

    if (showFilterSheet) {
        FilterSheetHost(viewModel = viewModel, onDismiss = { showFilterSheet = false })
    }
}

/** "Sort and group": every [SortOrder], then the Timeline / By linked pattern choice when there are patterns. */
@Composable
private fun SortAndGroupMenu(
    sortOrder: SortOrder,
    viewMode: DetectionViewMode,
    hasCorrelations: Boolean,
    onSortOrder: (SortOrder) -> Unit,
    onViewMode: (DetectionViewMode) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(
                imageVector = Icons.Filled.Sort,
                contentDescription = "Sort and group, ${sortOrder.label}",
                tint = if (sortOrder != SortOrder.NEWEST_FIRST || viewMode == DetectionViewMode.INCIDENTS) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            MenuSectionLabel("Sort")
            SortOrder.entries.forEach { order ->
                CheckedMenuItem(
                    label = order.label,
                    checked = order == sortOrder,
                    onClick = {
                        onSortOrder(order)
                        expanded = false
                    }
                )
            }
            if (hasCorrelations) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                MenuSectionLabel("Group")
                DetectionViewMode.entries.forEach { mode ->
                    DropdownMenuItem(
                        text = { Text(mode.label) },
                        onClick = {
                            onViewMode(mode)
                            expanded = false
                        },
                        modifier = Modifier.semantics {
                            role = Role.RadioButton
                            selected = mode == viewMode
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (mode == DetectionViewMode.INCIDENTS) {
                                    Icons.Filled.Layers
                                } else {
                                    Icons.Filled.ViewTimeline
                                },
                                contentDescription = null
                            )
                        },
                        trailingIcon = {
                            if (mode == viewMode) Icon(Icons.Filled.Check, contentDescription = null)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun MenuSectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.xs)
            .headingSemantics()
    )
}

@Composable
private fun CheckedMenuItem(label: String, checked: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label) },
        onClick = onClick,
        // One choice of a group: spoken "Selected" / "Not selected" from the node state.
        modifier = Modifier.semantics {
            role = Role.RadioButton
            selected = checked
        },
        leadingIcon = {
            if (checked) {
                Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            } else {
                Box(modifier = Modifier.padding(FlockTheme.sizes.iconMd / 2))
            }
        }
    )
}

/** Overflow: "All filters" (the full sheet), "Clear filters", "Linked patterns", "Route sweep report". Badged with the filter count. */
@Composable
private fun DetectionsOverflowMenu(
    activeFilterCount: Int,
    onAllFilters: () -> Unit,
    onClearFilters: () -> Unit,
    onLinkedPatterns: () -> Unit,
    onRouteSweep: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            BadgedBox(
                badge = {
                    if (activeFilterCount > 0) Badge { Text(activeFilterCount.toString()) }
                }
            ) {
                Icon(
                    imageVector = Icons.Filled.MoreVert,
                    contentDescription = if (activeFilterCount > 0) {
                        "More options, $activeFilterCount filters active"
                    } else {
                        "More options"
                    }
                )
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(if (activeFilterCount > 0) "All filters ($activeFilterCount)" else "All filters") },
                onClick = {
                    expanded = false
                    onAllFilters()
                },
                leadingIcon = { Icon(Icons.Filled.FilterList, contentDescription = null) }
            )
            if (activeFilterCount > 0) {
                DropdownMenuItem(
                    text = { Text("Clear filters") },
                    onClick = {
                        expanded = false
                        onClearFilters()
                    },
                    leadingIcon = { Icon(Icons.Filled.FilterAltOff, contentDescription = null) }
                )
            }
            // Always here: dismissed and quieted patterns are only reachable through that screen
            DropdownMenuItem(
                text = { Text("Linked patterns") },
                onClick = {
                    expanded = false
                    onLinkedPatterns()
                },
                leadingIcon = { Icon(Icons.Filled.Hub, contentDescription = null) }
            )
            DropdownMenuItem(
                text = { Text("Route sweep report") },
                onClick = {
                    expanded = false
                    onRouteSweep()
                },
                leadingIcon = { Icon(Icons.Filled.Route, contentDescription = null) }
            )
        }
    }
}

/**
 * Inline search. The text is held locally so typing never waits for the (debounced) filter slice; a change
 * made elsewhere (e.g. "Clear filters") is still picked up.
 */
@Composable
private fun DetectionsSearchField(
    externalQuery: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var text by rememberSaveable { mutableStateOf(externalQuery) }
    // Values this field sent that the slice has not echoed back yet.
    val pending = remember { ArrayDeque<String>() }
    LaunchedEffect(externalQuery) {
        val index = pending.indexOf(externalQuery)
        when {
            externalQuery == text -> pending.clear()
            index >= 0 -> repeat(index + 1) { pending.removeFirst() }
            else -> {
                pending.clear()
                text = externalQuery
            }
        }
    }
    val update: (String) -> Unit = { value ->
        text = value
        pending.addLast(value)
        onQueryChange(value)
    }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (text.isEmpty()) focusRequester.requestFocus() }
    OutlinedTextField(
        value = text,
        onValueChange = update,
        modifier = modifier
            .fillMaxWidth()
            .focusRequester(focusRequester)
            .semantics { contentDescription = "Search detections" },
        placeholder = { Text("Search type, MAC, SSID, name, note") },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        trailingIcon = {
            if (text.isNotEmpty()) {
                IconButton(onClick = { update("") }) {
                    Icon(Icons.Filled.Clear, contentDescription = "Clear search")
                }
            }
        },
        singleLine = true,
        shape = FlockTheme.shapes.md,
        colors = OutlinedTextFieldDefaults.colors(
            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
        )
    )
}

/** No detections at all; collects the scanning flag only while shown. */
@Composable
private fun DetectionsNoDetectionsState(viewModel: MainViewModel) {
    val topBar by viewModel.topBarState.collectAsStateWithLifecycle()
    EmptyState(
        isScanning = topBar.isScanning,
        onStartScanning = { viewModel.toggleScanning() }
    )
}

/**
 * "Showing 9,901 of 10,000 detections ..." when the in-memory list (ephemeral mode) was full
 * and the scanning service dropped rows; null when nothing was dropped. Pure.
 */
internal fun memoryCapNote(held: Int, dropped: Int): String? {
    if (dropped <= 0) return null
    return "Showing %,d of %,d detections. Ephemeral mode keeps detections in memory only; the list was full, so the %,d not seen for the longest time were dropped."
        .format(java.util.Locale.US, held, held + dropped, dropped)
}
