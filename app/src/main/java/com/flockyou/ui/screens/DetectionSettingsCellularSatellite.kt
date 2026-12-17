package com.flockyou.ui.screens

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.CellularPattern
import com.flockyou.data.CellularThresholds
import com.flockyou.data.DetectionSettings
import com.flockyou.data.FeasibilityData
import com.flockyou.data.SatellitePattern
import com.flockyou.data.SatelliteThresholds
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.monitoring.SatelliteMonitor
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.shannon.ShannonCapabilityDetector
import com.flockyou.shannon.ShannonSwitchPolicy
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SwitchRow
import com.flockyou.ui.theme.FlockYouTheme

// ==================== Cellular Settings ====================

private val CELLULAR_PATTERNS: Array<CellularPattern> = CellularPattern.values()

private val CELLULAR_GROUPS = patternGroups(
    CELLULAR_PATTERNS,
    "Fake towers and downgrades" to listOf(
        CellularPattern.ENCRYPTION_DOWNGRADE,
        CellularPattern.SUSPICIOUS_NETWORK_ID,
        CellularPattern.UNKNOWN_CELL_TOWER
    ),
    "Tower behaviour" to listOf(
        CellularPattern.RAPID_CELL_SWITCHING,
        CellularPattern.SIGNAL_SPIKE,
        CellularPattern.LAC_TAC_ANOMALY,
        CellularPattern.NEIGHBOUR_LIST_COLLAPSE,
        CellularPattern.TIMING_ADVANCE_NEAR_ZERO,
        CellularPattern.CELL_NEIGHBOURHOOD_ANOMALY,
        CellularPattern.TIMING_ADVANCE_MISMATCH
    ),
    "Modem diagnostics (Shannon)" to listOf(
        CellularPattern.SDM_NULL_CIPHER,
        CellularPattern.SDM_IMSI_PAGING,
        CellularPattern.SDM_SILENT_SMS,
        CellularPattern.SDM_FORCED_2G,
        CellularPattern.SDM_AUTH_ANOMALY
    )
)

private val CELLULAR_TEXT = PatternText<CellularPattern>(
    displayName = { it.displayName },
    description = { it.description },
    defaultEnabled = { it.defaultEnabled }
)

private val CELLULAR_FEASIBILITY: (CellularPattern, PrivilegeMode) -> com.flockyou.data.PatternFeasibility? =
    { pattern, mode -> FeasibilityData.getPatternFeasibility(pattern, mode) }

private val CELLULAR_DEFAULTS = CellularThresholds()

/**
 * Cellular sensor body: master switch (unless [showMasterSwitch] is false because the page header has it),
 * privilege-mode note, thresholds, grouped device list and advanced-only technical details.
 */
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
    onUpdateAnomalyInterval: (Long) -> Unit,
    showMasterSwitch: Boolean = true,
    onSetShannonDiagnostics: (Boolean) -> Unit = {},
    /** [ShannonSwitchPolicy.switchVisible]: flag compiled in and a Shannon modem with its node. */
    showShannonSwitch: Boolean = rememberShannonSwitchVisible()
) {
    val feasibility = remember(privilegeMode) {
        FeasibilityData.getProtocolFeasibility(DetectionProtocol.CELLULAR, privilegeMode)
    }
    SensorSettingsList(
        showMasterSwitch = showMasterSwitch,
        masterTitle = "Cellular Detection",
        masterDescription = "Monitor for IMSI catchers and cell anomalies",
        masterIcon = Icons.Default.CellTower,
        sensorEnabled = settings.enableCellularDetection,
        onToggleGlobal = onToggleGlobal,
        protocolName = DetectionProtocol.CELLULAR.name,
        privilegeMode = privilegeMode,
        feasibility = feasibility,
        groups = CELLULAR_GROUPS,
        allPatterns = CELLULAR_PATTERNS,
        enabledPatterns = settings.enabledCellularPatterns,
        text = CELLULAR_TEXT,
        patternFeasibility = CELLULAR_FEASIBILITY,
        onTogglePattern = onTogglePattern,
        thresholds = settings.cellularThresholds,
        extraGroup = if (showShannonSwitch) {
            {
                ShannonDiagnosticsGroup(
                    on = settings.enableShannonDiagnostics,
                    cellularOn = settings.enableCellularDetection,
                    onSet = onSetShannonDiagnostics
                )
            }
        } else null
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

/**
 * Whether this build on this phone can run modem diagnostics at all. The check reads system
 * properties and the node's access bits, once per composition of the page.
 */
@Composable
private fun rememberShannonSwitchVisible(): Boolean = remember {
    try {
        ShannonSwitchPolicy.switchVisible(
            featureEnabled = OemFeatureFlags.SHANNON_DIAG_ENABLED,
            capability = ShannonCapabilityDetector.detect()
        )
    } catch (e: Throwable) {
        // Layout preview / plain JVM: no BuildConfig, no modem
        false
    }
}

internal const val SHANNON_SWITCH_TITLE = "Modem diagnostics (Shannon)"
internal const val SHANNON_SWITCH_SUBTITLE =
    "Reads the modem's diagnostic stream to see signalling that the normal Android APIs do not expose: " +
        "unencrypted connections, identity (IMSI) requests, silent SMS and forced 2G. Uses some extra " +
        "battery while scanning."
internal const val SHANNON_SWITCH_SUBTITLE_CELLULAR_OFF =
    "Needs cellular detection, which is off. $SHANNON_SWITCH_SUBTITLE"

/** The one modem diagnostics switch. It only runs with cellular detection, so it is greyed out without it. */
@Composable
private fun ShannonDiagnosticsGroup(on: Boolean, cellularOn: Boolean, onSet: (Boolean) -> Unit) {
    SettingsGroup(title = "Modem") {
        SwitchRow(
            title = SHANNON_SWITCH_TITLE,
            subtitle = if (cellularOn) SHANNON_SWITCH_SUBTITLE else SHANNON_SWITCH_SUBTITLE_CELLULAR_OFF,
            icon = Icons.Default.Memory,
            checked = on,
            onCheckedChange = onSet,
            enabled = cellularOn
        )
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

    ThresholdSlider(
        label = "Signal Spike Threshold",
        value = signalSpike,
        valueRange = 10f..50f,
        unit = "dBm",
        description = "Minimum signal change to trigger spike alert",
        onValueChange = { signalSpike = it },
        onValueChangeFinished = { onUpdateSignalSpike(signalSpike.toInt()) },
        defaultValue = CELLULAR_DEFAULTS.signalSpikeThreshold.toFloat()
    )

    ThresholdSlider(
        label = "Rapid Switch (Stationary)",
        value = rapidSwitchStationary,
        valueRange = 1f..10f,
        unit = "/min",
        steps = 8,
        description = "Max cell switches per minute while stationary",
        onValueChange = { rapidSwitchStationary = it },
        onValueChangeFinished = { onUpdateRapidSwitchStationary(rapidSwitchStationary.toInt()) },
        defaultValue = CELLULAR_DEFAULTS.rapidSwitchCountStationary.toFloat()
    )

    ThresholdSlider(
        label = "Rapid Switch (Moving)",
        value = rapidSwitchMoving,
        valueRange = 3f..20f,
        unit = "/min",
        description = "Max cell switches per minute while moving",
        onValueChange = { rapidSwitchMoving = it },
        onValueChangeFinished = { onUpdateRapidSwitchMoving(rapidSwitchMoving.toInt()) },
        defaultValue = CELLULAR_DEFAULTS.rapidSwitchCountMoving.toFloat()
    )

    ThresholdSlider(
        label = "Trusted Cell Threshold",
        value = trustedThreshold,
        valueRange = 2f..20f,
        unit = "times",
        steps = 17,
        description = "Times seen before cell tower is trusted",
        onValueChange = { trustedThreshold = it },
        onValueChangeFinished = { onUpdateTrustedThreshold(trustedThreshold.toInt()) },
        defaultValue = CELLULAR_DEFAULTS.trustedCellThreshold.toFloat()
    )

    ThresholdSlider(
        label = "Anomaly Cooldown",
        value = anomalyInterval,
        valueRange = 10f..300f,
        unit = "sec",
        description = "Minimum time between same anomaly alerts",
        onValueChange = { anomalyInterval = it },
        onValueChangeFinished = { onUpdateAnomalyInterval((anomalyInterval * 1000).toLong()) },
        defaultValue = CELLULAR_DEFAULTS.minAnomalyIntervalMs / 1000f
    )
}

// ==================== Satellite Settings ====================

private val SATELLITE_PATTERNS: Array<SatellitePattern> = SatellitePattern.values()

private val SATELLITE_GROUPS = patternGroups(
    SATELLITE_PATTERNS,
    "Unexpected satellite use" to listOf(
        SatellitePattern.UNEXPECTED_SATELLITE,
        SatellitePattern.SATELLITE_IN_COVERAGE,
        SatellitePattern.RAPID_SATELLITE_SWITCHING,
        SatellitePattern.FORCED_TO_SATELLITE
    ),
    "Network identity" to listOf(
        SatellitePattern.UNKNOWN_SATELLITE_NETWORK,
        SatellitePattern.NTN_BAND_MISMATCH
    )
)

private val SATELLITE_TEXT = PatternText<SatellitePattern>(
    displayName = { it.displayName },
    description = { it.description },
    defaultEnabled = { it.defaultEnabled }
)

private val SATELLITE_FEASIBILITY: (SatellitePattern, PrivilegeMode) -> com.flockyou.data.PatternFeasibility? =
    { pattern, mode -> FeasibilityData.getPatternFeasibility(pattern, mode) }

private val SATELLITE_DEFAULTS = SatelliteThresholds()

/**
 * Satellite sensor body: master switch (unless [showMasterSwitch] is false because the page header has it),
 * privilege-mode note, thresholds, grouped device list and advanced-only technical details.
 */
@Composable
internal fun SatelliteSettingsContent(
    settings: DetectionSettings,
    privilegeMode: PrivilegeMode,
    onTogglePattern: (SatellitePattern, Boolean) -> Unit,
    onToggleGlobal: (Boolean) -> Unit,
    onUpdateUnexpectedThreshold: (Long) -> Unit,
    onUpdateMinTerrestrialSignal: (Int) -> Unit,
    onUpdateRapidSwitchWindow: (Long) -> Unit,
    onUpdateRapidSwitchCount: (Int) -> Unit,
    showMasterSwitch: Boolean = true,
    onSetServiceExpected: (Boolean) -> Unit = {},
    /** The phone declares the satellite telephony feature: pre-fills the switch until the user chooses. */
    deviceDeclaresSatellite: Boolean = rememberDeviceDeclaresSatellite()
) {
    val feasibility = remember(privilegeMode) {
        FeasibilityData.getProtocolFeasibility(DetectionProtocol.SATELLITE, privilegeMode)
    }
    SensorSettingsList(
        showMasterSwitch = showMasterSwitch,
        masterTitle = "Satellite Detection",
        masterDescription = "Monitor for satellite connection anomalies",
        masterIcon = Icons.Default.SatelliteAlt,
        sensorEnabled = settings.enableSatelliteDetection,
        onToggleGlobal = onToggleGlobal,
        protocolName = DetectionProtocol.SATELLITE.name,
        privilegeMode = privilegeMode,
        feasibility = feasibility,
        groups = SATELLITE_GROUPS,
        allPatterns = SATELLITE_PATTERNS,
        enabledPatterns = settings.enabledSatellitePatterns,
        text = SATELLITE_TEXT,
        patternFeasibility = SATELLITE_FEASIBILITY,
        onTogglePattern = onTogglePattern,
        thresholds = settings.satelliteThresholds,
        extraGroup = {
            SatelliteServiceExpectedGroup(
                userChoice = settings.satelliteServiceExpected,
                deviceDeclaresSatellite = deviceDeclaresSatellite,
                satelliteOn = settings.enableSatelliteDetection,
                onSet = onSetServiceExpected
            )
        }
    ) {
        SatelliteThresholdsContent(
            thresholds = settings.satelliteThresholds,
            onUpdateUnexpectedThreshold = onUpdateUnexpectedThreshold,
            onUpdateMinTerrestrialSignal = onUpdateMinTerrestrialSignal,
            onUpdateRapidSwitchWindow = onUpdateRapidSwitchWindow,
            onUpdateRapidSwitchCount = onUpdateRapidSwitchCount
        )
    }
}

/** Whether the phone has the satellite telephony system feature; false in previews and on a plain JVM. */
@Composable
private fun rememberDeviceDeclaresSatellite(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        try {
            context.packageManager.hasSystemFeature(SatelliteMonitor.FEATURE_TELEPHONY_SATELLITE)
        } catch (e: Throwable) {
            false
        }
    }
}

internal const val SATELLITE_EXPECTED_TITLE = "My carrier or phone has satellite service"
internal const val SATELLITE_EXPECTED_SUBTITLE =
    "A satellite connection that Android confirms, or that is on your own carrier, is then shown as expected: " +
        "a switch to it right after a usable mobile signal is reported at a low level, and your carrier's " +
        "satellite network name is not reported as unconfirmed. Unknown networks, satellite use out of strong " +
        "coverage, rapid switching and forced-to-satellite findings are reported as before."

/** Subtitle of the switch: what it does, and where its current value comes from. */
internal fun satelliteExpectedSubtitle(userChoice: Boolean?, deviceDeclaresSatellite: Boolean, satelliteOn: Boolean): String {
    val source = when {
        userChoice != null -> "Set by you. Reset to defaults returns it to automatic."
        deviceDeclaresSatellite -> "Pre-filled: this phone reports satellite support."
        else -> "Off: this phone reports no satellite support."
    }
    val prefix = if (satelliteOn) "" else "Needs satellite detection, which is off. "
    return "$prefix$SATELLITE_EXPECTED_SUBTITLE $source"
}

/**
 * The expected-service switch (SatelliteExpectation). Shows the effective value: the user's
 * choice, or the phone's declared satellite feature until the user has chosen.
 */
@Composable
private fun SatelliteServiceExpectedGroup(
    userChoice: Boolean?,
    deviceDeclaresSatellite: Boolean,
    satelliteOn: Boolean,
    onSet: (Boolean) -> Unit
) {
    SettingsGroup(title = "Expected service") {
        SwitchRow(
            title = SATELLITE_EXPECTED_TITLE,
            subtitle = satelliteExpectedSubtitle(userChoice, deviceDeclaresSatellite, satelliteOn),
            icon = Icons.Default.SatelliteAlt,
            checked = userChoice ?: deviceDeclaresSatellite,
            onCheckedChange = onSet,
            enabled = satelliteOn
        )
    }
}

@Composable
private fun SatelliteThresholdsContent(
    thresholds: SatelliteThresholds,
    onUpdateUnexpectedThreshold: (Long) -> Unit,
    onUpdateMinTerrestrialSignal: (Int) -> Unit,
    onUpdateRapidSwitchWindow: (Long) -> Unit,
    onUpdateRapidSwitchCount: (Int) -> Unit
) {
    var unexpectedThreshold by remember(thresholds.unexpectedSatelliteThresholdMs) { mutableStateOf(thresholds.unexpectedSatelliteThresholdMs.toFloat() / 1000f) }
    var minTerrestrialSignal by remember(thresholds.minSignalForTerrestrial) { mutableStateOf(thresholds.minSignalForTerrestrial.toFloat()) }
    var rapidSwitchWindow by remember(thresholds.rapidSwitchingWindowMs) { mutableStateOf(thresholds.rapidSwitchingWindowMs.toFloat() / 1000f) }
    var rapidSwitchCount by remember(thresholds.rapidSwitchingCount) { mutableStateOf(thresholds.rapidSwitchingCount.toFloat()) }

    ThresholdSlider(
        label = "Unexpected Satellite Threshold",
        value = unexpectedThreshold,
        valueRange = 1f..30f,
        unit = "sec",
        description = "How recently a usable terrestrial signal must have been seen for a switch to satellite to count as unexpected",
        onValueChange = { unexpectedThreshold = it },
        onValueChangeFinished = { onUpdateUnexpectedThreshold((unexpectedThreshold * 1000).toLong()) },
        defaultValue = SATELLITE_DEFAULTS.unexpectedSatelliteThresholdMs / 1000f
    )

    ThresholdSlider(
        label = "Min Terrestrial Signal",
        value = minTerrestrialSignal,
        valueRange = -120f..-70f,
        unit = "dBm",
        description = "Terrestrial signal above this counts as usable; 10 dB above it counts as strong coverage",
        onValueChange = { minTerrestrialSignal = it },
        onValueChangeFinished = { onUpdateMinTerrestrialSignal(minTerrestrialSignal.toInt()) },
        defaultValue = SATELLITE_DEFAULTS.minSignalForTerrestrial.toFloat()
    )

    ThresholdSlider(
        label = "Rapid Switching Window",
        value = rapidSwitchWindow,
        valueRange = 30f..300f,
        unit = "sec",
        description = "Time window for rapid switching detection",
        onValueChange = { rapidSwitchWindow = it },
        onValueChangeFinished = { onUpdateRapidSwitchWindow((rapidSwitchWindow * 1000).toLong()) },
        defaultValue = SATELLITE_DEFAULTS.rapidSwitchingWindowMs / 1000f
    )

    ThresholdSlider(
        label = "Rapid Switching Count",
        value = rapidSwitchCount,
        valueRange = 2f..10f,
        unit = "times",
        steps = 7,
        description = "Switches in window to trigger alert",
        onValueChange = { rapidSwitchCount = it },
        onValueChangeFinished = { onUpdateRapidSwitchCount(rapidSwitchCount.toInt()) },
        defaultValue = SATELLITE_DEFAULTS.rapidSwitchingCount.toFloat()
    )
}

// ==================== Previews ====================

@Preview(name = "Cellular settings - simple, no master switch")
@Composable
private fun CellularSettingsContentPreview() {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = false) {
            CellularSettingsContent(
                settings = DetectionSettings(),
                privilegeMode = PrivilegeMode.Sideload,
                onTogglePattern = { _, _ -> },
                onToggleGlobal = {},
                onUpdateSignalSpike = {},
                onUpdateRapidSwitchStationary = {},
                onUpdateRapidSwitchMoving = {},
                onUpdateTrustedThreshold = {},
                onUpdateAnomalyInterval = {},
                showMasterSwitch = false,
                showShannonSwitch = true
            )
        }
    }
}

@Preview(name = "Satellite settings - advanced")
@Composable
private fun SatelliteSettingsContentPreview() {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = true) {
            SatelliteSettingsContent(
                settings = DetectionSettings(),
                privilegeMode = PrivilegeMode.OEM(oemName = "Preview"),
                onTogglePattern = { _, _ -> },
                onToggleGlobal = {},
                onUpdateUnexpectedThreshold = {},
                onUpdateMinTerrestrialSignal = {},
                onUpdateRapidSwitchWindow = {},
                onUpdateRapidSwitchCount = {}
            )
        }
    }
}
