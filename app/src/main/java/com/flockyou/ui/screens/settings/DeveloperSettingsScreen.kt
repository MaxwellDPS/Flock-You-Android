@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.ScanSettings
import com.flockyou.service.BootReceiver
import com.flockyou.service.ScanConfig
import com.flockyou.service.ScanningService
import com.flockyou.testmode.TestModeConfig
import com.flockyou.testmode.TestModeStatus
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.LocalAppSnackbarHostState
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawField
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.flattenRawFields
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SettingsNavRow
import com.flockyou.ui.components.SettingsRow
import com.flockyou.ui.components.SwitchRow
import com.flockyou.ui.components.rememberAppSnackbarHostState
import com.flockyou.ui.navigation.Route
import com.flockyou.ui.navigation.isEnabled
import com.flockyou.ui.screens.MainViewModel
import com.flockyou.ui.screens.OuiDatabaseSection
import com.flockyou.ui.screens.ScanTimingSettingsHolder
import com.flockyou.ui.screens.SettingsViewModel
import com.flockyou.ui.screens.TestModeActiveBanner
import com.flockyou.ui.screens.TestModeSettingsViewModel
import com.flockyou.ui.screens.exportAllDebugInfo
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val CONTENT_TYPE_GROUP = "group"
private const val CONTENT_TYPE_BANNER = "banner"
private const val CONTENT_TYPE_HEADER = "header"
private const val CONTENT_TYPE_SIGNATURE = "learned_signature"

/**
 * Settings > System > Developer (manifest 13, 15k and the last row of 12).
 *
 * Visible in simple mode too, because it holds THE app-wide Advanced mode switch
 * ([SettingsViewModel.advancedMode], `DetectionSettingsRepository.advancedMode`). Page order: Advanced mode,
 * test mode, debug export, OUI database, service stop / force stop; then, in advanced mode only, Technical
 * details (build, privilege mode, OEM flags, live scan configuration reported by the service, requested and saved
 * scan configuration, scan statistics, detection breakdown)
 * and the learned signatures saved by the scanning service.
 */
@Composable
fun DeveloperSettingsScreen(
    mainViewModel: MainViewModel,
    onNavigateBack: () -> Unit,
    onNavigate: (Route) -> Unit,
    settingsViewModel: SettingsViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = rememberAppSnackbarHostState()
    val ownSnackbarHost = LocalAppSnackbarHostState.current == null
    val advanced = LocalAdvancedMode.current

    val advancedModeSetting by settingsViewModel.advancedMode.collectAsStateWithLifecycle()
    val ouiSettings by settingsViewModel.ouiSettings.collectAsStateWithLifecycle()
    val isOuiUpdating by settingsViewModel.isOuiUpdating.collectAsStateWithLifecycle()
    val testModeViewModel: TestModeSettingsViewModel = hiltViewModel()
    val testConfig by testModeViewModel.config.collectAsStateWithLifecycle()
    val testStatus by testModeViewModel.status.collectAsStateWithLifecycle()

    var confirmStop by rememberSaveable { mutableStateOf(false) }
    var confirmRemoveSignature by remember { mutableStateOf<String?>(null) }
    var confirmForceStop by rememberSaveable { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }

    // Technical details (advanced mode only): collapsed by default.
    var technicalExpanded by rememberSaveable { mutableStateOf(false) }
    val showSignatures = advanced && technicalExpanded

    // Learned signatures: read from the multi-process store off the main thread, only when shown.
    var signatureReload by rememberSaveable { mutableIntStateOf(0) }
    var signatures by remember { mutableStateOf<List<LearnedSignatureRow>?>(null) }
    val sessionLearned by settingsViewModel.sessionLearnedDevices.collectAsStateWithLifecycle()
    LaunchedEffect(showSignatures, signatureReload, sessionLearned) {
        if (showSignatures) {
            signatures = null
            signatures = loadLearnedSignatureRows(context, sessionLearned)
        }
    }

    fun showMessage(text: String) {
        scope.launch { snackbarHostState.showSnackbar(text) }
    }

    // The full debug export is built off the main thread, then shared or copied.
    fun withDebugExport(action: (String) -> Unit) {
        if (exporting) return
        exporting = true
        scope.launch {
            try {
                val text = withContext(Dispatchers.Default) { mainViewModel.exportAllDebugInfo() }
                action(text)
            } finally {
                exporting = false
            }
        }
    }

    if (confirmStop) {
        ConfirmDialog(
            title = "Stop scanning?",
            message = "The scanning service stops. Nothing is detected until you start scanning again from Home.",
            confirmLabel = "Stop",
            onConfirm = {
                confirmStop = false
                mainViewModel.stopScanning()
                showMessage("Scanning stopped")
            },
            onDismiss = { confirmStop = false },
            destructive = true,
            icon = Icons.Default.Stop
        )
    }
    confirmRemoveSignature?.let { id ->
        ConfirmDialog(
            title = "Remove this learned signature?",
            message = "The device is no longer recognised by it. Detections already in your history stay.",
            confirmLabel = "Remove",
            onConfirm = {
                confirmRemoveSignature = null
                scope.launch {
                    val removed = settingsViewModel.removeLearnedSignature(id)
                    signatureReload++
                    snackbarHostState.showSnackbar(
                        if (removed) "Learned signature removed"
                        else "Not removed. Start scanning and try again."
                    )
                }
            },
            onDismiss = { confirmRemoveSignature = null },
            destructive = true
        )
    }
    if (confirmForceStop) {
        ConfirmDialog(
            title = "Force stop the scanning service?",
            message = "The service shuts down and its auto-restart and start on boot are turned off. " +
                "Surveillance devices are not detected until you start scanning again.",
            confirmLabel = "Force stop",
            onConfirm = {
                confirmForceStop = false
                BootReceiver.setAutoStartOnBoot(context, false)
                // Tell the :scanning process to stop itself and cancel its watchdog; forceStop() alone
                // only touches this process and the service stays alive through the app's binding.
                settingsViewModel.stopServiceCompletely()
                ScanningService.forceStop(context)
                showMessage("Scanning service stopped")
            },
            onDismiss = { confirmForceStop = false },
            destructive = true,
            icon = Icons.Default.PowerSettingsNew
        )
    }

    Scaffold(
        topBar = { FlockTopBar(title = "Developer", onBack = onNavigateBack) },
        snackbarHost = { if (ownSnackbarHost) SnackbarHost(snackbarHostState) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
        ) {
            item(key = "advanced_mode", contentType = CONTENT_TYPE_GROUP) {
                AdvancedModeGroup(checked = advancedModeSetting, onCheckedChange = settingsViewModel::setAdvancedMode)
            }

            if (Route.TestMode.isEnabled()) {
                item(key = "test_mode", contentType = CONTENT_TYPE_GROUP) {
                    TestModeGroup(
                        config = testConfig,
                        status = testStatus,
                        onOpen = { onNavigate(Route.TestMode) }
                    )
                }
                if (testConfig.enabled) {
                    item(key = "test_mode_banner", contentType = CONTENT_TYPE_BANNER) { TestModeActiveBanner() }
                }
            }

            if (com.flockyou.config.OemFeatureFlags.ADSB_ENABLED) {
                item(key = "aircraft_demo", contentType = CONTENT_TYPE_GROUP) { AdsbDemoGroup() }
            }

            item(key = "debug_export", contentType = CONTENT_TYPE_GROUP) {
                DebugExportGroup(
                    exporting = exporting,
                    onShare = {
                        withDebugExport { text ->
                            if (!shareDebugExportText(context, text)) {
                                showMessage("No app can share the debug export")
                            }
                        }
                    },
                    onCopy = {
                        withDebugExport { text ->
                            // The clipboard is a binder transaction too: a long export crashes it
                            if (text.length > com.flockyou.export.DebugExportShare.MAX_CLIPBOARD_CHARS) {
                                showMessage("Too large to copy - use Share instead")
                            } else {
                                clipboard.setText(AnnotatedString(text))
                                showMessage("Debug info copied")
                            }
                        }
                    }
                )
            }

            item(key = "oui", contentType = CONTENT_TYPE_GROUP) {
                OuiDatabaseSection(
                    ouiSettings = ouiSettings,
                    isUpdating = isOuiUpdating,
                    onAutoUpdateToggle = settingsViewModel::setOuiAutoUpdate,
                    onIntervalChange = settingsViewModel::setOuiUpdateInterval,
                    onWifiOnlyToggle = settingsViewModel::setOuiWifiOnly,
                    onManualUpdate = settingsViewModel::triggerOuiUpdate
                )
            }

            item(key = "service", contentType = CONTENT_TYPE_GROUP) {
                ServiceGroup(onStop = { confirmStop = true }, onForceStop = { confirmForceStop = true })
            }

            if (advanced) {
                item(key = "technical", contentType = CONTENT_TYPE_GROUP) {
                    DeveloperTechnicalDetails(
                        expanded = technicalExpanded,
                        onExpandedChange = { technicalExpanded = it }
                    ) {
                        // Composed (and so collected) only while the section is expanded.
                        val scanTiming: ScanTimingSettingsHolder = hiltViewModel()
                        val scanSettings by scanTiming.settings.collectAsStateWithLifecycle()
                        val scanStats by settingsViewModel.scanStats.collectAsStateWithLifecycle()
                        val breakdownFlow = remember(mainViewModel) { detectionBreakdownFlow(mainViewModel) }
                        val breakdown by breakdownFlow.collectAsStateWithLifecycle(initialValue = null)
                        val buildInfo = remember(mainViewModel) {
                            DeveloperBuildInfo.current(mainViewModel.getAppVersion())
                        }
                        val detectionSettings by settingsViewModel.detectionSettings.collectAsStateWithLifecycle()
                        val cellularEnabled = detectionSettings.enableCellularDetection
                        // The service's live ScanConfig (ScanningServiceState.currentSettings in the :scanning
                        // process), sent over IPC by ScanningServiceBroadcaster and exposed by
                        // ScanningServiceConnection / SettingsViewModel. Null until the service has reported it
                        // (service not bound or not running); then every live field is drawn by RawFieldsSection.
                        // Collected only while this section is expanded.
                        val liveScanConfig by settingsViewModel.liveScanConfig.collectAsStateWithLifecycle()
                        // Secondary view: the config the saved settings ask for, mapped the way
                        // ServiceSettingsCollectors maps them. Fields the settings do not carry (bleCooldown,
                        // aggressiveBleMode) show the ScanConfig defaults and are labelled "service default, not
                        // live"; the live block above holds the values the service actually runs with.
                        val requestedFields = remember(scanSettings, cellularEnabled) {
                            requestedScanConfigFields(requestedScanConfig(scanSettings, cellularEnabled))
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)) {
                            DeveloperTechnicalContent(
                                buildInfo = buildInfo,
                                advancedMode = advanced,
                                privilegeMode = mainViewModel.privilegeMode,
                                scanSettings = scanSettings,
                                scanStats = scanStats,
                                breakdown = breakdown,
                                liveScanConfig = liveScanConfig
                            )
                            RawFieldsSection(
                                fields = requestedFields,
                                title = "Scan configuration (requested)"
                            )
                        }
                    }
                }
            }

            if (showSignatures) {
                item(key = "signatures_header", contentType = CONTENT_TYPE_HEADER) {
                    LearnedSignaturesHeader(
                        count = signatures?.size,
                        onReload = { signatureReload++ }
                    )
                }
                // Bounded: the store keeps at most LearnedSignatureHandler.MAX_LEARNED_SIGNATURES (100).
                items(
                    items = signatures.orEmpty(),
                    key = { row -> "signature_${row.signature.id}" },
                    contentType = { CONTENT_TYPE_SIGNATURE }
                ) { row ->
                    LearnedSignatureCard(row, onRemove = { confirmRemoveSignature = row.signature.id })
                }
            }
        }
    }
}

@Composable
private fun AdvancedModeGroup(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    SettingsGroup(title = "Technical details") {
        SwitchRow(
            title = "Advanced mode",
            subtitle = "Show technical details on every screen: identifiers, raw fields, diagnostics",
            icon = Icons.Default.Code,
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}

@Composable
private fun TestModeGroup(config: TestModeConfig, status: TestModeStatus, onOpen: () -> Unit) {
    SettingsGroup(title = "Testing") {
        SettingsNavRow(
            title = "Test mode",
            subtitle = when {
                status.isActive && status.activeScenarioName != null ->
                    "Running: ${status.activeScenarioName}, ${status.detectionCount} detections"
                config.enabled -> "On: detections are simulated"
                else -> "Simulate surveillance detections, record and replay scans"
            },
            icon = Icons.Default.Science,
            flag = if (config.enabled) "ACTIVE" else null,
            onClick = onOpen
        )
    }
}

@Composable
private fun DebugExportGroup(exporting: Boolean, onShare: () -> Unit, onCopy: () -> Unit) {
    SettingsGroup(title = "Debug export") {
        SettingsRow(
            title = "Export debug info",
            subtitle = "Share the full text export: status, errors, every detection, Flipper state",
            icon = Icons.Default.BugReport,
            enabled = !exporting,
            onClick = onShare,
            showChevron = true
        )
        SettingsDivider()
        SettingsRow(
            title = "Copy debug info",
            subtitle = "Copy the same export to the clipboard",
            icon = Icons.Default.ContentCopy,
            enabled = !exporting,
            onClick = onCopy
        )
    }
}

@Composable
private fun ServiceGroup(onStop: () -> Unit, onForceStop: () -> Unit) {
    SettingsGroup(title = "Service") {
        SettingsRow(
            title = "Stop scanning service",
            subtitle = "Stop scanning now; start it again from Home",
            icon = Icons.Default.Stop,
            onClick = onStop
        )
        SettingsDivider()
        SettingsRow(
            title = "Force stop service",
            subtitle = "Shut the scanning service down and turn off its auto-restart and start on boot",
            icon = Icons.Default.PowerSettingsNew,
            onClick = onForceStop
        )
    }
}

// region Previews

@Preview(name = "Developer - groups, simple")
@Composable
private fun DeveloperGroupsPreview() {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = false) {
            Column(
                modifier = Modifier.padding(FlockTheme.spacing.lg),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
            ) {
                AdvancedModeGroup(checked = false, onCheckedChange = {})
                TestModeGroup(config = TestModeConfig(enabled = true), status = TestModeStatus(), onOpen = {})
                TestModeActiveBanner()
                DebugExportGroup(exporting = false, onShare = {}, onCopy = {})
                ServiceGroup(onStop = {}, onForceStop = {})
            }
        }
    }
}

// endregion

/**
 * The [ScanConfig] that [settings] ask the scanning service for, mapped as ServiceSettingsCollectors maps them;
 * fields [ScanSettings] does not carry keep the [ScanConfig] defaults.
 */
internal fun requestedScanConfig(settings: ScanSettings, enableCellular: Boolean): ScanConfig =
    ScanConfig().copy(
        wifiScanInterval = settings.wifiScanIntervalSeconds * 1000L,
        bleScanDuration = settings.bleScanDurationSeconds * 1000L,
        inactiveTimeout = settings.inactiveTimeoutSeconds * 1000L,
        seenDeviceTimeout = settings.seenDeviceTimeoutMinutes * 60 * 1000L,
        enableBle = settings.enableBleScanning,
        enableWifi = settings.enableWifiScanning,
        enableCellular = enableCellular,
        trackSeenDevices = settings.trackSeenDevices
    )

/** [ScanConfig] fields that [ScanSettings] does not carry: [requestedScanConfig] leaves them at their defaults. */
internal val SCAN_CONFIG_DEFAULTED_KEYS: Set<String> = setOf("bleCooldown", "aggressiveBleMode")

internal const val SERVICE_DEFAULT_NOT_LIVE = "service default, not live"

/**
 * Every field of [config] (via [flattenRawFields], so unknown/new fields still render), with each field in
 * [SCAN_CONFIG_DEFAULTED_KEYS] labelled as a service default rather than the value the service is using.
 */
internal fun requestedScanConfigFields(config: ScanConfig): List<RawField> =
    flattenRawFields(config).map { field ->
        if (field.key in SCAN_CONFIG_DEFAULTED_KEYS) {
            field.copy(value = "${field.value} ($SERVICE_DEFAULT_NOT_LIVE)")
        } else {
            field
        }
    }
