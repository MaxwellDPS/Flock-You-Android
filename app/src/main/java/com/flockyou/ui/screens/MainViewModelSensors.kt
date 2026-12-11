package com.flockyou.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewModelScope
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.DetectionSettings
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.data.PrivacySettingsRepository
import com.flockyou.data.model.DetectionProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// Phase 3 sensor screens: the IPC streams they add to MainUiState, and the per-sensor on/off
// switch of the SensorScreen header. The feature slices themselves are in MainFeatureFlows.kt.

/**
 * Collects the sensor streams added in Phase 3 into [MainViewModel._uiState], with the same
 * pattern as the other serviceConnection collectors in MainViewModel's init.
 */
internal fun MainViewModel.startSensorCollectors() {
    // Event timelines of the WiFi, RF and ultrasonic sensors
    viewModelScope.launch {
        combine(
            serviceConnection.rogueWifiEvents,
            serviceConnection.rfEvents,
            serviceConnection.ultrasonicEvents
        ) { wifi, rf, ultrasonic -> Triple(wifi, rf, ultrasonic) }
            .collect { (wifi, rf, ultrasonic) ->
                _uiState.update {
                    it.copy(wifiEvents = wifi, rfEvents = rf, ultrasonicEvents = ultrasonic)
                }
            }
    }

    // Modem side: full cell info report and the Shannon diag streams (OEM only, empty elsewhere)
    viewModelScope.launch {
        combine(
            serviceConnection.cellInfoReport,
            serviceConnection.shannonAnomalies,
            serviceConnection.shannonStatistics
        ) { report, anomalies, statistics -> Triple(report, anomalies, statistics) }
            .collect { (report, anomalies, statistics) ->
                _uiState.update {
                    it.copy(
                        cellInfoReport = report,
                        shannonAnomalies = anomalies,
                        shannonStatistics = statistics
                    )
                }
            }
    }

    viewModelScope.launch {
        serviceConnection.gnssMonitorStatus.collect { status ->
            _uiState.update { it.copy(gnssMonitorStatus = status) }
        }
    }

    // Service flags (microphone refused, Shannon diag status...) for the sensor slices
    viewModelScope.launch {
        serviceConnection.serviceFlags.collect { flags ->
            _uiState.update { it.copy(serviceFlags = flags) }
        }
    }
}

/**
 * Switch one sensor on or off from its screen header. Returns false, and changes nothing, when
 * the switch cannot be applied now: ultrasonic needs the Privacy-screen consent (and the
 * microphone permission) before it can be switched on, and is unavailable when the OEM build
 * left it out. The screen then explains what is missing.
 */
fun MainViewModel.setSensorEnabled(protocol: DetectionProtocol, enabled: Boolean): Boolean =
    sensorSwitches.set(protocol, enabled)

/** Sensor on/off state per protocol, as the scanning service obeys it. Pure. */
internal fun sensorEnabledMap(settings: DetectionSettings): Map<DetectionProtocol, Boolean> = mapOf(
    DetectionProtocol.CELLULAR to settings.enableCellularDetection,
    DetectionProtocol.SATELLITE to settings.enableSatelliteDetection,
    DetectionProtocol.BLUETOOTH_LE to settings.enableBleDetection,
    DetectionProtocol.WIFI to settings.enableWifiDetection,
    DetectionProtocol.GNSS to settings.enableGnssDetection,
    DetectionProtocol.RF to settings.enableRfDetection,
    DetectionProtocol.AUDIO to settings.enableUltrasonicDetection
)

/**
 * Whether ultrasonic detection may be switched on: built in, consent given, microphone granted.
 * Switching it off is always allowed. Pure.
 */
internal fun canEnableUltrasonic(featureEnabled: Boolean, consentAcknowledged: Boolean, micGranted: Boolean): Boolean =
    featureEnabled && consentAcknowledged && micGranted

/**
 * The sensor switches. [enabled] reads the same multi-process DataStores the scanning service
 * reads; [set] writes through [DetectionSettingsRepository.setGlobalDetectionEnabled].
 */
internal class SensorSwitches(
    private val scope: CoroutineScope,
    private val context: Context,
    private val settingsRepository: DetectionSettingsRepository,
    privacySettingsRepository: PrivacySettingsRepository
) {
    val enabled: StateFlow<Map<DetectionProtocol, Boolean>> = settingsRepository.settings
        .map { sensorEnabledMap(it) }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), sensorEnabledMap(DetectionSettings()))

    // Eager so [set] can answer synchronously; until the first read it is false (refuse).
    private val ultrasonicConsent: StateFlow<Boolean> = privacySettingsRepository.settings
        .map { it.ultrasonicConsentAcknowledged }
        .catch { emit(false) }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, false)

    fun set(protocol: DetectionProtocol, on: Boolean): Boolean {
        if (protocol == DetectionProtocol.AUDIO && on) {
            val micGranted = ContextCompat.checkSelfPermission(
                context, Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (!canEnableUltrasonic(OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED, ultrasonicConsent.value, micGranted)) {
                return false
            }
        }
        scope.launch {
            when (protocol) {
                DetectionProtocol.CELLULAR -> settingsRepository.setGlobalDetectionEnabled(cellular = on)
                DetectionProtocol.SATELLITE -> settingsRepository.setGlobalDetectionEnabled(satellite = on)
                DetectionProtocol.BLUETOOTH_LE -> settingsRepository.setGlobalDetectionEnabled(ble = on)
                DetectionProtocol.WIFI -> settingsRepository.setGlobalDetectionEnabled(wifi = on)
                DetectionProtocol.GNSS -> settingsRepository.setGlobalDetectionEnabled(gnss = on)
                DetectionProtocol.RF -> settingsRepository.setGlobalDetectionEnabled(rf = on)
                DetectionProtocol.AUDIO -> settingsRepository.setGlobalDetectionEnabled(ultrasonic = on)
            }
        }
        return true
    }
}
