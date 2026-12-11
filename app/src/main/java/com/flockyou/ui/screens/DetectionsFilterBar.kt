package com.flockyou.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.components.DropdownFilterChip
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.ToggleFilterChip
import com.flockyou.ui.theme.FlockTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Chip row of the Detections screen (docs/ui-rework/designs/Detections.dc.html):
// "Needs review", "MEDIUM and up", "Sensor ▾", "Last 24 h ▾", then the FP and baseline chips, and the
// removable chips of filters set in the full filter sheet (threat level, device types, match ALL/ANY).
// Advanced mode adds a mono line with the FP threshold and the match mode (manifest 2a).

/** Device-type chips shown before collapsing the rest into "+N more". */
private const val MAX_DEVICE_TYPE_CHIPS = 3

/** Time-range options offered by the chip, in menu order. CUSTOM opens the full filter sheet. */
internal val TIME_RANGE_CHIP_OPTIONS: List<TimeRange> = listOf(
    TimeRange.LAST_HOUR,
    TimeRange.LAST_24H,
    TimeRange.LAST_7D,
    TimeRange.LAST_30D,
    TimeRange.CUSTOM
)

/** Short menu label of a time range: "Last hour", "Last 24 h", "Last 7 days", "Last 30 days", "All time", "Custom range...". */
internal fun timeRangeOptionLabel(range: TimeRange): String = when (range) {
    TimeRange.LAST_HOUR -> "Last hour"
    TimeRange.LAST_24H -> "Last 24 h"
    TimeRange.LAST_7D -> "Last 7 days"
    TimeRange.LAST_30D -> "Last 30 days"
    TimeRange.ALL_TIME -> "All time"
    TimeRange.CUSTOM -> "Custom range..."
}

/**
 * Chip summary of the time filter, or null when there is none (ALL_TIME). A custom range shows its dates
 * ("Mar 3 - Mar 5") when both ends are known, else "Custom range". Pure.
 */
internal fun timeRangeChipLabel(
    range: TimeRange,
    customStart: Long? = null,
    customEnd: Long? = null,
    locale: Locale = Locale.getDefault()
): String? = when (range) {
    TimeRange.ALL_TIME -> null
    TimeRange.CUSTOM -> if (customStart != null && customEnd != null) {
        val format = SimpleDateFormat("MMM d", locale)
        "${format.format(Date(customStart))} - ${format.format(Date(customEnd))}"
    } else {
        "Custom range"
    }
    else -> timeRangeOptionLabel(range)
}

/** Chip summary of the sensor filter: null when none, the sensor name for one, "N sensors" for more. Pure. */
internal fun protocolChipSummary(selected: Set<DetectionProtocol>): String? = when (selected.size) {
    0 -> null
    1 -> selected.first().displayName
    else -> "${selected.size} sensors"
}

/** "MEDIUM and up" (also when no minimum is set, as the design shows it), else "<LEVEL> and up". Pure. */
internal fun minThreatChipLabel(level: ThreatLevel?): String = "${(level ?: ThreatLevel.MEDIUM).name} and up"

/** The FP chip: "Show FPs (N hidden)" / "FP filter on" while hiding, "Hide FPs" while showing. Pure. */
internal fun falsePositiveChipLabel(hideFalsePositives: Boolean, hiddenCount: Int): String = when {
    !hideFalsePositives -> "Hide FPs"
    hiddenCount > 0 -> "Show FPs ($hiddenCount hidden)"
    else -> "FP filter on"
}

/** The baseline chip: "Baseline hidden (N)" / "Hide baseline (N)". Pure. */
internal fun baselineChipLabel(hideBaseline: Boolean, baselineCount: Int): String =
    if (hideBaseline) "Baseline hidden ($baselineCount)" else "Hide baseline ($baselineCount)"

/** Advanced line (manifest 2a): "FP threshold 0.60 · Match ALL". Pure. */
internal fun advancedFilterSummary(fpFilterThreshold: Float, matchAll: Boolean): String =
    String.format(Locale.ROOT, "FP threshold %.2f", fpFilterThreshold) +
        " · " + if (matchAll) "Match ALL" else "Match ANY"

/** Human name of a device type for its removable chip ("FLOCK SAFETY CAMERA" -> as the old chip read). Pure. */
internal fun deviceTypeChipLabel(type: DeviceType): String = type.name.replace("_", " ")

/** TalkBack action of a removable chip (drawn with a close glyph): "Double-tap to remove filter". */
internal const val REMOVE_FILTER_ACTION = "remove filter"

/** TalkBack action of the "+N more" chip. */
internal const val OPEN_ALL_FILTERS_ACTION = "open all filters"

/** Names what a tap on the chip does; outer semantics win over the chip's own click label. */
private fun Modifier.chipActionLabel(label: String, action: () -> Unit): Modifier =
    semantics { onClick(label = label) { action(); true } }

/**
 * Horizontally scrolling chip row. Every change goes straight to the ViewModel setters; nothing is filtered
 * here.
 *
 * @param falsePositiveCount detections hidden by the FP filter
 * @param baselineCount detections normal at a saved place (the baseline chip shows when > 0 or active)
 * @param onOpenAllFilters opens the full filter sheet (custom time range, "+N more" device types)
 * @param quietedTrackerCount trackers hidden by the quiet-tracker switches (chip shows when > 0)
 */
@Composable
internal fun DetectionsFilterBar(
    filters: DetectionFilterUiState,
    falsePositiveCount: Int,
    baselineCount: Int,
    onNeedsReviewChange: (Boolean) -> Unit,
    onMinThreatLevelChange: (ThreatLevel?) -> Unit,
    onToggleProtocol: (DetectionProtocol) -> Unit,
    onClearProtocols: () -> Unit,
    onTimeRangeChange: (TimeRange) -> Unit,
    onToggleHideFalsePositives: () -> Unit,
    onToggleHideBaseline: () -> Unit,
    onClearThreatLevel: () -> Unit,
    onRemoveDeviceType: (DeviceType) -> Unit,
    onMatchAllChange: (Boolean) -> Unit,
    onOpenAllFilters: () -> Unit,
    modifier: Modifier = Modifier,
    quietedTrackerCount: Int = 0,
    showQuietedTrackers: Boolean = false,
    onToggleShowQuietedTrackers: () -> Unit = {}
) {
    val advanced = LocalAdvancedMode.current
    val spacing = FlockTheme.spacing
    val protocolOptions = remember { DetectionProtocol.entries.toList() }
    val shownDeviceTypes = remember(filters.filterDeviceTypes) {
        filters.filterDeviceTypes.take(MAX_DEVICE_TYPE_CHIPS)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = spacing.lg),
            horizontalArrangement = Arrangement.spacedBy(spacing.sm)
        ) {
            ToggleFilterChip(
                label = "Needs review",
                selected = filters.filterNeedsReview,
                onToggle = { onNeedsReviewChange(!filters.filterNeedsReview) }
            )
            ToggleFilterChip(
                label = minThreatChipLabel(filters.filterMinThreatLevel),
                selected = filters.filterMinThreatLevel != null,
                onToggle = {
                    onMinThreatLevelChange(if (filters.filterMinThreatLevel != null) null else ThreatLevel.MEDIUM)
                }
            )
            DropdownFilterChip(
                label = "Sensor",
                selectedSummary = protocolChipSummary(filters.filterProtocols),
                options = protocolOptions,
                optionLabel = { it.displayName },
                isSelected = { it in filters.filterProtocols },
                onOptionClick = onToggleProtocol,
                multiSelect = true,
                onClear = onClearProtocols
            )
            DropdownFilterChip(
                label = timeRangeOptionLabel(TimeRange.ALL_TIME),
                selectedSummary = timeRangeChipLabel(
                    filters.filterTimeRange,
                    filters.filterCustomStartTime,
                    filters.filterCustomEndTime
                ),
                options = TIME_RANGE_CHIP_OPTIONS,
                optionLabel = ::timeRangeOptionLabel,
                isSelected = { it == filters.filterTimeRange },
                onOptionClick = { range ->
                    if (range == TimeRange.CUSTOM) onOpenAllFilters() else onTimeRangeChange(range)
                },
                onClear = { onTimeRangeChange(TimeRange.ALL_TIME) }
            )
            ToggleFilterChip(
                label = falsePositiveChipLabel(filters.hideFalsePositives, falsePositiveCount),
                // Selected = FPs are shown (the user lifted the filter), as the history chip was.
                selected = !filters.hideFalsePositives,
                onToggle = onToggleHideFalsePositives,
                leadingIcon = if (filters.hideFalsePositives) Icons.Filled.VisibilityOff else Icons.Filled.Visibility
            )
            if (baselineCount > 0 || filters.hideBaseline) {
                ToggleFilterChip(
                    label = baselineChipLabel(filters.hideBaseline, baselineCount),
                    selected = filters.hideBaseline,
                    onToggle = onToggleHideBaseline,
                    leadingIcon = Icons.Filled.Place
                )
            }
            // Quiet trackers (QuietTrackerPolicy): the way back to the rows the brand switches hide
            com.flockyou.ui.components.quietTrackersRowLabel(quietedTrackerCount, showQuietedTrackers)?.let { label ->
                ToggleFilterChip(
                    label = label,
                    selected = showQuietedTrackers,
                    onToggle = onToggleShowQuietedTrackers,
                    leadingIcon = if (showQuietedTrackers) Icons.Filled.Visibility else Icons.Filled.VisibilityOff
                )
            }
            // Filters set in the full sheet stay visible and removable here.
            filters.filterThreatLevel?.let { level ->
                ToggleFilterChip(
                    label = level.name,
                    selected = true,
                    onToggle = onClearThreatLevel,
                    leadingIcon = Icons.Filled.Close,
                    modifier = Modifier.chipActionLabel(REMOVE_FILTER_ACTION, onClearThreatLevel)
                )
            }
            shownDeviceTypes.forEach { type ->
                val remove = { onRemoveDeviceType(type) }
                ToggleFilterChip(
                    label = deviceTypeChipLabel(type),
                    selected = true,
                    onToggle = remove,
                    leadingIcon = Icons.Filled.Close,
                    modifier = Modifier.chipActionLabel(REMOVE_FILTER_ACTION, remove)
                )
            }
            if (filters.filterDeviceTypes.size > MAX_DEVICE_TYPE_CHIPS) {
                ToggleFilterChip(
                    label = "+${filters.filterDeviceTypes.size - MAX_DEVICE_TYPE_CHIPS} more",
                    selected = true,
                    onToggle = onOpenAllFilters,
                    modifier = Modifier.chipActionLabel(OPEN_ALL_FILTERS_ACTION, onOpenAllFilters)
                )
            }
            if (filters.filterThreatLevel != null || filters.filterDeviceTypes.isNotEmpty()) {
                ToggleFilterChip(
                    label = if (filters.filterMatchAll) "Match ALL" else "Match ANY",
                    selected = filters.filterMatchAll,
                    onToggle = { onMatchAllChange(!filters.filterMatchAll) }
                )
            }
        }
        if (advanced) {
            Text(
                text = advancedFilterSummary(filters.fpFilterThreshold, filters.filterMatchAll),
                style = FlockTheme.typography.dataSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = spacing.lg, vertical = spacing.xxs)
            )
        }
    }
}
