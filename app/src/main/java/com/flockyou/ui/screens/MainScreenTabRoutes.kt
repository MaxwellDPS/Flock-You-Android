package com.flockyou.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.R
import com.flockyou.data.model.Detection
import com.flockyou.ui.components.LocalOwnDeviceAction
import com.flockyou.ui.components.LocalPlaceBaseline
import com.flockyou.ui.components.OwnDeviceAction
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

// Small routes of the main scaffold. Each collects only the feature slices it shows, so the
// scaffold itself never collects MainUiState.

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
 * @param pagerSettled the pager has settled on this tab; one visit is counted per settled entry
 *   (not per recomposition, and not while merely swiping past).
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

/** Satellite connection banner above the pager, shown on every tab while connected. */
@Composable
internal fun SatelliteBannerHost(viewModel: MainViewModel) {
    val satellite by viewModel.satelliteState.collectAsStateWithLifecycle()
    val state = satellite.satelliteState
    if (state?.isConnected == true) {
        SatelliteConnectionBanner(satelliteState = state)
    }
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

/**
 * The detection detail sheet. Shows the live row ([MainViewModel.observeDetection]), not the
 * snapshot taken when the card was tapped, so notes and service-side updates made while the
 * sheet is open are reflected; falls back to the snapshot once the row is gone.
 */
@Composable
internal fun DetectionDetailHost(
    viewModel: MainViewModel,
    selected: Detection,
    onSelect: (Detection) -> Unit,
    onClose: () -> Unit,
    onNavigateToTrackerLocate: (com.flockyou.locate.LocateTarget) -> Unit
) {
    val context = LocalContext.current
    val liveFlow = remember(selected.id) { viewModel.observeDetection(selected.id) }
    val live by liveFlow.collectAsStateWithLifecycle(initialValue = selected)
    val detection = live ?: selected
    val selectedEnrichedData by viewModel.selectedEnrichedData.collectAsStateWithLifecycle()
    val relatedDetections by viewModel.relatedDetections.collectAsStateWithLifecycle()
    val ownDeviceKeys by viewModel.ownDeviceKeys.collectAsStateWithLifecycle()
    val advancedMode by viewModel.advancedMode.collectAsStateWithLifecycle()
    // Only this detection's place tag, derived from the source state, so list rebuilds (Room
    // emissions, reorders, search keystrokes) do not recompose the sheet and the history
    // list pipeline is not kept subscribed while only the sheet is visible.
    val placeTagFlow = remember(selected.id) {
        viewModel.uiState
            .map { it.placeTags[selected.id] }
            .distinctUntilChanged()
    }
    val placeTag by placeTagFlow.collectAsStateWithLifecycle(
        initialValue = viewModel.uiState.value.placeTags[selected.id]
    )

    // Load related detections when the sheet is shown
    LaunchedEffect(detection.id) {
        viewModel.loadRelatedDetections(detection)
    }

    // "This is mine" / "Not mine" for the action bar; null when the detection cannot be
    // tied to a device or is behavioural (following, evil twin, deauth, spam).
    val ownDeviceAction = if (viewModel.canMarkAsOwnDevice(detection)) {
        val isOwn = viewModel.isOwnDevice(detection, ownDeviceKeys)
        OwnDeviceAction(isOwn) {
            if (isOwn) viewModel.unmarkOwnDevice(detection) else viewModel.markAsOwnDevice(detection)
        }
    } else null

    val close: () -> Unit = {
        viewModel.clearRelatedDetections()
        onClose()
    }

    CompositionLocalProvider(
        LocalOwnDeviceAction provides ownDeviceAction,
        LocalPlaceBaseline provides placeTag
    ) {
        DetectionDetailSheet(
            detection = detection,
            enrichedData = viewModel.getEnrichedData(detection.id)
                ?: selectedEnrichedData?.takeIf { it.first == detection.id }?.second,
            privilegeMode = viewModel.privilegeMode,
            onLocate = com.flockyou.locate.TrackerLocate.targetFor(detection)?.let { target ->
                {
                    close()
                    onNavigateToTrackerLocate(target)
                }
            },
            onDismiss = close,
            onDelete = {
                viewModel.deleteDetection(detection)
                close()
            },
            onMarkSafe = {
                viewModel.markAsFalsePositive(detection)
                close()
            },
            onMarkThreat = {
                viewModel.markAsConfirmedThreat(detection)
                close()
            },
            onShare = {
                val shareText = buildDetectionShareText(detection, context)
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "${context.getString(R.string.share_detection_subject)}: ${detection.deviceType.displayName}")
                    putExtra(Intent.EXTRA_TEXT, shareText)
                }
                context.startActivity(Intent.createChooser(shareIntent, "Share Detection"))
            },
            onNavigate = if (detection.latitude != null && detection.longitude != null) {
                {
                    val geoUri = Uri.parse("geo:${detection.latitude},${detection.longitude}?q=${detection.latitude},${detection.longitude}(${detection.deviceType.displayName})")
                    val mapIntent = Intent(Intent.ACTION_VIEW, geoUri)
                    if (mapIntent.resolveActivity(context.packageManager) != null) {
                        context.startActivity(mapIntent)
                    }
                }
            } else null,
            onAddNote = { note ->
                viewModel.updateUserNote(detection, note)
            },
            onExport = {
                val exportText = buildDetectionExportJson(detection)
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/json"
                    putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.share_detection_export_subject))
                    putExtra(Intent.EXTRA_TEXT, exportText)
                }
                context.startActivity(Intent.createChooser(shareIntent, "Export Detection"))
            },
            advancedMode = advancedMode,
            relatedDetections = relatedDetections,
            onRelatedDetectionClick = { relatedDetection ->
                // Select the clicked related detection
                onSelect(relatedDetection)
                viewModel.onRelatedDetectionSelected(relatedDetection)
            },
            onSeeAllRelatedClick = null
        )
    }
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
