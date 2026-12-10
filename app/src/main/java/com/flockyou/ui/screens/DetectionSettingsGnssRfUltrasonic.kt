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

// ==================== GNSS Settings ====================

@Composable
internal fun GnssSettingsContent(
    settings: DetectionSettings,
    privilegeMode: PrivilegeMode,
    onTogglePattern: (GnssPattern, Boolean) -> Unit,
    onToggleGlobal: (Boolean) -> Unit,
    onUpdateCn0Deviation: (Double) -> Unit,
    onUpdateClockDrift: (Double) -> Unit,
    onUpdateMinSatellites: (Int) -> Unit
) {
    var showThresholds by remember { mutableStateOf(false) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            GlobalToggleCard(
                title = "GNSS/GPS Detection",
                description = "Monitor for GPS spoofing and jamming",
                icon = Icons.Default.GpsFixed,
                enabled = settings.enableGnssDetection,
                onToggle = onToggleGlobal,
                enabledCount = settings.enabledGnssPatterns.size,
                totalCount = GnssPattern.values().size
            )
        }

        // Feasibility banner
        item {
            FeasibilityInfoBanner(
                feasibility = FeasibilityData.getProtocolFeasibility(DetectionProtocol.GNSS, privilegeMode)
            )
        }

        item {
            ThresholdsSectionCard(
                title = "GNSS Thresholds",
                expanded = showThresholds,
                onToggle = { showThresholds = !showThresholds }
            ) {
                GnssThresholdsContent(
                    thresholds = settings.gnssThresholds,
                    onUpdateCn0Deviation = onUpdateCn0Deviation,
                    onUpdateClockDrift = onUpdateClockDrift,
                    onUpdateMinSatellites = onUpdateMinSatellites
                )
            }
        }

        item {
            Text(
                text = "Detection Patterns",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(vertical = 8.dp)
            )
        }

        items(GnssPattern.values().toList()) { pattern ->
            val feasibility = FeasibilityData.getPatternFeasibility(pattern, privilegeMode)
            PatternToggleCard(
                name = pattern.displayName,
                description = pattern.description,
                enabled = pattern in settings.enabledGnssPatterns,
                globalEnabled = settings.enableGnssDetection,
                onToggle = { onTogglePattern(pattern, it) },
                feasibilityNote = feasibility?.note,
                feasibilityLevel = feasibility?.level
            )
        }

        item { Spacer(modifier = Modifier.height(16.dp)) }
    }
}

@Composable
private fun GnssThresholdsContent(
    thresholds: GnssThresholds,
    onUpdateCn0Deviation: (Double) -> Unit,
    onUpdateClockDrift: (Double) -> Unit,
    onUpdateMinSatellites: (Int) -> Unit
) {
    var cn0Deviation by remember(thresholds.cn0DeviationThreshold) { mutableStateOf(thresholds.cn0DeviationThreshold.toFloat()) }
    var clockDrift by remember(thresholds.clockDriftThreshold) { mutableStateOf(thresholds.clockDriftThreshold.toFloat()) }
    var minSatellites by remember(thresholds.minSatellites) { mutableStateOf(thresholds.minSatellites.toFloat()) }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        ThresholdSlider(
            label = "C/N0 Deviation Threshold",
            value = cn0Deviation,
            valueRange = 5f..20f,
            unit = "dB-Hz",
            description = "Signal quality deviation to trigger spoofing alert",
            onValueChange = { cn0Deviation = it },
            onValueChangeFinished = {
                onUpdateCn0Deviation(cn0Deviation.toDouble())
            }
        )

        ThresholdSlider(
            label = "Clock Drift Threshold",
            value = clockDrift,
            valueRange = 50f..500f,
            unit = "ns",
            description = "Clock drift threshold for anomaly detection",
            onValueChange = { clockDrift = it },
            onValueChangeFinished = {
                onUpdateClockDrift(clockDrift.toDouble())
            }
        )

        ThresholdSlider(
            label = "Minimum Satellites",
            value = minSatellites,
            valueRange = 3f..8f,
            unit = "sats",
            steps = 4,
            description = "Minimum satellites required for valid fix",
            onValueChange = { minSatellites = it },
            onValueChangeFinished = {
                onUpdateMinSatellites(minSatellites.toInt())
            }
        )

        // No position-jump slider: GnssSatelliteMonitor has no position-jump check to
        // apply it to, so the stored value reached nothing.
    }
}

// ==================== RF Settings ====================

@Composable
internal fun RfSettingsContent(
    settings: DetectionSettings,
    privilegeMode: PrivilegeMode,
    onTogglePattern: (RfPattern, Boolean) -> Unit,
    onToggleGlobal: (Boolean) -> Unit,
    onUpdateHiddenNetworkThreshold: (Int) -> Unit,
    onUpdateJammerDetectionThreshold: (Int) -> Unit
) {
    var showThresholds by remember { mutableStateOf(false) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            GlobalToggleCard(
                title = "RF Analysis Detection",
                description = "Monitor for RF jammers, drones, and surveillance",
                icon = Icons.Default.Radio,
                enabled = settings.enableRfDetection,
                onToggle = onToggleGlobal,
                enabledCount = settings.enabledRfPatterns.size,
                totalCount = RfPattern.values().size
            )
        }

        // Feasibility banner (replaces hardcoded RF info banner)
        item {
            FeasibilityInfoBanner(
                feasibility = FeasibilityData.getProtocolFeasibility(DetectionProtocol.RF, privilegeMode)
            )
        }

        item {
            ThresholdsSectionCard(
                title = "RF Thresholds",
                expanded = showThresholds,
                onToggle = { showThresholds = !showThresholds }
            ) {
                RfThresholdsContent(
                    thresholds = settings.rfThresholds,
                    onUpdateHiddenNetworkThreshold = onUpdateHiddenNetworkThreshold,
                    onUpdateJammerDetectionThreshold = onUpdateJammerDetectionThreshold
                )
            }
        }

        item {
            Text(
                text = "Detection Patterns",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(vertical = 8.dp)
            )
        }

        items(RfPattern.values().toList()) { pattern ->
            PatternToggleCard(
                name = pattern.displayName,
                description = pattern.description,
                enabled = pattern in settings.enabledRfPatterns,
                globalEnabled = settings.enableRfDetection,
                onToggle = { onTogglePattern(pattern, it) }
            )
        }

        item { Spacer(modifier = Modifier.height(16.dp)) }
    }
}

@Composable
private fun RfThresholdsContent(
    thresholds: RfThresholds,
    onUpdateHiddenNetworkThreshold: (Int) -> Unit,
    onUpdateJammerDetectionThreshold: (Int) -> Unit
) {
    var hiddenNetwork by remember(thresholds.hiddenNetworkThreshold) { mutableStateOf(thresholds.hiddenNetworkThreshold.toFloat()) }
    var jammerDetection by remember(thresholds.jammerDetectionThreshold) { mutableStateOf(thresholds.jammerDetectionThreshold.toFloat()) }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        ThresholdSlider(
            label = "Hidden Network Threshold",
            value = hiddenNetwork,
            valueRange = 2f..15f,
            unit = "networks",
            steps = 12,
            description = "Number of hidden networks to trigger alert",
            onValueChange = { hiddenNetwork = it },
            onValueChangeFinished = {
                onUpdateHiddenNetworkThreshold(hiddenNetwork.toInt())
            }
        )

        ThresholdSlider(
            label = "Jammer Detection Threshold",
            value = jammerDetection,
            valueRange = 10f..60f,
            unit = "dB",
            description = "Signal drop threshold for jammer detection",
            onValueChange = { jammerDetection = it },
            onValueChangeFinished = {
                onUpdateJammerDetectionThreshold(jammerDetection.toInt())
            }
        )

        // No sub-GHz frequency list: the RF analyser never read it (the Flipper decides
        // which frequencies are scanned), so the stored value reached nothing.
    }
}

// ==================== Ultrasonic Settings ====================

@Composable
internal fun UltrasonicSettingsContent(
    settings: DetectionSettings,
    privilegeMode: PrivilegeMode,
    onTogglePattern: (UltrasonicPattern, Boolean) -> Unit,
    onToggleGlobal: (Boolean) -> Unit,
    onUpdateMinAmplitude: (Double) -> Unit,
    onUpdateFreqStart: (Int) -> Unit,
    onUpdateFreqEnd: (Int) -> Unit
) {
    var showThresholds by remember { mutableStateOf(false) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            GlobalToggleCard(
                title = "Ultrasonic Detection",
                description = "Monitor for ultrasonic tracking beacons",
                icon = Icons.Default.Mic,
                enabled = settings.enableUltrasonicDetection,
                onToggle = onToggleGlobal,
                enabledCount = settings.enabledUltrasonicPatterns.size,
                totalCount = UltrasonicPattern.values().size
            )
        }

        // Feasibility banner (replaces hardcoded Ultrasonic info banner)
        item {
            FeasibilityInfoBanner(
                feasibility = FeasibilityData.getProtocolFeasibility(DetectionProtocol.AUDIO, privilegeMode)
            )
        }

        item {
            ThresholdsSectionCard(
                title = "Ultrasonic Thresholds",
                expanded = showThresholds,
                onToggle = { showThresholds = !showThresholds }
            ) {
                UltrasonicThresholdsContent(
                    thresholds = settings.ultrasonicThresholds,
                    onUpdateMinAmplitude = onUpdateMinAmplitude,
                    onUpdateFreqStart = onUpdateFreqStart,
                    onUpdateFreqEnd = onUpdateFreqEnd
                )
            }
        }

        item {
            Text(
                text = "Detection Patterns",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(vertical = 8.dp)
            )
        }

        items(UltrasonicPattern.values().toList()) { pattern ->
            PatternToggleCard(
                name = pattern.displayName,
                description = pattern.description,
                enabled = pattern in settings.enabledUltrasonicPatterns,
                globalEnabled = settings.enableUltrasonicDetection,
                onToggle = { onTogglePattern(pattern, it) }
            )
        }

        item { Spacer(modifier = Modifier.height(16.dp)) }
    }
}

@Composable
private fun UltrasonicThresholdsContent(
    thresholds: UltrasonicThresholds,
    onUpdateMinAmplitude: (Double) -> Unit,
    onUpdateFreqStart: (Int) -> Unit,
    onUpdateFreqEnd: (Int) -> Unit
) {
    var minAmplitude by remember(thresholds.minAmplitude) { mutableStateOf(thresholds.minAmplitude.toFloat()) }
    var freqStart by remember(thresholds.frequencyRangeStart) { mutableStateOf(thresholds.frequencyRangeStart.toFloat()) }
    var freqEnd by remember(thresholds.frequencyRangeEnd) { mutableStateOf(thresholds.frequencyRangeEnd.toFloat()) }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        ThresholdSlider(
            label = "Minimum Amplitude",
            value = minAmplitude,
            valueRange = -50f..-20f,
            unit = "dB",
            description = "Minimum signal amplitude for detection",
            onValueChange = { minAmplitude = it },
            onValueChangeFinished = {
                onUpdateMinAmplitude(minAmplitude.toDouble())
            }
        )

        ThresholdSlider(
            label = "Frequency Range Start",
            value = freqStart,
            valueRange = 16000f..20000f,
            unit = "Hz",
            description = "Start of ultrasonic detection range",
            onValueChange = { freqStart = it },
            onValueChangeFinished = {
                // Keep the range non-empty: start must stay below end
                freqStart = freqStart.coerceAtMost(freqEnd - 500f).coerceAtLeast(16000f)
                onUpdateFreqStart(freqStart.toInt())
            }
        )

        ThresholdSlider(
            label = "Frequency Range End",
            value = freqEnd,
            // Capped at 22 kHz: capture runs at 44.1 kHz, so nothing above 22.05 kHz exists
            valueRange = 18000f..22000f,
            unit = "Hz",
            description = "End of ultrasonic detection range",
            onValueChange = { freqEnd = it },
            onValueChangeFinished = {
                // Keep the range non-empty: end must stay above start
                freqEnd = freqEnd.coerceAtLeast(freqStart + 500f).coerceAtMost(22000f)
                onUpdateFreqEnd(freqEnd.toInt())
            }
        )
    }
}
