package com.flockyou.ui.screens

import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flockyou.data.*
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.privilege.PrivilegeMode

// ==================== Cellular Settings ====================

@Composable
internal fun CellularSettingsContent(
    settings: DetectionSettings,
    privilegeMode: PrivilegeMode,
    onTogglePattern: (CellularPattern, Boolean) -> Unit,
    onToggleGlobal: (Boolean) -> Unit,
    onUpdateSignalSpike: (Int) -> Unit,
    onUpdateRapidSwitchStationary: (Int) -> Unit,
    onUpdateRapidSwitchMoving: (Int) -> Unit,
    onUpdateTrustedThreshold: (Int) -> Unit,
    onUpdateAnomalyInterval: (Long) -> Unit
) {
    var showThresholds by remember { mutableStateOf(false) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Global toggle
        item {
            GlobalToggleCard(
                title = "Cellular Detection",
                description = "Monitor for IMSI catchers and cell anomalies",
                icon = Icons.Default.CellTower,
                enabled = settings.enableCellularDetection,
                onToggle = onToggleGlobal,
                enabledCount = settings.enabledCellularPatterns.size,
                totalCount = CellularPattern.values().size
            )
        }

        // Feasibility banner
        item {
            FeasibilityInfoBanner(
                feasibility = FeasibilityData.getProtocolFeasibility(DetectionProtocol.CELLULAR, privilegeMode)
            )
        }

        // Thresholds section
        item {
            ThresholdsSectionCard(
                title = "Cellular Thresholds",
                expanded = showThresholds,
                onToggle = { showThresholds = !showThresholds }
            ) {
                CellularThresholdsContent(
                    thresholds = settings.cellularThresholds,
                    onUpdateSignalSpike = onUpdateSignalSpike,
                    onUpdateRapidSwitchStationary = onUpdateRapidSwitchStationary,
                    onUpdateRapidSwitchMoving = onUpdateRapidSwitchMoving,
                    onUpdateTrustedThreshold = onUpdateTrustedThreshold,
                    onUpdateAnomalyInterval = onUpdateAnomalyInterval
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

        items(CellularPattern.values().toList()) { pattern ->
            val feasibility = FeasibilityData.getPatternFeasibility(pattern, privilegeMode)
            PatternToggleCard(
                name = pattern.displayName,
                description = pattern.description,
                enabled = pattern in settings.enabledCellularPatterns,
                globalEnabled = settings.enableCellularDetection,
                onToggle = { onTogglePattern(pattern, it) },
                feasibilityNote = feasibility?.note,
                feasibilityLevel = feasibility?.level
            )
        }

        item { Spacer(modifier = Modifier.height(16.dp)) }
    }
}

@Composable
private fun CellularThresholdsContent(
    thresholds: CellularThresholds,
    onUpdateSignalSpike: (Int) -> Unit,
    onUpdateRapidSwitchStationary: (Int) -> Unit,
    onUpdateRapidSwitchMoving: (Int) -> Unit,
    onUpdateTrustedThreshold: (Int) -> Unit,
    onUpdateAnomalyInterval: (Long) -> Unit
) {
    var signalSpike by remember(thresholds.signalSpikeThreshold) { mutableStateOf(thresholds.signalSpikeThreshold.toFloat()) }
    var rapidSwitchStationary by remember(thresholds.rapidSwitchCountStationary) { mutableStateOf(thresholds.rapidSwitchCountStationary.toFloat()) }
    var rapidSwitchMoving by remember(thresholds.rapidSwitchCountMoving) { mutableStateOf(thresholds.rapidSwitchCountMoving.toFloat()) }
    var trustedThreshold by remember(thresholds.trustedCellThreshold) { mutableStateOf(thresholds.trustedCellThreshold.toFloat()) }
    var anomalyInterval by remember(thresholds.minAnomalyIntervalMs) { mutableStateOf(thresholds.minAnomalyIntervalMs.toFloat() / 1000f) }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        ThresholdSlider(
            label = "Signal Spike Threshold",
            value = signalSpike,
            valueRange = 10f..50f,
            unit = "dBm",
            description = "Minimum signal change to trigger spike alert",
            onValueChange = { signalSpike = it },
            onValueChangeFinished = {
                onUpdateSignalSpike(signalSpike.toInt())
            }
        )

        ThresholdSlider(
            label = "Rapid Switch (Stationary)",
            value = rapidSwitchStationary,
            valueRange = 1f..10f,
            unit = "/min",
            steps = 8,
            description = "Max cell switches per minute while stationary",
            onValueChange = { rapidSwitchStationary = it },
            onValueChangeFinished = {
                onUpdateRapidSwitchStationary(rapidSwitchStationary.toInt())
            }
        )

        ThresholdSlider(
            label = "Rapid Switch (Moving)",
            value = rapidSwitchMoving,
            valueRange = 3f..20f,
            unit = "/min",
            description = "Max cell switches per minute while moving",
            onValueChange = { rapidSwitchMoving = it },
            onValueChangeFinished = {
                onUpdateRapidSwitchMoving(rapidSwitchMoving.toInt())
            }
        )

        ThresholdSlider(
            label = "Trusted Cell Threshold",
            value = trustedThreshold,
            valueRange = 2f..20f,
            unit = "times",
            steps = 17,
            description = "Times seen before cell tower is trusted",
            onValueChange = { trustedThreshold = it },
            onValueChangeFinished = {
                onUpdateTrustedThreshold(trustedThreshold.toInt())
            }
        )

        ThresholdSlider(
            label = "Anomaly Cooldown",
            value = anomalyInterval,
            valueRange = 10f..300f,
            unit = "sec",
            description = "Minimum time between same anomaly alerts",
            onValueChange = { anomalyInterval = it },
            onValueChangeFinished = {
                onUpdateAnomalyInterval((anomalyInterval * 1000).toLong())
            }
        )
    }
}

// ==================== Satellite Settings ====================

@Composable
internal fun SatelliteSettingsContent(
    settings: DetectionSettings,
    privilegeMode: PrivilegeMode,
    onTogglePattern: (SatellitePattern, Boolean) -> Unit,
    onToggleGlobal: (Boolean) -> Unit,
    onUpdateUnexpectedThreshold: (Long) -> Unit,
    onUpdateRapidHandoffThreshold: (Long) -> Unit,
    onUpdateMinTerrestrialSignal: (Int) -> Unit,
    onUpdateRapidSwitchWindow: (Long) -> Unit,
    onUpdateRapidSwitchCount: (Int) -> Unit
) {
    var showThresholds by remember { mutableStateOf(false) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Global toggle
        item {
            GlobalToggleCard(
                title = "Satellite Detection",
                description = "Monitor for satellite connection anomalies",
                icon = Icons.Default.SatelliteAlt,
                enabled = settings.enableSatelliteDetection,
                onToggle = onToggleGlobal,
                enabledCount = settings.enabledSatellitePatterns.size,
                totalCount = SatellitePattern.values().size
            )
        }

        // Feasibility banner
        item {
            FeasibilityInfoBanner(
                feasibility = FeasibilityData.getProtocolFeasibility(DetectionProtocol.SATELLITE, privilegeMode)
            )
        }

        // Thresholds section
        item {
            ThresholdsSectionCard(
                title = "Satellite Thresholds",
                expanded = showThresholds,
                onToggle = { showThresholds = !showThresholds }
            ) {
                SatelliteThresholdsContent(
                    thresholds = settings.satelliteThresholds,
                    onUpdateUnexpectedThreshold = onUpdateUnexpectedThreshold,
                    onUpdateRapidHandoffThreshold = onUpdateRapidHandoffThreshold,
                    onUpdateMinTerrestrialSignal = onUpdateMinTerrestrialSignal,
                    onUpdateRapidSwitchWindow = onUpdateRapidSwitchWindow,
                    onUpdateRapidSwitchCount = onUpdateRapidSwitchCount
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

        items(SatellitePattern.values().toList()) { pattern ->
            PatternToggleCard(
                name = pattern.displayName,
                description = pattern.description,
                enabled = pattern in settings.enabledSatellitePatterns,
                globalEnabled = settings.enableSatelliteDetection,
                onToggle = { onTogglePattern(pattern, it) }
            )
        }

        item { Spacer(modifier = Modifier.height(16.dp)) }
    }
}

@Composable
private fun SatelliteThresholdsContent(
    thresholds: SatelliteThresholds,
    onUpdateUnexpectedThreshold: (Long) -> Unit,
    onUpdateRapidHandoffThreshold: (Long) -> Unit,
    onUpdateMinTerrestrialSignal: (Int) -> Unit,
    onUpdateRapidSwitchWindow: (Long) -> Unit,
    onUpdateRapidSwitchCount: (Int) -> Unit
) {
    var unexpectedThreshold by remember(thresholds.unexpectedSatelliteThresholdMs) { mutableStateOf(thresholds.unexpectedSatelliteThresholdMs.toFloat() / 1000f) }
    var rapidHandoff by remember(thresholds.rapidHandoffThresholdMs) { mutableStateOf(thresholds.rapidHandoffThresholdMs.toFloat() / 1000f) }
    var minTerrestrialSignal by remember(thresholds.minSignalForTerrestrial) { mutableStateOf(thresholds.minSignalForTerrestrial.toFloat()) }
    var rapidSwitchWindow by remember(thresholds.rapidSwitchingWindowMs) { mutableStateOf(thresholds.rapidSwitchingWindowMs.toFloat() / 1000f) }
    var rapidSwitchCount by remember(thresholds.rapidSwitchingCount) { mutableStateOf(thresholds.rapidSwitchingCount.toFloat()) }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        ThresholdSlider(
            label = "Unexpected Satellite Threshold",
            value = unexpectedThreshold,
            valueRange = 1f..30f,
            unit = "sec",
            description = "Time window to detect unexpected satellite",
            onValueChange = { unexpectedThreshold = it },
            onValueChangeFinished = {
                onUpdateUnexpectedThreshold((unexpectedThreshold * 1000).toLong())
            }
        )

        ThresholdSlider(
            label = "Rapid Handoff Threshold",
            value = rapidHandoff,
            valueRange = 0.5f..10f,
            unit = "sec",
            description = "Time for rapid handoff detection",
            onValueChange = { rapidHandoff = it },
            onValueChangeFinished = {
                onUpdateRapidHandoffThreshold((rapidHandoff * 1000).toLong())
            }
        )

        ThresholdSlider(
            label = "Min Terrestrial Signal",
            value = minTerrestrialSignal,
            valueRange = -120f..-70f,
            unit = "dBm",
            description = "Minimum signal for good terrestrial coverage",
            onValueChange = { minTerrestrialSignal = it },
            onValueChangeFinished = {
                onUpdateMinTerrestrialSignal(minTerrestrialSignal.toInt())
            }
        )

        ThresholdSlider(
            label = "Rapid Switching Window",
            value = rapidSwitchWindow,
            valueRange = 30f..300f,
            unit = "sec",
            description = "Time window for rapid switching detection",
            onValueChange = { rapidSwitchWindow = it },
            onValueChangeFinished = {
                onUpdateRapidSwitchWindow((rapidSwitchWindow * 1000).toLong())
            }
        )

        ThresholdSlider(
            label = "Rapid Switching Count",
            value = rapidSwitchCount,
            valueRange = 2f..10f,
            unit = "times",
            steps = 7,
            description = "Switches in window to trigger alert",
            onValueChange = { rapidSwitchCount = it },
            onValueChangeFinished = {
                onUpdateRapidSwitchCount(rapidSwitchCount.toInt())
            }
        )
    }
}
