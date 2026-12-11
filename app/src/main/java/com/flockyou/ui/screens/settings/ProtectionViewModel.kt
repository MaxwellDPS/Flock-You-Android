package com.flockyou.ui.screens.settings

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.data.BleThresholds
import com.flockyou.data.CellularThresholds
import com.flockyou.data.DetectionSettings
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.data.GnssThresholds
import com.flockyou.data.ProtectionPreset
import com.flockyou.data.ScanSettingsRepository
import com.flockyou.data.UltrasonicThresholds
import com.flockyou.data.WifiThresholds
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.privilege.PrivilegeModeDetector
import com.flockyou.service.ScanningServiceConnection
import com.flockyou.ui.components.RawField
import com.flockyou.ui.components.flattenRawFields
import com.flockyou.ui.components.settings.PresetSelectionPolicy
import com.flockyou.ui.navigation.ProtectionSensors
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.roundToInt

/**
 * The primary threshold of a sensor, shown as the "Sensitivity" slider of its Protection row.
 *
 * @param rawKey the [DetectionSettings] field path, shown with [rawValue] in advanced mode
 * @param moreAlertsAtStart true when a lower value alerts more (every primary threshold today is a minimum)
 */
@Immutable
data class SensitivitySpec(
    val value: Int,
    val defaultValue: Int,
    val range: IntRange,
    val moreAlertsAtStart: Boolean,
    val rawKey: String,
    val rawValue: String
)

/** One row of the Protection page's "Sensors" card. */
@Immutable
data class ProtectionSensorRow(
    val summary: SensorSummary,
    val sensitivity: SensitivitySpec?
)

/** Everything the Protection page shows, computed off the main thread. */
@Immutable
data class ProtectionUiState(
    val settings: DetectionSettings,
    val rows: List<ProtectionSensorRow>,
    /** The settings differ from what their stored preset would set (see [PresetSelectionPolicy]). */
    val isCustomized: Boolean,
    /** Every field of [settings], flattened for the advanced-mode RawFieldsSection. */
    val rawFields: List<RawField>
) {
    val currentPreset: ProtectionPreset get() = settings.currentPreset
}

/** Builds the Protection page state from [settings]. Pure, so it can run on any dispatcher and in tests. */
fun protectionUiState(settings: DetectionSettings): ProtectionUiState = ProtectionUiState(
    settings = settings,
    rows = protectionSensorSummaries(settings).map { summary ->
        ProtectionSensorRow(summary, sensitivitySpec(summary.id, settings))
    },
    isCustomized = PresetSelectionPolicy.isCustomized(settings),
    rawFields = flattenRawFields(settings)
)

/**
 * The primary threshold of sensor [id], or null when it has none (Satellite, RF).
 * Ranges match the sliders of the per-sensor page; defaults come from the thresholds data classes.
 */
fun sensitivitySpec(id: String, s: DetectionSettings): SensitivitySpec? = when (id) {
    ProtectionSensors.BLE -> s.bleThresholds.minRssiForAlert.let { v ->
        SensitivitySpec(
            value = v, defaultValue = BleThresholds().minRssiForAlert, range = -100..-50,
            moreAlertsAtStart = true, rawKey = "bleThresholds.minRssiForAlert", rawValue = "$v dBm"
        )
    }
    ProtectionSensors.WIFI -> s.wifiThresholds.minSignalForAlert.let { v ->
        SensitivitySpec(
            value = v, defaultValue = WifiThresholds().minSignalForAlert, range = -90..-50,
            moreAlertsAtStart = true, rawKey = "wifiThresholds.minSignalForAlert", rawValue = "$v dBm"
        )
    }
    ProtectionSensors.CELLULAR -> s.cellularThresholds.signalSpikeThreshold.let { v ->
        SensitivitySpec(
            value = v, defaultValue = CellularThresholds().signalSpikeThreshold, range = 10..50,
            moreAlertsAtStart = true, rawKey = "cellularThresholds.signalSpikeThreshold", rawValue = "$v dBm"
        )
    }
    ProtectionSensors.ULTRASONIC -> s.ultrasonicThresholds.minAmplitude.let { v ->
        SensitivitySpec(
            value = v.roundToInt(), defaultValue = UltrasonicThresholds().minAmplitude.roundToInt(),
            range = -50..-20, moreAlertsAtStart = true,
            rawKey = "ultrasonicThresholds.minAmplitude", rawValue = "$v dB"
        )
    }
    ProtectionSensors.GNSS -> s.gnssThresholds.cn0DeviationThreshold.let { v ->
        SensitivitySpec(
            value = v.roundToInt(), defaultValue = GnssThresholds().cn0DeviationThreshold.roundToInt(),
            range = 5..20, moreAlertsAtStart = true,
            rawKey = "gnssThresholds.cn0DeviationThreshold", rawValue = "$v dB-Hz"
        )
    }
    else -> null
}

/**
 * Pushes the scan config (BLE / Wi-Fi / cellular enables plus the persisted scan timing) to the running
 * scanning service over IPC, as the old Settings screen did after each BLE / Wi-Fi / cellular switch.
 * Reads the persisted values, so it must run after the write it reflects.
 */
class ScanConfigPusher @Inject constructor(
    private val detectionSettingsRepository: DetectionSettingsRepository,
    private val scanSettingsRepository: ScanSettingsRepository,
    private val serviceConnection: ScanningServiceConnection
) {
    suspend fun push() {
        val detection = detectionSettingsRepository.settings.first()
        val scan = scanSettingsRepository.settings.first()
        serviceConnection.updateScanSettings(
            wifiIntervalSeconds = scan.wifiScanIntervalSeconds,
            bleDurationSeconds = scan.bleScanDurationSeconds,
            enableBle = detection.enableBleDetection,
            enableWifi = detection.enableWifiDetection,
            enableCellular = detection.enableCellularDetection,
            trackSeenDevices = scan.trackSeenDevices
        )
    }
}

/**
 * Switches sensor [id] in [repository]. BLE / Wi-Fi / cellular also push the scan config to the service.
 * Returns false when ultrasonic could not be switched on for lack of microphone consent.
 */
internal suspend fun applySensorEnabled(
    repository: DetectionSettingsRepository,
    pusher: ScanConfigPusher,
    id: String,
    enabled: Boolean
): Boolean {
    when (id) {
        // setGlobalDetectionEnabled also writes the scan settings the service obeys (ScanSettingsRepository).
        ProtectionSensors.BLE -> repository.setGlobalDetectionEnabled(ble = enabled)
        ProtectionSensors.WIFI -> repository.setGlobalDetectionEnabled(wifi = enabled)
        ProtectionSensors.CELLULAR -> repository.setGlobalDetectionEnabled(cellular = enabled)
        ProtectionSensors.SATELLITE -> repository.setGlobalDetectionEnabled(satellite = enabled)
        ProtectionSensors.GNSS -> repository.setGlobalDetectionEnabled(gnss = enabled)
        ProtectionSensors.RF -> repository.setGlobalDetectionEnabled(rf = enabled)
        ProtectionSensors.ULTRASONIC -> return repository.requestUltrasonicEnabled(enabled)
        else -> return true
    }
    if (id == ProtectionSensors.BLE || id == ProtectionSensors.WIFI || id == ProtectionSensors.CELLULAR) {
        pusher.push()
    }
    return true
}

/** State and actions of the Protection page. */
@HiltViewModel
class ProtectionViewModel @Inject constructor(
    @ApplicationContext context: Context,
    private val repository: DetectionSettingsRepository,
    private val scanConfigPusher: ScanConfigPusher
) : ViewModel() {

    val privilegeMode: PrivilegeMode = PrivilegeModeDetector.detect(context)

    /** Null until the first settings value has been read (avoids flashing default switches). */
    val uiState: StateFlow<ProtectionUiState?> = repository.settings
        .map { protectionUiState(it) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private val _ultrasonicConsentNeeded = MutableStateFlow(false)

    /** True when switching ultrasonic on was refused for lack of microphone consent / permission. */
    val ultrasonicConsentNeeded: StateFlow<Boolean> = _ultrasonicConsentNeeded.asStateFlow()

    fun dismissUltrasonicConsent() {
        _ultrasonicConsentNeeded.value = false
    }

    /**
     * Applies [preset] (patterns and thresholds, plus the GNSS / RF switches the preset owns). It never changes
     * the BLE / Wi-Fi / cellular master switches, so nothing is pushed to the service's scan config.
     * The caller has already run [PresetSelectionPolicy] (and its confirmation).
     */
    fun applyPreset(preset: ProtectionPreset) {
        launchSafely { repository.applyPreset(preset) }
    }

    /**
     * Restores every detection setting (all sensors, patterns, thresholds, preset) to the built-in defaults,
     * as the old Detection settings page's "Reset all" did, then pushes the resulting scan config.
     */
    fun resetAllToDefaults() {
        launchSafely {
            repository.resetToDefaults()
            scanConfigPusher.push()
        }
    }

    fun setSensorEnabled(id: String, enabled: Boolean) {
        launchSafely {
            if (!applySensorEnabled(repository, scanConfigPusher, id, enabled)) {
                _ultrasonicConsentNeeded.value = true
            }
        }
    }

    /** Persists the primary threshold of sensor [id] (see [sensitivitySpec]). */
    fun setSensitivity(id: String, value: Int) {
        launchSafely {
            when (id) {
                ProtectionSensors.BLE -> repository.updateBleMinRssi(value)
                ProtectionSensors.WIFI -> repository.updateWifiMinSignal(value)
                ProtectionSensors.CELLULAR -> repository.updateCellularSignalSpikeThreshold(value)
                ProtectionSensors.ULTRASONIC -> repository.updateUltrasonicMinAmplitude(value.toDouble())
                ProtectionSensors.GNSS -> repository.updateGnssCn0Deviation(value.toDouble())
                else -> Unit
            }
        }
    }

    private fun launchSafely(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("ProtectionVM", "Protection settings update failed", e)
            }
        }
    }
}
