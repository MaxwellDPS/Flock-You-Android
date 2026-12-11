package com.flockyou.ui.screens

import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.Immutable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.data.CellularPattern
import com.flockyou.data.CellularThresholds
import com.flockyou.data.FeasibilityLevel
import com.flockyou.data.PatternFeasibility
import com.flockyou.data.ProtocolFeasibility
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.ui.components.ExpandableSection
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.SectionHeader
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SettingsRow
import com.flockyou.ui.components.SliderRow
import com.flockyou.ui.components.SwitchRow
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import com.flockyou.ui.theme.tintedContainer

// ==================== Common Components ====================
//
// Building blocks of the per-sensor settings bodies (Settings > Protection > <sensor>, and the legacy
// DetectionSettingsScreen tabs). The older helpers (GlobalToggleCard, ThresholdsSectionCard,
// FeasibilityInfoBanner, PatternToggleCard, ThresholdSlider) keep their signatures; they are restyled
// onto the shared settings components and FlockTheme tokens.

@Composable
internal fun GlobalToggleCard(
    title: String,
    description: String,
    icon: ImageVector,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    enabledCount: Int,
    totalCount: Int
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(
            containerColor = if (enabled) {
                MaterialTheme.colorScheme.primary.tintedContainer()
            } else {
                MaterialTheme.colorScheme.surface
            }
        )
    ) {
        // Controlled, not the optimistic SwitchRow: the master toggle may be refused or deferred by the caller
        // (Ultrasonic asks for microphone consent first), so the switch must follow [enabled], never run ahead.
        SettingsRow(
            title = title,
            subtitle = "$description\n$enabledCount of $totalCount patterns on",
            icon = icon,
            modifier = Modifier.toggleable(
                value = enabled,
                role = Role.Switch,
                onValueChange = onToggle
            ),
            trailing = { Switch(checked = enabled, onCheckedChange = null) }
        )
    }
}

/** Collapsible thresholds card with hoisted state. Kept for existing callers; delegates to [ExpandableSection]. */
@Composable
internal fun ThresholdsSectionCard(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable () -> Unit
) {
    ExpandableSection(
        title = title,
        expanded = expanded,
        onExpandedChange = { onToggle() },
        icon = Icons.Default.Tune
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
            content()
        }
    }
}

/**
 * "Thresholds" section of a sensor page: collapsed in simple mode, expanded in advanced mode (the saved state
 * resets when the mode changes).
 */
@Composable
internal fun ThresholdsSection(
    title: String = "Thresholds",
    subtitle: String? = "Fine-tune when this sensor raises an alert",
    content: @Composable () -> Unit
) {
    val advanced = LocalAdvancedMode.current
    ExpandableSection(
        title = title,
        initiallyExpanded = advanced,
        subtitle = subtitle,
        icon = Icons.Default.Tune
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
            content()
        }
    }
}

/** The privilege-mode note of a protocol (what works in this install mode). */
@Composable
internal fun FeasibilityInfoBanner(
    feasibility: ProtocolFeasibility
) {
    val accent = feasibilityAccent(feasibility.level)
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(
            containerColor = accent.tintedContainer()
        )
    ) {
        // One node: the level name is in the text, so the meaning never rests on the accent colour alone.
        Row(
            modifier = Modifier
                .padding(FlockTheme.spacing.md)
                .semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Icon(
                imageVector = when (feasibility.level) {
                    FeasibilityLevel.FULL -> Icons.Default.CheckCircle
                    FeasibilityLevel.DEGRADED -> Icons.Default.Info
                    FeasibilityLevel.HEURISTIC_ONLY -> Icons.Default.Warning
                    FeasibilityLevel.NOT_FEASIBLE -> Icons.Default.Error
                },
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(FlockTheme.sizes.iconMd)
            )
            Column {
                Text(
                    text = "${feasibility.level.displayName}: ${feasibility.summary}",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                feasibility.upgradeNote?.let { note ->
                    Spacer(modifier = Modifier.height(FlockTheme.spacing.xs))
                    Text(
                        text = note,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun feasibilityAccent(level: FeasibilityLevel?): Color = when (level) {
    FeasibilityLevel.FULL -> FlockTheme.colors.statusActive
    FeasibilityLevel.DEGRADED -> MaterialTheme.colorScheme.tertiary
    FeasibilityLevel.HEURISTIC_ONLY -> FlockTheme.colors.statusWarning
    FeasibilityLevel.NOT_FEASIBLE -> MaterialTheme.colorScheme.error
    null -> MaterialTheme.colorScheme.onSurfaceVariant
}

/** One pattern toggle in its own card. Kept for existing callers; the row itself is [PatternSwitchRow]. */
@Composable
internal fun PatternToggleCard(
    name: String,
    description: String,
    enabled: Boolean,
    globalEnabled: Boolean,
    onToggle: (Boolean) -> Unit,
    feasibilityNote: String? = null,
    feasibilityLevel: FeasibilityLevel? = null
) {
    SettingsGroup {
        PatternSwitchRow(
            name = name,
            description = description,
            enabled = enabled,
            globalEnabled = globalEnabled,
            onToggle = onToggle,
            feasibilityNote = feasibilityNote,
            feasibilityLevel = feasibilityLevel
        )
    }
}

/**
 * One device-list row: a [SwitchRow] with the pattern name and description, the privilege-mode note of the
 * pattern when there is one, and in advanced mode the enum name and default in mono.
 *
 * The switch is disabled while the sensor is off or when the pattern cannot work in this privilege mode.
 */
@Composable
internal fun PatternSwitchRow(
    name: String,
    description: String,
    enabled: Boolean,
    globalEnabled: Boolean,
    onToggle: (Boolean) -> Unit,
    feasibilityNote: String? = null,
    feasibilityLevel: FeasibilityLevel? = null,
    enumName: String? = null,
    defaultEnabled: Boolean? = null
) {
    val advanced = LocalAdvancedMode.current
    val isNotFeasible = feasibilityLevel == FeasibilityLevel.NOT_FEASIBLE
    val effectiveEnabled = globalEnabled && !isNotFeasible
    val showTechnical = advanced && (enumName != null || defaultEnabled != null)

    Column(modifier = Modifier.fillMaxWidth()) {
        SwitchRow(
            title = name,
            subtitle = description,
            checked = enabled && effectiveEnabled,
            onCheckedChange = onToggle,
            enabled = effectiveEnabled
        )
        if (feasibilityNote != null || showTechnical) {
            Column(
                modifier = Modifier.padding(
                    start = FlockTheme.spacing.lg,
                    end = FlockTheme.spacing.lg,
                    bottom = FlockTheme.spacing.md
                ),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
            ) {
                if (feasibilityNote != null) {
                    Text(
                        text = feasibilityNote,
                        style = MaterialTheme.typography.labelSmall,
                        color = when (feasibilityLevel) {
                            FeasibilityLevel.NOT_FEASIBLE -> MaterialTheme.colorScheme.error
                            FeasibilityLevel.HEURISTIC_ONLY -> FlockTheme.colors.statusWarning
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                if (showTechnical) {
                    Text(
                        text = patternTechnicalLabel(enumName, defaultEnabled, feasibilityLevel),
                        style = FlockTheme.typography.dataSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/** "SIGNAL_SPIKE · default on · feasibility HEURISTIC_ONLY" (parts that are null are left out). */
internal fun patternTechnicalLabel(
    enumName: String?,
    defaultEnabled: Boolean?,
    feasibilityLevel: FeasibilityLevel?
): String = listOfNotNull(
    enumName,
    defaultEnabled?.let { if (it) "default on" else "default off" },
    feasibilityLevel?.let { "feasibility ${it.name}" }
).joinToString(" · ")

// ==================== Device lists ====================

/** Title of the group that collects patterns not named in any other group. */
internal const val OTHER_GROUP_TITLE = "Other"

/** A themed group of patterns in a sensor's device list. */
@Immutable
internal data class PatternGroup<T : Enum<T>>(val title: String, val patterns: List<T>)

/**
 * Builds the device-list groups of a sensor. Every value of [all] is listed exactly once: values not named in
 * [groups] (e.g. a pattern added later) go into the "Other" group (appended when [groups] has none), so nothing silently disappears.
 * Called once per sensor at file level, never in composition.
 */
internal fun <T : Enum<T>> patternGroups(
    all: Array<T>,
    vararg groups: Pair<String, List<T>>
): List<PatternGroup<T>> {
    val seen = mutableSetOf<T>()
    // Keyed by title: group titles are lazy-list keys, so a repeated title is merged, never duplicated.
    val byTitle = LinkedHashMap<String, MutableList<T>>()
    groups.forEach { (title, patterns) ->
        val unique = patterns.filter { it in all && seen.add(it) }
        if (unique.isNotEmpty()) byTitle.getOrPut(title) { mutableListOf() } += unique
    }
    val rest = all.filter { it !in seen }
    if (rest.isNotEmpty()) byTitle.getOrPut(OTHER_GROUP_TITLE) { mutableListOf() } += rest
    return byTitle.map { (title, patterns) -> PatternGroup(title, patterns.toList()) }
}

/** Display text of a pattern enum, passed in because the seven pattern enums share no interface. */
@Immutable
internal class PatternText<T : Enum<T>>(
    val displayName: (T) -> String,
    val description: (T) -> String,
    val defaultEnabled: (T) -> Boolean
)

/**
 * One device-list group: section header with "N of M on", then a [SettingsGroup] of [PatternSwitchRow]s.
 */
@Composable
internal fun <T : Enum<T>> PatternGroupCard(
    group: PatternGroup<T>,
    enabledPatterns: Set<T>,
    globalEnabled: Boolean,
    text: PatternText<T>,
    feasibility: Map<T, PatternFeasibility?>,
    onTogglePattern: (T, Boolean) -> Unit
) {
    val onCount = remember(group, enabledPatterns) { group.patterns.count { it in enabledPatterns } }
    Column(modifier = Modifier.fillMaxWidth()) {
        SectionHeader(
            title = group.title,
            action = {
                Text(
                    text = "$onCount of ${group.patterns.size} on",
                    style = FlockTheme.typography.dataSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        )
        SettingsGroup {
            group.patterns.forEachIndexed { index, pattern ->
                if (index > 0) SettingsDivider()
                val patternFeasibility = feasibility[pattern]
                PatternSwitchRow(
                    name = text.displayName(pattern),
                    description = text.description(pattern),
                    enabled = pattern in enabledPatterns,
                    globalEnabled = globalEnabled,
                    onToggle = { onTogglePattern(pattern, it) },
                    feasibilityNote = patternFeasibility?.note,
                    feasibilityLevel = patternFeasibility?.level,
                    enumName = pattern.name,
                    defaultEnabled = text.defaultEnabled(pattern)
                )
            }
        }
    }
}

/**
 * Advanced-only "Technical details" of a sensor page: the privilege-mode note in full, the enabled pattern
 * identifiers and the raw thresholds object (every field, via [RawFieldsSection]).
 */
@Composable
internal fun SensorTechnicalDetails(
    protocolName: String,
    privilegeMode: PrivilegeMode,
    feasibility: ProtocolFeasibility,
    sensorEnabled: Boolean,
    enabledPatternNames: List<String>,
    totalPatternCount: Int,
    thresholds: Any
) {
    TechnicalDetailsSection(visibleInSimpleMode = false) {
        KeyValueRow(label = "Protocol", value = protocolName)
        KeyValueRow(label = "Sensor enabled", value = sensorEnabled.toString())
        KeyValueRow(label = "Privilege mode", value = privilegeMode.toString())
        KeyValueRow(label = "Feasibility", value = feasibility.level.name)
        KeyValueRow(label = "Summary", value = feasibility.summary, mono = false)
        KeyValueRow(
            label = "What works",
            value = remember(feasibility) { feasibility.whatWorks.joinToString("\n") },
            mono = false
        )
        KeyValueRow(
            label = "What does not",
            value = remember(feasibility) { feasibility.whatDoesnt.joinToString("\n") },
            mono = false
        )
        KeyValueRow(label = "Upgrade note", value = feasibility.upgradeNote, mono = false)
        KeyValueRow(label = "Patterns on", value = "${enabledPatternNames.size} of $totalPatternCount")
        KeyValueRow(
            label = "Enabled patterns",
            value = remember(enabledPatternNames) { enabledPatternNames.joinToString("\n") }
        )
        RawFieldsSection(obj = thresholds, title = "Thresholds (raw)")
    }
}

/**
 * The body of one sensor page: optional master switch, privilege-mode note, thresholds, grouped device list
 * and the advanced-only technical details. Lazy items carry stable keys and content types.
 */
@Composable
internal fun <T : Enum<T>> SensorSettingsList(
    showMasterSwitch: Boolean,
    masterTitle: String,
    masterDescription: String,
    masterIcon: ImageVector,
    sensorEnabled: Boolean,
    onToggleGlobal: (Boolean) -> Unit,
    protocolName: String,
    privilegeMode: PrivilegeMode,
    feasibility: ProtocolFeasibility,
    groups: List<PatternGroup<T>>,
    allPatterns: Array<T>,
    enabledPatterns: Set<T>,
    text: PatternText<T>,
    patternFeasibility: (T, PrivilegeMode) -> PatternFeasibility?,
    onTogglePattern: (T, Boolean) -> Unit,
    thresholds: Any,
    /** One extra settings group under the privilege-mode note (a sensor's own switch), or null. */
    extraGroup: (@Composable () -> Unit)? = null,
    thresholdsContent: @Composable () -> Unit
) {
    val feasibilityByPattern = remember(allPatterns, privilegeMode) {
        allPatterns.associateWith { patternFeasibility(it, privilegeMode) }
    }
    val enabledNames = remember(enabledPatterns) {
        allPatterns.filter { it in enabledPatterns }.map { it.name }
    }

    LazyColumn(
        contentPadding = PaddingValues(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        if (showMasterSwitch) {
            item(key = "master", contentType = "master") {
                GlobalToggleCard(
                    title = masterTitle,
                    description = masterDescription,
                    icon = masterIcon,
                    enabled = sensorEnabled,
                    onToggle = onToggleGlobal,
                    enabledCount = enabledPatterns.size,
                    totalCount = allPatterns.size
                )
            }
        }
        item(key = "feasibility", contentType = "feasibility") {
            FeasibilityInfoBanner(feasibility = feasibility)
        }
        if (extraGroup != null) {
            item(key = "extraGroup", contentType = "extraGroup") { extraGroup() }
        }
        item(key = "thresholds", contentType = "thresholds") {
            ThresholdsSection { thresholdsContent() }
        }
        items(
            items = groups,
            key = { "group:${it.title}" },
            contentType = { "patternGroup" }
        ) { group ->
            PatternGroupCard(
                group = group,
                enabledPatterns = enabledPatterns,
                globalEnabled = sensorEnabled,
                text = text,
                feasibility = feasibilityByPattern,
                onTogglePattern = onTogglePattern
            )
        }
        item(key = "technical", contentType = "technical") {
            SensorTechnicalDetails(
                protocolName = protocolName,
                privilegeMode = privilegeMode,
                feasibility = feasibility,
                sensorEnabled = sensorEnabled,
                enabledPatternNames = enabledNames,
                totalPatternCount = allPatterns.size,
                thresholds = thresholds
            )
        }
        item(key = "bottomSpacer", contentType = "spacer") {
            Spacer(modifier = Modifier.height(FlockTheme.spacing.lg))
        }
    }
}

// ==================== Sliders ====================

/** Formats a threshold value: whole numbers without decimals, otherwise one decimal. */
internal fun formatThresholdValue(value: Float): String =
    if (value == value.toInt().toFloat()) value.toInt().toString() else "%.1f".format(value)

/**
 * Threshold slider row (value + unit, and the default when [defaultValue] is given).
 *
 * Delegates to [SliderRow], which keeps the dragged value in local state. Both callbacks run once, on
 * release: [onValueChange] with the final value, then [onValueChangeFinished], where callers persist. So the
 * caller is not recomposed per drag frame and DataStore is written once.
 */
@Composable
internal fun ThresholdSlider(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    unit: String,
    description: String,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    steps: Int = 0,
    defaultValue: Float? = null
) {
    val subtitle = if (defaultValue != null) {
        "$description\nDefault ${formatThresholdValue(defaultValue)} $unit"
    } else {
        description
    }
    SliderRow(
        title = label,
        subtitle = subtitle,
        value = value,
        onValueChangeFinished = { final ->
            onValueChange(final)
            onValueChangeFinished()
        },
        valueRange = valueRange,
        steps = steps,
        valueLabel = { "${formatThresholdValue(it)} $unit" }
    )
}

// ==================== Previews ====================

private val previewGroups = patternGroups(
    CellularPattern.values(),
    "Fake towers and downgrades" to listOf(
        CellularPattern.ENCRYPTION_DOWNGRADE,
        CellularPattern.SUSPICIOUS_NETWORK_ID
    )
)

private val previewText = PatternText<CellularPattern>(
    displayName = { it.displayName },
    description = { it.description },
    defaultEnabled = { it.defaultEnabled }
)

@Composable
private fun SensorSettingsListPreviewBody() {
    SensorSettingsList(
        showMasterSwitch = true,
        masterTitle = "Cellular Detection",
        masterDescription = "Monitor for IMSI catchers and cell anomalies",
        masterIcon = Icons.Default.CellTower,
        sensorEnabled = true,
        onToggleGlobal = {},
        protocolName = "CELLULAR",
        privilegeMode = PrivilegeMode.Sideload,
        feasibility = ProtocolFeasibility(
            level = FeasibilityLevel.DEGRADED,
            summary = "Basic cell monitoring only",
            whatWorks = listOf("Network type", "Cell ID"),
            whatDoesnt = listOf("Modem diagnostics"),
            upgradeNote = "OEM builds read the modem directly"
        ),
        groups = previewGroups,
        allPatterns = CellularPattern.values(),
        enabledPatterns = setOf(CellularPattern.ENCRYPTION_DOWNGRADE, CellularPattern.SIGNAL_SPIKE),
        text = previewText,
        patternFeasibility = { _, _ -> null },
        onTogglePattern = { _, _ -> },
        thresholds = CellularThresholds()
    ) {
        ThresholdSlider(
            label = "Signal Spike Threshold",
            value = 25f,
            valueRange = 10f..50f,
            unit = "dBm",
            description = "Minimum signal change to trigger spike alert",
            onValueChange = {},
            onValueChangeFinished = {},
            defaultValue = 25f
        )
    }
}

@Preview(name = "Sensor settings - simple, dark")
@Composable
private fun SensorSettingsListSimplePreview() {
    FlockYouTheme { ProvideAdvancedMode(advancedMode = false) { SensorSettingsListPreviewBody() } }
}

@Preview(name = "Sensor settings - advanced, light")
@Composable
private fun SensorSettingsListAdvancedPreview() {
    FlockYouTheme(darkTheme = false) { ProvideAdvancedMode(advancedMode = true) { SensorSettingsListPreviewBody() } }
}
