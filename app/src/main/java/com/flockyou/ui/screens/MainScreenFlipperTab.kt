package com.flockyou.ui.screens

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.Divider
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.flockyou.data.FlipperUiSettings
import com.flockyou.data.FlipperViewMode
import com.flockyou.scanner.flipper.FlipperClient
import com.flockyou.scanner.flipper.FlipperConnectionPreference
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.scanner.flipper.FlipperOnboardingSettings
import com.flockyou.scanner.flipper.FlipperSettings
import kotlinx.coroutines.delay

// ============================================================================
// Flipper Zero Tab Content
// ============================================================================

@Composable
fun FlipperTabContent(
    modifier: Modifier = Modifier,
    connectionState: FlipperConnectionState,
    connectionType: FlipperClient.ConnectionType,
    flipperStatus: com.flockyou.scanner.flipper.FlipperStatusResponse?,
    isScanning: Boolean,
    detectionCount: Int,
    wipsAlertCount: Int,
    lastError: String?,
    advancedMode: Boolean = false,
    scanSchedulerStatus: com.flockyou.scanner.flipper.ScanSchedulerStatus = com.flockyou.scanner.flipper.ScanSchedulerStatus(),
    onboardingSettings: FlipperOnboardingSettings = FlipperOnboardingSettings(),
    showSetupWizard: Boolean = false,
    // UX improvement parameters
    autoReconnectState: com.flockyou.scanner.flipper.AutoReconnectState = com.flockyou.scanner.flipper.AutoReconnectState(),
    discoveredDevices: List<com.flockyou.scanner.flipper.DiscoveredFlipperDevice> = emptyList(),
    recentDevices: List<com.flockyou.scanner.flipper.RecentFlipperDevice> = emptyList(),
    isScanningForDevices: Boolean = false,
    connectionRssi: Int? = null,
    showDevicePicker: Boolean = false,
    // Settings parameters
    flipperSettings: FlipperSettings = FlipperSettings(),
    isInstalling: Boolean = false,
    installProgress: String? = null,
    // Callbacks
    onConnect: () -> Unit = {},
    onDisconnect: () -> Unit = {},
    onTogglePause: () -> Unit = {},
    onTriggerManualScan: (com.flockyou.scanner.flipper.FlipperScanType) -> Unit = {},
    onShowSetupWizard: () -> Unit = {},
    onDismissSetupWizard: () -> Unit = {},
    onCompleteSetupWizard: () -> Unit = {},
    onLearnMore: () -> Unit = {},
    onTroubleshooting: () -> Unit = {},
    // Device picker callbacks
    onShowDevicePicker: () -> Unit = {},
    onHideDevicePicker: () -> Unit = {},
    onStartDeviceScan: () -> Unit = {},
    onStopDeviceScan: () -> Unit = {},
    onSelectDiscoveredDevice: (com.flockyou.scanner.flipper.DiscoveredFlipperDevice) -> Unit = {},
    onSelectRecentDevice: (com.flockyou.scanner.flipper.RecentFlipperDevice) -> Unit = {},
    onRemoveRecentDevice: (String) -> Unit = {},
    onCancelAutoReconnect: () -> Unit = {},
    onConnectUsb: () -> Unit = {},
    // Settings callbacks
    onInstallFap: () -> Unit = {},
    onPreferredConnectionChange: (FlipperConnectionPreference) -> Unit = {},
    onAutoConnectUsbChange: (Boolean) -> Unit = {},
    onAutoConnectBluetoothChange: (Boolean) -> Unit = {},
    onEnableWifiScanningChange: (Boolean) -> Unit = {},
    onEnableSubGhzScanningChange: (Boolean) -> Unit = {},
    onEnableBleScanningChange: (Boolean) -> Unit = {},
    onEnableIrScanningChange: (Boolean) -> Unit = {},
    onEnableNfcScanningChange: (Boolean) -> Unit = {},
    onWipsEnabledChange: (Boolean) -> Unit = {},
    onWipsEvilTwinChange: (Boolean) -> Unit = {},
    onWipsDeauthChange: (Boolean) -> Unit = {},
    onWipsKarmaChange: (Boolean) -> Unit = {},
    onWipsRogueApChange: (Boolean) -> Unit = {},
    onNavigateToActiveProbes: () -> Unit = {},
    // Additional UI settings parameters (for compatibility)
    flipperUiSettings: com.flockyou.data.FlipperUiSettings = com.flockyou.data.FlipperUiSettings(),
    onViewModeChange: (com.flockyou.data.FlipperViewMode) -> Unit = {},
    onStatusCardExpandedChange: (Boolean) -> Unit = {},
    onSchedulerCardExpandedChange: (Boolean) -> Unit = {},
    onStatsCardExpandedChange: (Boolean) -> Unit = {},
    onCapabilitiesCardExpandedChange: (Boolean) -> Unit = {},
    onAdvancedCardExpandedChange: (Boolean) -> Unit = {},
    /** Tyre sensor (TPMS) card, see TpmsSensorsCard.kt. Null hides it. */
    tpmsContent: (@Composable () -> Unit)? = null
) {
    // Setup wizard: opened automatically on a first-time user's first visit (the
    // ViewModel checks hasCompletedSetupWizard / hasEverConnected), or explicitly
    // via "Setup Guide" / "Learn more", which must work even after "Don't show again".
    if (showSetupWizard && connectionState == FlipperConnectionState.DISCONNECTED) {
        FlipperSetupWizard(
            onComplete = onCompleteSetupWizard,
            onDismiss = onDismissSetupWizard,
            onConnect = onConnect,
            modifier = modifier
        )
        return
    }

    var showTroubleshooting by remember { mutableStateOf(false) }
    if (showTroubleshooting) {
        FlipperTroubleshootingDialog(onDismiss = { showTroubleshooting = false })
    }

    // Device picker bottom sheet
    if (showDevicePicker) {
        FlipperDevicePickerBottomSheet(
            discoveredDevices = discoveredDevices,
            recentDevices = recentDevices,
            isScanning = isScanningForDevices,
            onDismiss = onHideDevicePicker,
            onStartScan = onStartDeviceScan,
            onStopScan = onStopDeviceScan,
            onSelectDiscovered = onSelectDiscoveredDevice,
            onSelectRecent = onSelectRecentDevice,
            onRemoveRecent = onRemoveRecentDevice,
            onConnectUsb = onConnectUsb
        )
    }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Connection Status Card with controls
        item(key = "flipper_connection", contentType = "flipper_connection") {
            FlipperConnectionCardEnhanced(
                connectionState = connectionState,
                connectionType = connectionType,
                lastError = lastError,
                autoReconnectState = autoReconnectState,
                connectionRssi = connectionRssi,
                onConnect = onShowDevicePicker,
                onDisconnect = onDisconnect,
                onCancelAutoReconnect = onCancelAutoReconnect
            )
        }

        // Show content based on connection state
        when (connectionState) {
            FlipperConnectionState.READY -> {
                // Flipper Status Card
                item(key = "flipper_status", contentType = "flipper_status") {
                    FlipperStatusCard(
                        flipperStatus = flipperStatus,
                        isScanning = isScanning
                    )
                }

                // Scan Scheduler Status Card
                item(key = "flipper_scheduler", contentType = "flipper_scheduler") {
                    FlipperScanSchedulerCard(
                        scanSchedulerStatus = scanSchedulerStatus,
                        onTogglePause = onTogglePause,
                        onTriggerManualScan = onTriggerManualScan
                    )
                }

                // Scan Statistics Card
                item(key = "flipper_stats", contentType = "flipper_stats") {
                    FlipperScanStatsCard(
                        detectionCount = detectionCount,
                        wipsAlertCount = wipsAlertCount,
                        flipperStatus = flipperStatus
                    )
                }

                // Tyre sensors seen by the Sub-GHz scanner, with "mark as mine"
                if (tpmsContent != null) {
                    item(key = "flipper_tpms", contentType = "flipper_tpms") { tpmsContent() }
                }

                // Capabilities Card
                item(key = "flipper_capabilities", contentType = "flipper_capabilities") {
                    FlipperCapabilitiesCard(
                        flipperStatus = flipperStatus
                    )
                }

                // Flock Bridge FAP Install Card (when connected)
                item(key = "flipper_fap_install", contentType = "flipper_fap_install") {
                    FlipperFapInstallCard(
                        isInstalling = isInstalling,
                        installProgress = installProgress,
                        onInstall = onInstallFap
                    )
                }

                // Configuration Section Header
                item(key = "flipper_config_header", contentType = "flipper_config_header") {
                    Text(
                        text = "CONFIGURATION",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }

                // Connection Preferences Card
                item(key = "flipper_connection_prefs", contentType = "flipper_connection_prefs") {
                    FlipperConnectionPreferencesCard(
                        preferredConnection = flipperSettings.preferredConnection,
                        autoConnectUsb = flipperSettings.autoConnectUsb,
                        autoConnectBluetooth = flipperSettings.autoConnectBluetooth,
                        onPreferredConnectionChange = onPreferredConnectionChange,
                        onAutoConnectUsbChange = onAutoConnectUsbChange,
                        onAutoConnectBluetoothChange = onAutoConnectBluetoothChange
                    )
                }

                // Scan Modules Card
                item(key = "flipper_scan_modules", contentType = "flipper_scan_modules") {
                    FlipperScanModulesCard(
                        enableWifi = flipperSettings.enableWifiScanning,
                        enableSubGhz = flipperSettings.enableSubGhzScanning,
                        enableBle = flipperSettings.enableBleScanning,
                        enableIr = flipperSettings.enableIrScanning,
                        enableNfc = flipperSettings.enableNfcScanning,
                        onWifiChange = onEnableWifiScanningChange,
                        onSubGhzChange = onEnableSubGhzScanningChange,
                        onBleChange = onEnableBleScanningChange,
                        onIrChange = onEnableIrScanningChange,
                        onNfcChange = onEnableNfcScanningChange
                    )
                }

                // WIPS Settings Card
                item(key = "flipper_wips_settings", contentType = "flipper_wips_settings") {
                    FlipperWipsSettingsCard(
                        wipsEnabled = flipperSettings.wipsEnabled,
                        evilTwinDetection = flipperSettings.wipsEvilTwinDetection,
                        deauthDetection = flipperSettings.wipsDeauthDetection,
                        karmaDetection = flipperSettings.wipsKarmaDetection,
                        rogueApDetection = flipperSettings.wipsRogueApDetection,
                        onWipsEnabledChange = onWipsEnabledChange,
                        onEvilTwinChange = onWipsEvilTwinChange,
                        onDeauthChange = onWipsDeauthChange,
                        onKarmaChange = onWipsKarmaChange,
                        onRogueApChange = onWipsRogueApChange
                    )
                }

                // Active Probes Card (navigation entry)
                item(key = "flipper_active_probes", contentType = "flipper_active_probes") {
                    FlipperActiveProbesCard(
                        onNavigate = onNavigateToActiveProbes
                    )
                }

                // Advanced Mode: Detection Scheduler & Raw Data
                if (advancedMode) {
                    item(key = "flipper_advanced", contentType = "flipper_advanced") {
                        FlipperAdvancedInfoCard(
                            flipperStatus = flipperStatus
                        )
                    }
                }
            }
            FlipperConnectionState.DISCONNECTED -> {
                // Show enhanced disconnected card with helpful empty state
                item(key = "flipper_disconnected", contentType = "flipper_disconnected") {
                    FlipperDisconnectedCardEnhanced(
                        hasEverConnected = onboardingSettings.hasEverConnected,
                        onConnect = onConnect,
                        onShowSetupWizard = onShowSetupWizard,
                        onLearnMore = onLearnMore,
                        onTroubleshooting = {
                            showTroubleshooting = true
                            onTroubleshooting()
                        }
                    )
                }
                // The sensor list and own-vehicle marks stay reachable without a connection
                if (tpmsContent != null) {
                    item(key = "flipper_tpms", contentType = "flipper_tpms") { tpmsContent() }
                }
            }
            FlipperConnectionState.CONNECTING,
            FlipperConnectionState.CONNECTED,
            FlipperConnectionState.DISCOVERING_SERVICES,
            FlipperConnectionState.LAUNCHING_FAP -> {
                // Show connecting state
                item(key = "flipper_connecting", contentType = "flipper_connecting") {
                    FlipperConnectingCard()
                }
            }
            FlipperConnectionState.ERROR -> {
                // Show error state with retry option
                item(key = "flipper_error", contentType = "flipper_error") {
                    FlipperErrorCard(lastError = lastError, onRetry = onConnect)
                }
            }
        }
    }
}

// ============================================================================
// Flipper Settings Cards
// ============================================================================

@Composable
private fun FlipperFapInstallCard(
    isInstalling: Boolean,
    installProgress: String?,
    onInstall: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Download,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "FLOCK BRIDGE APP",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.weight(1f))
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.padding(top = 12.dp)) {
                    Text(
                        text = "Install or update the Flock Bridge FAP on your Flipper Zero to enable communication.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    if (isInstalling) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = installProgress ?: "Installing...",
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    } else {
                        Button(
                            onClick = onInstall,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                imageVector = Icons.Default.Download,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Install FAP to Flipper")
                        }
                    }

                    if (installProgress != null && !isInstalling) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = installProgress,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (installProgress.contains("complete", ignoreCase = true))
                                MaterialTheme.colorScheme.primary
                            else
                                MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FlipperActiveProbesCard(
    onNavigate: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onNavigate() }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Wifi,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.tertiary
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Active Probes",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "WiFi pentesting tools via Flipper",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = "Navigate",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
