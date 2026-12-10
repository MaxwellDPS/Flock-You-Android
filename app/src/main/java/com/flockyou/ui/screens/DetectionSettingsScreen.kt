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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import android.content.Context
import com.flockyou.data.*
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.privilege.PrivilegeModeDetector
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetectionSettingsScreen(
    viewModel: DetectionSettingsViewModel = hiltViewModel(),
    onNavigateBack: () -> Unit
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val privilegeMode = viewModel.privilegeMode

    var selectedTab by remember { mutableStateOf(0) }
    val tabs = listOf("Cellular", "Satellite", "BLE", "WiFi", "GNSS", "RF", "Ultrasonic")

    var showResetDialog by remember { mutableStateOf(false) }
    var showHelpDialog by remember { mutableStateOf(false) }
    // Per-device-type alert handling + "my devices" (AlertCustomizationScreen.kt)
    var showAlertCustomization by remember { mutableStateOf(false) }
    if (showAlertCustomization) {
        AlertCustomizationDialog(onDismiss = { showAlertCustomization = false })
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Detection Patterns")
                        Text(
                            text = "Configure detection rules and thresholds",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { showAlertCustomization = true }) {
                        Icon(Icons.Default.NotificationsActive, contentDescription = "Alerts by device type and my devices")
                    }
                    IconButton(onClick = { showHelpDialog = true }) {
                        Icon(Icons.Default.Info, contentDescription = "Help")
                    }
                    IconButton(onClick = { showResetDialog = true }) {
                        Icon(Icons.Default.RestartAlt, contentDescription = "Reset")
                    }
                }
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            // Tab row
            ScrollableTabRow(
                selectedTabIndex = selectedTab,
                edgePadding = 16.dp
            ) {
                tabs.forEachIndexed { index, title ->
                    Tab(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        text = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = when (index) {
                                        0 -> Icons.Default.CellTower
                                        1 -> Icons.Default.SatelliteAlt
                                        2 -> Icons.Default.Bluetooth
                                        3 -> Icons.Default.Wifi
                                        4 -> Icons.Default.GpsFixed
                                        5 -> Icons.Default.Radio
                                        else -> Icons.Default.Mic
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(title)
                            }
                        }
                    )
                }
            }
            
            // Tab content
            when (selectedTab) {
                0 -> CellularSettingsContent(
                    settings = settings,
                    privilegeMode = privilegeMode,
                    onTogglePattern = { pattern, enabled ->
                        viewModel.toggleCellularPattern(pattern, enabled)
                    },
                    onToggleGlobal = { enabled ->
                        viewModel.setGlobalEnabled(cellular = enabled)
                    },
                    onUpdateSignalSpike = { viewModel.updateCellularSignalSpikeThreshold(it) },
                    onUpdateRapidSwitchStationary = { viewModel.updateCellularRapidSwitchStationary(it) },
                    onUpdateRapidSwitchMoving = { viewModel.updateCellularRapidSwitchMoving(it) },
                    onUpdateTrustedThreshold = { viewModel.updateCellularTrustedThreshold(it) },
                    onUpdateAnomalyInterval = { viewModel.updateCellularAnomalyInterval(it) }
                )
                1 -> SatelliteSettingsContent(
                    settings = settings,
                    privilegeMode = privilegeMode,
                    onTogglePattern = { pattern, enabled ->
                        viewModel.toggleSatellitePattern(pattern, enabled)
                    },
                    onToggleGlobal = { enabled ->
                        viewModel.setGlobalEnabled(satellite = enabled)
                    },
                    onUpdateUnexpectedThreshold = { viewModel.updateSatelliteUnexpectedThreshold(it) },
                    onUpdateRapidHandoffThreshold = { viewModel.updateSatelliteRapidHandoffThreshold(it) },
                    onUpdateMinTerrestrialSignal = { viewModel.updateSatelliteMinTerrestrialSignal(it) },
                    onUpdateRapidSwitchWindow = { viewModel.updateSatelliteRapidSwitchWindow(it) },
                    onUpdateRapidSwitchCount = { viewModel.updateSatelliteRapidSwitchCount(it) }
                )
                2 -> BleSettingsContent(
                    settings = settings,
                    privilegeMode = privilegeMode,
                    onTogglePattern = { pattern, enabled ->
                        viewModel.toggleBlePattern(pattern, enabled)
                    },
                    onToggleGlobal = { enabled ->
                        viewModel.setGlobalEnabled(ble = enabled)
                    },
                    onUpdateMinRssi = { viewModel.updateBleMinRssi(it) },
                    onUpdateProximityRssi = { viewModel.updateBleProximityRssi(it) },
                    onUpdateTrackingDuration = { viewModel.updateBleTrackingDuration(it) },
                    onUpdateTrackingCount = { viewModel.updateBleTrackingCount(it) }
                )
                3 -> WifiSettingsContent(
                    settings = settings,
                    privilegeMode = privilegeMode,
                    onTogglePattern = { pattern, enabled ->
                        viewModel.toggleWifiPattern(pattern, enabled)
                    },
                    onToggleGlobal = { enabled ->
                        viewModel.setGlobalEnabled(wifi = enabled)
                    },
                    onUpdateMinSignal = { viewModel.updateWifiMinSignal(it) },
                    onUpdateStrongSignal = { viewModel.updateWifiStrongSignal(it) },
                    onUpdateTrackingDuration = { viewModel.updateWifiTrackingDuration(it) },
                    onUpdateTrackingCount = { viewModel.updateWifiTrackingCount(it) },
                    onUpdateMinTrackingDistance = { viewModel.updateWifiMinTrackingDistance(it) }
                )
                4 -> GnssSettingsContent(
                    settings = settings,
                    privilegeMode = privilegeMode,
                    onTogglePattern = { pattern, enabled ->
                        viewModel.toggleGnssPattern(pattern, enabled)
                    },
                    onToggleGlobal = { enabled ->
                        viewModel.setGlobalEnabled(gnss = enabled)
                    },
                    onUpdateCn0Deviation = { viewModel.updateGnssCn0Deviation(it) },
                    onUpdateClockDrift = { viewModel.updateGnssClockDrift(it) },
                    onUpdateMinSatellites = { viewModel.updateGnssMinSatellites(it) }
                )
                5 -> RfSettingsContent(
                    settings = settings,
                    privilegeMode = privilegeMode,
                    onTogglePattern = { pattern, enabled ->
                        viewModel.toggleRfPattern(pattern, enabled)
                    },
                    onToggleGlobal = { enabled ->
                        viewModel.setGlobalEnabled(rf = enabled)
                    },
                    onUpdateHiddenNetworkThreshold = { viewModel.updateRfHiddenNetworkThreshold(it) },
                    onUpdateJammerDetectionThreshold = { viewModel.updateRfJammerDetectionThreshold(it) }
                )
                6 -> UltrasonicSettingsContent(
                    settings = settings,
                    privilegeMode = privilegeMode,
                    onTogglePattern = { pattern, enabled ->
                        viewModel.toggleUltrasonicPattern(pattern, enabled)
                    },
                    onToggleGlobal = { enabled -> viewModel.requestUltrasonic(enabled) },
                    onUpdateMinAmplitude = { viewModel.updateUltrasonicMinAmplitude(it) },
                    onUpdateFreqStart = { viewModel.updateUltrasonicFreqStart(it) },
                    onUpdateFreqEnd = { viewModel.updateUltrasonicFreqEnd(it) }
                )
            }
        }
    }
    
    val ultrasonicConsentNeeded by viewModel.ultrasonicConsentNeeded.collectAsStateWithLifecycle()
    if (ultrasonicConsentNeeded) {
        AlertDialog(
            onDismissRequest = { viewModel.ultrasonicConsentNeeded.value = false },
            title = { Text("Microphone consent needed") },
            text = {
                Text(
                    "Ultrasonic detection listens with the microphone. Turn it on from " +
                        "Settings > Privacy, where you can review what is recorded and grant " +
                        "the microphone permission."
                )
            },
            confirmButton = {
                TextButton(onClick = { viewModel.ultrasonicConsentNeeded.value = false }) { Text("OK") }
            }
        )
    }

    // Reset confirmation dialog
    if (showResetDialog) {
        AlertDialog(
            onDismissRequest = { showResetDialog = false },
            icon = { Icon(Icons.Default.RestartAlt, contentDescription = null) },
            title = { Text("Reset to Defaults?") },
            text = { Text("This will reset all detection patterns and thresholds to their default values.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.resetToDefaults()
                        showResetDialog = false
                    }
                ) {
                    Text("Reset")
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Help dialog
    if (showHelpDialog) {
        AlertDialog(
            onDismissRequest = { showHelpDialog = false },
            icon = { Icon(Icons.Default.Info, contentDescription = null) },
            title = { Text("Detection Tuning Help") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "These settings control which surveillance devices are detected and how sensitive the detection is.",
                        style = MaterialTheme.typography.bodyMedium
                    )

                    HelpSection(
                        title = "Pattern Toggles",
                        description = "Enable or disable specific detection categories. Disabling a pattern stops alerts for that type of device."
                    )

                    HelpSection(
                        title = "Threshold Sliders",
                        description = "Adjust detection sensitivity. Lower thresholds = more sensitive (more alerts, possible false positives). Higher thresholds = less sensitive (fewer alerts, may miss weak signals)."
                    )

                    HelpSection(
                        title = "RSSI Values",
                        description = "Signal strength in dBm. -30 = very strong (close), -80 = weak (far). Set min RSSI higher to ignore distant devices."
                    )

                    HelpSection(
                        title = "Tracking Alerts",
                        description = "Duration and count thresholds determine when a device is flagged as \"following\" you across locations."
                    )

                    HelpSection(
                        title = "GNSS/GPS",
                        description = "Detects GPS spoofing, jamming, and satellite anomalies. C/N0 measures signal quality; deviations indicate interference."
                    )

                    HelpSection(
                        title = "RF Analysis",
                        description = "Detects jammers, drones, and hidden transmitters. Requires Flipper Zero or system privileges for sub-GHz scanning."
                    )

                    HelpSection(
                        title = "Ultrasonic",
                        description = "Detects inaudible ultrasonic beacons used for ad tracking and cross-device linking. Privacy consent required."
                    )

                    Text(
                        text = "Tip: If you get too many false positives, increase thresholds. If you're missing detections, decrease them.",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showHelpDialog = false }) {
                    Text("Got it")
                }
            }
        )
    }
}

@Composable
private fun HelpSection(
    title: String,
    description: String
) {
    Column {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
