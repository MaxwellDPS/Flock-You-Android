package com.flockyou.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.testmode.TestModeConfig
import com.flockyou.testmode.TestModeConfigRepository
import com.flockyou.testmode.TestModeOrchestrator
import dagger.Lazy
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/** Home shows "Test mode active" while test mode is on and "Show test mode banner" is on. Pure. */
internal fun showsTestModeBanner(config: TestModeConfig): Boolean = config.enabled && config.showTestModeBanner

/**
 * Whether Home shows the test mode banner. Reads the stored configuration, so the simulators are
 * created only when test mode is on. After a restart of the app that also resumes the scenario the
 * stored state says is running, instead of leaving "active" with nothing behind it.
 */
@HiltViewModel
class TestModeBannerViewModel @Inject constructor(
    configRepository: TestModeConfigRepository,
    orchestrator: Lazy<TestModeOrchestrator>
) : ViewModel() {

    val visible: StateFlow<Boolean> = configRepository.config
        .onEach { if (it.enabled) orchestrator.get() }
        .map(::showsTestModeBanner)
        .catch { emit(false) }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
}
