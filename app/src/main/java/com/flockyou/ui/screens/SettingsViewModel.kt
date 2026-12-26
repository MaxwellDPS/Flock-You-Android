package com.flockyou.ui.screens

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkManager
import com.flockyou.data.BlePattern
import com.flockyou.data.BroadcastSettings
import com.flockyou.data.BroadcastSettingsRepository
import com.flockyou.data.CellularPattern
import com.flockyou.data.DetectionSettings
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.data.GnssPattern
import com.flockyou.data.NetworkSettings
import com.flockyou.data.NetworkSettingsRepository
import com.flockyou.data.OuiSettings
import com.flockyou.data.OuiSettingsRepository
import com.flockyou.data.PlaceBaselineRepository
import com.flockyou.data.PrivacySettings
import com.flockyou.data.PrivacySettingsRepository
import com.flockyou.data.RetentionPeriod
import com.flockyou.data.RfPattern
import com.flockyou.data.SatellitePattern
import com.flockyou.data.UltrasonicPattern
import com.flockyou.data.WifiPattern
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.data.repository.EphemeralDetectionRepository
import com.flockyou.network.OrbotHelper
import com.flockyou.network.TorAwareHttpClient
import com.flockyou.network.TorConnectionStatus
import com.flockyou.scanner.flipper.FlipperScannerManager
import com.flockyou.service.ScanStatistics
import com.flockyou.service.ScanningServiceConnection
import com.flockyou.worker.DataRetentionWorker
import com.flockyou.worker.OuiUpdateWorker
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * ViewModel for the Settings and Privacy screens.
 *
 * Settings used to build its own MainViewModel, which started every IPC collector of the main
 * screen a second time. This one only holds the settings stores and the few service calls the
 * settings screens need.
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val application: Application,
    val settingsRepository: DetectionSettingsRepository,
    private val ouiSettingsRepository: OuiSettingsRepository,
    private val networkSettingsRepository: NetworkSettingsRepository,
    private val broadcastSettingsRepository: BroadcastSettingsRepository,
    private val privacySettingsRepository: PrivacySettingsRepository,
    private val orbotHelper: OrbotHelper,
    val torAwareHttpClient: TorAwareHttpClient,
    private val workManager: WorkManager,
    private val serviceConnection: ScanningServiceConnection,
    private val repository: DetectionRepository,
    private val ephemeralRepository: EphemeralDetectionRepository,
    private val placeBaselineRepository: PlaceBaselineRepository,
    private val flipperScannerManager: FlipperScannerManager,
    private val ownDeviceRepository: com.flockyou.data.repository.OwnDeviceRepository,
    private val tpmsOwnVehicleRepository: com.flockyou.data.TpmsOwnVehicleRepository,
    private val analysisFeedbackTracker: com.flockyou.ai.AnalysisFeedbackTracker
) : AndroidViewModel(application) {

    // ========== State ==========

    val detectionSettings: StateFlow<DetectionSettings> = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DetectionSettings())

    /** The one app-wide "Advanced mode" switch. */
    val advancedMode: StateFlow<Boolean> = settingsRepository.settings
        .map { it.advancedMode }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val ouiSettings: StateFlow<OuiSettings> = ouiSettingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), OuiSettings())

    private val _isOuiUpdating = MutableStateFlow(false)
    val isOuiUpdating: StateFlow<Boolean> = _isOuiUpdating.asStateFlow()

    val networkSettings: StateFlow<NetworkSettings> = networkSettingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), NetworkSettings())

    val broadcastSettings: StateFlow<BroadcastSettings> = broadcastSettingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), BroadcastSettings())

    val privacySettings: StateFlow<PrivacySettings> = privacySettingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), PrivacySettings())

    private val _isOrbotInstalled = MutableStateFlow(false)
    val isOrbotInstalled: StateFlow<Boolean> = _isOrbotInstalled.asStateFlow()

    private val _isOrbotRunning = MutableStateFlow(false)
    val isOrbotRunning: StateFlow<Boolean> = _isOrbotRunning.asStateFlow()

    private val _torConnectionStatus = MutableStateFlow<TorConnectionStatus?>(null)
    val torConnectionStatus: StateFlow<TorConnectionStatus?> = _torConnectionStatus.asStateFlow()

    private val _isTorTesting = MutableStateFlow(false)
    val isTorTesting: StateFlow<Boolean> = _isTorTesting.asStateFlow()

    /** Service state shown on the settings screen (already process-local StateFlows). */
    val isScanning: StateFlow<Boolean> = serviceConnection.isScanning
    val scanStats: StateFlow<ScanStatistics> = serviceConnection.scanStats
    val liveScanConfig: StateFlow<com.flockyou.service.ScanConfig?> = serviceConnection.liveScanConfig

    /**
     * Remove one learned signature. The scanning service owns the list, so it is asked to, and the
     * saved list is read back: true only once the signature is gone from it.
     */
    suspend fun removeLearnedSignature(signatureId: String): Boolean {
        if (!serviceConnection.removeLearnedSignature(signatureId)) return false
        val store = com.flockyou.detection.handler.LearnedSignatureStore(application)
        return awaitSignatures({ store.load() + sessionLearnedDevices.value }) { saved ->
            saved.none { it.id == signatureId }
        }
    }

    /** Devices learned in ephemeral mode: only in the scanning service's memory, never saved. */
    val sessionLearnedDevices: StateFlow<List<com.flockyou.detection.handler.LearnedSignature>> =
        serviceConnection.serviceFlags.map { it.sessionLearnedDevices }
            .stateIn(viewModelScope, SharingStarted.Eagerly, serviceConnection.serviceFlags.value.sessionLearnedDevices)

    init {
        // Orbot status, refreshed every 5 s like MainViewModel did. Polls only while a screen
        // collects isOrbotInstalled / isOrbotRunning (the Tor section is on screen).
        viewModelScope.launch {
            combine(
                _isOrbotInstalled.subscriptionCount,
                _isOrbotRunning.subscriptionCount
            ) { a, b -> a + b > 0 }
                .distinctUntilChanged()
                .collectLatest { active ->
                    while (active) {
                        refreshOrbotStatus()
                        delay(5000)
                    }
                }
        }
    }

    private suspend fun refreshOrbotStatus() {
        try {
            _isOrbotInstalled.value = orbotHelper.isOrbotInstalled()
            if (_isOrbotInstalled.value) {
                val settings = networkSettingsRepository.settings.first()
                _isOrbotRunning.value = orbotHelper.isOrbotRunning(
                    settings.torProxyHost,
                    settings.torProxyPort
                )
            } else {
                _isOrbotRunning.value = false
            }
        } catch (e: Exception) {
            Log.e("SettingsViewModel", "Error checking Orbot status", e)
        }
    }

    // ========== Advanced mode ==========

    fun setAdvancedMode(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAdvancedMode(enabled) }
    }

    // ========== Detection settings ==========

    /** Toggle global detection types. */
    fun setGlobalDetectionEnabled(
        cellular: Boolean? = null,
        satellite: Boolean? = null,
        ble: Boolean? = null,
        wifi: Boolean? = null,
        gnss: Boolean? = null,
        rf: Boolean? = null,
        ultrasonic: Boolean? = null
    ) {
        viewModelScope.launch {
            settingsRepository.setGlobalDetectionEnabled(cellular, satellite, ble, wifi, gnss, rf, ultrasonic)
        }
    }

    fun toggleCellularPattern(pattern: CellularPattern, enabled: Boolean) {
        viewModelScope.launch { settingsRepository.toggleCellularPattern(pattern, enabled) }
    }

    fun toggleSatellitePattern(pattern: SatellitePattern, enabled: Boolean) {
        viewModelScope.launch { settingsRepository.toggleSatellitePattern(pattern, enabled) }
    }

    fun toggleBlePattern(pattern: BlePattern, enabled: Boolean) {
        viewModelScope.launch { settingsRepository.toggleBlePattern(pattern, enabled) }
    }

    fun toggleWifiPattern(pattern: WifiPattern, enabled: Boolean) {
        viewModelScope.launch { settingsRepository.toggleWifiPattern(pattern, enabled) }
    }

    fun toggleGnssPattern(pattern: GnssPattern, enabled: Boolean) {
        viewModelScope.launch { settingsRepository.toggleGnssPattern(pattern, enabled) }
    }

    fun toggleRfPattern(pattern: RfPattern, enabled: Boolean) {
        viewModelScope.launch { settingsRepository.toggleRfPattern(pattern, enabled) }
    }

    fun toggleUltrasonicPattern(pattern: UltrasonicPattern, enabled: Boolean) {
        viewModelScope.launch { settingsRepository.toggleUltrasonicPattern(pattern, enabled) }
    }

    // ========== Scanning service ==========

    fun updateScanSettings(
        wifiIntervalSeconds: Int,
        bleDurationSeconds: Int,
        enableBle: Boolean,
        enableWifi: Boolean,
        enableCellular: Boolean,
        trackSeenDevices: Boolean
    ) {
        serviceConnection.updateScanSettings(
            wifiIntervalSeconds = wifiIntervalSeconds,
            bleDurationSeconds = bleDurationSeconds,
            enableBle = enableBle,
            enableWifi = enableWifi,
            enableCellular = enableCellular,
            trackSeenDevices = trackSeenDevices
        )
    }

    /**
     * Push the scan timing to the running service, taking the BLE / WiFi / cellular enables from
     * the persisted detection settings (so a screen that only shows timing does not have to
     * collect them). Used by the Background scanning page after a slider is released or the
     * seen-device switch is flipped.
     */
    fun pushScanTiming(
        wifiIntervalSeconds: Int,
        bleDurationSeconds: Int,
        trackSeenDevices: Boolean
    ) {
        viewModelScope.launch {
            val detection = settingsRepository.settings.first()
            serviceConnection.updateScanSettings(
                wifiIntervalSeconds = wifiIntervalSeconds,
                bleDurationSeconds = bleDurationSeconds,
                enableBle = detection.enableBleDetection,
                enableWifi = detection.enableWifiDetection,
                enableCellular = detection.enableCellularDetection,
                trackSeenDevices = trackSeenDevices
            )
        }
    }

    /** Tell the :scanning process to stop itself and cancel its watchdog. */
    fun stopServiceCompletely() = serviceConnection.stopServiceCompletely()

    /** Clear the scanning service's in-memory (ephemeral) detections over IPC. */
    fun clearEphemeralDetections() = serviceConnection.clearEphemeralDetections()

    // ========== OUI database ==========

    // Each setter re-applies the opt-in rule (OuiUpdatePolicy): the periodic job exists only
    // while automatic updates are on. The store is read back because ouiSettings is
    // WhileSubscribed and may still hold defaults.

    fun setOuiAutoUpdate(enabled: Boolean) {
        viewModelScope.launch {
            ouiSettingsRepository.setAutoUpdateEnabled(enabled)
            OuiUpdateWorker.applyAutoUpdateSetting(application, ouiSettingsRepository.settings.first())
        }
    }

    fun setOuiUpdateInterval(hours: Int) {
        viewModelScope.launch {
            ouiSettingsRepository.setUpdateInterval(hours)
            OuiUpdateWorker.applyAutoUpdateSetting(application, ouiSettingsRepository.settings.first())
        }
    }

    fun setOuiWifiOnly(wifiOnly: Boolean) {
        viewModelScope.launch {
            ouiSettingsRepository.setUseWifiOnly(wifiOnly)
            OuiUpdateWorker.applyAutoUpdateSetting(application, ouiSettingsRepository.settings.first())
        }
    }

    fun triggerOuiUpdate() {
        _isOuiUpdating.value = true
        val workId = OuiUpdateWorker.triggerImmediateUpdate(application)
        // first{} ends the collection once the work is finished (or its record is gone)
        viewModelScope.launch {
            try {
                workManager.getWorkInfoByIdFlow(workId).first { workInfo ->
                    workInfo == null || workInfo.state.isFinished
                }
            } finally {
                _isOuiUpdating.value = false
            }
        }
    }

    // ========== Network (Tor) ==========

    fun setUseTorProxy(enabled: Boolean) {
        viewModelScope.launch { networkSettingsRepository.setUseTorProxy(enabled) }
    }

    fun launchOrbot() {
        orbotHelper.launchOrbot()
    }

    fun openOrbotInstallPage() {
        orbotHelper.openOrbotInstallPage()
    }

    fun testTorConnection() {
        viewModelScope.launch {
            _isTorTesting.value = true
            try {
                _torConnectionStatus.value = torAwareHttpClient.testTorConnection()
            } finally {
                _isTorTesting.value = false
            }
        }
    }

    fun clearTorStatus() {
        _torConnectionStatus.value = null
    }

    // ========== Automation broadcasts ==========

    fun setBroadcastEnabled(enabled: Boolean) {
        viewModelScope.launch { broadcastSettingsRepository.setEnabled(enabled) }
    }

    fun setBroadcastOnDetection(enabled: Boolean) {
        viewModelScope.launch { broadcastSettingsRepository.setBroadcastOnDetection(enabled) }
    }

    fun setBroadcastOnCellular(enabled: Boolean) {
        viewModelScope.launch { broadcastSettingsRepository.setBroadcastOnCellular(enabled) }
    }

    fun setBroadcastOnSatellite(enabled: Boolean) {
        viewModelScope.launch { broadcastSettingsRepository.setBroadcastOnSatellite(enabled) }
    }

    fun setBroadcastOnWifi(enabled: Boolean) {
        viewModelScope.launch { broadcastSettingsRepository.setBroadcastOnWifi(enabled) }
    }

    fun setBroadcastOnRf(enabled: Boolean) {
        viewModelScope.launch { broadcastSettingsRepository.setBroadcastOnRf(enabled) }
    }

    fun setBroadcastOnGnss(enabled: Boolean) {
        viewModelScope.launch { broadcastSettingsRepository.setBroadcastOnGnss(enabled) }
    }

    fun setBroadcastOnUltrasonic(enabled: Boolean) {
        viewModelScope.launch { broadcastSettingsRepository.setBroadcastOnUltrasonic(enabled) }
    }

    fun setBroadcastIncludeLocation(enabled: Boolean) {
        viewModelScope.launch { broadcastSettingsRepository.setIncludeLocation(enabled) }
    }

    fun setBroadcastMinThreatLevel(level: String) {
        viewModelScope.launch { broadcastSettingsRepository.setMinThreatLevel(level) }
    }

    /** Saves the single receiving app; returns false if the package name was rejected. */
    suspend fun setBroadcastTargetPackage(packageName: String): Boolean =
        broadcastSettingsRepository.setTargetPackage(packageName)

    // ========== Privacy ==========

    fun setEphemeralMode(enabled: Boolean) {
        viewModelScope.launch {
            privacySettingsRepository.setEphemeralModeEnabled(enabled)
            if (enabled) {
                // Everything the confirmation dialog promises, deleted from here whether or
                // not scanning is running (the scanning service repeats it when it sees the
                // switch). The cell history tables and the joined-network file used to be left
                // to the service, which only deleted them at its next start of scanning.
                val failed = com.flockyou.data.EphemeralStoredDataPurge.purge(application, repository)
                if (failed.isNotEmpty()) {
                    Log.e("SettingsViewModel", "Ephemeral stored-data purge incomplete: $failed")
                }
            } else {
                // The detections live in the scanning service's process, so the clear has to go
                // over IPC; the local call only covers this process's (normally empty) instance.
                ephemeralRepository.clearAll()
                serviceConnection.clearEphemeralDetections()
            }
        }
    }

    fun setRetentionPeriod(period: RetentionPeriod) {
        viewModelScope.launch {
            privacySettingsRepository.setRetentionPeriod(period)
            DataRetentionWorker.schedulePeriodicCleanupHours(application, period.hours)
        }
    }

    fun setStoreLocationWithDetections(enabled: Boolean) {
        viewModelScope.launch { privacySettingsRepository.setStoreLocationWithDetections(enabled) }
    }

    fun setAutoPurgeOnScreenLock(enabled: Boolean) {
        viewModelScope.launch { privacySettingsRepository.setAutoPurgeOnScreenLock(enabled) }
    }

    fun setQuickWipeRequiresConfirmation(required: Boolean) {
        viewModelScope.launch { privacySettingsRepository.setQuickWipeRequiresConfirmation(required) }
    }

    /**
     * "Wipe all data now": deletes all recorded and user-marked data and keeps the settings.
     * What is cleared and what is deliberately kept is listed on [com.flockyou.data.QuickWipe].
     */
    fun performQuickWipe() {
        viewModelScope.launch {
            val failed = com.flockyou.data.QuickWipe.run(
                com.flockyou.data.QuickWipe.steps(
                    // Detections, cell history tables, joined networks, tyre sensor history,
                    // integrity events, export copies: deleted from here, scanning or not
                    clearStoredObservations = {
                        com.flockyou.data.EphemeralStoredDataPurge.purge(application, repository)
                    },
                    // The own-device list holds the user's own MACs/SSIDs
                    clearOwnDevices = { ownDeviceRepository.clear() },
                    // The monitor in this process forgets its sensors and state file as well,
                    // otherwise it writes the history back
                    clearOwnTyreSensors = {
                        flipperScannerManager.tpmsMonitor.clearAll()
                        tpmsOwnVehicleRepository.clear()
                    },
                    // Saved places (coordinates) and their learned baselines
                    clearSavedPlaces = { placeBaselineRepository.clearAll() },
                    // Stored copy; the service's in-memory copy goes over IPC below
                    clearLearnedSignatures = {
                        com.flockyou.detection.handler.LearnedSignatureStore(application).save(emptyList())
                    },
                    clearAnalysisFeedback = { analysisFeedbackTracker.clearAllFeedback() },
                    // Recorded scan captures (debug feature) hold raw scan data as well
                    wipeScanCaptures = { com.flockyou.capture.CaptureControlRepository(application).wipeCaptures() },
                    // WiFi presence check: pending request and pacing marks
                    wipePresenceCheck = { com.flockyou.scanner.probes.ActiveConfirmControlRepository(application).wipe() },
                    // Ephemeral storage (this process and, over IPC, the scanning service's copy)
                    clearEphemeral = {
                        ephemeralRepository.clearAll()
                        serviceConnection.clearEphemeralDetections()
                    },
                    // Service runtime data via IPC
                    clearServiceMemory = {
                        serviceConnection.clearSeenDevices()
                        serviceConnection.clearCellularHistory()
                        serviceConnection.clearSatelliteHistory()
                        serviceConnection.clearErrors()
                        serviceConnection.clearLearnedSignatures()
                        serviceConnection.resetDetectionCount()
                        // WiFi / RF anomaly lists hold SSIDs, BSSIDs and locations and are
                        // not in the database
                        serviceConnection.clearWifiRfAnomalies()
                    }
                )
            )
            if (failed.isNotEmpty()) {
                Log.e("SettingsViewModel", "Wipe all data incomplete: $failed")
            }
        }
    }
}
