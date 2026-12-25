package com.flockyou.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle

// Small routes shared by the pushed Flipper screen (SensorPushScreens.kt), the
// Detections tab (filter sheet) and Home (AI result dialog). Each collects only the feature slices
// it shows.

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
