package com.flockyou.ui.screens

import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.selection.selectableGroup
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.components.expandableSemantics
import com.flockyou.ui.components.accessibleClickable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.flockyou.data.BlePattern
import com.flockyou.data.BleThresholds
import com.flockyou.data.DetectionSettings
import com.flockyou.data.FeasibilityData
import com.flockyou.data.ProtocolFeasibility
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.SliderRow
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import kotlin.math.roundToInt

// ==================== Shared BLE / Wi-Fi helpers ====================

/** Rows describing what this privilege mode lets the sensor do; shared by the BLE and Wi-Fi technical details. */
@Composable
internal fun PrivilegeScanLimitRows(privilegeMode: PrivilegeMode, feasibility: ProtocolFeasibility) {
    KeyValueRow(label = "Privilege mode", value = privilegeMode.toString())
    KeyValueRow(label = "Privileged", value = privilegeMode.isPrivileged.toString())
    KeyValueRow(label = "Continuous BLE scan", value = privilegeMode.hasContinuousBleScan.toString())
    KeyValueRow(label = "Wi-Fi throttle bypass", value = privilegeMode.canDisableWifiThrottling.toString())
    KeyValueRow(label = "Real MAC addresses", value = privilegeMode.hasRealMacAccess.toString())
    KeyValueRow(label = "Feasibility", value = feasibility.level.name)
    KeyValueRow(label = "Summary", value = feasibility.summary, mono = false)
    KeyValueRow(label = "What works", value = feasibility.whatWorks.joinToString("\n"), mono = false)
    KeyValueRow(label = "What does not", value = feasibility.whatDoesnt.joinToString("\n"), mono = false)
    KeyValueRow(label = "Upgrade note", value = feasibility.upgradeNote, mono = false)
}

internal fun minutesLabel(minutes: Int): String = if (minutes == 1) "1 minute" else "$minutes minutes"

internal fun msToMinutes(ms: Long): Int = (ms / 60_000.0).roundToInt()

// ==================== BLE Settings ====================

/** Device list of the BLE sensor; every [BlePattern] value is listed (leftovers go to "Other"). */
private val BLE_PATTERN_GROUPS: List<PatternGroup<BlePattern>> = patternGroups(
    BlePattern.values(),
    "Cameras and plate readers" to listOf(BlePattern.FLOCK_SAFETY_ALPR, BlePattern.OTHER_ALPR, BlePattern.SMART_GLASSES, BlePattern.THERMAL_NIGHT_VISION, BlePattern.TRAFFIC_SENSOR),
    "Gunshot and audio sensors" to listOf(BlePattern.FLOCK_RAVEN, BlePattern.SHOTSPOTTER),
    "Trackers and attacks" to listOf(BlePattern.CONSUMER_TRACKERS, BlePattern.BLE_SPAM, BlePattern.HACKING_TOOLS),
    "Police and body cams" to listOf(
        BlePattern.AXON_DEVICES, BlePattern.MOTOROLA_POLICE, BlePattern.L3HARRIS, BlePattern.POLICE_EQUIPMENT
    ),
    "Phone forensics" to listOf(BlePattern.CELLEBRITE, BlePattern.GRAYKEY),
    "Drones" to listOf(
        BlePattern.DRONE_REMOTE_ID,
        BlePattern.DRONE_NAME,
        BlePattern.DRONE_APPROACH,
        BlePattern.DRONE_CIRCLING,
        BlePattern.DRONE_FOLLOWING
    ),
    "Other" to listOf(BlePattern.SMART_HOME_CAMERAS, BlePattern.BEACONS, BlePattern.GENERIC_SURVEILLANCE)
)

private val BLE_PATTERN_TEXT = PatternText<BlePattern>(
    displayName = { it.displayName },
    description = { it.description },
    defaultEnabled = { it.defaultEnabled }
)

@Composable
internal fun BleSettingsContent(
    settings: DetectionSettings,
    privilegeMode: PrivilegeMode,
    onTogglePattern: (BlePattern, Boolean) -> Unit,
    onToggleGlobal: (Boolean) -> Unit,
    onUpdateMinRssi: (Int) -> Unit,
    onUpdateProximityRssi: (Int) -> Unit,
    onUpdateTrackingDuration: (Long) -> Unit,
    onUpdateTrackingCount: (Int) -> Unit,
    showMasterSwitch: Boolean = true
) {
    val feasibility = remember(privilegeMode) {
        FeasibilityData.getProtocolFeasibility(DetectionProtocol.BLUETOOTH_LE, privilegeMode)
    }
    // FeasibilityData has no per-pattern notes for BLE today; asked anyway so a future note shows up.
    val patternFeasibility = remember(privilegeMode) {
        BlePattern.values().associateWith { FeasibilityData.getPatternFeasibility(it, privilegeMode) }
    }
    val enabledNames = remember(settings.enabledBlePatterns) {
        BlePattern.values().filter { it in settings.enabledBlePatterns }.joinToString("\n") { it.name }
    }

    LazyColumn(
        contentPadding = PaddingValues(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        if (showMasterSwitch) {
            item(key = "ble_master", contentType = "master") {
                GlobalToggleCard(
                    title = "Bluetooth LE detection",
                    description = "Scan for surveillance Bluetooth devices",
                    icon = Icons.Filled.Bluetooth,
                    enabled = settings.enableBleDetection,
                    onToggle = onToggleGlobal,
                    enabledCount = settings.enabledBlePatterns.size,
                    totalCount = BlePattern.values().size
                )
            }
        }

        item(key = "ble_feasibility", contentType = "feasibility") {
            FeasibilityInfoBanner(feasibility = feasibility)
        }

        items(
            items = BLE_PATTERN_GROUPS,
            key = { "ble_group:${it.title}" },
            contentType = { "patternGroup" }
        ) { group ->
            PatternGroupCard(
                group = group,
                enabledPatterns = settings.enabledBlePatterns,
                globalEnabled = settings.enableBleDetection,
                text = BLE_PATTERN_TEXT,
                feasibility = patternFeasibility,
                onTogglePattern = onTogglePattern
            )
        }

        item(key = "ble_thresholds", contentType = "thresholds") {
            ThresholdsSection {
                BleThresholdsContent(
                    thresholds = settings.bleThresholds,
                    onUpdateMinRssi = onUpdateMinRssi,
                    onUpdateProximityRssi = onUpdateProximityRssi,
                    onUpdateTrackingDuration = onUpdateTrackingDuration,
                    onUpdateTrackingCount = onUpdateTrackingCount
                )
            }
        }

        item(key = "ble_technical", contentType = "technical") {
            TechnicalDetailsSection(visibleInSimpleMode = false) {
                KeyValueRow(label = "Protocol", value = DetectionProtocol.BLUETOOTH_LE.name)
                KeyValueRow(label = "Sensor enabled", value = settings.enableBleDetection.toString())
                KeyValueRow(
                    label = "Patterns on",
                    value = "${settings.enabledBlePatterns.size} of ${BlePattern.values().size}"
                )
                KeyValueRow(label = "Enabled patterns", value = enabledNames)
                PrivilegeScanLimitRows(privilegeMode = privilegeMode, feasibility = feasibility)
                RawFieldsSection(obj = settings.bleThresholds, title = "BleThresholds (raw)")
            }
        }

        item(key = "ble_bottom", contentType = "spacer") { Spacer(modifier = Modifier.height(FlockTheme.spacing.lg)) }
    }
}

private val BLE_DEFAULTS = BleThresholds()

@Composable
private fun BleThresholdsContent(
    thresholds: BleThresholds,
    onUpdateMinRssi: (Int) -> Unit,
    onUpdateProximityRssi: (Int) -> Unit,
    onUpdateTrackingDuration: (Long) -> Unit,
    onUpdateTrackingCount: (Int) -> Unit
) {
    var showRssiHelp by rememberSaveable { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
        RssiHelpCard(expanded = showRssiHelp, onToggle = { showRssiHelp = !showRssiHelp })

        RssiPresetButtons(
            currentMinRssi = thresholds.minRssiForAlert,
            currentProximityRssi = thresholds.proximityAlertRssi,
            onPresetSelected = { preset ->
                onUpdateMinRssi(preset.minRssi)
                onUpdateProximityRssi(preset.proximityRssi)
            }
        )

        SliderRow(
            title = "Minimum signal for an alert",
            subtitle = "Weaker devices are ignored. Default ${BLE_DEFAULTS.minRssiForAlert} dBm",
            value = thresholds.minRssiForAlert.coerceIn(-100, -50),
            valueRange = -100..-50,
            onValueChangeFinished = onUpdateMinRssi,
            valueLabel = { "$it dBm · ${getRssiMeaning(it)}" }
        )

        SliderRow(
            title = "Tracker close to you",
            subtitle = "Average signal above which a tracker counts as carried with you. Default ${BLE_DEFAULTS.proximityAlertRssi} dBm",
            value = thresholds.proximityAlertRssi.coerceIn(-70, -30),
            valueRange = -70..-30,
            onValueChangeFinished = onUpdateProximityRssi,
            valueLabel = { "$it dBm · ${getRssiMeaning(it)}" }
        )

        SliderRow(
            title = "Tracking duration",
            subtitle = "Scales how long a tracker must stay near you to raise its score (built-in 30 min at the default). Default ${minutesLabel(msToMinutes(BLE_DEFAULTS.trackingDurationMs))}",
            value = msToMinutes(thresholds.trackingDurationMs).coerceIn(1, 30),
            valueRange = 1..30,
            onValueChangeFinished = { onUpdateTrackingDuration(it * 60_000L) },
            valueLabel = { minutesLabel(it) }
        )

        SliderRow(
            title = "Tracking places",
            subtitle = "Distinct places a tracker must be seen at for a following alert. Default ${BLE_DEFAULTS.minSeenCountForTracking}",
            value = thresholds.minSeenCountForTracking.coerceIn(2, 10),
            valueRange = 2..10,
            onValueChangeFinished = onUpdateTrackingCount,
            valueLabel = { "$it places" }
        )
    }
}

private enum class RssiPreset(
    val label: String,
    val hint: String,
    val minRssi: Int,
    val proximityRssi: Int
) {
    SENSITIVE("Sensitive", "More alerts", -90, -60),
    BALANCED("Balanced", "Recommended", -75, -50),
    CONSERVATIVE("Conservative", "Fewer alerts", -60, -40)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RssiHelpCard(expanded: Boolean, onToggle: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = FlockTheme.spacing.lg),
        shape = FlockTheme.shapes.md,
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(
            modifier = Modifier
                .accessibleClickable(onClickLabel = if (expanded) "collapse" else "expand", onClick = onToggle)
                .expandableSemantics(expanded)
                .padding(FlockTheme.spacing.md)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                )
                Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                Text(
                    text = "What is RSSI?",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f)
                )
                // State is spoken by the header (expandableSemantics); the chevron is decorative.
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.padding(top = FlockTheme.spacing.md)) {
                    Text(
                        text = "RSSI (Received Signal Strength Indicator) measures signal power in dBm (decibels-milliwatts).",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
                    Text(text = "Real-world meaning:", style = MaterialTheme.typography.labelMedium)
                    Spacer(modifier = Modifier.height(FlockTheme.spacing.xs))
                    RssiExampleRow("-30 dBm", "Very close (< 1 meter)", MaterialTheme.colorScheme.error)
                    RssiExampleRow("-50 dBm", "Same room (1-5 meters)", MaterialTheme.colorScheme.tertiary)
                    RssiExampleRow("-70 dBm", "Nearby (5-15 meters)", MaterialTheme.colorScheme.primary)
                    RssiExampleRow("-80 dBm", "Far away (15-30 meters)", MaterialTheme.colorScheme.onSurfaceVariant)
                    RssiExampleRow("-90 dBm", "Barely detectable", MaterialTheme.colorScheme.outline)
                    Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
                    Text(
                        text = "Lower values (more negative) = weaker signal = farther away",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun RssiExampleRow(rssi: String, meaning: String, color: Color) {
    Row(
        modifier = Modifier
            .padding(vertical = FlockTheme.spacing.xxs)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            shape = FlockTheme.shapes.xs,
            color = color.copy(alpha = 0.2f),
            modifier = Modifier.widthIn(min = 72.dp)
        ) {
            Text(
                text = rssi,
                style = FlockTheme.typography.dataSmall,
                color = color,
                modifier = Modifier.padding(horizontal = FlockTheme.spacing.sm, vertical = FlockTheme.spacing.xxs)
            )
        }
        Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
        Text(text = meaning, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RssiPresetButtons(
    currentMinRssi: Int,
    currentProximityRssi: Int,
    onPresetSelected: (RssiPreset) -> Unit
) {
    val selectedPreset = when {
        currentMinRssi <= -85 && currentProximityRssi <= -55 -> RssiPreset.SENSITIVE
        currentMinRssi in -80..-65 && currentProximityRssi in -55..-45 -> RssiPreset.BALANCED
        currentMinRssi >= -65 && currentProximityRssi >= -45 -> RssiPreset.CONSERVATIVE
        else -> null
    }

    Column(modifier = Modifier.padding(horizontal = FlockTheme.spacing.lg)) {
        Text(
            text = "Quick presets",
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.headingSemantics()
        )
        Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            RssiPreset.values().forEach { preset ->
                val selected = selectedPreset == preset
                FilterChip(
                    selected = selected,
                    onClick = { onPresetSelected(preset) },
                    label = {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(preset.label, style = MaterialTheme.typography.labelMedium)
                            Text(preset.hint, style = MaterialTheme.typography.labelSmall)
                        }
                    },
                    leadingIcon = if (selected) {
                        { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconXs)) }
                    } else null,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

private fun getRssiMeaning(rssi: Int): String = when {
    rssi >= -35 -> "touching"
    rssi >= -50 -> "very close"
    rssi >= -60 -> "same room"
    rssi >= -70 -> "nearby"
    rssi >= -80 -> "moderate distance"
    rssi >= -90 -> "far away"
    else -> "barely detectable"
}

// ==================== Previews ====================

@Preview(name = "BLE settings - simple")
@Composable
private fun BleSettingsSimplePreview() {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = false) {
            BleSettingsContent(
                settings = DetectionSettings(),
                privilegeMode = PrivilegeMode.Sideload,
                onTogglePattern = { _, _ -> },
                onToggleGlobal = {},
                onUpdateMinRssi = {},
                onUpdateProximityRssi = {},
                onUpdateTrackingDuration = {},
                onUpdateTrackingCount = {},
                showMasterSwitch = false
            )
        }
    }
}

@Preview(name = "BLE settings - advanced")
@Composable
private fun BleSettingsAdvancedPreview() {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = true) {
            BleSettingsContent(
                settings = DetectionSettings(),
                privilegeMode = PrivilegeMode.OEM(),
                onTogglePattern = { _, _ -> },
                onToggleGlobal = {},
                onUpdateMinRssi = {},
                onUpdateProximityRssi = {},
                onUpdateTrackingDuration = {},
                onUpdateTrackingCount = {}
            )
        }
    }
}
