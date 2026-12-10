package com.flockyou.ui.screens

import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flockyou.data.*
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.privilege.PrivilegeMode

// ==================== BLE Settings ====================

@Composable
internal fun BleSettingsContent(
    settings: DetectionSettings,
    privilegeMode: PrivilegeMode,
    onTogglePattern: (BlePattern, Boolean) -> Unit,
    onToggleGlobal: (Boolean) -> Unit,
    onUpdateMinRssi: (Int) -> Unit,
    onUpdateProximityRssi: (Int) -> Unit,
    onUpdateTrackingDuration: (Long) -> Unit,
    onUpdateTrackingCount: (Int) -> Unit
) {
    var showThresholds by remember { mutableStateOf(false) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Global toggle
        item {
            GlobalToggleCard(
                title = "BLE Detection",
                description = "Scan for surveillance Bluetooth devices",
                icon = Icons.Default.Bluetooth,
                enabled = settings.enableBleDetection,
                onToggle = onToggleGlobal,
                enabledCount = settings.enabledBlePatterns.size,
                totalCount = BlePattern.values().size
            )
        }

        // Feasibility banner
        item {
            FeasibilityInfoBanner(
                feasibility = FeasibilityData.getProtocolFeasibility(DetectionProtocol.BLUETOOTH_LE, privilegeMode)
            )
        }

        // Thresholds section
        item {
            ThresholdsSectionCard(
                title = "BLE Thresholds",
                expanded = showThresholds,
                onToggle = { showThresholds = !showThresholds }
            ) {
                BleThresholdsContent(
                    thresholds = settings.bleThresholds,
                    onUpdateMinRssi = onUpdateMinRssi,
                    onUpdateProximityRssi = onUpdateProximityRssi,
                    onUpdateTrackingDuration = onUpdateTrackingDuration,
                    onUpdateTrackingCount = onUpdateTrackingCount
                )
            }
        }

        // Pattern toggles
        item {
            Text(
                text = "Detection Patterns",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(vertical = 8.dp)
            )
        }

        items(BlePattern.values().toList()) { pattern ->
            PatternToggleCard(
                name = pattern.displayName,
                description = pattern.description,
                enabled = pattern in settings.enabledBlePatterns,
                globalEnabled = settings.enableBleDetection,
                onToggle = { onTogglePattern(pattern, it) }
            )
        }

        item { Spacer(modifier = Modifier.height(16.dp)) }
    }
}

@Composable
private fun BleThresholdsContent(
    thresholds: BleThresholds,
    onUpdateMinRssi: (Int) -> Unit,
    onUpdateProximityRssi: (Int) -> Unit,
    onUpdateTrackingDuration: (Long) -> Unit,
    onUpdateTrackingCount: (Int) -> Unit
) {
    var minRssi by remember(thresholds.minRssiForAlert) { mutableStateOf(thresholds.minRssiForAlert.toFloat()) }
    var proximityRssi by remember(thresholds.proximityAlertRssi) { mutableStateOf(thresholds.proximityAlertRssi.toFloat()) }
    var trackingDuration by remember(thresholds.trackingDurationMs) { mutableStateOf(thresholds.trackingDurationMs.toFloat() / 60000f) }
    var trackingCount by remember(thresholds.minSeenCountForTracking) { mutableStateOf(thresholds.minSeenCountForTracking.toFloat()) }
    var showRssiHelp by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // RSSI Help Card (expandable)
        RssiHelpCard(
            expanded = showRssiHelp,
            onToggle = { showRssiHelp = !showRssiHelp }
        )

        // Preset buttons
        RssiPresetButtons(
            currentMinRssi = minRssi.toInt(),
            currentProximityRssi = proximityRssi.toInt(),
            onPresetSelected = { preset ->
                when (preset) {
                    RssiPreset.SENSITIVE -> {
                        minRssi = -90f
                        proximityRssi = -60f
                        onUpdateMinRssi(-90)
                        onUpdateProximityRssi(-60)
                    }
                    RssiPreset.BALANCED -> {
                        minRssi = -75f
                        proximityRssi = -50f
                        onUpdateMinRssi(-75)
                        onUpdateProximityRssi(-50)
                    }
                    RssiPreset.CONSERVATIVE -> {
                        minRssi = -60f
                        proximityRssi = -40f
                        onUpdateMinRssi(-60)
                        onUpdateProximityRssi(-40)
                    }
                }
            }
        )

        Divider()

        ThresholdSliderWithRssiContext(
            label = "Minimum RSSI for Alert",
            value = minRssi,
            valueRange = -100f..-50f,
            unit = "dBm",
            description = "Minimum signal strength to trigger alert",
            onValueChange = { minRssi = it },
            onValueChangeFinished = {
                onUpdateMinRssi(minRssi.toInt())
            }
        )

        ThresholdSliderWithRssiContext(
            label = "Proximity Alert RSSI",
            value = proximityRssi,
            valueRange = -70f..-30f,
            unit = "dBm",
            description = "Signal strength for close proximity warning",
            onValueChange = { proximityRssi = it },
            onValueChangeFinished = {
                onUpdateProximityRssi(proximityRssi.toInt())
            }
        )

        ThresholdSlider(
            label = "Tracking Duration",
            value = trackingDuration,
            valueRange = 1f..30f,
            unit = "min",
            description = "Time before tracking alert is triggered",
            onValueChange = { trackingDuration = it },
            onValueChangeFinished = {
                onUpdateTrackingDuration((trackingDuration * 60000).toLong())
            }
        )

        ThresholdSlider(
            label = "Tracking Sighting Count",
            value = trackingCount,
            valueRange = 2f..10f,
            unit = "times",
            steps = 7,
            description = "Minimum sightings for tracking alert",
            onValueChange = { trackingCount = it },
            onValueChangeFinished = {
                onUpdateTrackingCount(trackingCount.toInt())
            }
        )
    }
}

// RSSI Preset enum
private enum class RssiPreset {
    SENSITIVE, BALANCED, CONSERVATIVE
}

// RSSI Help Card component
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RssiHelpCard(
    expanded: Boolean,
    onToggle: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
        ),
        onClick = onToggle
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "What is RSSI?",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.padding(top = 12.dp)) {
                    Text(
                        text = "RSSI (Received Signal Strength Indicator) measures signal power in dBm (decibels-milliwatts).",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Real-world meaning:",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    RssiExampleRow("-30 dBm", "Very close (< 1 meter)", MaterialTheme.colorScheme.error)
                    RssiExampleRow("-50 dBm", "Same room (1-5 meters)", MaterialTheme.colorScheme.tertiary)
                    RssiExampleRow("-70 dBm", "Nearby (5-15 meters)", MaterialTheme.colorScheme.primary)
                    RssiExampleRow("-80 dBm", "Far away (15-30 meters)", MaterialTheme.colorScheme.onSurfaceVariant)
                    RssiExampleRow("-90 dBm", "Barely detectable", MaterialTheme.colorScheme.outline)
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Lower values (more negative) = weaker signal = farther away",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun RssiExampleRow(
    rssi: String,
    meaning: String,
    color: Color
) {
    Row(
        modifier = Modifier.padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            shape = RoundedCornerShape(4.dp),
            color = color.copy(alpha = 0.2f),
            modifier = Modifier.width(70.dp)
        ) {
            Text(
                text = rssi,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = color,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = meaning,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

// Preset buttons component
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

    Column {
        Text(
            text = "Quick Presets",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = selectedPreset == RssiPreset.SENSITIVE,
                onClick = { onPresetSelected(RssiPreset.SENSITIVE) },
                label = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Sensitive", style = MaterialTheme.typography.labelMedium)
                        Text("More alerts", style = MaterialTheme.typography.labelSmall)
                    }
                },
                leadingIcon = if (selectedPreset == RssiPreset.SENSITIVE) {
                    { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                } else null,
                modifier = Modifier.weight(1f)
            )
            FilterChip(
                selected = selectedPreset == RssiPreset.BALANCED,
                onClick = { onPresetSelected(RssiPreset.BALANCED) },
                label = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Balanced", style = MaterialTheme.typography.labelMedium)
                        Text("Recommended", style = MaterialTheme.typography.labelSmall)
                    }
                },
                leadingIcon = if (selectedPreset == RssiPreset.BALANCED) {
                    { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                } else null,
                modifier = Modifier.weight(1f)
            )
            FilterChip(
                selected = selectedPreset == RssiPreset.CONSERVATIVE,
                onClick = { onPresetSelected(RssiPreset.CONSERVATIVE) },
                label = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Conservative", style = MaterialTheme.typography.labelMedium)
                        Text("Fewer alerts", style = MaterialTheme.typography.labelSmall)
                    }
                },
                leadingIcon = if (selectedPreset == RssiPreset.CONSERVATIVE) {
                    { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                } else null,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

// Threshold slider with RSSI context visualization
@Composable
private fun ThresholdSliderWithRssiContext(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    unit: String,
    description: String,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    steps: Int = 0
) {
    val rssiMeaning = getRssiMeaning(value.toInt())

    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = "${if (value == value.toInt().toFloat()) value.toInt() else "%.1f".format(value)} $unit",
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = rssiMeaning,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }
        }
        Text(
            text = description,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Slider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            steps = steps,
            modifier = Modifier.fillMaxWidth()
        )
        // Visual distance indicator
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Far away",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "Very close",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun getRssiMeaning(rssi: Int): String {
    return when {
        rssi >= -35 -> "touching"
        rssi >= -50 -> "very close"
        rssi >= -60 -> "same room"
        rssi >= -70 -> "nearby"
        rssi >= -80 -> "moderate distance"
        rssi >= -90 -> "far away"
        else -> "barely detectable"
    }
}

// ==================== WiFi Settings ====================

@Composable
internal fun WifiSettingsContent(
    settings: DetectionSettings,
    privilegeMode: PrivilegeMode,
    onTogglePattern: (WifiPattern, Boolean) -> Unit,
    onToggleGlobal: (Boolean) -> Unit,
    onUpdateMinSignal: (Int) -> Unit,
    onUpdateStrongSignal: (Int) -> Unit,
    onUpdateTrackingDuration: (Long) -> Unit,
    onUpdateTrackingCount: (Int) -> Unit,
    onUpdateMinTrackingDistance: (Double) -> Unit
) {
    var showThresholds by remember { mutableStateOf(false) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Global toggle
        item {
            GlobalToggleCard(
                title = "WiFi Detection",
                description = "Scan for surveillance WiFi networks",
                icon = Icons.Default.Wifi,
                enabled = settings.enableWifiDetection,
                onToggle = onToggleGlobal,
                enabledCount = settings.enabledWifiPatterns.size,
                totalCount = WifiPattern.values().size
            )
        }

        // Feasibility banner
        item {
            FeasibilityInfoBanner(
                feasibility = FeasibilityData.getProtocolFeasibility(DetectionProtocol.WIFI, privilegeMode)
            )
        }

        // Thresholds section
        item {
            ThresholdsSectionCard(
                title = "WiFi Thresholds",
                expanded = showThresholds,
                onToggle = { showThresholds = !showThresholds }
            ) {
                WifiThresholdsContent(
                    thresholds = settings.wifiThresholds,
                    onUpdateMinSignal = onUpdateMinSignal,
                    onUpdateStrongSignal = onUpdateStrongSignal,
                    onUpdateTrackingDuration = onUpdateTrackingDuration,
                    onUpdateTrackingCount = onUpdateTrackingCount,
                    onUpdateMinTrackingDistance = onUpdateMinTrackingDistance
                )
            }
        }

        // Pattern toggles
        item {
            Text(
                text = "Detection Patterns",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(vertical = 8.dp)
            )
        }

        items(WifiPattern.values().toList()) { pattern ->
            val feasibility = FeasibilityData.getPatternFeasibility(pattern, privilegeMode)
            PatternToggleCard(
                name = pattern.displayName,
                description = pattern.description,
                enabled = pattern in settings.enabledWifiPatterns,
                globalEnabled = settings.enableWifiDetection,
                onToggle = { onTogglePattern(pattern, it) },
                feasibilityNote = feasibility?.note,
                feasibilityLevel = feasibility?.level
            )
        }

        item { Spacer(modifier = Modifier.height(16.dp)) }
    }
}

@Composable
private fun WifiThresholdsContent(
    thresholds: WifiThresholds,
    onUpdateMinSignal: (Int) -> Unit,
    onUpdateStrongSignal: (Int) -> Unit,
    onUpdateTrackingDuration: (Long) -> Unit,
    onUpdateTrackingCount: (Int) -> Unit,
    onUpdateMinTrackingDistance: (Double) -> Unit
) {
    var minSignal by remember(thresholds.minSignalForAlert) { mutableStateOf(thresholds.minSignalForAlert.toFloat()) }
    var strongSignal by remember(thresholds.strongSignalThreshold) { mutableStateOf(thresholds.strongSignalThreshold.toFloat()) }
    var trackingDuration by remember(thresholds.trackingDurationMs) { mutableStateOf(thresholds.trackingDurationMs.toFloat() / 60000f) }
    var trackingCount by remember(thresholds.minSeenCountForTracking) { mutableStateOf(thresholds.minSeenCountForTracking.toFloat()) }
    var minTrackingDistance by remember(thresholds.minTrackingDistanceMeters) { mutableStateOf((thresholds.minTrackingDistanceMeters / 1609.0).toFloat()) }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        ThresholdSlider(
            label = "Minimum Signal for Alert",
            value = minSignal,
            valueRange = -90f..-50f,
            unit = "dBm",
            description = "Minimum signal level to trigger alert",
            onValueChange = { minSignal = it },
            onValueChangeFinished = {
                onUpdateMinSignal(minSignal.toInt())
            }
        )

        ThresholdSlider(
            label = "Strong Signal Threshold",
            value = strongSignal,
            valueRange = -70f..-30f,
            unit = "dBm",
            description = "Signal level for strong signal alert",
            onValueChange = { strongSignal = it },
            onValueChangeFinished = {
                onUpdateStrongSignal(strongSignal.toInt())
            }
        )

        ThresholdSlider(
            label = "Tracking Duration",
            value = trackingDuration,
            valueRange = 1f..30f,
            unit = "min",
            description = "Time before tracking alert is triggered",
            onValueChange = { trackingDuration = it },
            onValueChangeFinished = {
                onUpdateTrackingDuration((trackingDuration * 60000).toLong())
            }
        )

        ThresholdSlider(
            label = "Tracking Sighting Count",
            value = trackingCount,
            valueRange = 2f..10f,
            unit = "times",
            steps = 7,
            description = "Minimum sightings for tracking alert",
            onValueChange = { trackingCount = it },
            onValueChangeFinished = {
                onUpdateTrackingCount(trackingCount.toInt())
            }
        )

        ThresholdSlider(
            label = "Min Tracking Distance",
            value = minTrackingDistance,
            valueRange = 0.1f..5f,
            unit = "mi",
            description = "Minimum distance traveled for tracking alert",
            onValueChange = { minTrackingDistance = it },
            onValueChangeFinished = {
                onUpdateMinTrackingDistance(minTrackingDistance.toDouble() * 1609.0)
            }
        )
    }
}
