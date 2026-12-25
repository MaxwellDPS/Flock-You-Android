package com.flockyou.ui.screens

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.data.ScanSettings
import com.flockyou.data.ScanSettingsRepository
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.privilege.PrivilegeModeDetector
import com.flockyou.service.ScanningServiceConnection
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/** Scan window of privileged (system / OEM) builds: ScannerModeHelper.getRecommendedBleScanDuration. */
internal const val BLE_CONTINUOUS_WINDOW_SECONDS = 60

/** Gap between scans of privileged builds: ScannerModeHelper.getRecommendedBleCooldown. */
internal const val BLE_CONTINUOUS_GAP_SECONDS = 1

/** Default gap between scans of sideload builds (ScanConfig.bleCooldown default). */
internal const val BLE_SIDELOAD_GAP_SECONDS = 4

/**
 * The BLE scan settings the Bluetooth sensor screen shows (read only; editing stays in Settings).
 *
 * @param bleScanDurationSeconds the persisted "BLE scan duration" setting
 * @param continuousScan the privilege mode allows continuous BLE scanning (system / OEM)
 * @param baseWindowSeconds the scan window before the battery / boost multipliers: on privileged
 *   builds the longer of the setting and 60 s (as the scan loop does), else the setting
 * @param baseGapSeconds the gap before the next scan: 1 s on privileged builds, else the 4 s default
 * @param privilegeModeName "Sideload", "System(...)" or "OEM(...)"
 * @param batteryModeName the mode the service scans with now (it follows the battery level and the charger);
 *   the chosen mode, or blank in automatic mode, while the service has not reported one
 * @param scanSettings every persisted scan setting, for the advanced raw-fields fallback
 */
@Immutable
data class BleScanSettingsUi(
    val bleScanDurationSeconds: Int = ScanSettings().bleScanDurationSeconds,
    val enableBleScanning: Boolean = true,
    val continuousScan: Boolean = false,
    val baseWindowSeconds: Int = ScanSettings().bleScanDurationSeconds,
    val baseGapSeconds: Int = BLE_SIDELOAD_GAP_SECONDS,
    val privilegeModeName: String = "Sideload",
    val batteryModeName: String = "",
    val autoBatteryAdaptive: Boolean = true,
    val scanSettings: ScanSettings = ScanSettings()
)

/** Pure: the screen's view of [settings] under [mode]. */
internal fun bleScanSettingsUi(
    settings: ScanSettings,
    mode: PrivilegeMode,
    effectiveBatteryMode: String? = null
): BleScanSettingsUi {
    val continuous = mode.hasContinuousBleScan
    return BleScanSettingsUi(
        bleScanDurationSeconds = settings.bleScanDurationSeconds,
        enableBleScanning = settings.enableBleScanning,
        continuousScan = continuous,
        baseWindowSeconds = if (continuous) {
            maxOf(settings.bleScanDurationSeconds, BLE_CONTINUOUS_WINDOW_SECONDS)
        } else {
            settings.bleScanDurationSeconds
        },
        baseGapSeconds = if (continuous) BLE_CONTINUOUS_GAP_SECONDS else BLE_SIDELOAD_GAP_SECONDS,
        privilegeModeName = mode.toString(),
        batteryModeName = effectiveBatteryMode
            ?: if (settings.autoBatteryAdaptive) "" else settings.getBatteryMode().displayName,
        autoBatteryAdaptive = settings.autoBatteryAdaptive,
        scanSettings = settings
    )
}

/**
 * Read-only BLE scan settings for [BluetoothSensorScreen]. Reads the same multi-process
 * [ScanSettingsRepository] the scanning service reads. Created once per screen, never per row.
 */
@HiltViewModel
class BluetoothSensorSettingsViewModel @Inject constructor(
    scanSettingsRepository: ScanSettingsRepository,
    serviceConnection: ScanningServiceConnection,
    @ApplicationContext context: Context
) : ViewModel() {

    /** Cached after the first detection (MainViewModel detects it at start-up). */
    private val privilegeMode: PrivilegeMode = PrivilegeModeDetector.detect(context)

    private val initial = bleScanSettingsUi(ScanSettings(), privilegeMode)

    /** Everything the screen shows about the BLE scan settings. */
    val bleSettings: StateFlow<BleScanSettingsUi> = combine(
        scanSettingsRepository.settings,
        serviceConnection.batteryState.map { it?.modeName }.distinctUntilChanged()
    ) { settings, batteryMode -> bleScanSettingsUi(settings, privilegeMode, batteryMode) }
        .catch { emit(initial) }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initial)

    /** The persisted "BLE scan duration" setting in seconds. */
    val bleScanDurationSeconds: StateFlow<Int> = scanSettingsRepository.settings
        .map { it.bleScanDurationSeconds }
        .catch { emit(initial.bleScanDurationSeconds) }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initial.bleScanDurationSeconds)

    /** The scan window before battery / boost multipliers, see [BleScanSettingsUi.baseWindowSeconds]. */
    val effectiveBleScanWindowSeconds: StateFlow<Int> = scanSettingsRepository.settings
        .map { bleScanSettingsUi(it, privilegeMode).baseWindowSeconds }
        .catch { emit(initial.baseWindowSeconds) }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initial.baseWindowSeconds)
}
