package com.flockyou.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.FilterAltOff
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.SelectableChipColors
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/*
 * Filter chips for the list screens (docs/ui-rework/designs/Detections.dc.html: "Needs review",
 * "MEDIUM and up", "Sensor ▾", "Last 24 h ▾").
 *
 * Colours follow the design: selected chips are fy-secondary-container with fy-on-secondary-container,
 * unselected chips are outlined (fy-outline) with fy-on-surface text. The pairs are checked in
 * ComponentContrastTest ("FilterChipMenu: ..."). M3 chips already pad themselves to the 48dp touch target.
 */

@Composable
private fun flockFilterChipColors(): SelectableChipColors {
    val scheme = MaterialTheme.colorScheme
    return FilterChipDefaults.filterChipColors(
        containerColor = scheme.surface.copy(alpha = 0f),
        labelColor = scheme.onSurface,
        iconColor = scheme.onSurfaceVariant,
        selectedContainerColor = scheme.secondaryContainer,
        selectedLabelColor = scheme.onSecondaryContainer,
        selectedLeadingIconColor = scheme.onSecondaryContainer,
        selectedTrailingIconColor = scheme.onSecondaryContainer
    )
}

@Composable
private fun flockFilterChipBorder(selected: Boolean) = FilterChipDefaults.filterChipBorder(
    enabled = true,
    selected = selected,
    borderColor = MaterialTheme.colorScheme.outline,
    selectedBorderColor = MaterialTheme.colorScheme.secondaryContainer
)

/**
 * An on/off filter chip. When selected it shows a check mark (or [leadingIcon] when given), so the state is
 * never conveyed by colour alone.
 */
@Composable
fun ToggleFilterChip(
    label: String,
    selected: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null
) {
    val iconSize = FilterChipDefaults.IconSize
    FilterChip(
        selected = selected,
        onClick = onToggle,
        label = { Text(text = label, maxLines = 1) },
        modifier = modifier,
        leadingIcon = when {
            leadingIcon != null -> {
                { Icon(imageVector = leadingIcon, contentDescription = null, modifier = Modifier.size(iconSize)) }
            }
            selected -> {
                { Icon(imageVector = Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(iconSize)) }
            }
            else -> null
        },
        shape = FlockTheme.shapes.sm,
        colors = flockFilterChipColors(),
        border = flockFilterChipBorder(selected)
    )
}

/** Content description of a [DropdownFilterChip], e.g. "Sensor filter, Bluetooth LE" or "Sensor filter, any". */
internal fun dropdownFilterChipDescription(label: String, selectedSummary: String?): String =
    "$label filter, ${selectedSummary ?: "any"}"

/**
 * A chip that opens a menu of options: "label ▾" when nothing is chosen, the [selectedSummary] (selected
 * styling) when something is.
 *
 * @param selectedSummary short text of the current choice (e.g. "Bluetooth LE", "2 sensors"); null = no filter
 * @param isSelected whether an option shows a check mark in the menu
 * @param onOptionClick called when an option is tapped; the caller updates the filter
 * @param multiSelect keep the menu open after a tap so several options can be toggled
 * @param onClear when given and a choice is active, the menu ends with a "Clear" item
 */
@Composable
fun <T> DropdownFilterChip(
    label: String,
    selectedSummary: String?,
    options: List<T>,
    optionLabel: (T) -> String,
    isSelected: (T) -> Boolean,
    onOptionClick: (T) -> Unit,
    modifier: Modifier = Modifier,
    multiSelect: Boolean = false,
    onClear: (() -> Unit)? = null
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val active = selectedSummary != null
    val scheme = MaterialTheme.colorScheme
    val iconSize = FilterChipDefaults.IconSize
    val description = dropdownFilterChipDescription(label, selectedSummary)

    Box(modifier = modifier) {
        FilterChip(
            selected = active,
            onClick = { expanded = true },
            label = { Text(text = selectedSummary ?: label, maxLines = 1) },
            // Read as "Sensor filter, Bluetooth LE, drop-down list"; the selected state comes from the chip.
            modifier = Modifier.semantics {
                contentDescription = description
                role = Role.DropdownList
            },
            leadingIcon = if (active) {
                { Icon(imageVector = Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(iconSize)) }
            } else {
                null
            },
            trailingIcon = {
                Icon(imageVector = Icons.Filled.ArrowDropDown, contentDescription = null, modifier = Modifier.size(iconSize))
            },
            shape = FlockTheme.shapes.sm,
            colors = flockFilterChipColors(),
            border = flockFilterChipBorder(active)
        )
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = scheme.surface,
            tonalElevation = FlockTheme.elevation.level0,
            shadowElevation = FlockTheme.elevation.level2
        ) {
            val itemColors = MenuDefaults.itemColors(
                textColor = scheme.onSurface,
                leadingIconColor = scheme.primary,
                trailingIconColor = scheme.onSurfaceVariant
            )
            options.forEach { option ->
                val checked = isSelected(option)
                DropdownMenuItem(
                    text = { Text(text = optionLabel(option)) },
                    onClick = {
                        onOptionClick(option)
                        if (!multiSelect) expanded = false
                    },
                    // Multi-select options read as checkboxes ("checked" / "not checked"), single-select options as
                    // radio buttons ("selected"), so the check mark is never the only cue.
                    modifier = Modifier.semantics {
                        if (multiSelect) {
                            role = Role.Checkbox
                            toggleableState = ToggleableState(checked)
                        } else {
                            role = Role.RadioButton
                            selected = checked
                        }
                    },
                    leadingIcon = {
                        if (checked) {
                            Icon(imageVector = Icons.Filled.Check, contentDescription = null)
                        } else {
                            // Keeps labels aligned whether or not they are checked.
                            Spacer(Modifier.size(FlockTheme.sizes.iconMd))
                        }
                    },
                    colors = itemColors
                )
            }
            if (onClear != null && active) {
                HorizontalDivider(color = scheme.outlineVariant)
                DropdownMenuItem(
                    text = { Text(text = "Clear") },
                    onClick = {
                        onClear()
                        expanded = false
                    },
                    leadingIcon = { Icon(imageVector = Icons.Outlined.FilterAltOff, contentDescription = null) },
                    colors = MenuDefaults.itemColors(
                        textColor = scheme.onSurface,
                        leadingIconColor = scheme.onSurfaceVariant
                    )
                )
            }
        }
    }
}

// ---- Previews -------------------------------------------------------------------------------

private enum class PreviewSensor(val label: String) { BLUETOOTH("Bluetooth LE"), WIFI("Wi-Fi"), CELL("Cellular") }

@Composable
private fun FilterChipMenuPreviewContent(darkTheme: Boolean) {
    FlockYouTheme(darkTheme = darkTheme) {
        Surface(color = MaterialTheme.colorScheme.background) {
            Column(
                modifier = Modifier.padding(FlockTheme.spacing.lg),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
            ) {
                var needsReview by remember { mutableStateOf(true) }
                var mediumUp by remember { mutableStateOf(false) }
                var sensors by remember { mutableStateOf(setOf<PreviewSensor>()) }
                var window by remember { mutableStateOf<String?>("Last 24 h") }
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                ) {
                    ToggleFilterChip("Needs review", needsReview, { needsReview = !needsReview })
                    ToggleFilterChip("MEDIUM and up", mediumUp, { mediumUp = !mediumUp })
                    DropdownFilterChip(
                        label = "Sensor",
                        selectedSummary = when (sensors.size) {
                            0 -> null
                            1 -> sensors.first().label
                            else -> "${sensors.size} sensors"
                        },
                        options = PreviewSensor.entries,
                        optionLabel = { it.label },
                        isSelected = { it in sensors },
                        onOptionClick = { sensors = if (it in sensors) sensors - it else sensors + it },
                        multiSelect = true,
                        onClear = { sensors = emptySet() }
                    )
                    DropdownFilterChip(
                        label = "Time",
                        selectedSummary = window,
                        options = listOf("Last hour", "Last 24 h", "Last 7 days"),
                        optionLabel = { it },
                        isSelected = { it == window },
                        onOptionClick = { window = it },
                        onClear = { window = null }
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                    ToggleFilterChip("Sensors", selected = false, onToggle = {}, leadingIcon = Icons.Outlined.Sensors)
                    DropdownFilterChip(
                        label = "Sensor",
                        selectedSummary = null,
                        options = PreviewSensor.entries,
                        optionLabel = { it.label },
                        isSelected = { false },
                        onOptionClick = {}
                    )
                }
            }
        }
    }
}

@Preview(name = "FilterChipMenu dark", widthDp = 390)
@Composable
private fun FilterChipMenuDarkPreview() = FilterChipMenuPreviewContent(darkTheme = true)

@Preview(name = "FilterChipMenu light", widthDp = 390)
@Composable
private fun FilterChipMenuLightPreview() = FilterChipMenuPreviewContent(darkTheme = false)
