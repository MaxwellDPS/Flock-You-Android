package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.FlipperUiSettings
import com.flockyou.detection.tpms.TpmsMonitor
import com.flockyou.detection.tpms.TpmsSensorView
import com.flockyou.detection.tpms.TpmsUiState
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.scanner.flipper.FlipperOnboardingSettings
import com.flockyou.scanner.flipper.FlipperScanType
import com.flockyou.scanner.flipper.FlipperSettings
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.sensor.SensorLinkRow
import com.flockyou.ui.components.sensor.sensorSection
import com.flockyou.ui.components.sensor.sensorSectionHeader
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.delay

// The Flipper Zero part of the RF sensor screen (Rf.dc.html), as lazy items. Used by FlipperTabRoute
// (MainScreenTabRoutes.kt) and by the RF sensor screen, which places these items in its own list.
//
// Pieces: connection card (RfFlipperConnection.kt), sub-GHz activity (RfSubGhzActivity.kt), connecting / error
// cards and device picker (MainScreenFlipperConnection.kt), device status (MainScreenFlipperStatus.kt),
// scan scheduler (MainScreenFlipperScanControls.kt), FAP install and empty states
// (MainScreenFlipperTab.kt), tyre sensors (TpmsSensorsCard.kt), raw fields (FlipperSensorTechnical.kt).

/** Rows of the tyre sensor list shown before "Show all" in simple mode. */
private const val TPMS_COLLAPSED_ROWS = 6

/**
 * The collected Flipper slices the items read, plus the small UI state of the Flipper section (troubleshooting
 * dialog, TPMS "show all" and "forget all" confirmation). Item lambdas read the `State`s inside their own content,
 * so a status update recomposes only the items that show it.
 */
@Stable
internal class FlipperSensorTabState(
    val viewModel: MainViewModel,
    flipperState: State<FlipperUiState>,
    flipperUiSettings: State<FlipperUiSettings>,
    flipperOnboardingSettings: State<FlipperOnboardingSettings>,
    flipperSettings: State<FlipperSettings>,
    flipperIsInstalling: State<Boolean>,
    flipperInstallProgress: State<String?>,
    showFlipperSetupWizard: State<Boolean>,
    tpmsState: State<TpmsUiState>,
    subGhzActivityState: State<SubGhzActivity>
) {
    val flipper: FlipperUiState by flipperState
    val uiSettings: FlipperUiSettings by flipperUiSettings
    val onboardingSettings: FlipperOnboardingSettings by flipperOnboardingSettings
    val settings: FlipperSettings by flipperSettings
    val isInstalling: Boolean by flipperIsInstalling
    val installProgress: String? by flipperInstallProgress
    val showSetupWizard: Boolean by showFlipperSetupWizard
    val tpms: TpmsUiState by tpmsState
    /** Per-band sub-GHz readings folded from the live scanner status (RfSubGhzActivity.kt). */
    val subGhzActivity: SubGhzActivity by subGhzActivityState

    /** The connection state alone, so the item list is rebuilt only when it changes. */
    val connectionState: FlipperConnectionState by derivedStateOf { flipperState.value.connectionState }
    val hasEverConnected: Boolean by derivedStateOf { flipperOnboardingSettings.value.hasEverConnected }
    val showFapCard: Boolean by derivedStateOf {
        flipperState.value.connectionState == FlipperConnectionState.READY ||
            flipperIsInstalling.value || flipperInstallProgress.value != null
    }

    /** The sensor list as the monitor ordered it, and its collapsed slice (taken here, not in composition). */
    val tpmsSensors: List<TpmsSensorView> by derivedStateOf { tpmsState.value.sensors }
    val tpmsCollapsed: List<TpmsSensorView> by derivedStateOf { tpmsState.value.sensors.take(TPMS_COLLAPSED_ROWS) }

    var showTroubleshooting by mutableStateOf(false)
    var tpmsShowAll by mutableStateOf(false)
    var tpmsConfirmClear by mutableStateOf(false)

    val tpmsMonitor: TpmsMonitor get() = viewModel.flipperScannerManager.tpmsMonitor

    // Actions: the existing MainViewModelFlipper functions.
    fun showDevicePicker() = viewModel.showFlipperDevicePicker()
    fun disconnect() = viewModel.disconnectFlipper()
    fun cancelAutoReconnect() = viewModel.cancelFlipperAutoReconnect()
    fun togglePause() = viewModel.toggleFlipperPause()
    fun manualScan(type: FlipperScanType) { viewModel.triggerFlipperManualScan(type) }
    fun installFap() = viewModel.installFapToFlipper()
    fun openSetupWizard() = viewModel.openFlipperSetupWizard()
    fun setStatsExpanded(expanded: Boolean) = viewModel.setFlipperStatsCardExpanded(expanded)
}

/**
 * Collects the Flipper slices (collectAsStateWithLifecycle) and counts one Flipper visit per entry
 * ([onFlipperTabEntered], which may open the setup wizard on a first visit) when [countVisit]. The RF screen
 * counts a visit only when opened as the Flipper destination, so a first look at RF does not open the wizard.
 */
@Composable
internal fun rememberFlipperSensorTabState(
    viewModel: MainViewModel,
    countVisit: Boolean = true
): FlipperSensorTabState {
    val flipper = viewModel.flipperState.collectAsStateWithLifecycle()
    val uiSettings = viewModel.flipperUiSettings.collectAsStateWithLifecycle()
    val onboarding = viewModel.flipperOnboardingSettings.collectAsStateWithLifecycle()
    val settings = viewModel.flipperSettings.collectAsStateWithLifecycle()
    val installing = viewModel.flipperIsInstalling.collectAsStateWithLifecycle()
    val progress = viewModel.flipperInstallProgress.collectAsStateWithLifecycle()
    val wizard = viewModel.showFlipperSetupWizard.collectAsStateWithLifecycle()
    val tpms = viewModel.flipperScannerManager.tpmsMonitor.state.collectAsStateWithLifecycle()
    val subGhzFlow = remember(viewModel) { subGhzActivityFlow(viewModel.flipperSubGhzScanStatus) }
    val subGhz = subGhzFlow.collectAsStateWithLifecycle(initialValue = SubGhzActivity.EMPTY)

    LaunchedEffect(countVisit) { if (countVisit) viewModel.onFlipperTabEntered() }

    return remember(viewModel) {
        FlipperSensorTabState(
            viewModel = viewModel,
            flipperState = flipper,
            flipperUiSettings = uiSettings,
            flipperOnboardingSettings = onboarding,
            flipperSettings = settings,
            flipperIsInstalling = installing,
            flipperInstallProgress = progress,
            showFlipperSetupWizard = wizard,
            tpmsState = tpms,
            subGhzActivityState = subGhz
        )
    }
}

/**
 * The Flipper items (keys prefixed "flipper-") as one standalone list (FlipperTabRoute): connection, sub-GHz
 * activity, device status and scans, tyre sensors, links, and in advanced mode the raw technical details. The RF
 * sensor screen places the same pieces in its own order (RfDetectionScreen.kt).
 */
internal fun LazyListScope.flipperSensorItems(
    state: FlipperSensorTabState,
    advanced: Boolean,
    onNavigateToActiveProbes: () -> Unit,
    onNavigateToFlipperSettings: () -> Unit
) {
    flipperSensorItemsImpl(state, advanced, onNavigateToActiveProbes, onNavigateToFlipperSettings)
}

/** As [flipperSensorItems]; a null [onNavigateToFlipperSettings] leaves the settings link out. */
internal fun LazyListScope.flipperSensorItemsImpl(
    state: FlipperSensorTabState,
    advanced: Boolean,
    onNavigateToActiveProbes: () -> Unit,
    onNavigateToFlipperSettings: (() -> Unit)?
) {
    flipperConnectionItems(state, onManage = onNavigateToFlipperSettings)
    flipperSubGhzItems(state)
    flipperDeviceItems(state, advanced)
    sensorSection(key = "flipper-links", contentType = "flipper-links") {
        FlipperLinks(onNavigateToActiveProbes, onNavigateToFlipperSettings)
    }
    if (advanced) flipperTechnicalItems(state)
}

/**
 * "Flipper Zero" section: header, the connection card, the state-specific card (connecting / error / disconnected
 * empty state) and the FAP install card.
 */
internal fun LazyListScope.flipperConnectionItems(state: FlipperSensorTabState, onManage: (() -> Unit)?) {
    val connection = state.connectionState

    sensorSectionHeader(key = "flipper-header", title = "Flipper Zero")
    sensorSection(key = "flipper-connection", contentType = "flipper-connection") {
        RfFlipperConnectionCard(
            flipper = state.flipper,
            onConnect = state::showDevicePicker,
            onDisconnect = state::disconnect,
            onCancelAutoReconnect = state::cancelAutoReconnect,
            onManage = onManage
        )
    }

    when (connection) {
        FlipperConnectionState.DISCONNECTED -> sensorSection(
            key = "flipper-disconnected",
            contentType = "flipper-disconnected"
        ) {
            FlipperDisconnectedSection(
                hasEverConnected = state.hasEverConnected,
                onConnect = state::showDevicePicker,
                onShowSetupWizard = state::openSetupWizard,
                onTroubleshooting = { state.showTroubleshooting = true }
            )
        }
        FlipperConnectionState.ERROR -> sensorSection(key = "flipper-error", contentType = "flipper-error") {
            FlipperErrorCard(lastError = state.flipper.lastError, onRetry = state::showDevicePicker)
        }
        FlipperConnectionState.READY -> Unit
        else -> sensorSection(key = "flipper-connecting", contentType = "flipper-connecting") {
            FlipperConnectingCard(connectionState = connection)
        }
    }

    if (state.showFapCard) {
        sensorSection(key = "flipper-fap", contentType = "flipper-fap") {
            FlipperFapInstallCard(
                isInstalling = state.isInstalling,
                installProgress = state.installProgress,
                canInstall = state.connectionState == FlipperConnectionState.READY,
                onInstall = state::installFap
            )
        }
    }
}

/** "Sub-GHz activity": one bar per band from the Flipper's live scanner status. */
internal fun LazyListScope.flipperSubGhzItems(state: FlipperSensorTabState) {
    sensorSectionHeader(key = "flipper-subghz-header", title = "Sub-GHz activity")
    sensorSection(key = "flipper-subghz", contentType = "flipper-subghz") {
        val activity = state.subGhzActivity
        val emptyText = when {
            state.connectionState != FlipperConnectionState.READY ->
                "Connect a Flipper Zero to see activity on the sub-GHz bands."
            !state.flipper.scanSchedulerStatus.subGhzScanActive && !activity.hasData -> "Sub-GHz scanning is off."
            !activity.hasData -> "Waiting for the first sub-GHz reading."
            else -> null
        }
        RfSubGhzActivityCard(activity = activity, emptyText = emptyText)
    }
}

/** "Flipper scans" (device status and scan scheduler, while connected) and the tyre sensors. */
internal fun LazyListScope.flipperDeviceItems(state: FlipperSensorTabState, advanced: Boolean) {
    if (state.connectionState == FlipperConnectionState.READY) {
        sensorSectionHeader(key = "flipper-scans-header", title = "Flipper scans")
        sensorSection(key = "flipper-status", contentType = "flipper-status") {
            val flipper = state.flipper
            FlipperDeviceStatusCard(
                status = flipper.status,
                isScanning = flipper.isScanning,
                detectionCount = flipper.detectionCount,
                wipsAlertCount = flipper.wipsAlertCount,
                statsExpanded = state.uiSettings.statsCardExpanded,
                onStatsExpandedChange = state::setStatsExpanded
            )
        }
        sensorSection(key = "flipper-scheduler", contentType = "flipper-scheduler") {
            FlipperSchedulerCard(
                scheduler = state.flipper.scanSchedulerStatus,
                onTogglePause = state::togglePause,
                onTriggerManualScan = state::manualScan
            )
        }
    }

    val tpms = state.tpms
    tpmsSensorItems(
        tpms = tpms,
        rows = if (advanced || state.tpmsShowAll) state.tpmsSensors else state.tpmsCollapsed,
        advanced = advanced,
        showAll = state.tpmsShowAll,
        collapsedRows = TPMS_COLLAPSED_ROWS,
        onToggleShowAll = { state.tpmsShowAll = !state.tpmsShowAll },
        onMarkMine = { id -> state.tpmsMonitor.markMine(id) },
        onMarkNotMine = { id -> state.tpmsMonitor.markNotMine(id) },
        onRequestClear = { state.tpmsConfirmClear = true }
    )
}

/** Links to Active probes and (when non-null) Flipper settings. */
@Composable
internal fun FlipperLinks(onNavigateToActiveProbes: () -> Unit, onNavigateToFlipperSettings: (() -> Unit)?) {
    Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
        SensorLinkRow(
            icon = Icons.Filled.Wifi,
            title = "Active probes",
            subtitle = "Wi-Fi testing tools through the Flipper",
            onClick = onNavigateToActiveProbes
        )
        if (onNavigateToFlipperSettings != null) {
            SensorLinkRow(
                icon = Icons.Filled.Settings,
                title = "Flipper settings",
                subtitle = "Connection, scan modules and WIPS",
                onClick = onNavigateToFlipperSettings
            )
        }
    }
}

/**
 * Dialogs of the Flipper section: setup wizard (full screen, only while disconnected, as before), device picker,
 * troubleshooting and the TPMS "forget all" confirmation.
 */
@Composable
internal fun FlipperSensorDialogs(state: FlipperSensorTabState, viewModel: MainViewModel) {
    if (state.showSetupWizard && state.connectionState == FlipperConnectionState.DISCONNECTED) {
        Dialog(
            onDismissRequest = { viewModel.dismissFlipperSetupWizard() },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                FlipperSetupWizard(
                    onComplete = { viewModel.completeFlipperSetupWizard() },
                    onDismiss = { viewModel.dismissFlipperSetupWizard() },
                    onConnect = { viewModel.showFlipperDevicePicker() },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }

    val flipper = state.flipper
    if (flipper.showDevicePicker) {
        FlipperDevicePickerBottomSheet(
            discoveredDevices = flipper.discoveredDevices,
            recentDevices = flipper.recentDevices,
            isScanning = flipper.isScanningForDevices,
            onDismiss = { viewModel.hideFlipperDevicePicker() },
            onStartScan = { viewModel.startFlipperDeviceScan() },
            onStopScan = { viewModel.stopFlipperDeviceScan() },
            onSelectDiscovered = { viewModel.connectToDiscoveredFlipper(it) },
            onSelectRecent = { viewModel.connectToRecentFlipper(it) },
            onRemoveRecent = { viewModel.removeFlipperFromHistory(it) },
            onConnectUsb = { viewModel.connectFlipperViaUsb() }
        )
    }

    if (state.showTroubleshooting) {
        FlipperTroubleshootingDialog(onDismiss = { state.showTroubleshooting = false })
    }

    if (state.tpmsConfirmClear) {
        ConfirmDialog(
            title = "Forget tyre sensors?",
            message = "Removes every observed sensor, the places it was seen, and your own-vehicle " +
                "list. Detections already in history stay.",
            confirmLabel = "Forget all",
            onConfirm = {
                state.tpmsConfirmClear = false
                state.tpmsMonitor.clearAll()
            },
            onDismiss = { state.tpmsConfirmClear = false },
            destructive = true
        )
    }
}

// ============================================================================
// Overall status level (shown in the connection card supporting line)
// ============================================================================

/** The overall Flipper state in one word group, most urgent first. */
internal enum class FlipperStatusLevel(val tone: StatusTone) {
    CONNECTION_ERROR(StatusTone.ERROR),
    DISCONNECTED(StatusTone.INACTIVE),
    CONNECTING(StatusTone.WARNING),
    SCAN_ERROR(StatusTone.ERROR),
    LOW_BATTERY(StatusTone.WARNING),
    PAUSED(StatusTone.PAUSED),
    ACTIVE(StatusTone.ACTIVE)
}

/** Battery at or below this percentage is reported as low. */
internal const val FLIPPER_LOW_BATTERY_PERCENT = 20

/** Status level of [flipper]. Pure, for tests. */
internal fun flipperStatusLevel(flipper: FlipperUiState): FlipperStatusLevel = when (flipper.connectionState) {
    FlipperConnectionState.ERROR -> FlipperStatusLevel.CONNECTION_ERROR
    FlipperConnectionState.DISCONNECTED -> FlipperStatusLevel.DISCONNECTED
    FlipperConnectionState.CONNECTING,
    FlipperConnectionState.CONNECTED,
    FlipperConnectionState.DISCOVERING_SERVICES,
    FlipperConnectionState.LAUNCHING_FAP -> FlipperStatusLevel.CONNECTING
    FlipperConnectionState.READY -> when {
        flipper.lastError != null -> FlipperStatusLevel.SCAN_ERROR
        (flipper.status?.batteryPercent ?: 100) <= FLIPPER_LOW_BATTERY_PERCENT -> FlipperStatusLevel.LOW_BATTERY
        !flipper.isScanning || flipper.scanSchedulerStatus.isPaused -> FlipperStatusLevel.PAUSED
        else -> FlipperStatusLevel.ACTIVE
    }
}

/** Words for [level]. Pure, for tests. */
internal fun flipperStatusText(level: FlipperStatusLevel, flipper: FlipperUiState): String = when (level) {
    FlipperStatusLevel.CONNECTION_ERROR -> "Connection Error"
    FlipperStatusLevel.DISCONNECTED -> "Disconnected"
    FlipperStatusLevel.CONNECTING -> "Connecting..."
    FlipperStatusLevel.SCAN_ERROR -> "Scan Error"
    FlipperStatusLevel.LOW_BATTERY -> "Low Battery (${flipper.status?.batteryPercent ?: 0}%)"
    FlipperStatusLevel.PAUSED -> "Scanning Paused"
    FlipperStatusLevel.ACTIVE -> "All Systems Active"
}

/** Number of periodic scan loops (Wi-Fi, Sub-GHz, BLE) that are active. */
internal fun flipperActiveLoopCount(flipper: FlipperUiState): Int {
    val s = flipper.scanSchedulerStatus
    return listOf(s.wifiScanActive, s.subGhzScanActive, s.bleScanActive).count { it }
}

/** Current time in milliseconds, updated every [periodMs] while composed (for "12 s ago" and cooldown labels). */
@Composable
internal fun rememberTickingNow(periodMs: Long = 1_000L): Long {
    val now by produceState(initialValue = System.currentTimeMillis(), periodMs) {
        while (true) {
            delay(periodMs)
            value = System.currentTimeMillis()
        }
    }
    return now
}
