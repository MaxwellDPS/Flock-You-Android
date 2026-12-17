package com.flockyou.ui.screens

import android.content.Context
import android.hardware.usb.UsbManager
import android.widget.Toast
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.*
import com.flockyou.ui.components.accessibleClickable
import com.flockyou.ui.components.accessibleToggleable
import com.flockyou.ui.components.headingSemantics
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import com.flockyou.ui.theme.FlockFonts
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.scanner.flipper.FlipperConnectionPreference
import com.flockyou.scanner.flipper.FlipperSettings
import com.flockyou.scanner.flipper.FlipperSubGhzScanStatus
import com.flockyou.ui.components.SectionHeader
import com.flockyou.ui.screens.FlipperSettingsViewModel.ConnectionState
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FlipperSettingsScreen(
    onNavigateBack: () -> Unit,
    onNavigateToActiveProbes: () -> Unit = {},
    viewModel: FlipperSettingsViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val connectionState by viewModel.connectionState.collectAsStateWithLifecycle()
    val isInstalling by viewModel.isInstalling.collectAsStateWithLifecycle()
    val installProgress by viewModel.installProgress.collectAsStateWithLifecycle()
    val showDevicePicker by viewModel.showDevicePicker.collectAsStateWithLifecycle()
    val discoveredDevices by viewModel.discoveredDevices.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()
    val subGhzScanStatus by viewModel.subGhzScanStatus.collectAsStateWithLifecycle()

    // Bluetooth device picker dialog
    if (showDevicePicker) {
        BluetoothDevicePickerDialog(
            devices = discoveredDevices,
            isScanning = isScanning,
            onDeviceSelected = { device -> viewModel.selectBluetoothDevice(device) },
            onDismiss = { viewModel.hideBluetoothDevicePicker() },
            onRescan = { viewModel.startBleScan() }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Flipper Zero") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Connection Status Section
            item(key = "flippe_84", contentType = "flippe_84") {
                SectionHeader(title = "Connection")
            }

            item(key = "flippe_88", contentType = "flippe_88") {
                FlipperConnectionCard(
                    connectionState = connectionState,
                    settings = settings,
                    onToggleEnabled = { scope.launch { viewModel.setFlipperEnabled(it) } },
                    onConnect = { viewModel.connect() },
                    onConnectUsb = { viewModel.connectViaUsb() },
                    onDisconnect = { viewModel.disconnect() },
                    onScanBluetooth = { viewModel.showBluetoothDevicePicker() }
                )
            }

            // FAP Installation Section
            item(key = "flippe_101", contentType = "flippe_101") {
                Spacer(modifier = Modifier.height(16.dp))
                SectionHeader(title = "Flock Bridge App")
            }

            item(key = "flippe_106", contentType = "flippe_106") {
                FapInstallationCard(
                    isInstalling = isInstalling,
                    installProgress = installProgress,
                    connectionState = connectionState,
                    onInstall = {
                        scope.launch {
                            viewModel.installFapToFlipper(context)
                        }
                    }
                )
            }

            // Connection Preferences Section
            item(key = "flippe_120", contentType = "flippe_120") {
                Spacer(modifier = Modifier.height(16.dp))
                SectionHeader(title = "Connection Preferences")
            }

            item(key = "flippe_125", contentType = "flippe_125") {
                ConnectionPreferencesCard(
                    settings = settings,
                    onPreferenceChange = { scope.launch { viewModel.setPreferredConnection(it) } },
                    onAutoConnectUsbChange = { scope.launch { viewModel.setAutoConnectUsb(it) } },
                    onAutoConnectBluetoothChange = { scope.launch { viewModel.setAutoConnectBluetooth(it) } }
                )
            }

            // Scan Settings Section
            item(key = "flippe_135", contentType = "flippe_135") {
                Spacer(modifier = Modifier.height(16.dp))
                SectionHeader(title = "Scan Modules")
            }

            item(key = "flippe_140", contentType = "flippe_140") {
                ScanModulesCard(
                    settings = settings,
                    onWifiChange = { scope.launch { viewModel.setEnableWifiScanning(it) } },
                    onSubGhzChange = { scope.launch { viewModel.setEnableSubGhzScanning(it) } },
                    onBleChange = { scope.launch { viewModel.setEnableBleScanning(it) } },
                    onIrChange = { scope.launch { viewModel.setEnableIrScanning(it) } },
                    onNfcChange = { scope.launch { viewModel.setEnableNfcScanning(it) } }
                )
            }

            // Live Sub-GHz Scan Status Section (only show when connected)
            if (connectionState is ConnectionState.Connected && subGhzScanStatus != null) {
                item(key = "flippe_153", contentType = "flippe_153") {
                    Spacer(modifier = Modifier.height(16.dp))
                    SectionHeader(title = "Live Sub-GHz Scan Status")
                }

                item(key = "flippe_158", contentType = "flippe_158") {
                    SubGhzScanStatusCard(status = subGhzScanStatus!!)
                }
            }

            // WIPS Settings Section
            item(key = "flippe_164", contentType = "flippe_164") {
                Spacer(modifier = Modifier.height(16.dp))
                SectionHeader(title = "WIPS (WiFi Intrusion Detection)")
            }

            item(key = "flippe_169", contentType = "flippe_169") {
                WipsSettingsCard(
                    settings = settings,
                    onWipsEnabledChange = { scope.launch { viewModel.setWipsEnabled(it) } },
                    onEvilTwinChange = { scope.launch { viewModel.setWipsEvilTwinDetection(it) } },
                    onDeauthChange = { scope.launch { viewModel.setWipsDeauthDetection(it) } },
                    onKarmaChange = { scope.launch { viewModel.setWipsKarmaDetection(it) } },
                    onRogueApChange = { scope.launch { viewModel.setWipsRogueApDetection(it) } }
                )
            }

            // Active Probes Section
            item(key = "flippe_181", contentType = "flippe_181") {
                Spacer(modifier = Modifier.height(16.dp))
                SectionHeader(title = "Active Probes")
            }

            item(key = "flippe_186", contentType = "flippe_186") {
                ActiveProbesEntryCard(
                    onNavigateToActiveProbes = onNavigateToActiveProbes
                )
            }

            // About Section
            item(key = "flippe_193", contentType = "flippe_193") {
                Spacer(modifier = Modifier.height(16.dp))
                SectionHeader(title = "About")
            }

            item(key = "flippe_198", contentType = "flippe_198") {
                FlipperAboutCard()
            }

            item(key = "flippe_202", contentType = "flippe_202") {
                Spacer(modifier = Modifier.height(32.dp))
            }
        }
    }
}

@Composable
private fun FlipperConnectionCard(
    connectionState: ConnectionState,
    settings: FlipperSettings,
    onToggleEnabled: (Boolean) -> Unit,
    onConnect: () -> Unit,
    onConnectUsb: () -> Unit,
    onDisconnect: () -> Unit,
    onScanBluetooth: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = when (connectionState) {
                is ConnectionState.Connected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
                is ConnectionState.Connecting -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.3f)
                is ConnectionState.Error -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f)
                else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
            }
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = when (connectionState) {
                        is ConnectionState.Connected -> Icons.Default.CheckCircle
                        is ConnectionState.Connecting -> Icons.Default.Sync
                        is ConnectionState.Error -> Icons.Default.Error
                        else -> Icons.Default.DevicesOther
                    },
                    contentDescription = null,
                    tint = when (connectionState) {
                        is ConnectionState.Connected -> MaterialTheme.colorScheme.primary
                        is ConnectionState.Connecting -> MaterialTheme.colorScheme.tertiary
                        is ConnectionState.Error -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                    Text(text = "Flipper Zero", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        text = when (connectionState) {
                            is ConnectionState.Connected ->
                                "Connected via ${connectionState.connectionType}"
                            is ConnectionState.Connecting -> "Connecting..."
                            is ConnectionState.Error -> connectionState.message
                            is ConnectionState.Disconnected -> "Not connected"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = settings.flipperEnabled, onCheckedChange = onToggleEnabled,
                    modifier = Modifier.semantics { contentDescription = "Flipper Zero integration" })
            }

            if (settings.flipperEnabled) {
                Spacer(modifier = Modifier.height(12.dp))

                // Show saved Bluetooth address if available
                settings.savedBluetoothAddress?.let { address ->
                    Text(
                        text = "Saved Flipper: $address",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    when (connectionState) {
                        is ConnectionState.Connected -> {
                            OutlinedButton(
                                onClick = onDisconnect,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.LinkOff, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Disconnect")
                            }
                        }
                        is ConnectionState.Connecting -> {
                            OutlinedButton(
                                onClick = onDisconnect,
                                modifier = Modifier.weight(1f),
                                enabled = true
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Cancel")
                            }
                        }
                        else -> {
                            OutlinedButton(
                                onClick = onConnectUsb
                            ) {
                                Icon(Icons.Default.Usb, contentDescription = null)
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("USB")
                            }
                            OutlinedButton(
                                onClick = onScanBluetooth
                            ) {
                                Icon(Icons.Default.Bluetooth, contentDescription = null)
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Scan")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FapInstallationCard(
    isInstalling: Boolean,
    installProgress: String?,
    connectionState: ConnectionState,
    onInstall: () -> Unit
) {
    val isConnected = connectionState is ConnectionState.Connected

    Card(
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.PhoneAndroid,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Flock Bridge FAP",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Multi-spectrum scanner for Flipper Zero",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Feature list
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                )
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    FeatureRow(icon = Icons.Default.Wifi, text = "WiFi scanning via ESP32")
                    FeatureRow(icon = Icons.Default.Radio, text = "Sub-GHz RF detection")
                    FeatureRow(icon = Icons.Default.Bluetooth, text = "BLE scanning")
                    FeatureRow(icon = Icons.Default.Sensors, text = "IR/NFC detection")
                    FeatureRow(icon = Icons.Default.Security, text = "WIPS intrusion detection")
                    Text(
                        text = "What a connected Flipper finds is stored under its own toggles in " +
                            "Detection Settings > RF. The RF master switch there only starts the " +
                            "phone's WiFi-derived analysis and is not needed for Flipper findings.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (installProgress != null) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Installing Flock Bridge" })
                Spacer(modifier = Modifier.height(8.dp))
                Text(text = installProgress, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                Spacer(modifier = Modifier.height(8.dp))
            }

            Button(
                onClick = onInstall,
                modifier = Modifier.fillMaxWidth(),
                enabled = isConnected && !isInstalling
            ) {
                if (isInstalling) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Installing...")
                } else {
                    Icon(Icons.Default.Download, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Install to Flipper")
                }
            }

            if (!isConnected) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Connect your Flipper Zero to install the app",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun FeatureRow(icon: ImageVector, text: String) {
    Row(
        modifier = Modifier.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = MaterialTheme.colorScheme.primary
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
private fun ConnectionPreferencesCard(
    settings: FlipperSettings,
    onPreferenceChange: (FlipperConnectionPreference) -> Unit,
    onAutoConnectUsbChange: (Boolean) -> Unit,
    onAutoConnectBluetoothChange: (Boolean) -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Connection Mode",
                modifier = Modifier.headingSemantics(),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))

            Column(Modifier.selectableGroup()) { FlipperConnectionPreference.entries.forEach { preference ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(selected = settings.preferredConnection == preference, role = Role.RadioButton) { onPreferenceChange(preference) }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = settings.preferredConnection == preference, onClick = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = when (preference) {
                                FlipperConnectionPreference.USB_PREFERRED -> "USB Preferred"
                                FlipperConnectionPreference.BLUETOOTH_PREFERRED -> "Bluetooth Preferred"
                                FlipperConnectionPreference.USB_ONLY -> "USB Only"
                                FlipperConnectionPreference.BLUETOOTH_ONLY -> "Bluetooth Only"
                            },
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = when (preference) {
                                FlipperConnectionPreference.USB_PREFERRED -> "Try USB first, fall back to Bluetooth"
                                FlipperConnectionPreference.BLUETOOTH_PREFERRED -> "Try Bluetooth first, fall back to USB"
                                FlipperConnectionPreference.USB_ONLY -> "Only connect via USB cable"
                                FlipperConnectionPreference.BLUETOOTH_ONLY -> "Only connect via Bluetooth"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } }

            Divider(modifier = Modifier.padding(vertical = 8.dp))

            Row(
                modifier = Modifier.fillMaxWidth().accessibleToggleable(checked = settings.autoConnectUsb, onCheckedChange = onAutoConnectUsbChange).heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Auto-connect USB",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = "Connect when Flipper is plugged in",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = settings.autoConnectUsb, onCheckedChange = null)
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth().accessibleToggleable(checked = settings.autoConnectBluetooth, onCheckedChange = onAutoConnectBluetoothChange).heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Auto-connect Bluetooth",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = "Connect to saved Flipper automatically",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = settings.autoConnectBluetooth, onCheckedChange = null)
            }
        }
    }
}

@Composable
private fun ScanModulesCard(
    settings: FlipperSettings,
    onWifiChange: (Boolean) -> Unit,
    onSubGhzChange: (Boolean) -> Unit,
    onBleChange: (Boolean) -> Unit,
    onIrChange: (Boolean) -> Unit,
    onNfcChange: (Boolean) -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            ScanToggle(
                icon = Icons.Default.Wifi,
                title = "WiFi Scanning",
                subtitle = "Requires ESP32 module",
                checked = settings.enableWifiScanning,
                onCheckedChange = onWifiChange
            )
            ScanToggle(
                icon = Icons.Default.Radio,
                title = "Sub-GHz RF",
                subtitle = "300-928 MHz surveillance detection",
                checked = settings.enableSubGhzScanning,
                onCheckedChange = onSubGhzChange
            )
            ScanToggle(
                icon = Icons.Default.Bluetooth,
                title = "BLE Scanning",
                subtitle = "Bluetooth Low Energy devices",
                checked = settings.enableBleScanning,
                onCheckedChange = onBleChange
            )
            ScanToggle(
                icon = Icons.Default.Sensors,
                title = "Infrared",
                subtitle = "IR transmitter detection",
                checked = settings.enableIrScanning,
                onCheckedChange = onIrChange
            )
            ScanToggle(
                icon = Icons.Default.Nfc,
                title = "NFC",
                subtitle = "NFC/RFID detection",
                checked = settings.enableNfcScanning,
                onCheckedChange = onNfcChange
            )
        }
    }
}

@Composable
private fun ScanToggle(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .accessibleToggleable(checked = checked, onCheckedChange = onCheckedChange)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (checked) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun SubGhzScanStatusCard(status: FlipperSubGhzScanStatus) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            // Header with frequency and preset
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Radio,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = String.format("%.3f MHz", status.frequencyMhz),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FlockFonts.Mono
                    )
                    Text(
                        text = status.presetName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                // Status indicators
                Column(horizontalAlignment = Alignment.End) {
                    if (status.scanActive) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = MaterialTheme.colorScheme.primary
                        ) {
                            Text(
                                text = "SCANNING",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (status.decodeInProgress) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = MaterialTheme.colorScheme.tertiary
                        ) {
                            Text(
                                text = "DECODING",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onTertiary,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (status.jammingDetected) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = MaterialTheme.colorScheme.error
                        ) {
                            Text(
                                text = "JAMMING",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onError,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Stats grid
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                StatItem(
                    label = "RSSI",
                    value = "${status.currentRssi} dBm",
                    modifier = Modifier.weight(1f)
                )
                StatItem(
                    label = "Freq Index",
                    value = "${status.frequencyIndex + 1}/${status.totalFrequencies}",
                    modifier = Modifier.weight(1f)
                )
                StatItem(
                    label = "Dwell",
                    value = "${status.dwellTimeMs}ms",
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                StatItem(
                    label = "Hops",
                    value = status.hopCount.toString(),
                    modifier = Modifier.weight(1f)
                )
                StatItem(
                    label = "Detections",
                    value = status.detectionCount.toString(),
                    modifier = Modifier.weight(1f)
                )
                StatItem(
                    label = "Uptime",
                    // status.timestamp is the Flipper uptime in milliseconds
                    value = formatUptime(status.timestamp / 1000),
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun StatItem(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.semantics(mergeDescendants = true) {},
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            fontFamily = FlockFonts.Mono
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun formatUptime(seconds: Long): String {
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    val secs = seconds % 60
    return when {
        hours > 0 -> String.format("%dh %dm", hours, minutes)
        minutes > 0 -> String.format("%dm %ds", minutes, secs)
        else -> String.format("%ds", secs)
    }
}

@Composable
private fun WipsSettingsCard(
    settings: FlipperSettings,
    onWipsEnabledChange: (Boolean) -> Unit,
    onEvilTwinChange: (Boolean) -> Unit,
    onDeauthChange: (Boolean) -> Unit,
    onKarmaChange: (Boolean) -> Unit,
    onRogueApChange: (Boolean) -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().accessibleToggleable(checked = settings.wipsEnabled, onCheckedChange = onWipsEnabledChange).heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "WIPS Enabled",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Wireless Intrusion Prevention System",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = settings.wipsEnabled, onCheckedChange = null)
            }

            if (settings.wipsEnabled) {
                Divider(modifier = Modifier.padding(vertical = 8.dp))

                WipsToggle(
                    title = "Evil Twin Detection",
                    subtitle = "Detect fake access points impersonating legitimate ones",
                    checked = settings.wipsEvilTwinDetection,
                    onCheckedChange = onEvilTwinChange
                )
                WipsToggle(
                    title = "Deauth Attack Detection",
                    subtitle = "Detect WiFi deauthentication attacks",
                    checked = settings.wipsDeauthDetection,
                    onCheckedChange = onDeauthChange
                )
                WipsToggle(
                    title = "Karma Attack Detection",
                    subtitle = "Detect rogue APs responding to all probe requests",
                    checked = settings.wipsKarmaDetection,
                    onCheckedChange = onKarmaChange
                )
                WipsToggle(
                    title = "Rogue AP Detection",
                    subtitle = "Detect unauthorized access points",
                    checked = settings.wipsRogueApDetection,
                    onCheckedChange = onRogueApChange
                )
            }
        }
    }
}

@Composable
private fun WipsToggle(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .accessibleToggleable(checked = checked, onCheckedChange = onCheckedChange)
            .heightIn(min = 48.dp).padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActiveProbesEntryCard(
    onNavigateToActiveProbes: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        onClick = onNavigateToActiveProbes,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f)
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.RadioButtonChecked,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Active Probes",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Transmit RF signals for authorized penetration testing",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    imageVector = Icons.Default.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                )
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    FeatureRow(icon = Icons.Default.Security, text = "TPMS wake-up (125kHz LF)")
                    FeatureRow(icon = Icons.Default.Traffic, text = "Traffic preemption testing (IR)")
                    FeatureRow(icon = Icons.Default.Wifi, text = "Fleet SSID probing")
                    FeatureRow(icon = Icons.Default.Key, text = "Access control testing")
                    FeatureRow(icon = Icons.Default.Keyboard, text = "HID injection testing")
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Requires explicit authorization for each probe category",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
private fun FlipperAboutCard() {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = "About Flipper Integration",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "The Flock Bridge app runs on your Flipper Zero and communicates with " +
                        "this Android app to provide extended multi-spectrum surveillance detection. " +
                        "It supports both USB and Bluetooth connections.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "For WiFi scanning capabilities, an ESP32 module connected to your " +
                        "Flipper's GPIO is required.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(12.dp))
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                )
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = "Version: 1.2",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FlockFonts.Mono
                    )
                    Text(
                        text = "Protocol: Flock Bridge v1",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FlockFonts.Mono
                    )
                }
            }
        }
    }
}

@Composable
private fun BluetoothDevicePickerDialog(
    devices: List<FlipperSettingsViewModel.DiscoveredFlipperDevice>,
    isScanning: Boolean,
    onDeviceSelected: (FlipperSettingsViewModel.DiscoveredFlipperDevice) -> Unit,
    onDismiss: () -> Unit,
    onRescan: () -> Unit
) {
    // Sort once per device-list change, not on every recomposition
    val sortedDevices = remember(devices) { devices.sortedByDescending { it.rssi } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Bluetooth,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Select Flipper Zero")
            }
        },
        text = {
            Column {
                if (isScanning) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = "Scanning for Flipper devices...",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                }

                if (devices.isEmpty() && !isScanning) {
                    Text(
                        text = "No Flipper Zero devices found.\n\nMake sure your Flipper's Bluetooth is enabled and the device is in range.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    sortedDevices.forEach { device ->
                        key(device.address) {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .accessibleClickable(onClickLabel = "connect to this Flipper") { onDeviceSelected(device) },
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.DevicesOther,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = device.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = device.address,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FlockFonts.Mono,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                // Signal strength indicator
                                val signalStrength = when {
                                    device.rssi >= -50 -> "Strong"
                                    device.rssi >= -70 -> "Good"
                                    device.rssi >= -85 -> "Fair"
                                    else -> "Weak"
                                }
                                Text(
                                    text = "$signalStrength (${device.rssi} dBm)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (!isScanning) {
                TextButton(onClick = onRescan) {
                    Icon(Icons.Default.Refresh, contentDescription = null)
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Rescan")
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
