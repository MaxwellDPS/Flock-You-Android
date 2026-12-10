package com.flockyou.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flockyou.R
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.flockyou.config.NetworkConfig
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.NetworkSettings
import com.flockyou.data.OuiSettings
import com.flockyou.data.PrivacySettings
import com.flockyou.network.OrbotHelper
import com.flockyou.network.TorConnectionStatus
import com.flockyou.service.BootReceiver
import com.flockyou.service.ScanningService
import com.flockyou.ui.components.SectionHeader
import com.flockyou.ui.components.settings.QuickSettingsHero
import com.flockyou.ui.components.settings.ProtectionPresetSelector
import com.flockyou.ui.components.settings.DetectionCategoryCard
import com.flockyou.ui.components.settings.DetectionCategory
import com.flockyou.ui.components.settings.PatternItem
import com.flockyou.data.ProtectionPreset
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onNavigateBack: () -> Unit,
    onNavigateToNotifications: () -> Unit = {},
    onNavigateToSurfaces: () -> Unit = {},
    onNavigateToPlaces: () -> Unit = {},
    onNavigateToDetectionSettings: () -> Unit = {},
    onNavigateToSecurity: () -> Unit = {},
    onNavigateToPrivacy: () -> Unit = {},
    onNavigateToNuke: () -> Unit = {},
    onNavigateToAllDetections: () -> Unit = {},
    onNavigateToAiSettings: () -> Unit = {},
    onNavigateToServiceHealth: () -> Unit = {},
    onNavigateToTestMode: () -> Unit = {},
    onNavigateToFlipperSettings: () -> Unit = {},
    onNavigateToBugSweep: () -> Unit = {},
    onNavigateToDeviceIntegrity: () -> Unit = {},
    onNavigateToKnownCameras: () -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val viewModel: MainViewModel = hiltViewModel()
    val uiState by viewModel.uiState.collectAsState()
    // Use IPC-based data from uiState instead of direct companion object access
    val scanStats = uiState.scanStats
    val ouiSettings by viewModel.ouiSettings.collectAsState()
    val isOuiUpdating by viewModel.isOuiUpdating.collectAsState()
    // Detection settings - persisted via DataStore
    val detectionSettings by viewModel.detectionSettings.collectAsState()
    var showScanSettings by remember { mutableStateOf(false) }
    var batteryOptimizationIgnored by remember {
        mutableStateOf(isBatteryOptimizationIgnored(context))
    }
    var autoStartOnBoot by remember {
        mutableStateOf(BootReceiver.isAutoStartOnBoot(context))
    }
    
    // Re-check battery optimization when returning to screen
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                batteryOptimizationIgnored = isBatteryOptimizationIgnored(context)
                autoStartOnBoot = BootReceiver.isAutoStartOnBoot(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }
    
    // Scan timing settings - seeded from (and written back to) the persisted scan settings,
    // so the sliders show the stored values and toggles do not push stale defaults to the service.
    val scanTiming: ScanTimingSettingsHolder = hiltViewModel()
    val persistedScanSettings by scanTiming.settings.collectAsState()
    var wifiInterval by remember(persistedScanSettings.wifiScanIntervalSeconds) {
        mutableStateOf(persistedScanSettings.wifiScanIntervalSeconds)
    }
    var bleDuration by remember(persistedScanSettings.bleScanDurationSeconds) {
        mutableStateOf(persistedScanSettings.bleScanDurationSeconds)
    }
    val trackSeenDevices = persistedScanSettings.trackSeenDevices

    // Detection toggles are now derived from persisted detectionSettings
    // Use derivedStateOf to avoid recomposition issues
    val enableBle by remember(detectionSettings) { mutableStateOf(detectionSettings.enableBleDetection) }
    val enableWifi by remember(detectionSettings) { mutableStateOf(detectionSettings.enableWifiDetection) }
    val enableCellular by remember(detectionSettings) { mutableStateOf(detectionSettings.enableCellularDetection) }
    val enableSatellite by remember(detectionSettings) { mutableStateOf(detectionSettings.enableSatelliteDetection) }
    val enableGnss by remember(detectionSettings) { mutableStateOf(detectionSettings.enableGnssDetection) }
    val enableRf by remember(detectionSettings) { mutableStateOf(detectionSettings.enableRfDetection) }
    val enableUltrasonic by remember(detectionSettings) { mutableStateOf(detectionSettings.enableUltrasonicDetection) }

    // Section expansion states
    var detectionExpanded by remember { mutableStateOf(true) }
    var notificationsExpanded by remember { mutableStateOf(false) }
    var privacyExpanded by remember { mutableStateOf(false) }
    var securityExpanded by remember { mutableStateOf(false) }
    // advancedVisible is now persisted via detectionSettings
    val advancedVisible by remember(detectionSettings) { mutableStateOf(detectionSettings.showAdvancedSettings) }

    // Category expansion states within detection section
    var cellularExpanded by remember { mutableStateOf(false) }
    var satelliteExpanded by remember { mutableStateOf(false) }
    var bleExpanded by remember { mutableStateOf(false) }
    var wifiExpanded by remember { mutableStateOf(false) }
    var gnssExpanded by remember { mutableStateOf(false) }
    var rfExpanded by remember { mutableStateOf(false) }
    var ultrasonicExpanded by remember { mutableStateOf(false) }

    // Protection preset state - derived from persisted detectionSettings
    val currentPreset by remember(detectionSettings) { mutableStateOf(detectionSettings.currentPreset) }
    var showPresetBottomSheet by remember { mutableStateOf(false) }
    val settingsScope = rememberCoroutineScope()
    // Ultrasonic uses the microphone: switching it on needs the Privacy-screen consent (and the
    // mic permission). Without them the request is refused and the user is taken there.
    val requestUltrasonic: (Boolean) -> Unit = { enabled ->
        settingsScope.launch {
            if (!viewModel.settingsRepository.requestUltrasonicEnabled(enabled)) onNavigateToPrivacy()
        }
    }
    
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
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
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. QuickSettingsHero (always visible)
            item {
                QuickSettingsHero(
                    currentPreset = currentPreset,
                    onPresetClick = { showPresetBottomSheet = true },
                    bleEnabled = enableBle,
                    wifiEnabled = enableWifi,
                    cellularEnabled = enableCellular,
                    satelliteEnabled = enableSatellite,
                    onToggleBle = { enabled ->
                        // Persist to DataStore via ViewModel
                        viewModel.setGlobalDetectionEnabled(ble = enabled)
                        scanTiming.setEnableBle(enabled)
                        updateScanSettings(
                            viewModel, wifiInterval, bleDuration,
                            enabled, enableWifi, enableCellular, trackSeenDevices
                        )
                    },
                    onToggleWifi = { enabled ->
                        // Persist to DataStore via ViewModel
                        viewModel.setGlobalDetectionEnabled(wifi = enabled)
                        scanTiming.setEnableWifi(enabled)
                        updateScanSettings(
                            viewModel, wifiInterval, bleDuration,
                            enableBle, enabled, enableCellular, trackSeenDevices
                        )
                    },
                    onToggleCellular = { enabled ->
                        // Persist to DataStore via ViewModel
                        viewModel.setGlobalDetectionEnabled(cellular = enabled)
                        updateScanSettings(
                            viewModel, wifiInterval, bleDuration,
                            enableBle, enableWifi, enabled, trackSeenDevices
                        )
                    },
                    onToggleSatellite = { enabled ->
                        // Persist to DataStore via ViewModel
                        viewModel.setGlobalDetectionEnabled(satellite = enabled)
                    },
                    activePatternCount = detectionSettings.enabledBlePatterns.size +
                            detectionSettings.enabledWifiPatterns.size +
                            detectionSettings.enabledCellularPatterns.size +
                            detectionSettings.enabledSatellitePatterns.size +
                            detectionSettings.enabledGnssPatterns.size +
                            detectionSettings.enabledRfPatterns.size +
                            detectionSettings.enabledUltrasonicPatterns.size,
                    isScanning = uiState.isScanning
                )
            }

            // 2. ProtectionPresetSelector chip row
            item {
                ProtectionPresetSelector(
                    currentPreset = currentPreset,
                    isCustomized = com.flockyou.ui.components.settings.PresetSelectionPolicy.isCustomized(detectionSettings),
                    onPresetSelected = { preset ->
                        // Persist the preset via ViewModel - this updates all patterns and thresholds
                        viewModel.applyProtectionPreset(preset)
                        // A preset changes patterns and thresholds only. It does not change the
                        // persisted BLE/WiFi/cellular master toggles, so nothing is pushed to the
                        // service's scan config here (pushing hard-coded flags used to switch WiFi
                        // scanning off for ESSENTIAL while the toggle still showed it on).
                    },
                    showBottomSheet = showPresetBottomSheet,
                    onDismissBottomSheet = { showPresetBottomSheet = false }
                )
            }

            // 3. Detection Configuration Section Header
            item {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { detectionExpanded = !detectionExpanded },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    SectionHeader(title = "Detection Configuration")
                    Icon(
                        imageVector = if (detectionExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (detectionExpanded) "Collapse" else "Expand",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Detection Category Cards (when detection section expanded)
            if (detectionExpanded) {
                // Cellular Category Card
                item {
                    DetectionCategoryCard(
                        category = DetectionCategory.CELLULAR,
                        categoryEnabled = enableCellular,
                        enabledPatternCount = detectionSettings.enabledCellularPatterns.size,
                        totalPatternCount = com.flockyou.data.CellularPattern.values().size,
                        expanded = cellularExpanded,
                        onCategoryToggle = { enabled ->
                            viewModel.setGlobalDetectionEnabled(cellular = enabled)
                            updateScanSettings(
                                viewModel, wifiInterval, bleDuration,
                                enableBle, enableWifi, enabled, trackSeenDevices
                            )
                        },
                        onExpandClick = { cellularExpanded = !cellularExpanded },
                        patterns = com.flockyou.data.CellularPattern.values().map { pattern ->
                            PatternItem(
                                pattern.name,
                                pattern.displayName,
                                pattern.description,
                                pattern in detectionSettings.enabledCellularPatterns
                            )
                        },
                        onPatternToggle = { id, enabled ->
                            val pattern = com.flockyou.data.CellularPattern.valueOf(id)
                            viewModel.toggleCellularPattern(pattern, enabled)
                        },
                        thresholdsContent = {
                            Text(
                                text = "Signal threshold and timing settings for cellular detection",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        },
                        onResetDefaults = { settingsScope.launch { viewModel.settingsRepository.resetCellularToDefaults() } }
                    )
                }

                // Satellite Category Card
                item {
                    DetectionCategoryCard(
                        category = DetectionCategory.SATELLITE,
                        categoryEnabled = enableSatellite,
                        enabledPatternCount = detectionSettings.enabledSatellitePatterns.size,
                        totalPatternCount = com.flockyou.data.SatellitePattern.values().size,
                        expanded = satelliteExpanded,
                        onCategoryToggle = { enabled ->
                            viewModel.setGlobalDetectionEnabled(satellite = enabled)
                        },
                        onExpandClick = { satelliteExpanded = !satelliteExpanded },
                        patterns = com.flockyou.data.SatellitePattern.values().map { pattern ->
                            PatternItem(
                                pattern.name,
                                pattern.displayName,
                                pattern.description,
                                pattern in detectionSettings.enabledSatellitePatterns
                            )
                        },
                        onPatternToggle = { id, enabled ->
                            val pattern = com.flockyou.data.SatellitePattern.valueOf(id)
                            viewModel.toggleSatellitePattern(pattern, enabled)
                        },
                        thresholdsContent = {
                            Text(
                                text = "Satellite detection sensitivity settings",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        },
                        onResetDefaults = { settingsScope.launch { viewModel.settingsRepository.resetSatelliteToDefaults() } }
                    )
                }

                // BLE Category Card
                item {
                    DetectionCategoryCard(
                        category = DetectionCategory.BLE,
                        categoryEnabled = enableBle,
                        enabledPatternCount = detectionSettings.enabledBlePatterns.size,
                        totalPatternCount = com.flockyou.data.BlePattern.values().size,
                        expanded = bleExpanded,
                        onCategoryToggle = { enabled ->
                            viewModel.setGlobalDetectionEnabled(ble = enabled)
                            scanTiming.setEnableBle(enabled)
                            updateScanSettings(
                                viewModel, wifiInterval, bleDuration,
                                enabled, enableWifi, enableCellular, trackSeenDevices
                            )
                        },
                        onExpandClick = { bleExpanded = !bleExpanded },
                        patterns = com.flockyou.data.BlePattern.values().map { pattern ->
                            PatternItem(
                                pattern.name,
                                pattern.displayName,
                                pattern.description,
                                pattern in detectionSettings.enabledBlePatterns
                            )
                        },
                        onPatternToggle = { id, enabled ->
                            val pattern = com.flockyou.data.BlePattern.valueOf(id)
                            viewModel.toggleBlePattern(pattern, enabled)
                        },
                        thresholdsContent = {
                            Column {
                                Text(
                                    text = "BLE Scan Duration: ${bleDuration}s",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Slider(
                                    value = bleDuration.toFloat(),
                                    onValueChange = { bleDuration = it.toInt() },
                                    valueRange = 5f..30f,
                                    steps = 4,
                                    onValueChangeFinished = {
                                        scanTiming.setBleScanDuration(bleDuration)
                                        updateScanSettings(
                                            viewModel, wifiInterval, bleDuration,
                                            enableBle, enableWifi, enableCellular, trackSeenDevices
                                        )
                                    }
                                )
                            }
                        },
                        onResetDefaults = {
                            settingsScope.launch { viewModel.settingsRepository.resetBleToDefaults() }
                            val defaultDuration = com.flockyou.data.ScanSettings().bleScanDurationSeconds
                            bleDuration = defaultDuration
                            scanTiming.setBleScanDuration(defaultDuration)
                            updateScanSettings(
                                viewModel, wifiInterval, defaultDuration,
                                enableBle, enableWifi, enableCellular, trackSeenDevices
                            )
                        }
                    )
                }

                // WiFi Category Card
                item {
                    DetectionCategoryCard(
                        category = DetectionCategory.WIFI,
                        categoryEnabled = enableWifi,
                        enabledPatternCount = detectionSettings.enabledWifiPatterns.size,
                        totalPatternCount = com.flockyou.data.WifiPattern.values().size,
                        expanded = wifiExpanded,
                        onCategoryToggle = { enabled ->
                            viewModel.setGlobalDetectionEnabled(wifi = enabled)
                            scanTiming.setEnableWifi(enabled)
                            updateScanSettings(
                                viewModel, wifiInterval, bleDuration,
                                enableBle, enabled, enableCellular, trackSeenDevices
                            )
                        },
                        onExpandClick = { wifiExpanded = !wifiExpanded },
                        patterns = com.flockyou.data.WifiPattern.values().map { pattern ->
                            PatternItem(
                                pattern.name,
                                pattern.displayName,
                                pattern.description,
                                pattern in detectionSettings.enabledWifiPatterns
                            )
                        },
                        onPatternToggle = { id, enabled ->
                            val pattern = com.flockyou.data.WifiPattern.valueOf(id)
                            viewModel.toggleWifiPattern(pattern, enabled)
                        },
                        thresholdsContent = {
                            Column {
                                Text(
                                    text = "WiFi Scan Interval: ${wifiInterval}s",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    text = "Android limits to 4 scans per 2 minutes",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Slider(
                                    value = wifiInterval.toFloat(),
                                    onValueChange = { wifiInterval = it.toInt() },
                                    // Same range the repository accepts (default is 25 s)
                                    valueRange = 20f..120f,
                                    steps = 19,
                                    onValueChangeFinished = {
                                        scanTiming.setWifiScanInterval(wifiInterval)
                                        updateScanSettings(
                                            viewModel, wifiInterval, bleDuration,
                                            enableBle, enableWifi, enableCellular, trackSeenDevices
                                        )
                                    }
                                )
                            }
                        },
                        onResetDefaults = {
                            settingsScope.launch { viewModel.settingsRepository.resetWifiToDefaults() }
                            val defaultInterval = com.flockyou.data.ScanSettings().wifiScanIntervalSeconds
                            wifiInterval = defaultInterval
                            scanTiming.setWifiScanInterval(defaultInterval)
                            updateScanSettings(
                                viewModel, defaultInterval, bleDuration,
                                enableBle, enableWifi, enableCellular, trackSeenDevices
                            )
                        }
                    )
                }

                // GNSS Category Card
                item {
                    DetectionCategoryCard(
                        category = DetectionCategory.GNSS,
                        categoryEnabled = enableGnss,
                        enabledPatternCount = detectionSettings.enabledGnssPatterns.size,
                        totalPatternCount = com.flockyou.data.GnssPattern.values().size,
                        expanded = gnssExpanded,
                        onCategoryToggle = { enabled ->
                            viewModel.setGlobalDetectionEnabled(gnss = enabled)
                        },
                        onExpandClick = { gnssExpanded = !gnssExpanded },
                        patterns = com.flockyou.data.GnssPattern.values().map { pattern ->
                            PatternItem(
                                pattern.name,
                                pattern.displayName,
                                pattern.description,
                                pattern in detectionSettings.enabledGnssPatterns
                            )
                        },
                        onPatternToggle = { id, enabled ->
                            val pattern = com.flockyou.data.GnssPattern.valueOf(id)
                            viewModel.toggleGnssPattern(pattern, enabled)
                        },
                        thresholdsContent = {
                            Text(
                                text = "GPS spoofing and jamming detection thresholds",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        },
                        onResetDefaults = { settingsScope.launch { viewModel.settingsRepository.resetGnssToDefaults() } }
                    )
                }

                // RF Category Card
                item {
                    DetectionCategoryCard(
                        category = DetectionCategory.RF,
                        categoryEnabled = enableRf,
                        enabledPatternCount = detectionSettings.enabledRfPatterns.size,
                        totalPatternCount = com.flockyou.data.RfPattern.values().size,
                        expanded = rfExpanded,
                        onCategoryToggle = { enabled ->
                            viewModel.setGlobalDetectionEnabled(rf = enabled)
                        },
                        onExpandClick = { rfExpanded = !rfExpanded },
                        patterns = com.flockyou.data.RfPattern.values().map { pattern ->
                            PatternItem(
                                pattern.name,
                                pattern.displayName,
                                pattern.description,
                                pattern in detectionSettings.enabledRfPatterns
                            )
                        },
                        onPatternToggle = { id, enabled ->
                            val pattern = com.flockyou.data.RfPattern.valueOf(id)
                            viewModel.toggleRfPattern(pattern, enabled)
                        },
                        thresholdsContent = {
                            Text(
                                text = "RF jammer and drone detection thresholds",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        },
                        onResetDefaults = { settingsScope.launch { viewModel.settingsRepository.resetRfToDefaults() } }
                    )
                }

                // Ultrasonic Category Card (hidden when the build compiles the feature out)
                if (OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED) item {
                    DetectionCategoryCard(
                        category = DetectionCategory.AUDIO,
                        categoryEnabled = enableUltrasonic,
                        enabledPatternCount = detectionSettings.enabledUltrasonicPatterns.size,
                        totalPatternCount = com.flockyou.data.UltrasonicPattern.values().size,
                        expanded = ultrasonicExpanded,
                        onCategoryToggle = { enabled -> requestUltrasonic(enabled) },
                        onExpandClick = { ultrasonicExpanded = !ultrasonicExpanded },
                        patterns = com.flockyou.data.UltrasonicPattern.values().map { pattern ->
                            PatternItem(
                                pattern.name,
                                pattern.displayName,
                                pattern.description,
                                pattern in detectionSettings.enabledUltrasonicPatterns
                            )
                        },
                        onPatternToggle = { id, enabled ->
                            val pattern = com.flockyou.data.UltrasonicPattern.valueOf(id)
                            viewModel.toggleUltrasonicPattern(pattern, enabled)
                        },
                        thresholdsContent = {
                            Text(
                                text = "Ultrasonic beacon detection thresholds",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        },
                        onResetDefaults = { settingsScope.launch { viewModel.settingsRepository.resetUltrasonicToDefaults() } }
                    )
                }

                // All Detections link
                item {
                    SettingsItem(
                        icon = Icons.Default.Visibility,
                        title = "All Detection Patterns",
                        subtitle = "View all patterns, manage custom rules",
                        onClick = onNavigateToAllDetections
                    )
                }

                // Imported camera dataset (map layer, proximity alerts)
                if (OemFeatureFlags.MAP_ENABLED) item {
                    SettingsItem(
                        icon = Icons.Default.Videocam,
                        title = "Known Cameras",
                        subtitle = "Import a DeFlock / OpenStreetMap camera file for the map and alerts",
                        onClick = onNavigateToKnownCameras
                    )
                }
            }

            // 4. Alerts & Notifications Section (collapsible)
            item {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { notificationsExpanded = !notificationsExpanded },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    SectionHeader(title = "Alerts & Notifications")
                    Icon(
                        imageVector = if (notificationsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (notificationsExpanded) "Collapse" else "Expand",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (notificationsExpanded) {
                item {
                    SettingsItem(
                        icon = Icons.Default.Notifications,
                        title = "Notifications",
                        subtitle = "Alert sounds, vibration, quiet hours",
                        onClick = onNavigateToNotifications
                    )
                }

                item {
                    SettingsItem(
                        icon = Icons.Default.Widgets,
                        title = "Widget, Tiles & Watch",
                        subtitle = "Discreet mode, alerts on a paired watch",
                        onClick = onNavigateToSurfaces
                    )
                }

                item {
                    SettingsItem(
                        icon = Icons.Default.Place,
                        title = "Places",
                        subtitle = "Quieter alerts for what is normal at home or work",
                        onClick = onNavigateToPlaces
                    )
                }

                item {
                    AutomationBroadcastSection(viewModel = viewModel)
                }
            }

            // 5. Privacy & Data Section (collapsible)
            item {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { privacyExpanded = !privacyExpanded },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    SectionHeader(title = "Privacy & Data")
                    Icon(
                        imageVector = if (privacyExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (privacyExpanded) "Collapse" else "Expand",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (privacyExpanded) {
                if (OemFeatureFlags.TOR_ENABLED) {
                    item {
                        NetworkPrivacySection(viewModel = viewModel)
                    }
                }

                // Privileged cellular options (renders nothing on sideload)
                item {
                    OemCellularSettingsSection()
                }

                item {
                    DangerZoneSection(
                        privacySettings = viewModel.privacySettings.collectAsState().value,
                        onNavigateToPrivacy = onNavigateToPrivacy,
                        onNavigateToNuke = onNavigateToNuke
                    )
                }
            }

            // 6. Security Section (collapsible)
            item {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { securityExpanded = !securityExpanded },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    SectionHeader(title = "Security")
                    Icon(
                        imageVector = if (securityExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (securityExpanded) "Collapse" else "Expand",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (securityExpanded) {
                item {
                    SettingsItem(
                        icon = Icons.Default.Lock,
                        title = "App Lock",
                        subtitle = "PIN and biometric authentication",
                        onClick = onNavigateToSecurity
                    )
                }

                item {
                    SettingsItem(
                        icon = Icons.Default.HealthAndSafety,
                        title = "Device Integrity",
                        subtitle = "Monitoring apps, microphone and camera use, USB and 2G exposure on this phone",
                        onClick = onNavigateToDeviceIntegrity
                    )
                }

                // Battery Optimization Card
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = if (batteryOptimizationIgnored)
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
                            else
                                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f)
                        )
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = if (batteryOptimizationIgnored)
                                        Icons.Default.BatteryChargingFull
                                    else
                                        Icons.Default.BatterySaver,
                                    contentDescription = null,
                                    tint = if (batteryOptimizationIgnored)
                                        MaterialTheme.colorScheme.primary
                                    else
                                        MaterialTheme.colorScheme.error
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Battery Optimization",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = if (batteryOptimizationIgnored)
                                            "Unrestricted - scanning will run continuously"
                                        else
                                            "Restricted - Android may stop scanning",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (batteryOptimizationIgnored)
                                            MaterialTheme.colorScheme.primary
                                        else
                                            MaterialTheme.colorScheme.error
                                    )
                                }
                            }

                            if (!batteryOptimizationIgnored) {
                                Spacer(modifier = Modifier.height(12.dp))
                                Button(
                                    onClick = { openBatteryOptimizationSettings(context) },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Default.BatteryAlert, contentDescription = null)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Disable Battery Optimization")
                                }
                            }
                        }
                    }
                }

                // Auto-start on boot toggle
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = null,
                                tint = if (autoStartOnBoot)
                                    MaterialTheme.colorScheme.primary
                                else
                                    MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Auto-start on Boot",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = if (autoStartOnBoot)
                                        "Scanning starts automatically when device boots"
                                    else
                                        "Manual start required after reboot",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = autoStartOnBoot,
                                onCheckedChange = { enabled ->
                                    autoStartOnBoot = enabled
                                    BootReceiver.setAutoStartOnBoot(context, enabled)
                                }
                            )
                        }
                    }
                }
            }

            // 7. Advanced Toggle + Advanced Section
            item {
                Spacer(modifier = Modifier.height(8.dp))
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { viewModel.setShowAdvancedSettings(!advancedVisible) }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Code,
                            contentDescription = null,
                            tint = if (advancedVisible)
                                MaterialTheme.colorScheme.primary
                            else
                                MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Show Advanced",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = if (advancedVisible)
                                    "Showing technical settings"
                                else
                                    "Tap to show technical settings",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = advancedVisible,
                            onCheckedChange = { viewModel.setShowAdvancedSettings(it) }
                        )
                    }
                }
            }

            // Advanced Section (hidden by default)
            if (advancedVisible) {
                // Advanced Mode toggle
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeveloperMode,
                                contentDescription = null,
                                tint = if (uiState.advancedMode)
                                    MaterialTheme.colorScheme.primary
                                else
                                    MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Advanced Mode",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = if (uiState.advancedMode)
                                        "Showing all technical details and raw data"
                                    else
                                        "Show additional technical information",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = uiState.advancedMode,
                                onCheckedChange = { enabled ->
                                    viewModel.setAdvancedMode(enabled)
                                }
                            )
                        }
                    }
                }

                // Scan Statistics Section
                item {
                    SectionHeader(title = "Scan Statistics")
                }

                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            StatRow("BLE Devices Seen", scanStats.bleDevicesSeen.toString())
                            StatRow("WiFi Networks Seen", scanStats.wifiNetworksSeen.toString())
                            Divider(modifier = Modifier.padding(vertical = 8.dp))
                            StatRow("Total BLE Scans", scanStats.totalBleScans.toString())
                            StatRow("Total WiFi Scans", scanStats.totalWifiScans.toString())
                            StatRow("Successful WiFi Scans", scanStats.successfulWifiScans.toString())
                            StatRow(
                                "Throttled WiFi Scans",
                                scanStats.throttledWifiScans.toString(),
                                valueColor = if (scanStats.throttledWifiScans > 0)
                                    MaterialTheme.colorScheme.error
                                else
                                    MaterialTheme.colorScheme.onSurface
                            )
                            Divider(modifier = Modifier.padding(vertical = 8.dp))
                            scanStats.lastBleSuccessTime?.let { time ->
                                StatRow(
                                    "Last BLE Success",
                                    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(time))
                                )
                            }
                            scanStats.lastWifiSuccessTime?.let { time ->
                                StatRow(
                                    "Last WiFi Success",
                                    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(time))
                                )
                            }
                        }
                    }
                }

                // Service Health Status
                item {
                    SettingsItem(
                        icon = Icons.Default.MonitorHeart,
                        title = "Service Health",
                        subtitle = "View detector status, errors, and restart counts",
                        onClick = onNavigateToServiceHealth
                    )
                }

                // Manual bug sweep tools
                item {
                    SettingsItem(
                        icon = Icons.Default.Explore,
                        title = "Bug Sweep",
                        subtitle = "Magnet sweep and infrared camera spotter for rooms, cars and bags",
                        onClick = onNavigateToBugSweep
                    )
                }

                // Test Mode
                item {
                    SettingsItem(
                        icon = Icons.Default.Science,
                        title = "Test Mode",
                        subtitle = "Simulate surveillance detections for testing",
                        onClick = onNavigateToTestMode
                    )
                }

                // AI Analysis
                if (OemFeatureFlags.AI_ENABLED) item {
                    SettingsItem(
                        icon = Icons.Default.Psychology,
                        title = "AI-Powered Analysis",
                        subtitle = "On-device LLM for threat insights",
                        onClick = onNavigateToAiSettings
                    )
                }

                // Flipper Zero
                if (OemFeatureFlags.FLIPPER_ZERO_ENABLED) item {
                    SettingsItem(
                        icon = Icons.Default.Usb,
                        title = "Flipper Zero",
                        subtitle = "Connection, scan modules and active probes",
                        onClick = onNavigateToFlipperSettings
                    )
                }

                // esp-sniffer wiring: ESP32 USB sniffer boards (EspSnifferSettingsEntry.kt)
                if (OemFeatureFlags.ESP32_SNIFFER_ENABLED) item { EspSnifferSettingsEntry() }

                // OUI Database Section
                item {
                    OuiDatabaseSection(
                        ouiSettings = ouiSettings,
                        isUpdating = isOuiUpdating,
                        onAutoUpdateToggle = { viewModel.setOuiAutoUpdate(it) },
                        onIntervalChange = { viewModel.setOuiUpdateInterval(it) },
                        onWifiOnlyToggle = { viewModel.setOuiWifiOnly(it) },
                        onManualUpdate = { viewModel.triggerOuiUpdate() }
                    )
                }

                // Service Kill Switch
                item {
                    var showKillConfirmation by remember { mutableStateOf(false) }

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f)
                        )
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.PowerSettingsNew,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Stop All Scanning",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = "Completely stop the scanning service",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(12.dp))
                            Button(
                                onClick = { showKillConfirmation = true },
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error
                                )
                            ) {
                                Icon(Icons.Default.Stop, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Force Stop Service")
                            }
                        }
                    }

                    if (showKillConfirmation) {
                        AlertDialog(
                            onDismissRequest = { showKillConfirmation = false },
                            icon = { Icon(Icons.Default.Warning, contentDescription = null) },
                            title = { Text("Stop Scanning Service?") },
                            text = {
                                Text(
                                    "This will completely stop the scanning service and disable auto-restart. " +
                                    "You will need to manually restart the app to resume scanning.\n\n" +
                                    "Surveillance devices will NOT be detected while the service is stopped."
                                )
                            },
                            confirmButton = {
                                Button(
                                    onClick = {
                                        showKillConfirmation = false
                                        BootReceiver.setAutoStartOnBoot(context, false)
                                        autoStartOnBoot = false
                                        // Tell the :scanning process to stop itself and cancel its
                                        // watchdog; forceStop() alone only touches this process and
                                        // the service stays alive through the app's binding.
                                        viewModel.serviceConnection.stopServiceCompletely()
                                        ScanningService.forceStop(context)
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.error
                                    )
                                ) {
                                    Text("Stop Service")
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { showKillConfirmation = false }) {
                                    Text("Cancel")
                                }
                            }
                        )
                    }
                }
            }

            // 8. About Section
            item {
                Spacer(modifier = Modifier.height(8.dp))
                SectionHeader(title = "About")
            }

            item {
                SettingsItem(
                    icon = Icons.Default.Info,
                    title = stringResource(R.string.app_title_full),
                    subtitle = stringResource(R.string.about_app_subtitle),
                    onClick = { }
                )
            }

            item {
                SettingsItem(
                    icon = Icons.Default.Code,
                    title = "Open Source",
                    subtitle = "View source code on GitHub",
                    onClick = {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(NetworkConfig.GITHUB_REPO_URL))
                        context.startActivity(intent)
                    }
                )
            }

            item {
                Spacer(modifier = Modifier.height(32.dp))
            }
        }
    }
}

private fun updateScanSettings(
    viewModel: MainViewModel,
    wifiIntervalSeconds: Int,
    bleDurationSeconds: Int,
    enableBle: Boolean,
    enableWifi: Boolean,
    enableCellular: Boolean,
    trackSeenDevices: Boolean
) {
    viewModel.updateScanSettings(
        wifiIntervalSeconds = wifiIntervalSeconds,
        bleDurationSeconds = bleDurationSeconds,
        enableBle = enableBle,
        enableWifi = enableWifi,
        enableCellular = enableCellular,
        trackSeenDevices = trackSeenDevices
    )
}

private fun isBatteryOptimizationIgnored(context: Context): Boolean {
    val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    return powerManager.isIgnoringBatteryOptimizations(context.packageName)
}

private fun openBatteryOptimizationSettings(context: Context) {
    try {
        // Direct request to disable battery optimization for this app
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    } catch (e: Exception) {
        // Fall back to battery optimization list
        try {
            val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e2: Exception) {
            // Fall back to app settings as last resort
            try {
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } catch (e3: Exception) {
                // Final fallback: open general battery settings
                try {
                    val intent = Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                } catch (e4: Exception) {
                    android.util.Log.e("SettingsScreen", "Failed to open any battery settings", e4)
                }
            }
        }
    }
}
