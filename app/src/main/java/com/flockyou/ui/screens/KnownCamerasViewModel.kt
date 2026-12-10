package com.flockyou.ui.screens

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.data.cameras.KnownCameraDatasetInfo
import com.flockyou.data.cameras.KnownCameraFileStore
import com.flockyou.data.cameras.KnownCameraImportException
import com.flockyou.data.cameras.KnownCameraRepository
import com.flockyou.data.cameras.KnownCameraSettings
import com.flockyou.data.cameras.KnownCameraSettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class KnownCameraImportState(
    val importing: Boolean = false,
    val message: String? = null,
    val isError: Boolean = false
)

/** Settings screen for the imported camera dataset: import, info, clear, toggles. */
@HiltViewModel
class KnownCamerasViewModel @Inject constructor(
    private val repository: KnownCameraRepository,
    private val settingsRepository: KnownCameraSettingsRepository
) : ViewModel() {

    val settings: StateFlow<KnownCameraSettings> = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), KnownCameraSettings())

    val info: StateFlow<KnownCameraDatasetInfo?> = repository.info

    private val _importState = MutableStateFlow(KnownCameraImportState())
    val importState: StateFlow<KnownCameraImportState> = _importState.asStateFlow()

    init {
        viewModelScope.launch { repository.refreshInfo() }
    }

    fun import(uri: Uri, mode: KnownCameraFileStore.ImportMode) {
        if (_importState.value.importing) return
        _importState.value = KnownCameraImportState(importing = true)
        viewModelScope.launch {
            _importState.value = try {
                val result = repository.importFromUri(uri, mode)
                val skipped = if (result.stats.skipped > 0) ", ${result.stats.skipped} entries skipped" else ""
                val duplicates = result.stats.accepted - result.added
                val merged = if (duplicates > 0) ", $duplicates duplicates removed" else ""
                KnownCameraImportState(
                    message = "Imported ${result.added} cameras from ${result.stats.format}$skipped$merged"
                )
            } catch (e: KnownCameraImportException) {
                KnownCameraImportState(message = e.message ?: "Import failed", isError = true)
            }
        }
    }

    fun clear() {
        viewModelScope.launch {
            repository.clear()
            _importState.value = KnownCameraImportState(message = "Camera dataset removed")
        }
    }

    fun dismissMessage() {
        _importState.value = _importState.value.copy(message = null)
    }

    fun setShowOnMap(enabled: Boolean) = viewModelScope.launch { settingsRepository.setShowOnMap(enabled) }

    fun setProximityAlerts(enabled: Boolean) =
        viewModelScope.launch { settingsRepository.setProximityAlertsEnabled(enabled) }

    fun setAlertRadius(meters: Int) = viewModelScope.launch { settingsRepository.setAlertRadiusMeters(meters) }

    fun setAlertForGenericCameras(enabled: Boolean) =
        viewModelScope.launch { settingsRepository.setAlertForGenericCameras(enabled) }

    fun setCorroboration(enabled: Boolean) =
        viewModelScope.launch { settingsRepository.setCorroborationEnabled(enabled) }
}
