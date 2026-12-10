package com.flockyou.ui.screens

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle

// Small routes shared by the pushed Cellular / Flipper screens (SensorPushScreens.kt), the
// Detections tab (filter sheet) and Home (AI result dialog). Each collects only the feature slices
// it shows.

/** Cellular tab: collects the cellular and satellite slices only. */
@Composable
internal fun CellularTabRoute(viewModel: MainViewModel) {
    val cellular by viewModel.cellularState.collectAsStateWithLifecycle()
    val satellite by viewModel.satelliteState.collectAsStateWithLifecycle()
    val onToggleScan = remember<() -> Unit>(viewModel) { { viewModel.toggleScanning() } }
    val onClearCellular = remember<() -> Unit>(viewModel) { { viewModel.clearCellularHistory() } }
    val onClearSatellite = remember<() -> Unit>(viewModel) { { viewModel.clearSatelliteHistory() } }

    CellularTabContent(
        modifier = Modifier.fillMaxSize(),
        cellStatus = cellular.cellStatus,
        cellularStatus = cellular.cellularStatus,
        cellularAnomalies = cellular.anomalies,
        seenCellTowers = cellular.seenCellTowers,
        cellularEvents = cellular.cellularEvents,
        satelliteState = satellite.satelliteState,
        satelliteAnomalies = satellite.anomalies,
        isScanning = cellular.isScanning,
        onToggleScan = onToggleScan,
        onClearCellularHistory = onClearCellular,
        onClearSatelliteHistory = onClearSatellite
    )
}

/**
 * Flipper tab: collects the Flipper slice and the Flipper settings only.
 *
 * @param pagerSettled true once the screen is entered; one visit is counted per entry (the
 *   LaunchedEffect is keyed on it, so never per recomposition). The name predates the removed pager.
 */
@Composable
internal fun FlipperTabRoute(
    viewModel: MainViewModel,
    pagerSettled: Boolean,
    onNavigateToActiveProbes: () -> Unit
) {
    val flipper by viewModel.flipperState.collectAsStateWithLifecycle()
    val advancedMode by viewModel.advancedMode.collectAsStateWithLifecycle()
    val flipperUiSettings by viewModel.flipperUiSettings.collectAsStateWithLifecycle()
    val flipperSettings by viewModel.flipperSettings.collectAsStateWithLifecycle()
    val flipperIsInstalling by viewModel.flipperIsInstalling.collectAsStateWithLifecycle()
    val flipperInstallProgress by viewModel.flipperInstallProgress.collectAsStateWithLifecycle()
    val flipperOnboardingSettings by viewModel.flipperOnboardingSettings.collectAsStateWithLifecycle()
    val showFlipperSetupWizard by viewModel.showFlipperSetupWizard.collectAsStateWithLifecycle()

    LaunchedEffect(pagerSettled) {
        if (pagerSettled) viewModel.onFlipperTabEntered()
    }

    FlipperTabContent(
        modifier = Modifier.fillMaxSize(),
        connectionState = flipper.connectionState,
        connectionType = flipper.connectionType,
        flipperStatus = flipper.status,
        isScanning = flipper.isScanning,
        detectionCount = flipper.detectionCount,
        wipsAlertCount = flipper.wipsAlertCount,
        lastError = flipper.lastError,
        advancedMode = advancedMode,
        scanSchedulerStatus = flipper.scanSchedulerStatus,
        onboardingSettings = flipperOnboardingSettings,
        showSetupWizard = showFlipperSetupWizard,
        tpmsContent = { TpmsSensorsSection(viewModel.flipperScannerManager.tpmsMonitor) },
        onShowSetupWizard = { viewModel.openFlipperSetupWizard() },
        onDismissSetupWizard = { viewModel.dismissFlipperSetupWizard() },
        onCompleteSetupWizard = { viewModel.completeFlipperSetupWizard() },
        onLearnMore = { viewModel.openFlipperSetupWizard() },
        // UX improvement parameters
        autoReconnectState = flipper.autoReconnectState,
        discoveredDevices = flipper.discoveredDevices,
        recentDevices = flipper.recentDevices,
        isScanningForDevices = flipper.isScanningForDevices,
        connectionRssi = flipper.connectionRssi,
        showDevicePicker = flipper.showDevicePicker,
        // Settings parameters
        flipperSettings = flipperSettings,
        isInstalling = flipperIsInstalling,
        installProgress = flipperInstallProgress,
        // Callbacks
        flipperUiSettings = flipperUiSettings,
        onConnect = { viewModel.showFlipperDevicePicker() },
        onDisconnect = { viewModel.disconnectFlipper() },
        onTogglePause = { viewModel.toggleFlipperPause() },
        onTriggerManualScan = { scanType -> viewModel.triggerFlipperManualScan(scanType) },
        onViewModeChange = { viewModel.setFlipperViewMode(it) },
        onStatusCardExpandedChange = { viewModel.setFlipperStatusCardExpanded(it) },
        onSchedulerCardExpandedChange = { viewModel.setFlipperSchedulerCardExpanded(it) },
        onStatsCardExpandedChange = { viewModel.setFlipperStatsCardExpanded(it) },
        onCapabilitiesCardExpandedChange = { viewModel.setFlipperCapabilitiesCardExpanded(it) },
        onAdvancedCardExpandedChange = { viewModel.setFlipperAdvancedCardExpanded(it) },
        // Device picker callbacks
        onShowDevicePicker = { viewModel.showFlipperDevicePicker() },
        onHideDevicePicker = { viewModel.hideFlipperDevicePicker() },
        onStartDeviceScan = { viewModel.startFlipperDeviceScan() },
        onStopDeviceScan = { viewModel.stopFlipperDeviceScan() },
        onSelectDiscoveredDevice = { viewModel.connectToDiscoveredFlipper(it) },
        onSelectRecentDevice = { viewModel.connectToRecentFlipper(it) },
        onRemoveRecentDevice = { viewModel.removeFlipperFromHistory(it) },
        onCancelAutoReconnect = { viewModel.cancelFlipperAutoReconnect() },
        onConnectUsb = { viewModel.connectFlipperViaUsb() },
        // Settings callbacks
        onInstallFap = { viewModel.installFapToFlipper() },
        onPreferredConnectionChange = { viewModel.setFlipperPreferredConnection(it) },
        onAutoConnectUsbChange = { viewModel.setFlipperAutoConnectUsb(it) },
        onAutoConnectBluetoothChange = { viewModel.setFlipperAutoConnectBluetooth(it) },
        onEnableWifiScanningChange = { viewModel.setFlipperEnableWifiScanning(it) },
        onEnableSubGhzScanningChange = { viewModel.setFlipperEnableSubGhzScanning(it) },
        onEnableBleScanningChange = { viewModel.setFlipperEnableBleScanning(it) },
        onEnableIrScanningChange = { viewModel.setFlipperEnableIrScanning(it) },
        onEnableNfcScanningChange = { viewModel.setFlipperEnableNfcScanning(it) },
        onWipsEnabledChange = { viewModel.setFlipperWipsEnabled(it) },
        onWipsEvilTwinChange = { viewModel.setFlipperWipsEvilTwinDetection(it) },
        onWipsDeauthChange = { viewModel.setFlipperWipsDeauthDetection(it) },
        onWipsKarmaChange = { viewModel.setFlipperWipsKarmaDetection(it) },
        onWipsRogueApChange = { viewModel.setFlipperWipsRogueApDetection(it) },
        onNavigateToActiveProbes = onNavigateToActiveProbes
    )
}

/** Filter bottom sheet; collects the filter slice only while it is open. */
@Composable
internal fun FilterSheetHost(viewModel: MainViewModel, onDismiss: () -> Unit) {
    val filters by viewModel.detectionFilterState.collectAsStateWithLifecycle()
    FilterBottomSheet(
        currentThreatFilter = filters.filterThreatLevel,
        currentTypeFilters = filters.filterDeviceTypes,
        filterMatchAll = filters.filterMatchAll,
        filterProtocols = filters.filterProtocols,
        filterTimeRange = filters.filterTimeRange,
        filterCustomStartTime = filters.filterCustomStartTime,
        filterCustomEndTime = filters.filterCustomEndTime,
        filterSignalStrength = filters.filterSignalStrength,
        filterActiveOnly = filters.filterActiveOnly,
        onThreatFilterChange = { viewModel.setThreatFilter(it) },
        onTypeFilterToggle = { viewModel.toggleDeviceTypeFilter(it) },
        onMatchAllChange = { viewModel.setFilterMatchAll(it) },
        onProtocolToggle = { viewModel.toggleProtocolFilter(it) },
        onTimeRangeChange = { viewModel.setTimeRange(it) },
        onCustomTimeRangeChange = { start, end -> viewModel.setCustomTimeRange(start, end) },
        onSignalStrengthToggle = { viewModel.toggleSignalStrengthFilter(it) },
        onActiveOnlyChange = { viewModel.setActiveOnly(it) },
        onClearFilters = { viewModel.clearFilters() },
        onDismiss = onDismiss
    )
}

/** AI analysis result dialog; radio names come precomputed from the AI slice. */
@Composable
internal fun AiAnalysisResultHost(viewModel: MainViewModel) {
    val ai by viewModel.aiAnalysisState.collectAsStateWithLifecycle()
    ai.analysisResult?.let { result ->
        AiAnalysisResultDialog(
            result = result,
            onDismiss = { viewModel.clearAnalysisResult() },
            literals = ai.radioNames
        )
    }
}
