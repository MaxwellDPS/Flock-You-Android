package com.flockyou.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.data.BatteryAdaptiveMode
import com.flockyou.data.ScanSettings
import com.flockyou.data.ScanSettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Exposes the persisted scan timing settings (WiFi interval, BLE duration, seen-device
 * tracking, BLE/WiFi scan enables) to the Settings screen.
 *
 * The Settings screen used to keep these in local `remember` state seeded with hard-coded
 * defaults, so the sliders never showed the stored values and every toggle pushed those
 * defaults to the running service. The service reads the same repository on start, so
 * values written here survive a service restart.
 */
@HiltViewModel
class ScanTimingSettingsHolder @Inject constructor(
    private val scanSettingsRepository: ScanSettingsRepository
) : ViewModel() {

    val settings: StateFlow<ScanSettings> = scanSettingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, ScanSettings())

    fun setWifiScanInterval(seconds: Int) {
        viewModelScope.launch { scanSettingsRepository.updateWifiScanInterval(seconds) }
    }

    fun setBleScanDuration(seconds: Int) {
        viewModelScope.launch { scanSettingsRepository.updateBleScanDuration(seconds) }
    }

    fun setEnableBle(enabled: Boolean) {
        viewModelScope.launch { scanSettingsRepository.setEnableBle(enabled) }
    }

    fun setEnableWifi(enabled: Boolean) {
        viewModelScope.launch { scanSettingsRepository.setEnableWifi(enabled) }
    }

    fun setTrackSeenDevices(enabled: Boolean) {
        viewModelScope.launch { scanSettingsRepository.setTrackSeenDevices(enabled) }
    }

    /** The service reads the change from the shared store and applies it at once. */
    fun setAutoBatteryAdaptive(enabled: Boolean) {
        viewModelScope.launch { scanSettingsRepository.setAutoBatteryAdaptive(enabled) }
    }

    fun setBatteryAdaptiveMode(mode: BatteryAdaptiveMode) {
        viewModelScope.launch { scanSettingsRepository.setBatteryAdaptiveMode(mode.id) }
    }
}
