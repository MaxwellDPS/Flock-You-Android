@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.DetectionSettings
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.ErrorState
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.openAppPermissionSettings
import com.flockyou.ui.components.toColor
import com.flockyou.ui.navigation.ProtectionSensors
import com.flockyou.ui.navigation.Route
import com.flockyou.ui.navigation.isEnabled
import com.flockyou.ui.screens.BleSettingsContent
import com.flockyou.ui.screens.CellularSettingsContent
import com.flockyou.ui.screens.DetectionSettingsViewModel
import com.flockyou.ui.screens.GnssSettingsContent
import com.flockyou.ui.screens.RfSettingsContent
import com.flockyou.ui.screens.SatelliteSettingsContent
import com.flockyou.ui.screens.UltrasonicSettingsContent
import com.flockyou.ui.screens.WifiSettingsContent
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/**
 * One sensor's page: header switch (the sensor's enable flag), help, "Reset to defaults" (confirmed) and "Alerts
 * by device type", then the sensor's device list and thresholds (the matching *SettingsContent, without its own
 * master switch). Registered for [Route.ProtectionSensor].
 *
 * @param sensor one of [ProtectionSensors.all]; anything else (or a sensor the build compiles out) shows an error
 */
@Composable
fun ProtectionSensorScreen(
    sensor: String,
    onNavigateBack: () -> Unit,
    onNavigate: (Route) -> Unit,
    viewModel: DetectionSettingsViewModel = hiltViewModel()
) {
    val valid = remember(sensor) { Route.ProtectionSensor(sensor).isEnabled() }
    if (!valid) {
        InvalidSensorContent(onNavigateBack = onNavigateBack)
        return
    }

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val consentNeeded by viewModel.ultrasonicConsentNeeded.collectAsStateWithLifecycle()
    var showResetDialog by rememberSaveable { mutableStateOf(false) }
    var showHelpDialog by rememberSaveable { mutableStateOf(false) }
    val name = sensorDisplayName(sensor)
    val context = LocalContext.current
    // Ultrasonic with consent given but no microphone: ask for it right here, then retry the same enable call.
    val micGate = rememberUltrasonicEnableGate { on -> viewModel.setSensorEnabled(sensor, on) }
    val setEnabled: (Boolean) -> Unit = { on ->
        if (sensor == ProtectionSensors.ULTRASONIC) micGate.set(on) else viewModel.setSensorEnabled(sensor, on)
    }
    val enabled = sensorEnabled(sensor, settings)

    Scaffold(
        topBar = {
            FlockTopBar(
                title = name,
                onBack = onNavigateBack,
                hue = sensorProtocol(sensor)?.toColor(),
                actions = {
                    SensorHeaderActions(
                        name = name,
                        enabled = enabled,
                        resyncKey = consentNeeded to micGate.resync,
                        onEnabledChange = setEnabled,
                        onHelp = { showHelpDialog = true },
                        onReset = { showResetDialog = true },
                        onAlertCustomization = { onNavigate(Route.AlertCustomization) }
                    )
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            val denial = micGate.denial
            if (sensor == ProtectionSensors.ULTRASONIC && denial != null && !enabled) {
                UltrasonicMicDeniedLine(
                    denial = denial,
                    onOpenSettings = { openAppPermissionSettings(context) },
                    modifier = Modifier.padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.sm)
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                SensorContent(sensor = sensor, settings = settings, viewModel = viewModel, onSetEnabled = setEnabled)
            }
        }
    }

    if (showResetDialog) {
        ConfirmDialog(
            title = "Reset $name to defaults?",
            message = "Every $name device choice and threshold goes back to its default. Other sensors and " +
                "the $name switch are not changed.",
            confirmLabel = "Reset",
            destructive = true,
            icon = Icons.Filled.RestartAlt,
            onConfirm = {
                showResetDialog = false
                viewModel.resetSensorToDefaults(sensor)
            },
            onDismiss = { showResetDialog = false }
        )
    }
    if (showHelpDialog) {
        DetectionTuningHelpDialog(onDismiss = { showHelpDialog = false })
    }
    if (consentNeeded) {
        UltrasonicConsentDialog(
            onOpenPrivacy = {
                viewModel.dismissUltrasonicConsent()
                onNavigate(Route.Privacy)
            },
            onDismiss = viewModel::dismissUltrasonicConsent
        )
    }
}

/** The enable flag of [sensor]. */
internal fun sensorEnabled(sensor: String, s: DetectionSettings): Boolean = when (sensor) {
    ProtectionSensors.BLE -> s.enableBleDetection
    ProtectionSensors.WIFI -> s.enableWifiDetection
    ProtectionSensors.CELLULAR -> s.enableCellularDetection
    ProtectionSensors.SATELLITE -> s.enableSatelliteDetection
    ProtectionSensors.ULTRASONIC -> s.enableUltrasonicDetection
    ProtectionSensors.GNSS -> s.enableGnssDetection
    ProtectionSensors.RF -> s.enableRfDetection
    else -> false
}

@Composable
private fun SensorHeaderActions(
    name: String,
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    resyncKey: Any? = null,
    onHelp: () -> Unit,
    onReset: () -> Unit,
    onAlertCustomization: () -> Unit
) {
    // Optimistic: moves at once, resyncs when the persisted value changes or a switch is refused
    // ([resyncKey]: ultrasonic without microphone consent).
    var local by remember(enabled, resyncKey) { mutableStateOf(enabled) }
    Switch(
        checked = local,
        onCheckedChange = {
            local = it
            onEnabledChange(it)
        },
        modifier = Modifier.semantics { contentDescription = "$name detection" }
    )
    IconButton(onClick = onHelp) {
        Icon(Icons.Filled.Info, contentDescription = "Open detection tuning help")
    }
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { menuOpen = true }) {
            Icon(Icons.Filled.MoreVert, contentDescription = "More $name options")
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(
                text = { Text("Alerts by device type") },
                leadingIcon = { Icon(Icons.Filled.NotificationsActive, contentDescription = null) },
                onClick = {
                    menuOpen = false
                    onAlertCustomization()
                }
            )
            DropdownMenuItem(
                text = { Text("Reset to defaults") },
                leadingIcon = { Icon(Icons.Filled.RestartAlt, contentDescription = null) },
                onClick = {
                    menuOpen = false
                    onReset()
                }
            )
        }
    }
}

/** The matching *SettingsContent, wired to [viewModel] as the old Detection Patterns screen did. */
@Composable
private fun SensorContent(
    sensor: String,
    settings: DetectionSettings,
    viewModel: DetectionSettingsViewModel,
    onSetEnabled: (Boolean) -> Unit
) {
    val privilegeMode = viewModel.privilegeMode
    when (sensor) {
        ProtectionSensors.CELLULAR -> CellularSettingsContent(
            settings = settings,
            privilegeMode = privilegeMode,
            onTogglePattern = viewModel::toggleCellularPattern,
            onToggleGlobal = onSetEnabled,
            onUpdateSignalSpike = viewModel::updateCellularSignalSpikeThreshold,
            onUpdateRapidSwitchStationary = viewModel::updateCellularRapidSwitchStationary,
            onUpdateRapidSwitchMoving = viewModel::updateCellularRapidSwitchMoving,
            onUpdateTrustedThreshold = viewModel::updateCellularTrustedThreshold,
            onUpdateAnomalyInterval = viewModel::updateCellularAnomalyInterval,
            showMasterSwitch = false,
            onSetShannonDiagnostics = viewModel::setShannonDiagnosticsEnabled
        )
        ProtectionSensors.SATELLITE -> SatelliteSettingsContent(
            settings = settings,
            privilegeMode = privilegeMode,
            onTogglePattern = viewModel::toggleSatellitePattern,
            onToggleGlobal = onSetEnabled,
            onUpdateUnexpectedThreshold = viewModel::updateSatelliteUnexpectedThreshold,
            onUpdateMinTerrestrialSignal = viewModel::updateSatelliteMinTerrestrialSignal,
            onUpdateRapidSwitchWindow = viewModel::updateSatelliteRapidSwitchWindow,
            onUpdateRapidSwitchCount = viewModel::updateSatelliteRapidSwitchCount,
            showMasterSwitch = false,
            onSetServiceExpected = viewModel::setSatelliteServiceExpected
        )
        ProtectionSensors.BLE -> BleSettingsContent(
            settings = settings,
            privilegeMode = privilegeMode,
            onTogglePattern = viewModel::toggleBlePattern,
            onToggleGlobal = onSetEnabled,
            onUpdateMinRssi = viewModel::updateBleMinRssi,
            onUpdateProximityRssi = viewModel::updateBleProximityRssi,
            onUpdateTrackingDuration = viewModel::updateBleTrackingDuration,
            onUpdateTrackingCount = viewModel::updateBleTrackingCount,
            showMasterSwitch = false
        )
        ProtectionSensors.WIFI -> WifiSettingsContent(
            settings = settings,
            privilegeMode = privilegeMode,
            onTogglePattern = viewModel::toggleWifiPattern,
            onToggleGlobal = onSetEnabled,
            onUpdateMinSignal = viewModel::updateWifiMinSignal,
            onUpdateStrongSignal = viewModel::updateWifiStrongSignal,
            onUpdateTrackingDuration = viewModel::updateWifiTrackingDuration,
            onUpdateTrackingCount = viewModel::updateWifiTrackingCount,
            onUpdateMinTrackingDistance = viewModel::updateWifiMinTrackingDistance,
            wifiMonitorModeOn = settings.enableWifiMonitorMode,
            onSetWifiMonitorMode = viewModel::setWifiMonitorModeEnabled,
            wifiMonitorDwellMs = settings.wifiMonitorDwellMs,
            onSetWifiMonitorDwell = viewModel::setWifiMonitorDwellMs,
            wifiMonitorFixedMhz = settings.wifiMonitorFixedMhz,
            onSetWifiMonitorFixedMhz = viewModel::setWifiMonitorFixedMhz,
            showMasterSwitch = false
        )
        ProtectionSensors.GNSS -> GnssSettingsContent(
            settings = settings,
            privilegeMode = privilegeMode,
            onTogglePattern = viewModel::toggleGnssPattern,
            onToggleGlobal = onSetEnabled,
            onUpdateCn0Deviation = viewModel::updateGnssCn0Deviation,
            onUpdateClockDrift = viewModel::updateGnssClockDrift,
            onUpdateMinSatellites = viewModel::updateGnssMinSatellites,
            onUpdatePositionJump = viewModel::updateGnssPositionJump,
            showMasterSwitch = false
        )
        ProtectionSensors.RF -> RfSettingsContent(
            settings = settings,
            privilegeMode = privilegeMode,
            onTogglePattern = viewModel::toggleRfPattern,
            onToggleGlobal = onSetEnabled,
            onUpdateHiddenNetworkThreshold = viewModel::updateRfHiddenNetworkThreshold,
            onUpdateJammerDetectionThreshold = viewModel::updateRfJammerDetectionThreshold,
            showMasterSwitch = false
        )
        ProtectionSensors.ULTRASONIC -> UltrasonicSettingsContent(
            settings = settings,
            privilegeMode = privilegeMode,
            onTogglePattern = viewModel::toggleUltrasonicPattern,
            onToggleGlobal = onSetEnabled,
            onUpdateMinAmplitude = viewModel::updateUltrasonicMinAmplitude,
            onUpdateFreqStart = viewModel::updateUltrasonicFreqStart,
            onUpdateFreqEnd = viewModel::updateUltrasonicFreqEnd,
            showMasterSwitch = false
        )
    }
}

@Composable
private fun InvalidSensorContent(onNavigateBack: () -> Unit) {
    Scaffold(
        topBar = { FlockTopBar(title = "Protection", onBack = onNavigateBack) }
    ) { padding ->
        ErrorState(
            title = "This sensor isn't available",
            message = "It may not be part of this build. Go back to Protection to see the sensors you have.",
            icon = Icons.Filled.SearchOff,
            retryLabel = "Back",
            onRetry = onNavigateBack,
            modifier = Modifier.padding(padding)
        )
    }
}

// ==================== PREVIEWS ====================

@Preview(name = "Protection sensor - invalid id")
@Composable
private fun InvalidSensorPreview() {
    FlockYouTheme { InvalidSensorContent(onNavigateBack = {}) }
}

@Preview(name = "Protection sensor - header actions")
@Composable
private fun SensorHeaderPreview() {
    FlockYouTheme {
        FlockTopBar(
            title = "Bluetooth LE",
            onBack = {},
            hue = sensorProtocol(ProtectionSensors.BLE)?.toColor(),
            actions = {
                SensorHeaderActions(
                    name = "Bluetooth LE",
                    enabled = true,
                    onEnabledChange = {},
                    onHelp = {},
                    onReset = {},
                    onAlertCustomization = {}
                )
            }
        )
    }
}
