package com.flockyou.ui.screens

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.data.PrivacySettingsRepository
import com.flockyou.scanner.flipper.*
import com.flockyou.scanner.probes.*
import com.flockyou.scanner.probes.execution.FlipperProbeExecutor
import com.flockyou.scanner.probes.execution.ProbeInputs
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

/** True when global active-probe authorization is missing or expired. */
internal fun needsProbeReauthorization(settings: ActiveProbeSettings): Boolean = !settings.hasGlobalConsent

internal data class TimedLocation(val latitude: Double, val longitude: Double, val timestampMs: Long)

private val ARM_GATE_WORDS = Regex("\\b(arm|armed|disarmed)\\b", RegexOption.IGNORE_CASE)

internal fun probeReplyErrorMessage(probeName: String, code: Int, message: String): String =
    if (ARM_GATE_WORDS.containsMatchIn(message)) {
        "$probeName refused: active probes are not armed on the Flipper. " +
            "Arm active probes in Flock Bridge on the Flipper, then try again."
    } else {
        val detail = message.ifBlank { "error $code" }
        "$probeName refused by the Flipper ($detail). " +
            "If active probes are not armed, arm them in Flock Bridge on the Flipper and try again."
    }

/** Legacy outcome helpers retained for old-peer behavior and pure result tests. */
internal sealed class ProbeReply {
    data class Done(val observationCount: Int = 0, val observationsDropped: Boolean = false) : ProbeReply()
    data class Refused(val code: Int, val message: String) : ProbeReply()
    object Cancelled : ProbeReply()
    object Interrupted : ProbeReply()
    object Silence : ProbeReply()
}

internal fun probeReplyFor(probeType: Int, message: FlipperMessage): ProbeReply? = when {
    message is FlipperMessage.ProbeDone && message.probeType == probeType -> ProbeReply.Done()
    message is FlipperMessage.Error && message.code >= 0 -> ProbeReply.Refused(message.code, message.message)
    else -> null
}

internal fun probeOutcome(probe: ProbeDefinition, sent: Boolean, reply: ProbeReply): ProbeExecutionState = when {
    !sent -> ProbeExecutionState.Error(probe.id, "Failed to execute ${probe.name}")
    reply is ProbeReply.Done -> ProbeExecutionState.Success(
        probe.id, probe.name, reply.observationCount, reply.observationsDropped
    )
    reply is ProbeReply.Refused -> ProbeExecutionState.Error(
        probe.id, probeReplyErrorMessage(probe.name, reply.code, reply.message)
    )
    reply is ProbeReply.Cancelled -> ProbeExecutionState.Error(
        probe.id, "${probe.name} cancelled; completion is not an observed effect."
    )
    reply is ProbeReply.Interrupted -> ProbeExecutionState.Error(
        probe.id, "${probe.name} interrupted by a transport/firmware change; not retransmitted automatically."
    )
    else -> ProbeExecutionState.Error(
        probe.id,
        "${probe.name}: no confirmation from the Flipper. It may not have run; " +
            "check the connection and that Flock Bridge on the Flipper is up to date."
    )
}

/**
 * What to write for one probe run. [frames] is empty whenever nothing may be sent; a
 * non-empty [frames] always comes with the [operation] that will match its reply.
 */
internal class ProbeSendPlan(
    val operation: FlipperProbeOperation?,
    val frames: List<ByteArray>,
    /** Why nothing is sent although the probe has a frame; null otherwise. */
    val refusal: String? = null
)

/** Said when a probe is not sent because the reply to an earlier one is still outstanding. */
internal const val PROBE_NOT_SENT_STILL_WAITING =
    "Not sent: the Flipper has not answered an earlier probe yet, so a reply to this one " +
        "could not be told apart from that one's. Nothing was transmitted. Try again in a few seconds."

/**
 * Registers the run with [tracker] and builds its frames. A probe is written only when its
 * reply can be matched: if the tracker refuses to register it (an earlier run of the same
 * kind is still outstanding), NOTHING is sent. Before, the frame was written anyway and the
 * user was told "no confirmation", so a probe could transmit while the UI said it may not
 * have.
 */
internal fun planProbeSend(
    tracker: FlipperProbeOperationTracker,
    probeType: Int?,
    correlated: Boolean,
    legacyFrame: ByteArray?,
    nextOperationId: (excluding: Long?) -> Long = FlipperProbeProtocol::nextOperationId
): ProbeSendPlan {
    // No command for this probe in the app: nothing to send, nothing to register
    if (probeType == null || legacyFrame == null) return ProbeSendPlan(null, emptyList())
    val operation = if (correlated) {
        val excluded = tracker.outstanding.firstOrNull { it.isV2 }?.opId
        tracker.registerV2(nextOperationId(excluded), probeType)
    } else {
        tracker.registerLegacy(probeType)
    } ?: return ProbeSendPlan(null, emptyList(), PROBE_NOT_SENT_STILL_WAITING)
    val frames = if (operation.isV2) {
        FlipperProbeProtocol.createRequestFrames(operation.opId, legacyFrame)
    } else {
        listOf(legacyFrame)
    }
    return ProbeSendPlan(operation, frames)
}

/** Message type of the command each app-runnable probe sends; null = the app cannot run it. */
internal fun probeMessageType(probeId: String): Int? = when (probeId) {
    "tire_kicker" -> FlipperProtocol.MSG_LF_PROBE_TX
    "opticom_verifier" -> FlipperProtocol.MSG_IR_STROBE_TX
    "honey_potter" -> FlipperProtocol.MSG_WIFI_PROBE_TX
    "blueforce_handshake" -> FlipperProtocol.MSG_BLE_ACTIVE_SCAN
    "zigbee_knocker" -> FlipperProtocol.MSG_ZIGBEE_BEACON_TX
    "ghost_car" -> FlipperProtocol.MSG_GPIO_PULSE_TX
    else -> null
}

@HiltViewModel
class ActiveProbesViewModel @Inject constructor(
    @ApplicationContext internal val appContext: android.content.Context,
    internal val settingsRepository: ActiveProbeSettingsRepository,
    internal val flipperScannerManager: FlipperScannerManager,
    internal val flipperProbeExecutor: FlipperProbeExecutor,
    internal val activeProbeCoordinator: ActiveProbesCoordinator,
    internal val privacySettingsRepository: PrivacySettingsRepository
) : ViewModel() {
    companion object {
        private const val MAX_LOCATION_AGE_MS = 2 * 60 * 1000L
        private const val PROBE_RESULT_DISPLAY_DURATION_MS = 3000L
        private const val PROBE_ERROR_DISPLAY_DURATION_MS = 8000L
        private const val TAG = "ActiveProbesViewModel"
    }

    val settings: StateFlow<ActiveProbeSettings> = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ActiveProbeSettings())

    internal val visibleExecutionState = MutableStateFlow<ProbeExecutionState>(ProbeExecutionState.Idle)
    val probeExecutionState: StateFlow<ProbeExecutionState> = visibleExecutionState.asStateFlow()

    /** Independent run-keyed UI state; no single global Executing claim hides another resource. */
    internal val executionStates = MutableStateFlow<Map<String, ProbeExecutionState>>(emptyMap())
    val probeExecutionStates: StateFlow<Map<String, ProbeExecutionState>> = executionStates.asStateFlow()
    internal val runIdsByProbe = ConcurrentHashMap<String, String>()
    internal val resetStateJobs = ConcurrentHashMap<String, Job>()
    @Volatile internal var lastRunId: String? = null

    private val _showAuthorizationDialog = MutableStateFlow(false)
    val showAuthorizationDialog: StateFlow<Boolean> = _showAuthorizationDialog.asStateFlow()
    private val _pendingProbeConfirmation = MutableStateFlow<ProbeDefinition?>(null)
    val pendingProbeConfirmation: StateFlow<ProbeDefinition?> = _pendingProbeConfirmation.asStateFlow()
    @Volatile private var pendingProbeInputs: ProbeInputs? = null

    internal val toast = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val toastMessage: SharedFlow<String> = toast.asSharedFlow()

    val flipperConnectionState: StateFlow<FlipperConnectionState> = flipperScannerManager.connectionState
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), FlipperConnectionState.DISCONNECTED)
    val flipperStatus: StateFlow<FlipperStatusResponse?> = flipperScannerManager.flipperStatus
    val isFlipperConnected: Boolean get() = flipperConnectionState.value == FlipperConnectionState.READY

    internal fun currentLocation(): TimedLocation? {
        val fine = androidx.core.content.ContextCompat.checkSelfPermission(
            appContext, android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val coarse = androidx.core.content.ContextCompat.checkSelfPermission(
            appContext, android.Manifest.permission.ACCESS_COARSE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) return null
        return try {
            val lm = appContext.getSystemService(android.content.Context.LOCATION_SERVICE)
                as? android.location.LocationManager ?: return null
            val now = System.currentTimeMillis()
            lm.getProviders(true).mapNotNull { provider ->
                try { lm.getLastKnownLocation(provider) } catch (_: SecurityException) { null }
            }.filter { now - it.time <= MAX_LOCATION_AGE_MS }.maxByOrNull { it.time }
                ?.let { TimedLocation(it.latitude, it.longitude, it.time) }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to read current location for geofence check", e)
            null
        }
    }

    suspend fun setActiveProbesEnabled(enabled: Boolean) {
        if (enabled && needsProbeReauthorization(settings.value)) _showAuthorizationDialog.value = true
        else settingsRepository.setActiveProbesEnabled(enabled)
    }

    fun requestReauthorization() { _showAuthorizationDialog.value = true }

    suspend fun setAuthorizationAndEnable(note: String) {
        val current = settings.value
        val geofence = if (current.hasGeofence) {
            ActiveProbeSettingsRepository.GeofenceBounds(
                current.authorizationLatMin!!, current.authorizationLatMax!!,
                current.authorizationLonMin!!, current.authorizationLonMax!!
            )
        } else null
        settingsRepository.setAuthorizationContext(note, geofence = geofence)
        settingsRepository.setActiveProbesEnabled(true)
        _showAuthorizationDialog.value = false
    }

    fun dismissAuthorizationDialog() { _showAuthorizationDialog.value = false }
    suspend fun setCategoryEnabled(category: ProbeCategory, enabled: Boolean) =
        settingsRepository.setCategoryEnabled(category, enabled)

    /** Typed inputs are optional for the existing UI; typed Tire callers never get empty/default commands. */
    fun requestProbeExecution(probeId: String, inputs: ProbeInputs? = null) =
        requestProbeExecution(probeId, inputs, confirmed = false)

    fun confirmProbeExecution() {
        val probe = _pendingProbeConfirmation.value ?: return
        val inputs = pendingProbeInputs ?: defaultProbeInputs(probe, settings.value).getOrNull() ?: return
        _pendingProbeConfirmation.value = null
        pendingProbeInputs = null
        requestProbeExecution(probe.id, inputs, confirmed = true)
    }

    fun dismissProbeConfirmation() {
        _pendingProbeConfirmation.value = null
        pendingProbeInputs = null
    }

    private fun requestProbeExecution(probeId: String, inputs: ProbeInputs?, confirmed: Boolean) {
        val probe = ProbeCatalog.getById(probeId)
        if (probe == null) {
            viewModelScope.launch { toast.emit("Unknown probe: $probeId") }
            return
        }
        if (probe.id == ProbeCatalog.WIFI_PRESENCE_CHECK.id) {
            viewModelScope.launch { toast.emit("Open a WiFi detection to check whether its device is present") }
            return
        }
        val currentSettings = settings.value
        val typed = try {
            (inputs ?: defaultProbeInputs(probe, currentSettings).getOrThrow()).also {
                require(it.probeId == probe.id) { "Typed inputs belong to ${it.probeId}, not ${probe.id}" }
            }
        } catch (failure: IllegalArgumentException) {
            viewModelScope.launch { toast.emit(failure.message ?: "Invalid probe inputs") }
            return
        }
        val location = if (currentSettings.hasAnyGeofenceData) currentLocation() else null
        when (val result = settingsRepository.isProbeAllowed(
            currentSettings, probeId, currentLatitude = location?.latitude,
            currentLongitude = location?.longitude, locationTimestampMs = location?.timestampMs
        )) {
            is ProbeAllowedResult.Allowed -> if (confirmed || probe.type == ProbeType.PASSIVE) {
                executeProbe(probe, typed)
            } else {
                pendingProbeInputs = typed
                _pendingProbeConfirmation.value = probe
            }
            is ProbeAllowedResult.Denied -> {
                viewModelScope.launch { toast.emit(result.reason) }
                if (currentSettings.activeProbesEnabled && needsProbeReauthorization(currentSettings)) {
                    _showAuthorizationDialog.value = true
                }
            }
        }
    }

    private fun executeProbe(probe: ProbeDefinition, inputs: ProbeInputs) {
        viewModelScope.launch { executeProbeThroughCoordinator(probe, inputs) }
    }

    /** Existing UI cancels the latest run; history/detail can address a run UUID explicitly. */
    fun cancelProbeExecution(runId: String? = null) {
        val id = runId ?: lastRunId ?: return
        viewModelScope.launch {
            if (activeProbeCoordinator.coordinator.cancel(id)) {
                val previous = executionStates.value[id] as? ProbeExecutionState.Executing
                previous?.let {
                    recordExecutionState(id, ProbeExecutionState.Cancelling(
                        it.probeId, it.probeName,
                        (activeProbeCoordinator.coordinator.activeRuns.value[id]?.wireOperationId), id
                    ))
                }
            }
        }
    }

    internal fun recordExecutionState(runId: String, state: ProbeExecutionState) {
        executionStates.value = executionStates.value + (runId to state)
        visibleExecutionState.value = state
        lastRunId = runId
        if (state !is ProbeExecutionState.Executing && state !is ProbeExecutionState.Cancelling) {
            resetStateJobs[runId]?.cancel()
            resetStateJobs[runId] = viewModelScope.launch {
                kotlinx.coroutines.delay(
                    if (state is ProbeExecutionState.Error) PROBE_ERROR_DISPLAY_DURATION_MS
                    else PROBE_RESULT_DISPLAY_DURATION_MS
                )
                executionStates.update { it - runId }
                if (visibleExecutionState.value == state) visibleExecutionState.value = ProbeExecutionState.Idle
                resetStateJobs.remove(runId)
            }
        }
    }

    suspend fun setSafetyLimits(
        maxLfDurationMs: Int? = null,
        maxIrStrobeDurationMs: Int? = null,
        maxReplayCount: Int? = null
    ) = settingsRepository.setSafetyLimits(maxLfDurationMs, maxIrStrobeDurationMs, maxReplayCount)

    suspend fun setProbeConsent(probeId: String, granted: Boolean) {
        if (granted) settingsRepository.grantProbeConsent(probeId)
        else settingsRepository.revokeProbeConsent(probeId)
    }

    suspend fun setConsentedProbes(probeIds: Set<String>) = settingsRepository.setConsentedProbes(probeIds)
    suspend fun setAuthorizationGeofence(geofence: ActiveProbeSettingsRepository.GeofenceBounds?) =
        settingsRepository.setAuthorizationGeofence(geofence)
    suspend fun clearAuthorization() = settingsRepository.clearAuthorization()
}

sealed class ProbeExecutionState {
    object Idle : ProbeExecutionState()
    data class Executing(
        val probeId: String,
        val probeName: String,
        val cancellable: Boolean = false,
        val runId: String? = null
    ) : ProbeExecutionState()
    data class Cancelling(
        val probeId: String,
        val probeName: String,
        val operationId: Long?,
        val runId: String? = null
    ) : ProbeExecutionState()
    data class Success(
        val probeId: String,
        val probeName: String,
        val observationCount: Int = 0,
        val observationsDropped: Boolean = false,
        val runId: String? = null,
        val transmitted: Boolean = false,
        val completionAck: Boolean = false,
        val effectObserved: Boolean = false,
        val operatorConfirmed: Boolean = false
    ) : ProbeExecutionState()
    data class Error(val probeId: String, val message: String, val runId: String? = null) : ProbeExecutionState()
}
