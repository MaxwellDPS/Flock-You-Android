package com.flockyou.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.scanner.flipper.FlipperScannerManager
import com.flockyou.scanner.probes.ActiveProbeSettings
import com.flockyou.scanner.probes.ActiveProbeSettingsRepository
import com.flockyou.scanner.probes.ProbeCatalog
import com.flockyou.scanner.probes.ProbeCategory
import com.flockyou.scanner.probes.ProbeDefinition
import com.flockyou.scanner.probes.passive.PassiveProbeEngine
import com.flockyou.scanner.probes.passive.PassiveProbeHit
import com.flockyou.scanner.probes.passive.PassiveProbeSpec
import com.flockyou.scanner.probes.passive.PassiveProbeState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/** Whether a probe category's own toggle is on. Passive probes need this and nothing else. */
fun ActiveProbeSettings.isCategoryEnabled(category: ProbeCategory): Boolean = when (category) {
    ProbeCategory.PUBLIC_SAFETY -> publicSafetyProbesEnabled
    ProbeCategory.INFRASTRUCTURE -> infrastructureProbesEnabled
    ProbeCategory.INDUSTRIAL -> industrialProbesEnabled
    ProbeCategory.PHYSICAL_ACCESS -> physicalAccessProbesEnabled
    ProbeCategory.DIGITAL -> digitalProbesEnabled
}

/** Everything the sheet of one passive probe shows. */
data class PassiveProbeUiState(
    val probe: ProbeDefinition,
    val spec: PassiveProbeSpec,
    val state: PassiveProbeState,
    val hits: List<PassiveProbeHit>,
    /** The probe needs a Flipper and none is ready. */
    val flipperMissing: Boolean,
    val categoryEnabled: Boolean
) {
    /**
     * The probe is open: Stop is offered. A phone probe whose scanner is off counts, because
     * it is still subscribed and starts showing detections once the scanner is switched on.
     */
    val isRunning: Boolean
        get() = state == PassiveProbeState.Starting || state == PassiveProbeState.Listening ||
            state is PassiveProbeState.ScannerOff

    /** Start is offered: not permanently unavailable, category on, Flipper there if needed. */
    val canStart: Boolean
        get() = spec.unavailableReason == null && categoryEnabled && !flipperMissing && !isRunning
}

/** The pieces of [PassiveProbeUiState] that change, for every passive probe. */
data class PassiveProbesSnapshot(
    val states: Map<String, PassiveProbeState> = emptyMap(),
    val hits: Map<String, List<PassiveProbeHit>> = emptyMap(),
    val flipperReady: Boolean = false,
    val settings: ActiveProbeSettings = ActiveProbeSettings()
) {
    fun uiState(probeId: String, engine: PassiveProbeEngine): PassiveProbeUiState? {
        val probe = ProbeCatalog.getById(probeId) ?: return null
        val spec = engine.spec(probeId) ?: return null
        return PassiveProbeUiState(
            probe = probe,
            spec = spec,
            state = states[probeId] ?: PassiveProbeState.Idle,
            hits = hits[probeId].orEmpty(),
            flipperMissing = spec.backend.needsFlipper && !flipperReady,
            categoryEnabled = settings.isCategoryEnabled(probe.category)
        )
    }
}

/**
 * Passive probes: listening only. They need the probe's category toggle but neither the
 * active-probe master toggle nor its authorization, and nothing here transmits.
 */
@HiltViewModel
class PassiveProbesViewModel @Inject constructor(
    private val engine: PassiveProbeEngine,
    settingsRepository: ActiveProbeSettingsRepository,
    flipperScannerManager: FlipperScannerManager
) : ViewModel() {

    val snapshot: StateFlow<PassiveProbesSnapshot> = combine(
        engine.states,
        engine.hits,
        flipperScannerManager.connectionState,
        settingsRepository.settings
    ) { states, hits, connection, settings ->
        PassiveProbesSnapshot(states, hits, connection == FlipperConnectionState.READY, settings)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), PassiveProbesSnapshot())

    fun uiState(probeId: String, snapshot: PassiveProbesSnapshot): PassiveProbeUiState? =
        snapshot.uiState(probeId, engine)

    fun start(probeId: String) {
        // The category toggle is the user's switch for these probes: respect it here too
        if (uiState(probeId, snapshot.value)?.canStart != true) return
        engine.start(probeId)
    }

    fun stop(probeId: String) {
        engine.stop(probeId)
    }

    fun clearHits(probeId: String) = engine.clearHits(probeId)
}
