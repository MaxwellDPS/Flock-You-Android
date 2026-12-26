package com.flockyou.ui.screens

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Radio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.data.DetectionSettings
import com.flockyou.data.FeasibilityData
import com.flockyou.data.GnssPattern
import com.flockyou.data.GnssThresholds
import com.flockyou.data.PatternFeasibility
import com.flockyou.data.RfPattern
import com.flockyou.data.RfThresholds
import com.flockyou.data.UltrasonicPattern
import com.flockyou.data.UltrasonicThresholds
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.theme.FlockYouTheme

// ==================== GNSS Settings ====================

private val GNSS_PATTERNS: Array<GnssPattern> = GnssPattern.values()

private val GNSS_GROUPS = patternGroups(
    GNSS_PATTERNS,
    "Spoofing and jamming" to listOf(
        GnssPattern.SPOOFING,
        GnssPattern.JAMMING
    ),
    "Signal checks" to listOf(
        GnssPattern.SIGNAL_ANOMALY,
        GnssPattern.GEOMETRY_ANOMALY,
        GnssPattern.CLOCK_ANOMALY,
        GnssPattern.MULTIPATH
    ),
    "Position and constellations" to listOf(
        GnssPattern.POSITION_JUMP,
        GnssPattern.CONSTELLATION_CROSSCHECK
    ),
    "Independent cross-checks" to listOf(
        GnssPattern.NETWORK_POSITION_CROSSCHECK,
        GnssPattern.RAW_MEASUREMENT_CONSISTENCY,
        GnssPattern.DUAL_FREQUENCY,
        GnssPattern.BARO_ALTITUDE
    )
)

private val GNSS_TEXT = PatternText<GnssPattern>(
    displayName = { it.displayName },
    description = { it.description },
    defaultEnabled = { it.defaultEnabled }
)

private val GNSS_FEASIBILITY: (GnssPattern, PrivilegeMode) -> PatternFeasibility? =
    { pattern, mode -> FeasibilityData.getPatternFeasibility(pattern, mode) }

private val GNSS_DEFAULTS = GnssThresholds()

/**
 * GNSS sensor body: master switch (unless [showMasterSwitch] is false because the page header has it),
 * privilege-mode note, thresholds, grouped device list and advanced-only technical details.
 */
@Composable
internal fun GnssSettingsContent(
    settings: DetectionSettings,
    privilegeMode: PrivilegeMode,
    onTogglePattern: (GnssPattern, Boolean) -> Unit,
    onToggleGlobal: (Boolean) -> Unit,
    onUpdateCn0Deviation: (Double) -> Unit,
    onUpdateClockDrift: (Double) -> Unit,
    onUpdateMinSatellites: (Int) -> Unit,
    onUpdatePositionJump: (Double) -> Unit,
    showMasterSwitch: Boolean = true
) {
    val feasibility = remember(privilegeMode) {
        FeasibilityData.getProtocolFeasibility(DetectionProtocol.GNSS, privilegeMode)
    }
    SensorSettingsList(
        showMasterSwitch = showMasterSwitch,
        masterTitle = "GNSS/GPS Detection",
        masterDescription = "Monitor for GPS spoofing and jamming. While on, keeps the GPS receiver running (a fix every few seconds), which uses noticeably more battery",
        masterIcon = Icons.Default.GpsFixed,
        sensorEnabled = settings.enableGnssDetection,
        onToggleGlobal = onToggleGlobal,
        protocolName = DetectionProtocol.GNSS.name,
        privilegeMode = privilegeMode,
        feasibility = feasibility,
        groups = GNSS_GROUPS,
        allPatterns = GNSS_PATTERNS,
        enabledPatterns = settings.enabledGnssPatterns,
        text = GNSS_TEXT,
        patternFeasibility = GNSS_FEASIBILITY,
        onTogglePattern = onTogglePattern,
        thresholds = settings.gnssThresholds
    ) {
        GnssThresholdsContent(
            thresholds = settings.gnssThresholds,
            onUpdateCn0Deviation = onUpdateCn0Deviation,
            onUpdateClockDrift = onUpdateClockDrift,
            onUpdateMinSatellites = onUpdateMinSatellites,
            onUpdatePositionJump = onUpdatePositionJump
        )
    }
}

@Composable
private fun GnssThresholdsContent(
    thresholds: GnssThresholds,
    onUpdateCn0Deviation: (Double) -> Unit,
    onUpdateClockDrift: (Double) -> Unit,
    onUpdateMinSatellites: (Int) -> Unit,
    onUpdatePositionJump: (Double) -> Unit
) {
    var positionJump by remember(thresholds.positionJumpThreshold) { mutableStateOf(thresholds.positionJumpThreshold.toFloat()) }
    var cn0Deviation by remember(thresholds.cn0DeviationThreshold) { mutableStateOf(thresholds.cn0DeviationThreshold.toFloat()) }
    var clockDrift by remember(thresholds.clockDriftThreshold) { mutableStateOf(thresholds.clockDriftThreshold.toFloat()) }
    var minSatellites by remember(thresholds.minSatellites) { mutableStateOf(thresholds.minSatellites.toFloat()) }

    ThresholdSlider(
        label = "Signal Drop Threshold",
        value = cn0Deviation,
        valueRange = 5f..20f,
        unit = "dB",
        description = "Sudden drop in satellite signal strength that counts as signal loss or collapse (jamming check)",
        onValueChange = { cn0Deviation = it },
        onValueChangeFinished = { onUpdateCn0Deviation(cn0Deviation.toDouble()) },
        defaultValue = GNSS_DEFAULTS.cn0DeviationThreshold.toFloat()
    )

    ThresholdSlider(
        label = "Clock Step Threshold",
        value = clockDrift,
        valueRange = 50f..500f,
        unit = "µs",
        description = "Smallest unexplained receiver clock step that counts as evidence; a step ten times this size is reported on its own",
        onValueChange = { clockDrift = it },
        onValueChangeFinished = { onUpdateClockDrift(clockDrift.toDouble()) },
        defaultValue = GNSS_DEFAULTS.clockDriftThreshold.toFloat()
    )

    ThresholdSlider(
        label = "Minimum Satellites",
        value = minSatellites,
        valueRange = 3f..8f,
        unit = "sats",
        steps = 4,
        description = "Minimum satellites required for valid fix",
        onValueChange = { minSatellites = it },
        onValueChangeFinished = { onUpdateMinSatellites(minSatellites.toInt()) },
        defaultValue = GNSS_DEFAULTS.minSatellites.toFloat()
    )

    ThresholdSlider(
        label = "Position Jump Threshold",
        value = positionJump,
        valueRange = 25f..500f,
        unit = "m",
        description = "Distance beyond what speed and elapsed time allow that counts as a position jump",
        onValueChange = { positionJump = it },
        onValueChangeFinished = { onUpdatePositionJump(positionJump.toDouble()) },
        defaultValue = GNSS_DEFAULTS.positionJumpThreshold.toFloat()
    )
}

// ==================== RF Settings ====================

private val RF_PATTERNS: Array<RfPattern> = RfPattern.values()

// Grouped by where the evidence comes from, so a toggle never reads as a phone-side radio
// measurement: the phone has no sub-GHz receiver and infers the first group from WiFi scans.
private val RF_GROUPS = patternGroups(
    RF_PATTERNS,
    "Inferred from WiFi scans" to listOf(
        RfPattern.JAMMER,
        RfPattern.DRONE,
        RfPattern.SURVEILLANCE_AREA,
        RfPattern.INTERFERENCE,
        RfPattern.HIDDEN_NETWORK
    ),
    "Flipper Zero receivers" to listOf(
        RfPattern.SUBGHZ_SIGNAL,
        RfPattern.SUBGHZ_REPLAY,
        RfPattern.SUBGHZ_FOLLOWING,
        RfPattern.STEADY_CARRIER,
        RfPattern.TPMS_FOLLOWING,
        RfPattern.HIDDEN_TRANSMITTER
    ),
    "Aircraft receiver (ADS-B)" to listOf(
        RfPattern.AIRCRAFT_WATCH_LIST,
        RfPattern.AIRCRAFT_LE_REGISTRY,
        RfPattern.AIRCRAFT_ORBIT,
        RfPattern.AIRCRAFT_SPEED_ENFORCEMENT,
        RfPattern.AIRCRAFT_EMERGENCY_SQUAWK
    )
)

private val RF_TEXT = PatternText<RfPattern>(
    displayName = { it.displayName },
    description = { it.description },
    defaultEnabled = { it.defaultEnabled }
)

private val RF_FEASIBILITY: (RfPattern, PrivilegeMode) -> PatternFeasibility? =
    { pattern, mode -> FeasibilityData.getPatternFeasibility(pattern, mode) }

private val RF_DEFAULTS = RfThresholds()

/**
 * RF sensor body: master switch (unless [showMasterSwitch] is false because the page header has it),
 * privilege-mode note, thresholds, grouped device list and advanced-only technical details.
 */
@Composable
internal fun RfSettingsContent(
    settings: DetectionSettings,
    privilegeMode: PrivilegeMode,
    onTogglePattern: (RfPattern, Boolean) -> Unit,
    onToggleGlobal: (Boolean) -> Unit,
    onUpdateHiddenNetworkThreshold: (Int) -> Unit,
    onUpdateJammerDetectionThreshold: (Int) -> Unit,
    showMasterSwitch: Boolean = true
) {
    val feasibility = remember(privilegeMode) {
        FeasibilityData.getProtocolFeasibility(DetectionProtocol.RF, privilegeMode)
    }
    SensorSettingsList(
        showMasterSwitch = showMasterSwitch,
        // What the switch starts: the WiFi-scan analyser only. Flipper Zero results (sub-GHz,
        // replays, jamming, tyre sensors, infrared) follow their own toggles below and the
        // Flipper's scan switches, whether or not this is on (DetectionSettingsGate.allows).
        masterTitle = "RF Analysis (WiFi-derived)",
        masterDescription = "Infers jamming, drone WiFi and camera clusters from the phone's WiFi scans. The phone measures no radio spectrum itself. Flipper Zero findings do not need this switch: they follow their own toggles below while a Flipper is connected",
        masterIcon = Icons.Default.Radio,
        sensorEnabled = settings.enableRfDetection,
        onToggleGlobal = onToggleGlobal,
        protocolName = DetectionProtocol.RF.name,
        privilegeMode = privilegeMode,
        feasibility = feasibility,
        groups = RF_GROUPS,
        allPatterns = RF_PATTERNS,
        enabledPatterns = settings.enabledRfPatterns,
        text = RF_TEXT,
        patternFeasibility = RF_FEASIBILITY,
        onTogglePattern = onTogglePattern,
        thresholds = settings.rfThresholds
    ) {
        RfThresholdsContent(
            thresholds = settings.rfThresholds,
            onUpdateHiddenNetworkThreshold = onUpdateHiddenNetworkThreshold,
            onUpdateJammerDetectionThreshold = onUpdateJammerDetectionThreshold
        )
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

    ThresholdSlider(
        label = "Hidden WiFi Network Count",
        value = hiddenNetwork,
        valueRange = 2f..15f,
        unit = "networks",
        steps = 12,
        description = "Hidden WiFi networks in one scan before it is flagged (needs the Hidden WiFi Networks toggle)",
        onValueChange = { hiddenNetwork = it },
        onValueChangeFinished = { onUpdateHiddenNetworkThreshold(hiddenNetwork.toInt()) },
        defaultValue = RF_DEFAULTS.hiddenNetworkThreshold.toFloat()
    )

    ThresholdSlider(
        label = "WiFi Signal Drop (one jamming check)",
        value = jammerDetection,
        valueRange = 10f..60f,
        unit = "",
        // What the slider moves (ThresholdMapping.rf, JammerRule.looksLikeJamming): only the
        // average-signal check, and the drop is the value minus 5 dB
        description = "Once nearby WiFi networks have fallen to a third, a scan counts as a jamming reading if strong steady networks vanished, if none are left, or if the average signal of those left fell by this value minus 5 dB (default 30 = 25 dB). Only that last check moves with the slider",
        onValueChange = { jammerDetection = it },
        onValueChangeFinished = { onUpdateJammerDetectionThreshold(jammerDetection.toInt()) },
        defaultValue = RF_DEFAULTS.jammerDetectionThreshold.toFloat()
    )

    // No sub-GHz frequency list: nothing read it (the Flipper firmware has its own hop list),
    // so the setting was removed.
}

// ==================== Ultrasonic Settings ====================

private val ULTRASONIC_PATTERNS: Array<UltrasonicPattern> = UltrasonicPattern.values()

private val ULTRASONIC_GROUPS = patternGroups(
    ULTRASONIC_PATTERNS,
    "Bursts and following" to listOf(
        UltrasonicPattern.AD_TRACKING,
        UltrasonicPattern.CROSS_DEVICE_LINKING
    ),
    "Repeating and continuous carriers" to listOf(
        UltrasonicPattern.RETAIL_ANALYTICS,
        UltrasonicPattern.CONTINUOUS_MONITORING
    ),
    "Interference with the microphone" to listOf(
        UltrasonicPattern.MIC_JAMMER
    )
)

private val ULTRASONIC_TEXT = PatternText<UltrasonicPattern>(
    displayName = { it.displayName },
    description = { it.description },
    defaultEnabled = { it.defaultEnabled }
)

private val ULTRASONIC_FEASIBILITY: (UltrasonicPattern, PrivilegeMode) -> PatternFeasibility? =
    { pattern, mode -> FeasibilityData.getPatternFeasibility(pattern, mode) }

private val ULTRASONIC_DEFAULTS = UltrasonicThresholds()

/** Smallest allowed gap between the start and the end of the ultrasonic frequency range. */
private const val ULTRASONIC_MIN_RANGE_HZ = 500f

/**
 * Ultrasonic sensor body: master switch (unless [showMasterSwitch] is false because the page header has it),
 * privilege-mode note, thresholds, grouped device list and advanced-only technical details.
 *
 * [onToggleGlobal] is passed through unchanged: the caller runs the microphone consent flow before enabling.
 */
@Composable
internal fun UltrasonicSettingsContent(
    settings: DetectionSettings,
    privilegeMode: PrivilegeMode,
    onTogglePattern: (UltrasonicPattern, Boolean) -> Unit,
    onToggleGlobal: (Boolean) -> Unit,
    onUpdateMinAmplitude: (Double) -> Unit,
    onUpdateFreqStart: (Int) -> Unit,
    onUpdateFreqEnd: (Int) -> Unit,
    showMasterSwitch: Boolean = true
) {
    val feasibility = remember(privilegeMode) {
        FeasibilityData.getProtocolFeasibility(DetectionProtocol.AUDIO, privilegeMode)
    }
    SensorSettingsList(
        showMasterSwitch = showMasterSwitch,
        masterTitle = "Ultrasonic Detection",
        masterDescription = "Monitor for ultrasonic tracking beacons",
        masterIcon = Icons.Default.Mic,
        sensorEnabled = settings.enableUltrasonicDetection,
        onToggleGlobal = onToggleGlobal,
        protocolName = DetectionProtocol.AUDIO.name,
        privilegeMode = privilegeMode,
        feasibility = feasibility,
        groups = ULTRASONIC_GROUPS,
        allPatterns = ULTRASONIC_PATTERNS,
        enabledPatterns = settings.enabledUltrasonicPatterns,
        text = ULTRASONIC_TEXT,
        patternFeasibility = ULTRASONIC_FEASIBILITY,
        onTogglePattern = onTogglePattern,
        thresholds = settings.ultrasonicThresholds
    ) {
        UltrasonicThresholdsContent(
            thresholds = settings.ultrasonicThresholds,
            onUpdateMinAmplitude = onUpdateMinAmplitude,
            onUpdateFreqStart = onUpdateFreqStart,
            onUpdateFreqEnd = onUpdateFreqEnd
        )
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

    ThresholdSlider(
        label = "Detection Sensitivity",
        value = minAmplitude,
        valueRange = -50f..-20f,
        unit = "dB",
        // What it does (ThresholdMapping.ultrasonic): shifts how far a tone must stand above the
        // noise floor. -35 = 20 dB above the floor; each dB on the slider moves that by one dB.
        description = "How far a tone must stand above the background noise to count. " +
            "-35 is the default (20 dB above the noise floor); lower values are more sensitive.",
        onValueChange = { minAmplitude = it },
        onValueChangeFinished = { onUpdateMinAmplitude(minAmplitude.toDouble()) },
        defaultValue = ULTRASONIC_DEFAULTS.minAmplitude.toFloat()
    )

    // The slider keeps its own drag state and only resyncs when `value` changes. When the clamp below moves
    // the dropped value back to the value it had before the drag, `value` does not change, so the slider is
    // re-created (generation key) to show the clamped value. Only happens when a clamp applies.
    var startGeneration by remember { mutableIntStateOf(0) }
    var endGeneration by remember { mutableIntStateOf(0) }

    key(startGeneration) {
        ThresholdSlider(
            label = "Frequency Range Start",
            value = freqStart,
            valueRange = 16000f..20000f,
            unit = "Hz",
            description = "Start of ultrasonic detection range",
            onValueChange = { freqStart = it },
            onValueChangeFinished = {
                // Keep the range non-empty: start must stay below end
                val dropped = freqStart
                freqStart = freqStart.coerceAtMost(freqEnd - ULTRASONIC_MIN_RANGE_HZ).coerceAtLeast(16000f)
                if (freqStart != dropped) startGeneration++
                onUpdateFreqStart(freqStart.toInt())
            },
            defaultValue = ULTRASONIC_DEFAULTS.frequencyRangeStart.toFloat()
        )
    }

    key(endGeneration) {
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
                val dropped = freqEnd
                freqEnd = freqEnd.coerceAtLeast(freqStart + ULTRASONIC_MIN_RANGE_HZ).coerceAtMost(22000f)
                if (freqEnd != dropped) endGeneration++
                onUpdateFreqEnd(freqEnd.toInt())
            },
            defaultValue = ULTRASONIC_DEFAULTS.frequencyRangeEnd.toFloat()
        )
    }
}

// ==================== Previews ====================

@Preview(name = "GNSS settings - simple")
@Composable
private fun GnssSettingsContentPreview() {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = false) {
            GnssSettingsContent(
                settings = DetectionSettings(),
                privilegeMode = PrivilegeMode.Sideload,
                onTogglePattern = { _, _ -> },
                onToggleGlobal = {},
                onUpdateCn0Deviation = {},
                onUpdateClockDrift = {},
                onUpdateMinSatellites = {},
                onUpdatePositionJump = {}
            )
        }
    }
}

@Preview(name = "RF settings - advanced, no master switch")
@Composable
private fun RfSettingsContentPreview() {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = true) {
            RfSettingsContent(
                settings = DetectionSettings(),
                privilegeMode = PrivilegeMode.System(),
                onTogglePattern = { _, _ -> },
                onToggleGlobal = {},
                onUpdateHiddenNetworkThreshold = {},
                onUpdateJammerDetectionThreshold = {},
                showMasterSwitch = false
            )
        }
    }
}

@Preview(name = "Ultrasonic settings - advanced, light")
@Composable
private fun UltrasonicSettingsContentPreview() {
    FlockYouTheme(darkTheme = false) {
        ProvideAdvancedMode(advancedMode = true) {
            UltrasonicSettingsContent(
                settings = DetectionSettings(),
                privilegeMode = PrivilegeMode.Sideload,
                onTogglePattern = { _, _ -> },
                onToggleGlobal = {},
                onUpdateMinAmplitude = {},
                onUpdateFreqStart = {},
                onUpdateFreqEnd = {}
            )
        }
    }
}
