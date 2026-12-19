package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.theme.FlockTheme

// Small routes shared by the pushed Flipper screen (SensorPushScreens.kt), the
// Detections tab (filter sheet) and Home (AI result dialog). Each collects only the feature slices
// it shows.

/**
 * Flipper screen: the Flipper section items ([flipperSensorItems]) in their own list, plus its dialogs.
 * Collects only the Flipper slices (see [rememberFlipperSensorTabState], which also counts one visit per entry).
 *
 * @param pagerSettled kept for the existing caller; the visit is counted once per entry regardless. The name
 *   predates the removed pager.
 * @param onNavigateToFlipperSettings null leaves the "Flipper settings" link out.
 */
@Composable
internal fun FlipperTabRoute(
    viewModel: MainViewModel,
    @Suppress("UNUSED_PARAMETER") pagerSettled: Boolean,
    onNavigateToActiveProbes: () -> Unit,
    onNavigateToFlipperSettings: (() -> Unit)? = null
) {
    val state = rememberFlipperSensorTabState(viewModel)
    val advanced = LocalAdvancedMode.current

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        flipperSensorItemsImpl(
            state = state,
            advanced = advanced,
            onNavigateToActiveProbes = onNavigateToActiveProbes,
            onNavigateToFlipperSettings = onNavigateToFlipperSettings
        )
    }
    FlipperSensorDialogs(state = state, viewModel = viewModel)
}

/** Filter bottom sheet; collects the filter slice only while it is open. */
@Composable
internal fun FilterSheetHost(viewModel: MainViewModel, onDismiss: () -> Unit) {
    val filters by viewModel.detectionFilterState.collectAsStateWithLifecycle()
    FilterBottomSheet(
        currentThreatFilters = filters.filterThreatLevels,
        currentTypeFilters = filters.filterDeviceTypes,
        filterMatchAll = filters.filterMatchAll,
        filterProtocols = filters.filterProtocols,
        filterTimeRange = filters.filterTimeRange,
        filterCustomStartTime = filters.filterCustomStartTime,
        filterCustomEndTime = filters.filterCustomEndTime,
        filterSignalStrength = filters.filterSignalStrength,
        filterActiveOnly = filters.filterActiveOnly,
        onThreatLevelToggle = { viewModel.toggleThreatLevelFilter(it) },
        onTypeFilterToggle = { viewModel.toggleDeviceTypeFilter(it) },
        onMatchAllChange = { viewModel.setFilterMatchAll(it) },
        onProtocolToggle = { viewModel.toggleProtocolFilter(it) },
        onTimeRangeChange = { viewModel.setTimeRange(it) },
        onCustomTimeRangeChange = { start, end -> viewModel.setCustomTimeRange(start, end) },
        onSignalStrengthToggle = { viewModel.toggleSignalStrengthFilter(it) },
        onActiveOnlyChange = { viewModel.setActiveOnly(it) },
        onClearFilters = { viewModel.clearFilters() },
        onDismiss = onDismiss
    )
}

/** AI analysis result dialog; radio names come precomputed from the AI slice. */
@Composable
internal fun AiAnalysisResultHost(viewModel: MainViewModel) {
    val ai by viewModel.aiAnalysisState.collectAsStateWithLifecycle()
    ai.analysisResult?.let { result ->
        AiAnalysisResultDialog(
            result = result,
            onDismiss = { viewModel.clearAnalysisResult() },
            literals = ai.radioNames
        )
    }
}
