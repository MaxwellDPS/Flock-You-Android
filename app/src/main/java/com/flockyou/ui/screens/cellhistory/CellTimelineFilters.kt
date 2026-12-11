package com.flockyou.ui.screens.cellhistory

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import com.flockyou.ui.components.CustomDateRangePicker
import com.flockyou.ui.components.DropdownFilterChip
import com.flockyou.ui.components.ToggleFilterChip
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.theme.FlockTheme

/*
 * Search field and filter chip row of the cell tower timeline. The filtering itself happens in
 * CellHistoryViewModel; these composables only show the current filter and forward changes.
 */

/** Trust chips. Mapped by name to the ViewModel's trust filter values. */
enum class TimelineTrustChip(val label: String) {
    NEW("New"),
    KNOWN("Known"),
    TRUSTED("Trusted")
}

/** Network generations offered as chips; the values are the ones the ViewModel filters on. */
internal val TIMELINE_GENERATIONS = listOf("2G", "3G", "4G", "5G")

/** Trust chips after "New towers" in the chip row (Known, Trusted). */
private val SECONDARY_TRUST_CHIPS = TimelineTrustChip.entries.filter { it != TimelineTrustChip.NEW }

/** What the chip row shows. Built once per filter change in [CellTimelineScreen]. */
@Immutable
data class CellTimelineFilterUi(
    val text: String = "",
    val generations: Set<String> = emptySet(),
    val trust: Set<TimelineTrustChip> = emptySet(),
    val anomaliesOnly: Boolean = false,
    val sims: Set<Int> = emptySet(),
    val dateFromMillis: Long? = null,
    val dateToMillis: Long? = null,
    val categories: Set<CellEventCategory> = emptySet()
) {
    val isActive: Boolean
        get() = text.isNotBlank() || generations.isNotEmpty() || trust.isNotEmpty() || anomaliesOnly ||
            sims.isNotEmpty() || dateFromMillis != null || dateToMillis != null || categories.isNotEmpty()
}

/** Filter callbacks, held in one stable object so the chip row does not recompose for new lambdas. */
@Stable
class CellTimelineFilterActions(
    val onText: (String) -> Unit,
    val onToggleGeneration: (String) -> Unit,
    val onToggleTrust: (TimelineTrustChip) -> Unit,
    val onAnomaliesOnly: (Boolean) -> Unit,
    val onToggleSim: (Int) -> Unit,
    val onDateRange: (Long?, Long?) -> Unit,
    val onToggleCategory: (CellEventCategory) -> Unit,
    val onClear: () -> Unit
)

/** Readable label for an event category, from its enum name (e.g. LAC_TAC_CHANGE -> "Lac tac change"). */
internal fun CellEventCategory.displayLabel(): String =
    name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }

/**
 * Search field (local text state; the ViewModel debounces) plus a horizontally scrolling chip row, laid out as in
 * docs/ui-rework/designs/CellTimeline.dc.html: date, network, New towers, Anomalies, SIM, then Known / Trusted,
 * event type and Clear.
 */
@Composable
fun CellTimelineFilterBar(
    filter: CellTimelineFilterUi,
    availableSims: List<Int>,
    actions: CellTimelineFilterActions,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        TimelineSearchField(text = filter.text, onText = actions.onText)
        TimelineChipRow(filter = filter, availableSims = availableSims, actions = actions)
    }
}

@Composable
private fun TimelineSearchField(text: String, onText: (String) -> Unit) {
    // Local state so typing never waits for the ViewModel; external clears (Clear filters) reset it.
    var local by rememberSaveable { mutableStateOf(text) }
    LaunchedEffect(text) { if (text != local && text.isEmpty()) local = text }
    val focus = LocalFocusManager.current
    val scheme = MaterialTheme.colorScheme
    // Design: a filled pill (fy-surface-variant) with a leading search glyph, no outline or indicator line.
    TextField(
        value = local,
        onValueChange = {
            local = it
            onText(it)
        },
        // Labelled for TalkBack: the placeholder is only a hint and disappears once text is typed.
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = "Search cell events" },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge,
        placeholder = { Text("Operator, cell ID, MCC-MNC, TAC, band", maxLines = 1) },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        trailingIcon = {
            if (local.isNotEmpty()) {
                IconButton(onClick = {
                    local = ""
                    onText("")
                }) {
                    Icon(Icons.Filled.Clear, contentDescription = "Clear search")
                }
            }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        shape = FlockTheme.shapes.full,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = scheme.surfaceVariant,
            unfocusedContainerColor = scheme.surfaceVariant,
            focusedTextColor = scheme.onSurface,
            unfocusedTextColor = scheme.onSurface,
            focusedPlaceholderColor = scheme.onSurfaceVariant,
            unfocusedPlaceholderColor = scheme.onSurfaceVariant,
            focusedLeadingIconColor = scheme.onSurfaceVariant,
            unfocusedLeadingIconColor = scheme.onSurfaceVariant,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
            cursorColor = scheme.primary
        )
    )
}

/** Date chip presets (design: "Last 24 h ▾"). [CUSTOM] opens the range picker. */
internal enum class TimelineDatePreset(val label: String, val spanMillis: Long?) {
    LAST_24_H("Last 24 h", 24L * 60 * 60 * 1000),
    LAST_7_D("Last 7 days", 7L * 24 * 60 * 60 * 1000),
    LAST_30_D("Last 30 days", 30L * 24 * 60 * 60 * 1000),
    CUSTOM("Custom range…", null)
}

/**
 * Chip row in the design's order: date, network, New towers, Anomalies, SIM (only with more than one SIM), then
 * the remaining filters the screen already offered (Known, Trusted, event type) and Clear.
 */
@Composable
private fun TimelineChipRow(
    filter: CellTimelineFilterUi,
    availableSims: List<Int>,
    actions: CellTimelineFilterActions
) {
    var showDatePicker by rememberSaveable { mutableStateOf(false) }
    // The preset the user picked last; only used for the chip's label while that range is still the active one.
    var datePreset by rememberSaveable { mutableStateOf<TimelineDatePreset?>(null) }
    val hasDateRange = filter.dateFromMillis != null || filter.dateToMillis != null
    // Chip summaries: recomputed only when their selection changes, not on every recomposition.
    val networkSummary = remember(filter.generations) {
        filter.generations.takeIf { it.isNotEmpty() }
            ?.let { selected -> TIMELINE_GENERATIONS.filter { it in selected }.joinToString(" · ") }
    }
    val simSummary = remember(filter.sims, availableSims) {
        when (filter.sims.size) {
            0 -> null
            1 -> simLabel(filter.sims.first())
            else -> availableSims.filter { it in filter.sims }.joinToString(" · ") { simLabel(it) }
        }
    }
    Row(
        // One group of filter chips; each chip reports its own selected state.
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        DropdownFilterChip(
            label = "Any date",
            selectedSummary = if (hasDateRange) {
                datePreset?.takeIf { it != TimelineDatePreset.CUSTOM && filter.dateToMillis == null }?.label
                    ?: dateRangeLabel(filter.dateFromMillis, filter.dateToMillis)
            } else {
                null
            },
            options = TimelineDatePreset.entries,
            optionLabel = { it.label },
            isSelected = { hasDateRange && it == (datePreset ?: TimelineDatePreset.CUSTOM) },
            onOptionClick = { preset ->
                val span = preset.spanMillis
                if (span == null) {
                    showDatePicker = true
                } else {
                    datePreset = preset
                    actions.onDateRange(System.currentTimeMillis() - span, null)
                }
            },
            onClear = if (hasDateRange) {
                {
                    datePreset = null
                    actions.onDateRange(null, null)
                }
            } else {
                null
            }
        )
        DropdownFilterChip(
            label = "Network",
            selectedSummary = networkSummary,
            options = TIMELINE_GENERATIONS,
            optionLabel = { it },
            isSelected = { it in filter.generations },
            onOptionClick = actions.onToggleGeneration,
            multiSelect = true,
            onClear = if (filter.generations.isNotEmpty()) {
                { filter.generations.forEach(actions.onToggleGeneration) }
            } else {
                null
            }
        )
        ToggleFilterChip(
            label = "New towers",
            selected = TimelineTrustChip.NEW in filter.trust,
            onToggle = { actions.onToggleTrust(TimelineTrustChip.NEW) }
        )
        ToggleFilterChip(
            label = "Anomalies",
            selected = filter.anomaliesOnly,
            onToggle = { actions.onAnomaliesOnly(!filter.anomaliesOnly) },
            leadingIcon = Icons.Filled.Warning
        )
        if (availableSims.size > 1) {
            DropdownFilterChip(
                label = "SIM",
                selectedSummary = simSummary,
                options = availableSims,
                optionLabel = { simLabel(it) },
                isSelected = { it in filter.sims },
                onOptionClick = actions.onToggleSim,
                multiSelect = true,
                onClear = if (filter.sims.isNotEmpty()) {
                    { filter.sims.forEach(actions.onToggleSim) }
                } else {
                    null
                }
            )
        }
        SECONDARY_TRUST_CHIPS.forEach { chip ->
            ToggleFilterChip(
                label = chip.label,
                selected = chip in filter.trust,
                onToggle = { actions.onToggleTrust(chip) }
            )
        }
        DropdownFilterChip(
            label = "Event type",
            selectedSummary = when (filter.categories.size) {
                0 -> null
                1 -> filter.categories.first().displayLabel()
                else -> "${filter.categories.size} types"
            },
            options = CellEventCategory.entries,
            optionLabel = { it.displayLabel() },
            isSelected = { it in filter.categories },
            onOptionClick = actions.onToggleCategory,
            multiSelect = true,
            onClear = if (filter.categories.isNotEmpty()) {
                { filter.categories.forEach(actions.onToggleCategory) }
            } else {
                null
            }
        )
        if (filter.isActive) {
            TextButton(
                onClick = actions.onClear,
                modifier = Modifier.heightIn(min = FlockTheme.sizes.touchTarget)
            ) {
                Text("Clear")
            }
        }
    }

    if (showDatePicker) {
        CustomDateRangePicker(
            initialStart = filter.dateFromMillis,
            initialEnd = filter.dateToMillis,
            onConfirm = { start, end ->
                datePreset = TimelineDatePreset.CUSTOM
                actions.onDateRange(start, end)
                showDatePicker = false
            },
            onDismiss = { showDatePicker = false }
        )
    }
}

/** SIM slots are 0-based in the cellular events; users see "SIM 1", "SIM 2". */
internal fun simLabel(slot: Int): String = "SIM ${slot + 1}"

private fun dateRangeLabel(from: Long?, to: Long?): String = when {
    from == null && to == null -> "Any date"
    from != null && to != null -> "${UiTimeFormat.format(from, "d MMM")} – ${UiTimeFormat.format(to, "d MMM")}"
    from != null -> "From ${UiTimeFormat.format(from, "d MMM")}"
    else -> "Until ${UiTimeFormat.format(to!!, "d MMM")}"
}
