@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class
)
package com.flockyou.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.ExperimentalMaterialApi
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.pullrefresh.PullRefreshIndicator
import androidx.compose.material.pullrefresh.pullRefresh
import androidx.compose.material.pullrefresh.rememberPullRefreshState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.model.Detection
import com.flockyou.ui.components.EmptyState
import com.flockyou.ui.components.FilteredEmptyState
import com.flockyou.ui.components.IncidentCard
import com.flockyou.ui.components.OwnDeviceMarker
import com.flockyou.ui.components.PatternAlertBanner
import com.flockyou.ui.components.PlaceBaselineMarker
import com.flockyou.ui.components.SwipeableDetectionCard
import kotlinx.coroutines.launch

// History tab of the main scaffold. Everything it renders comes precomputed from the
// ViewModel slices (filtered, sorted, held in a stable order and grouped off the main thread);
// nothing is filtered, sorted or grouped in composition.

private enum class MarkAction { REVIEWED, FALSE_POSITIVE }

@OptIn(ExperimentalMaterialApi::class)
@Composable
internal fun HistoryTab(
    viewModel: MainViewModel,
    isCurrentTab: Boolean,
    snackbarHostState: SnackbarHostState,
    onDetectionClick: (Detection) -> Unit,
    onShowFilterSheet: () -> Unit
) {
    val listState by viewModel.detectionListState.collectAsStateWithLifecycle()
    val filters by viewModel.detectionFilterState.collectAsStateWithLifecycle()
    val selection by viewModel.selectionState.collectAsStateWithLifecycle()
    val ai by viewModel.aiAnalysisState.collectAsStateWithLifecycle()
    val prioritizedEnrichmentIds by viewModel.prioritizedEnrichmentIds.collectAsStateWithLifecycle()
    val advancedMode by viewModel.advancedMode.collectAsStateWithLifecycle()
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()

    val coroutineScope = rememberCoroutineScope()
    val historyListState = rememberLazyListState()

    // Returning to the tab puts the list back in sorted order (see StableListOrder.kt)
    LaunchedEffect(isCurrentTab) { if (isCurrentTab) viewModel.requestListReorder() }

    // Track expanded detection IDs (persists during scroll)
    val expandedDetectionIds = remember { mutableStateMapOf<String, Boolean>() }

    // Last swipe action, for the undo snackbar
    var lastMarked by remember { mutableStateOf<Pair<Detection, MarkAction>?>(null) }
    LaunchedEffect(lastMarked) {
        val (detection, action) = lastMarked ?: return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = when (action) {
                MarkAction.REVIEWED -> "Marked as reviewed"
                MarkAction.FALSE_POSITIVE -> "Marked as false positive"
            },
            actionLabel = "Undo",
            duration = SnackbarDuration.Short
        )
        if (result == SnackbarResult.ActionPerformed) {
            viewModel.undoMarkDetection(detection)
        }
        lastMarked = null
    }

    // Stable row callbacks: created once, so rows can skip
    val onMarkReviewed = remember<(Detection) -> Unit>(viewModel) {
        { det: Detection ->
            viewModel.markAsReviewed(det)
            lastMarked = det to MarkAction.REVIEWED
        }
    }
    val onMarkFalsePositive = remember<(Detection) -> Unit>(viewModel) {
        { det: Detection ->
            viewModel.markAsFalsePositive(det)
            lastMarked = det to MarkAction.FALSE_POSITIVE
        }
    }
    val aiAvailable = remember(viewModel, ai.isAiAnalysisAvailable) {
        ai.isAiAnalysisAvailable || viewModel.isAiAnalysisAvailable()
    }
    val onAnalyze = remember<((Detection) -> Unit)?>(viewModel, aiAvailable) {
        val analyze: (Detection) -> Unit = { det -> viewModel.analyzeDetection(det) }
        if (aiAvailable) analyze else null
    }
    val onPrioritizeEnrichment = remember<(Detection) -> Unit>(viewModel) {
        { det: Detection -> viewModel.prioritizeEnrichment(det) }
    }
    val onToggleSelection = remember<(String) -> Unit>(viewModel) {
        { id: String -> viewModel.toggleDetectionSelection(id) }
    }
    val onExpandToggle = remember<(String) -> Unit>(expandedDetectionIds) {
        { id: String -> expandedDetectionIds[id] = !(expandedDetectionIds[id] ?: false) }
    }

    val uncorrelatedHighestThreat = remember(listState.uncorrelatedItems) {
        listState.uncorrelatedItems.maxOfOrNull { it.threatScore } ?: 0
    }

    val pullRefreshState = rememberPullRefreshState(
        refreshing = isRefreshing,
        onRefresh = { viewModel.requestRefresh() }
    )

    @Composable
    fun DetectionRow(detection: Detection) {
        HistoryDetectionRow(
            detection = detection,
            isOwnDevice = detection.id in listState.ownDeviceIds,
            placeTag = listState.placeTags[detection.id],
            advancedMode = advancedMode,
            isExpanded = expandedDetectionIds[detection.id] == true,
            isAnalyzing = ai.analyzingDetectionId == detection.id,
            isEnrichmentPending = detection.id in prioritizedEnrichmentIds,
            relatedCount = listState.relatedDetectionCounts[detection.id] ?: 0,
            selectionMode = selection.selectionMode,
            isSelected = detection.id in selection.selectedDetectionIds,
            onDetectionClick = onDetectionClick,
            onMarkReviewed = onMarkReviewed,
            onMarkFalsePositive = onMarkFalsePositive,
            onExpandToggle = onExpandToggle,
            onAnalyze = onAnalyze,
            onPrioritizeEnrichment = onPrioritizeEnrichment,
            onToggleSelection = onToggleSelection
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pullRefresh(pullRefreshState)
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = historyListState,
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Filter chips if filters active (only on history tab)
            if (filters.filterThreatLevel != null || filters.filterDeviceTypes.isNotEmpty()) {
                item(key = "filter_chips", contentType = "filters") {
                    ActiveFilterChips(
                        filters = filters,
                        viewModel = viewModel,
                        onShowFilterSheet = onShowFilterSheet
                    )
                }
            }

            // Search bar
            item(key = "search_bar", contentType = "search") {
                HistorySearchField(
                    externalQuery = filters.searchQuery,
                    onQueryChange = { viewModel.setSearchQuery(it) }
                )
            }

            // Section header with sort and FP toggle
            item(key = "section_header", contentType = "section_header") {
                HistorySectionHeader(
                    filters = filters,
                    hasCorrelations = listState.visibleCorrelations.isNotEmpty(),
                    falsePositiveCount = listState.falsePositiveCount,
                    baselineCount = listState.baselineCount,
                    viewModel = viewModel
                )
            }

            when {
                listState.isLoading -> {
                    item(key = "loading_state", contentType = "loading") {
                        HistoryLoadingState()
                    }
                }
                listState.items.isEmpty() -> {
                    item(key = "empty_state", contentType = "empty") {
                        if (listState.hasAnyDetections) {
                            // Filters (including "hide false positives") are hiding all results
                            FilteredEmptyState(
                                onClearFilters = {
                                    val onlyFpFilter = !viewModel.hasActiveFilters()
                                    viewModel.clearFilters()
                                    if (onlyFpFilter && filters.hideFalsePositives) {
                                        viewModel.toggleHideFalsePositives()
                                    }
                                }
                            )
                        } else {
                            // Genuinely no detections
                            HistoryNoDetectionsState(viewModel = viewModel)
                        }
                    }
                }
                else -> {
                    // Pattern alerts banner
                    if (listState.visibleCorrelations.isNotEmpty()) {
                        item(key = "pattern_alerts", contentType = "pattern_alerts") {
                            PatternAlertBanner(
                                correlatedThreats = listState.visibleCorrelations,
                                onDismiss = { viewModel.dismissCorrelation(it) }
                            )
                        }
                    }

                    // Selection mode action bar
                    if (selection.selectionMode) {
                        item(key = "selection_bar", contentType = "selection_bar") {
                            SelectionActionBar(
                                selectedCount = selection.selectedDetectionIds.size,
                                totalCount = listState.items.size,
                                onSelectAll = { viewModel.selectAllDetections(listState.items.map { it.id }) },
                                onCancel = { viewModel.toggleSelectionMode() },
                                onMarkReviewed = { viewModel.batchMarkReviewed() },
                                onMarkFalsePositive = { viewModel.batchMarkFalsePositive() }
                            )
                        }
                    }

                    if (filters.viewMode == DetectionViewMode.INCIDENTS && listState.visibleCorrelations.isNotEmpty()) {
                        // Incident-grouped view: correlated threats as incident cards,
                        // then uncorrelated detections below
                        items(
                            items = listState.visibleCorrelations,
                            key = { "incident_${it.id}" },
                            contentType = { "incident" }
                        ) { threat ->
                            IncidentCard(
                                correlatedThreat = threat,
                                onDetectionClick = onDetectionClick
                            )
                        }

                        val uncorrelated = listState.uncorrelatedItems
                        if (uncorrelated.isNotEmpty()) {
                            stickyHeader(key = "header_uncorrelated", contentType = "header") {
                                TimeGroupHeader(
                                    label = "Other Detections",
                                    count = uncorrelated.size,
                                    highestThreat = uncorrelatedHighestThreat
                                )
                            }
                            items(
                                items = uncorrelated,
                                key = { it.id },
                                contentType = { "detection" }
                            ) { detection ->
                                DetectionRow(detection)
                            }
                        }
                    } else {
                        // Time-grouped timeline view (default)
                        listState.groups.forEach { group ->
                            stickyHeader(key = group.key, contentType = "header") {
                                TimeGroupHeader(
                                    label = group.label,
                                    count = group.items.size,
                                    highestThreat = group.highestThreatScore
                                )
                            }
                            items(
                                items = group.items,
                                key = { it.id },
                                contentType = { "detection" }
                            ) { detection ->
                                DetectionRow(detection)
                            }
                        }
                    }
                }
            }
        }

        ListOrderPill(
            visible = listState.reorderPending,
            onClick = {
                viewModel.requestListReorder()
                coroutineScope.launch { historyListState.animateScrollToItem(0) }
            },
            modifier = Modifier.align(Alignment.TopCenter)
        )

        // Pull-to-refresh indicator with text
        Column(
            modifier = Modifier.align(Alignment.TopCenter),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            PullRefreshIndicator(
                refreshing = isRefreshing,
                state = pullRefreshState,
                contentColor = MaterialTheme.colorScheme.primary
            )
            AnimatedVisibility(
                visible = isRefreshing,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                Surface(
                    modifier = Modifier.padding(top = 4.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Text(
                        text = "Refreshing detections...",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
}

/**
 * One history row: own-device and place markers, then the swipeable card. All callbacks are
 * stable (id- or detection-based), so the row skips when its own values do not change.
 */
@Composable
private fun HistoryDetectionRow(
    detection: Detection,
    isOwnDevice: Boolean,
    placeTag: com.flockyou.baseline.BaselineAssessment?,
    advancedMode: Boolean,
    isExpanded: Boolean,
    isAnalyzing: Boolean,
    isEnrichmentPending: Boolean,
    relatedCount: Int,
    selectionMode: Boolean,
    isSelected: Boolean,
    onDetectionClick: (Detection) -> Unit,
    onMarkReviewed: (Detection) -> Unit,
    onMarkFalsePositive: (Detection) -> Unit,
    onExpandToggle: (String) -> Unit,
    onAnalyze: ((Detection) -> Unit)?,
    onPrioritizeEnrichment: (Detection) -> Unit,
    onToggleSelection: (String) -> Unit
) {
    if (isOwnDevice) OwnDeviceMarker()
    placeTag?.let { PlaceBaselineMarker(it) }
    SwipeableDetectionCard(
        detection = detection,
        onClick = remember<() -> Unit>(detection, onDetectionClick) { { onDetectionClick(detection) } },
        onMarkReviewed = onMarkReviewed,
        onMarkFalsePositive = onMarkFalsePositive,
        advancedMode = advancedMode,
        isExpanded = isExpanded,
        onExpandToggle = remember<() -> Unit>(detection.id, onExpandToggle) { { onExpandToggle(detection.id) } },
        onAnalyzeClick = onAnalyze,
        isAnalyzing = isAnalyzing,
        onPrioritizeEnrichment = onPrioritizeEnrichment,
        isEnrichmentPending = isEnrichmentPending,
        relatedCount = relatedCount,
        selectionMode = selectionMode,
        isSelected = isSelected,
        onToggleSelection = remember<() -> Unit>(detection.id, onToggleSelection) { { onToggleSelection(detection.id) } }
    )
}

/**
 * Search field. The text is held locally so typing never waits for the (asynchronous) filter
 * slice; a change made elsewhere (e.g. "Clear filters") is still picked up.
 */
@Composable
private fun HistorySearchField(
    externalQuery: String,
    onQueryChange: (String) -> Unit
) {
    var text by rememberSaveable { mutableStateOf(externalQuery) }
    // Values this field sent that the slice has not echoed back yet
    val pending = remember { ArrayDeque<String>() }
    LaunchedEffect(externalQuery) {
        val index = pending.indexOf(externalQuery)
        if (externalQuery == text) {
            // In sync (echoes may have been conflated away)
            pending.clear()
        } else if (index >= 0) {
            repeat(index + 1) { pending.removeFirst() }
        } else if (externalQuery != text) {
            pending.clear()
            text = externalQuery
        }
    }
    val update: (String) -> Unit = { value ->
        text = value
        pending.addLast(value)
        onQueryChange(value)
    }
    OutlinedTextField(
        value = text,
        onValueChange = update,
        modifier = Modifier.fillMaxWidth(),
        placeholder = { Text("Search detections...") },
        leadingIcon = {
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = "Search"
            )
        },
        trailingIcon = {
            if (text.isNotEmpty()) {
                IconButton(onClick = { update("") }) {
                    Icon(
                        imageVector = Icons.Default.Clear,
                        contentDescription = "Clear search"
                    )
                }
            }
        },
        singleLine = true,
        shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(
            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        )
    )
}

@Composable
private fun HistoryLoadingState() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator()
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "Loading detections...",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Empty history; collects the scanning flag only while shown. */
@Composable
private fun HistoryNoDetectionsState(viewModel: MainViewModel) {
    val topBar by viewModel.topBarState.collectAsStateWithLifecycle()
    EmptyState(
        isScanning = topBar.isScanning,
        onStartScanning = { viewModel.toggleScanning() }
    )
}

@Composable
private fun ActiveFilterChips(
    filters: DetectionFilterUiState,
    viewModel: MainViewModel,
    onShowFilterSheet: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Filter mode indicator
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Filter mode:",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FilterChip(
                selected = filters.filterMatchAll,
                onClick = { viewModel.setFilterMatchAll(!filters.filterMatchAll) },
                label = { Text(if (filters.filterMatchAll) "Match ALL" else "Match ANY") },
                leadingIcon = {
                    Icon(
                        imageVector = if (filters.filterMatchAll) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                }
            )
        }

        // Active filter chips
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            filters.filterThreatLevel?.let { level ->
                FilterChip(
                    selected = true,
                    onClick = { viewModel.setThreatFilter(null) },
                    label = { Text(level.name) },
                    trailingIcon = {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Remove filter",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                )
            }
        }

        // Device type filter chips (can have multiple now)
        if (filters.filterDeviceTypes.isNotEmpty()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                filters.filterDeviceTypes.take(3).forEach { type ->
                    FilterChip(
                        selected = true,
                        onClick = { viewModel.removeDeviceTypeFilter(type) },
                        label = { Text(type.name.replace("_", " ")) },
                        trailingIcon = {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Remove filter",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    )
                }
                if (filters.filterDeviceTypes.size > 3) {
                    FilterChip(
                        selected = true,
                        onClick = onShowFilterSheet,
                        label = { Text("+${filters.filterDeviceTypes.size - 3} more") }
                    )
                }
            }
        }
    }
}

@Composable
private fun HistorySectionHeader(
    filters: DetectionFilterUiState,
    hasCorrelations: Boolean,
    falsePositiveCount: Int,
    baselineCount: Int,
    viewModel: MainViewModel
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "DETECTION HISTORY",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // View mode toggle (Timeline / Incidents)
                if (hasCorrelations) {
                    val incidents = filters.viewMode == DetectionViewMode.INCIDENTS
                    IconButton(
                        onClick = {
                            viewModel.setViewMode(
                                if (incidents) DetectionViewMode.TIMELINE else DetectionViewMode.INCIDENTS
                            )
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = if (incidents) Icons.Default.ViewTimeline else Icons.Default.Layers,
                            contentDescription = "Switch to ${if (incidents) "Timeline" else "Incidents"}",
                            tint = if (incidents) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                // Sort button with dropdown
                var showSortMenu by remember { mutableStateOf(false) }
                Box {
                    IconButton(
                        onClick = { showSortMenu = true },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Sort,
                            contentDescription = "Sort by ${filters.sortOrder.label}",
                            tint = if (filters.sortOrder != SortOrder.NEWEST_FIRST)
                                MaterialTheme.colorScheme.primary
                            else
                                MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    DropdownMenu(
                        expanded = showSortMenu,
                        onDismissRequest = { showSortMenu = false }
                    ) {
                        SortOrder.entries.forEach { order ->
                            DropdownMenuItem(
                                text = { Text(order.label) },
                                onClick = {
                                    viewModel.setSortOrder(order)
                                    showSortMenu = false
                                },
                                leadingIcon = {
                                    if (filters.sortOrder == order) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = "Selected",
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            )
                        }
                    }
                }

                // FP filter toggle
                FilterChip(
                    selected = !filters.hideFalsePositives,
                    onClick = { viewModel.toggleHideFalsePositives() },
                    label = {
                        Text(
                            text = if (filters.hideFalsePositives) {
                                if (falsePositiveCount > 0) "Show FPs ($falsePositiveCount hidden)" else "FP filter on"
                            } else {
                                "Showing all"
                            },
                            style = MaterialTheme.typography.labelSmall
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = if (filters.hideFalsePositives)
                                Icons.Default.VisibilityOff
                            else
                                Icons.Default.Visibility,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                )
            }
        }

        // Place profiles: hide what is normal at a saved place
        if (baselineCount > 0 || filters.hideBaseline) {
            FilterChip(
                selected = filters.hideBaseline,
                onClick = { viewModel.toggleHideBaseline() },
                label = {
                    Text(
                        text = if (filters.hideBaseline) {
                            "Baseline hidden ($baselineCount)"
                        } else {
                            "Hide baseline ($baselineCount)"
                        },
                        style = MaterialTheme.typography.labelSmall
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Place,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                }
            )
        }
    }
}
