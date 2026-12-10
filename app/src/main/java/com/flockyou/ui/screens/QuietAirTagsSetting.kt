package com.flockyou.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.ui.components.QuietAirTagsSwitchRow
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Reads and writes [com.flockyou.data.DetectionSettings.quietAirTags]. Its own small
 * ViewModel so the switch can sit on any settings screen with a single call.
 */
@HiltViewModel
class QuietAirTagsViewModel @Inject constructor(
    private val repository: DetectionSettingsRepository
) : ViewModel() {

    val quietAirTags: StateFlow<Boolean> = repository.settings
        .map { it.quietAirTags }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    fun setQuietAirTags(enabled: Boolean) {
        viewModelScope.launch { repository.setQuietAirTagsEnabled(enabled) }
    }
}

/**
 * The "Quiet AirTags" switch with its state attached: the one call a settings screen needs.
 * The stateless row is [QuietAirTagsSwitchRow].
 */
@Composable
fun QuietAirTagsSetting(viewModel: QuietAirTagsViewModel = hiltViewModel()) {
    val quiet by viewModel.quietAirTags.collectAsState()
    QuietAirTagsSwitchRow(checked = quiet, onCheckedChange = viewModel::setQuietAirTags)
}
