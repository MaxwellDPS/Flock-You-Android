package com.flockyou.ui.screens

import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.data.model.DeviceType
import com.flockyou.data.quietedTrackerTypes
import com.flockyou.ui.components.QuietTrackersSwitchRows
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Reads and writes the per-brand quiet switches of [com.flockyou.data.DetectionSettings].
 * Its own small ViewModel so the block can sit on any settings screen with a single call.
 */
@HiltViewModel
class QuietTrackersViewModel @Inject constructor(
    private val repository: DetectionSettingsRepository
) : ViewModel() {

    val quietedTypes: StateFlow<Set<DeviceType>> = repository.settings
        .map { it.quietedTrackerTypes() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    fun setQuiet(type: DeviceType, enabled: Boolean) {
        viewModelScope.launch { repository.setQuietTrackerEnabled(type, enabled) }
    }
}

/**
 * The "Quiet trackers" block with its state attached: the one call a settings screen needs.
 * The stateless block is [QuietTrackersSwitchRows].
 */
@Composable
fun QuietTrackersSetting(viewModel: QuietTrackersViewModel = hiltViewModel()) {
    val quieted by viewModel.quietedTypes.collectAsStateWithLifecycle()
    QuietTrackersSwitchRows(quietedTypes = quieted, onToggle = viewModel::setQuiet)
}
