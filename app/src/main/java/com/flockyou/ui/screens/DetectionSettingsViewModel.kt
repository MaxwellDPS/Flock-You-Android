package com.flockyou.ui.screens

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.data.*
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.privilege.PrivilegeModeDetector
import com.flockyou.ui.navigation.ProtectionSensors
import com.flockyou.ui.screens.settings.ScanConfigPusher
import com.flockyou.ui.screens.settings.applySensorEnabled
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class DetectionSettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: DetectionSettingsRepository,
    private val scanConfigPusher: ScanConfigPusher
) : ViewModel() {

    val privilegeMode: PrivilegeMode = PrivilegeModeDetector.detect(context)

    val settings: StateFlow<DetectionSettings> = repository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DetectionSettings())

    /** Set when the ultrasonic switch was refused for lack of microphone consent / permission. */
    val ultrasonicConsentNeeded = MutableStateFlow(false)

    init {
        // Idempotent; also run by the scanning service. Done here too so the screen shows the
        // migrated state even before the service has started once.
        viewModelScope.launch {
            try {
                repository.runMigrations()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("DetectionSettingsVM", "Settings migration failed", e)
            }
        }
    }

    /** Ultrasonic uses the microphone: switching it on needs the Privacy-screen consent. */
    fun requestUltrasonic(enabled: Boolean) {
        viewModelScope.launch {
            if (!repository.requestUltrasonicEnabled(enabled)) ultrasonicConsentNeeded.value = true
        }
    }
    
    fun toggleCellularPattern(pattern: CellularPattern, enabled: Boolean) {
        viewModelScope.launch { repository.toggleCellularPattern(pattern, enabled) }
    }
    
    fun toggleSatellitePattern(pattern: SatellitePattern, enabled: Boolean) {
        viewModelScope.launch { repository.toggleSatellitePattern(pattern, enabled) }
    }
    
    fun toggleBlePattern(pattern: BlePattern, enabled: Boolean) {
        viewModelScope.launch { repository.toggleBlePattern(pattern, enabled) }
    }
    
    fun toggleWifiPattern(pattern: WifiPattern, enabled: Boolean) {
        viewModelScope.launch { repository.toggleWifiPattern(pattern, enabled) }
    }

    fun toggleGnssPattern(pattern: GnssPattern, enabled: Boolean) {
        viewModelScope.launch { repository.toggleGnssPattern(pattern, enabled) }
    }

    fun toggleRfPattern(pattern: RfPattern, enabled: Boolean) {
        viewModelScope.launch { repository.toggleRfPattern(pattern, enabled) }
    }

    fun toggleUltrasonicPattern(pattern: UltrasonicPattern, enabled: Boolean) {
        viewModelScope.launch { repository.toggleUltrasonicPattern(pattern, enabled) }
    }

    fun setGlobalEnabled(
        cellular: Boolean? = null,
        satellite: Boolean? = null,
        ble: Boolean? = null,
        wifi: Boolean? = null,
        gnss: Boolean? = null,
        rf: Boolean? = null,
        ultrasonic: Boolean? = null
    ) {
        viewModelScope.launch {
            repository.setGlobalDetectionEnabled(cellular, satellite, ble, wifi, gnss, rf, ultrasonic)
            // The running service takes BLE / Wi-Fi / cellular enables from the scan config.
            if (ble != null || wifi != null || cellular != null) scanConfigPusher.push()
        }
    }

    /**
     * Switch the sensor with id [sensor] (one of [ProtectionSensors.all]). Ultrasonic goes through
     * the microphone consent check and sets [ultrasonicConsentNeeded] when refused; BLE / Wi-Fi /
     * cellular also push the scan config to the service.
     */
    fun setSensorEnabled(sensor: String, enabled: Boolean) {
        viewModelScope.launch {
            if (!applySensorEnabled(repository, scanConfigPusher, sensor, enabled)) {
                ultrasonicConsentNeeded.value = true
            }
        }
    }

    fun dismissUltrasonicConsent() {
        ultrasonicConsentNeeded.value = false
    }

    /** Wi-Fi monitor mode (OEM builds with the flag only; the Wi-Fi content shows the switch). */
    fun setWifiMonitorFixedMhz(mhz: Int) {
        viewModelScope.launch { repository.setWifiMonitorFixedMhz(mhz) }
    }

    fun setWifiMonitorDwellMs(dwellMs: Int) {
        viewModelScope.launch { repository.setWifiMonitorDwellMs(dwellMs) }
    }

    fun setWifiMonitorModeEnabled(enabled: Boolean) {
        viewModelScope.launch { repository.setWifiMonitorModeEnabled(enabled) }
    }
    
    /** Modem diagnostics (Shannon); the cellular content shows the switch only where it can exist. */
    fun setSatelliteServiceExpected(expected: Boolean) {
        viewModelScope.launch { repository.setSatelliteServiceExpected(expected) }
    }

    fun setShannonDiagnosticsEnabled(enabled: Boolean) {
        viewModelScope.launch { repository.setShannonDiagnosticsEnabled(enabled) }
    }

    fun updateCellularThresholds(thresholds: CellularThresholds) {
        viewModelScope.launch { repository.updateCellularThresholds(thresholds) }
    }

    fun updateSatelliteThresholds(thresholds: SatelliteThresholds) {
        viewModelScope.launch { repository.updateSatelliteThresholds(thresholds) }
    }

    fun updateBleThresholds(thresholds: BleThresholds) {
        viewModelScope.launch { repository.updateBleThresholds(thresholds) }
    }

    fun updateWifiThresholds(thresholds: WifiThresholds) {
        viewModelScope.launch { repository.updateWifiThresholds(thresholds) }
    }

    // Individual cellular threshold updates (prevents race conditions)
    fun updateCellularSignalSpikeThreshold(value: Int) {
        viewModelScope.launch { repository.updateCellularSignalSpikeThreshold(value) }
    }

    fun updateCellularRapidSwitchStationary(value: Int) {
        viewModelScope.launch { repository.updateCellularRapidSwitchStationary(value) }
    }

    fun updateCellularRapidSwitchMoving(value: Int) {
        viewModelScope.launch { repository.updateCellularRapidSwitchMoving(value) }
    }

    fun updateCellularTrustedThreshold(value: Int) {
        viewModelScope.launch { repository.updateCellularTrustedThreshold(value) }
    }

    fun updateCellularAnomalyInterval(value: Long) {
        viewModelScope.launch { repository.updateCellularAnomalyInterval(value) }
    }

    // Individual satellite threshold updates
    fun updateSatelliteUnexpectedThreshold(value: Long) {
        viewModelScope.launch { repository.updateSatelliteUnexpectedThreshold(value) }
    }


    fun updateSatelliteMinTerrestrialSignal(value: Int) {
        viewModelScope.launch { repository.updateSatelliteMinTerrestrialSignal(value) }
    }

    fun updateSatelliteRapidSwitchWindow(value: Long) {
        viewModelScope.launch { repository.updateSatelliteRapidSwitchWindow(value) }
    }

    fun updateSatelliteRapidSwitchCount(value: Int) {
        viewModelScope.launch { repository.updateSatelliteRapidSwitchCount(value) }
    }

    // Individual BLE threshold updates
    fun updateBleMinRssi(value: Int) {
        viewModelScope.launch { repository.updateBleMinRssi(value) }
    }

    fun updateBleProximityRssi(value: Int) {
        viewModelScope.launch { repository.updateBleProximityRssi(value) }
    }

    fun updateBleTrackingDuration(value: Long) {
        viewModelScope.launch { repository.updateBleTrackingDuration(value) }
    }

    fun updateBleTrackingCount(value: Int) {
        viewModelScope.launch { repository.updateBleTrackingCount(value) }
    }

    // Individual WiFi threshold updates
    fun updateWifiMinSignal(value: Int) {
        viewModelScope.launch { repository.updateWifiMinSignal(value) }
    }

    fun updateWifiStrongSignal(value: Int) {
        viewModelScope.launch { repository.updateWifiStrongSignal(value) }
    }

    fun updateWifiTrackingDuration(value: Long) {
        viewModelScope.launch { repository.updateWifiTrackingDuration(value) }
    }

    fun updateWifiTrackingCount(value: Int) {
        viewModelScope.launch { repository.updateWifiTrackingCount(value) }
    }

    fun updateWifiMinTrackingDistance(value: Double) {
        viewModelScope.launch { repository.updateWifiMinTrackingDistance(value) }
    }

    // Individual GNSS threshold updates
    fun updateGnssCn0Deviation(value: Double) {
        viewModelScope.launch { repository.updateGnssCn0Deviation(value) }
    }

    fun updateGnssClockDrift(value: Double) {
        viewModelScope.launch { repository.updateGnssClockDrift(value) }
    }

    fun updateGnssMinSatellites(value: Int) {
        viewModelScope.launch { repository.updateGnssMinSatellites(value) }
    }

    fun updateGnssPositionJump(value: Double) {
        viewModelScope.launch { repository.updateGnssPositionJump(value) }
    }

    // Individual RF threshold updates
    fun updateRfHiddenNetworkThreshold(value: Int) {
        viewModelScope.launch { repository.updateRfHiddenNetworkThreshold(value) }
    }

    fun updateRfJammerDetectionThreshold(value: Int) {
        viewModelScope.launch { repository.updateRfJammerDetectionThreshold(value) }
    }

    // Individual Ultrasonic threshold updates
    fun updateUltrasonicMinAmplitude(value: Double) {
        viewModelScope.launch { repository.updateUltrasonicMinAmplitude(value) }
    }

    fun updateUltrasonicFreqStart(value: Int) {
        viewModelScope.launch { repository.updateUltrasonicFreqStart(value) }
    }

    fun updateUltrasonicFreqEnd(value: Int) {
        viewModelScope.launch { repository.updateUltrasonicFreqEnd(value) }
    }

    fun resetToDefaults() {
        viewModelScope.launch { repository.resetToDefaults() }
    }

    /**
     * Restore only [sensor]'s patterns and thresholds to the built-in defaults; other sensors and
     * the sensor's master switch are left alone. An unknown id does nothing.
     */
    fun resetSensorToDefaults(sensor: String) {
        viewModelScope.launch {
            when (sensor) {
                ProtectionSensors.CELLULAR -> repository.resetCellularToDefaults()
                ProtectionSensors.SATELLITE -> repository.resetSatelliteToDefaults()
                ProtectionSensors.BLE -> repository.resetBleToDefaults()
                ProtectionSensors.WIFI -> repository.resetWifiToDefaults()
                ProtectionSensors.GNSS -> repository.resetGnssToDefaults()
                ProtectionSensors.RF -> repository.resetRfToDefaults()
                ProtectionSensors.ULTRASONIC -> repository.resetUltrasonicToDefaults()
                else -> Unit
            }
        }
    }
}
