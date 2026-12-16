package com.flockyou.ui.screens

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.scanner.flipper.FlipperClient
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.flipper.FlipperProtocol
import com.flockyou.scanner.flipper.FlipperScannerManager
import com.flockyou.scanner.flipper.FlipperProbeOperation
import com.flockyou.scanner.flipper.FlipperProbeOperationTracker
import com.flockyou.scanner.flipper.FlipperProbeProtocol
import com.flockyou.scanner.flipper.FlipperProbeObservation
import com.flockyou.scanner.flipper.FlipperProbeResult
import com.flockyou.scanner.flipper.FlipperProbeResultCode
import com.flockyou.scanner.flipper.FlipperStatusResponse
import com.flockyou.scanner.probes.*
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * True when the active-probe consent is missing or has expired, i.e. when the
 * authorisation dialog must be shown again before probes can run. Basing this on
 * the note alone meant the dialog never came back after the 24 h expiry.
 */
internal fun needsProbeReauthorization(settings: ActiveProbeSettings): Boolean =
    !settings.hasGlobalConsent

private data class TimedLocation(val latitude: Double, val longitude: Double, val timestampMs: Long)

private val ARM_GATE_WORDS = Regex("\\b(arm|armed|disarmed)\\b", RegexOption.IGNORE_CASE)

/**
 * User-facing text for an error frame the Flipper sent in reply to an active probe.
 * Flock Bridge refuses probe TX with a protocol error until active probes are armed
 * on the Flipper itself, so every probe error tells the user how to arm them; an
 * error that names the arm gate gets the short, specific message.
 */
internal fun probeReplyErrorMessage(probeName: String, code: Int, message: String): String {
    return if (ARM_GATE_WORDS.containsMatchIn(message)) {
        "$probeName refused: active probes are not armed on the Flipper. " +
            "Arm active probes in Flock Bridge on the Flipper, then try again."
    } else {
        val detail = message.ifBlank { "error $code" }
        "$probeName refused by the Flipper ($detail). " +
            "If active probes are not armed, arm them in Flock Bridge on the Flipper and try again."
    }
}

/** What the Flipper said about a probe that was sent, or that it said nothing. */
internal sealed class ProbeReply {
    data class Done(val observationCount: Int = 0, val observationsDropped: Boolean = false) : ProbeReply()
    data class Refused(val code: Int, val message: String) : ProbeReply()
    object Cancelled : ProbeReply()
    object Interrupted : ProbeReply()
    object Silence : ProbeReply()
}

/**
 * Whether [message] settles the probe whose command has message type [probeType].
 * Only a ProbeDone naming that probe is success. Error frames with a negative code are the
 * phone's own parse errors (see FlipperProtocol.parseMessage), not a verdict of the Flipper.
 */
internal fun probeReplyFor(probeType: Int, message: FlipperMessage): ProbeReply? = when {
    message is FlipperMessage.ProbeDone && message.probeType == probeType -> ProbeReply.Done()
    message is FlipperMessage.Error && message.code >= 0 -> ProbeReply.Refused(message.code, message.message)
    else -> null
}

/** The outcome shown to the user. Nothing but [ProbeReply.Done] is reported as success. */
internal fun probeOutcome(probe: ProbeDefinition, sent: Boolean, reply: ProbeReply): ProbeExecutionState = when {
    !sent -> ProbeExecutionState.Error(probe.id, "Failed to execute ${probe.name}")
    reply is ProbeReply.Done -> ProbeExecutionState.Success(
        probe.id, probe.name, reply.observationCount, reply.observationsDropped
    )
    reply is ProbeReply.Refused -> ProbeExecutionState.Error(
        probe.id, probeReplyErrorMessage(probe.name, reply.code, reply.message)
    )
    reply is ProbeReply.Cancelled -> ProbeExecutionState.Error(probe.id, "${probe.name} cancelled; completion is not an observed effect.")
    reply is ProbeReply.Interrupted -> ProbeExecutionState.Error(probe.id, "${probe.name} interrupted by a transport/firmware change; not retransmitted automatically.")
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
    @ApplicationContext private val appContext: android.content.Context,
    private val settingsRepository: ActiveProbeSettingsRepository,
    private val flipperScannerManager: FlipperScannerManager
) : ViewModel() {

    companion object {
        private const val TAG = "ActiveProbesViewModel"
        private const val PROBE_RESULT_DISPLAY_DURATION_MS = 3000L
        private const val PROBE_ERROR_DISPLAY_DURATION_MS = 8000L
        // Flock Bridge answers a probe with ProbeDone when its output has finished, or with
        // an error. One command runs for at most FlipperProtocol.MAX_PROBE_AIRTIME_MS on the
        // Flipper, which handles commands one at a time; allow for that plus the link.
        private const val PROBE_REPLY_TIMEOUT_MS = FlipperProtocol.MAX_PROBE_AIRTIME_MS + 4000L
        // A fix older than this is not trusted for the geofence check
        private const val MAX_LOCATION_AGE_MS = 2 * 60 * 1000L
    }

    // Resets the execution state to Idle after the result has been shown
    private var resetStateJob: Job? = null
    private val operationTracker = com.flockyou.scanner.flipper.FlipperProbeOperationTracker()
    @Volatile private var currentOperation: FlipperProbeOperation? = null

    /** One FIFO writer keeps a late cancel behind every request/chunk frame. */
    private sealed interface ProbeWrite {
        val client: FlipperClient
        val generation: Long

        data class Request(
            override val client: FlipperClient,
            override val generation: Long,
            val frames: List<ByteArray>,
            val completion: CompletableDeferred<Boolean>
        ) : ProbeWrite

        data class Cancel(
            override val client: FlipperClient,
            override val generation: Long,
            val frame: ByteArray
        ) : ProbeWrite
    }

    // A single operation contributes one request and at most one cancel. Writes complete or
    // fail back to the operation even when the writer has not started draining the queue yet.
    private val probeWrites = Channel<ProbeWrite>(capacity = 2)

    init {
        viewModelScope.launch(Dispatchers.IO) {
            for (write in probeWrites) {
                when (write) {
                    is ProbeWrite.Request -> {
                        // The generation check and the synchronous write are repeated for every
                        // frame: chunks must not cross onto a peer selected after reconnecting.
                        val sent = write.frames.all { frame ->
                            writeOnCapturedGeneration(write, frame)
                        }
                        write.completion.complete(sent)
                    }
                    is ProbeWrite.Cancel -> writeOnCapturedGeneration(write, write.frame)
                }
            }
        }
    }

    private fun writeOnCapturedGeneration(write: ProbeWrite, frame: ByteArray): Boolean = try {
        write.client.transportGeneration.value == write.generation &&
            write.client.sendRawCommand(frame)
    } catch (e: Exception) {
        Log.w(TAG, "Active probe write failed", e)
        false
    }

    /**
     * Most recent last-known location (lat, lon) from any provider, or null when there is no
     * permission or no recent fix. Used for the active-probe geofence check, which fails
     * closed on null.
     */
    private fun currentLocation(): TimedLocation? {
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
            lm.getProviders(true)
                .mapNotNull { provider ->
                    try {
                        lm.getLastKnownLocation(provider)
                    } catch (e: SecurityException) {
                        null
                    }
                }
                .filter { now - it.time <= MAX_LOCATION_AGE_MS }
                .maxByOrNull { it.time }
                ?.let { TimedLocation(it.latitude, it.longitude, it.time) }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to read current location for geofence check", e)
            null
        }
    }

    val settings: StateFlow<ActiveProbeSettings> = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ActiveProbeSettings())

    private val _probeExecutionState = MutableStateFlow<ProbeExecutionState>(ProbeExecutionState.Idle)
    val probeExecutionState: StateFlow<ProbeExecutionState> = _probeExecutionState.asStateFlow()

    private val _showAuthorizationDialog = MutableStateFlow(false)
    val showAuthorizationDialog: StateFlow<Boolean> = _showAuthorizationDialog.asStateFlow()

    // A transmitting probe waiting for the user's "Send" in the confirmation dialog
    private val _pendingProbeConfirmation = MutableStateFlow<ProbeDefinition?>(null)
    val pendingProbeConfirmation: StateFlow<ProbeDefinition?> = _pendingProbeConfirmation.asStateFlow()

    private val _toastMessage = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val toastMessage: SharedFlow<String> = _toastMessage.asSharedFlow()

    val flipperConnectionState: StateFlow<FlipperConnectionState> = flipperScannerManager.connectionState
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), FlipperConnectionState.DISCONNECTED)
    val flipperStatus: StateFlow<FlipperStatusResponse?> = flipperScannerManager.flipperStatus

    val isFlipperConnected: Boolean
        get() = flipperConnectionState.value == FlipperConnectionState.READY

    // ========================================================================
    // Master Toggle
    // ========================================================================

    suspend fun setActiveProbesEnabled(enabled: Boolean) {
        if (enabled && needsProbeReauthorization(settings.value)) {
            _showAuthorizationDialog.value = true
        } else {
            settingsRepository.setActiveProbesEnabled(enabled)
        }
    }

    /** Re-open the authorisation dialog (e.g. after the authorisation expired). */
    fun requestReauthorization() {
        _showAuthorizationDialog.value = true
    }

    suspend fun setAuthorizationAndEnable(note: String) {
        // Keep an existing geofence when re-authorising
        val current = settings.value
        val geofence = if (current.hasGeofence) {
            ActiveProbeSettingsRepository.GeofenceBounds(
                latMin = current.authorizationLatMin!!,
                latMax = current.authorizationLatMax!!,
                lonMin = current.authorizationLonMin!!,
                lonMax = current.authorizationLonMax!!
            )
        } else {
            null
        }
        settingsRepository.setAuthorizationContext(note, geofence = geofence)
        settingsRepository.setActiveProbesEnabled(true)
        _showAuthorizationDialog.value = false
    }

    fun dismissAuthorizationDialog() {
        _showAuthorizationDialog.value = false
    }

    // ========================================================================
    // Category Toggles
    // ========================================================================

    suspend fun setCategoryEnabled(category: ProbeCategory, enabled: Boolean) {
        settingsRepository.setCategoryEnabled(category, enabled)
    }

    // ========================================================================
    // Probe Execution
    // ========================================================================

    /**
     * A tap on a probe row. A probe that transmits is not sent by that tap: it is checked
     * against the authorization and then shown in a confirmation dialog with its warning;
     * [confirmProbeExecution] sends it (after checking the authorization again).
     */
    fun requestProbeExecution(probeId: String) = requestProbeExecution(probeId, confirmed = false)

    /** "Send" in the confirmation dialog. */
    fun confirmProbeExecution() {
        val probe = _pendingProbeConfirmation.value ?: return
        _pendingProbeConfirmation.value = null
        requestProbeExecution(probe.id, confirmed = true)
    }

    fun dismissProbeConfirmation() {
        _pendingProbeConfirmation.value = null
    }

    private fun requestProbeExecution(probeId: String, confirmed: Boolean) {
        val probe = ProbeCatalog.getById(probeId)
        if (probe == null) {
            viewModelScope.launch { _toastMessage.emit("Unknown probe: $probeId") }
            return
        }

        // The WiFi presence check is not a Flipper probe and has no target here: it runs from
        // a WiFi detection, through the scanning service's own gate (ActiveConfirmController)
        if (probe.id == ProbeCatalog.WIFI_PRESENCE_CHECK.id) {
            viewModelScope.launch { _toastMessage.emit("Open a WiFi detection to check whether its device is present") }
            return
        }

        // Pass the current location so the geofence restriction is actually evaluated
        val currentSettings = settings.value
        val location = if (currentSettings.hasAnyGeofenceData) currentLocation() else null
        val result = settingsRepository.isProbeAllowed(
            currentSettings,
            probeId,
            currentLatitude = location?.latitude,
            currentLongitude = location?.longitude,
            locationTimestampMs = location?.timestampMs
        )
        when (result) {
            is ProbeAllowedResult.Allowed ->
                if (confirmed || probe.type == ProbeType.PASSIVE) {
                    executeProbe(probe)
                } else {
                    _pendingProbeConfirmation.value = probe
                }
            is ProbeAllowedResult.Denied -> {
                viewModelScope.launch { _toastMessage.emit(result.reason) }
                // Consent missing or expired: bring the authorisation dialog back
                if (currentSettings.activeProbesEnabled && needsProbeReauthorization(currentSettings)) {
                    _showAuthorizationDialog.value = true
                }
            }
        }
    }

    private fun executeProbe(probe: ProbeDefinition) {
        val flipperClient = flipperScannerManager.client
        if (!isFlipperConnected || flipperClient == null) {
            viewModelScope.launch { _toastMessage.emit("Flipper Zero not connected") }
            return
        }
        val availability = probeAvailability(probe, isFlipperConnected, flipperClient.status.value)
        if (!availability.enabled) {
            viewModelScope.launch { _toastMessage.emit(availability.reason ?: "Probe unavailable") }
            return
        }
        if (_probeExecutionState.value is ProbeExecutionState.Executing ||
            _probeExecutionState.value is ProbeExecutionState.Cancelling
        ) {
            viewModelScope.launch { _toastMessage.emit("A probe is already running") }
            return
        }

        resetStateJob?.cancel()
        val probeType = probeMessageType(probe.id)
        val status = flipperClient.status.value
        val v2 = probeType != null && supportsCorrelatedProbe(status, probeType)
        operationTracker.advanceGeneration(flipperClient.transportGeneration.value)
        val probeSettings = settings.value
        val plan = planProbeSend(operationTracker, probeType, v2, legacyProbeFrame(probe, probeSettings))
        plan.refusal?.let { refusal ->
            // Not registered, so its reply could not be matched: do not transmit at all
            currentOperation = null
            _probeExecutionState.value = ProbeExecutionState.Error(probe.id, "${probe.name}: $refusal")
            resetStateJob = viewModelScope.launch {
                kotlinx.coroutines.delay(PROBE_ERROR_DISPLAY_DURATION_MS)
                _probeExecutionState.value = ProbeExecutionState.Idle
            }
            return
        }
        val operation = plan.operation
        val frames = plan.frames
        currentOperation = operation
        // Cancellation is exposed only after the request is in the FIFO writer below, so even
        // an immediate cancel cannot overtake the request or any of its chunks.
        _probeExecutionState.value = ProbeExecutionState.Executing(probe.id, probe.name, cancellable = false)

        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            // Registered above, collected before the first write: a fast ACCEPTED or terminal
            // result cannot race the listener. Legacy timeout is unchanged; v2 is 16 seconds.
            val replyWait = async(start = CoroutineStart.UNDISPATCHED) {
                if (operation == null) return@async ProbeReply.Silence
                awaitProbeReply(flipperClient, operation)
            }
            val requestCompletion = CompletableDeferred<Boolean>()
            val queued = if (frames.isEmpty()) {
                requestCompletion.complete(false)
                false
            } else {
                val request = ProbeWrite.Request(
                    flipperClient,
                    operation?.generation ?: flipperClient.transportGeneration.value,
                    frames,
                    requestCompletion
                )
                probeWrites.trySend(request).isSuccess.also { success ->
                    if (!success) requestCompletion.complete(false)
                }
            }
            if (queued && operation?.isV2 == true) {
                _probeExecutionState.value = ProbeExecutionState.Executing(
                    probe.id, probe.name, cancellable = true
                )
            }
            val sent = requestCompletion.await()
            val currentGeneration = flipperClient.transportGeneration.value
            val reply = when {
                sent -> replyWait.await()
                operation != null && currentGeneration != operation.generation -> {
                    // The writer stopped between frames. Do not report a generic send failure
                    // when the peer changed, and clear this generation's correlation state.
                    operationTracker.advanceGeneration(currentGeneration)
                    ProbeReply.Interrupted
                }
                else -> ProbeReply.Silence
            }
            replyWait.cancel()
            if (reply is ProbeReply.Silence) operation?.let(operationTracker::abandon)
            currentOperation = null

            val outcome = probeOutcome(probe, sent, reply)
            if (sent && probeSettings.logActiveProbeUsage) {
                Log.w(TAG, "Active probe ${probe.id} requested, result ${outcome::class.simpleName}")
            }
            _probeExecutionState.value = outcome
            val showFor = if (outcome is ProbeExecutionState.Error) PROBE_ERROR_DISPLAY_DURATION_MS
            else PROBE_RESULT_DISPLAY_DURATION_MS
            resetStateJob = viewModelScope.launch {
                kotlinx.coroutines.delay(showFor)
                _probeExecutionState.value = ProbeExecutionState.Idle
            }
        }
    }

    fun cancelProbeExecution() {
        val operation = currentOperation ?: return
        val client = flipperScannerManager.client ?: return
        if (!operation.isV2 || !operationTracker.markCancelling(operation.opId)) return
        val executing = _probeExecutionState.value as? ProbeExecutionState.Executing
        _probeExecutionState.value = ProbeExecutionState.Cancelling(
            executing?.probeId ?: "", executing?.probeName ?: "Probe", operation.opId
        )
        probeWrites.trySend(
            ProbeWrite.Cancel(client, operation.generation, FlipperProbeProtocol.createCancel(operation.opId))
        )
    }

    private suspend fun awaitProbeReply(
        client: FlipperClient,
        operation: FlipperProbeOperation
    ): ProbeReply = withTimeoutOrNull(
        if (operation.isV2) FlipperProbeProtocol.OPERATION_DEADLINE_MS else PROBE_REPLY_TIMEOUT_MS
    ) {
        val inputs = merge<Any>(
            client.messages.map { it },
            client.transportGeneration.drop(1).map { GenerationChange(it) }
        )
        inputs.mapNotNull { input ->
            val event = when (input) {
                is GenerationChange -> operationTracker.advanceGeneration(input.generation)
                    .firstOrNull { sameOperation(it.operation, operation) }
                is FlipperMessage -> {
                    if (client.transportGeneration.value != operation.generation) {
                        operationTracker.advanceGeneration(client.transportGeneration.value)
                            .firstOrNull { sameOperation(it.operation, operation) }
                    } else operationTracker.accept(input)
                }
                else -> null
            }
            event?.takeIf { sameOperation(it.operation, operation) }?.toProbeReply()
        }.first()
    } ?: ProbeReply.Silence

    private fun sameOperation(a: FlipperProbeOperation, b: FlipperProbeOperation): Boolean =
        a.generation == b.generation && a.opId == b.opId && a.innerType == b.innerType && a.kind == b.kind

    private fun com.flockyou.scanner.flipper.FlipperProbeOperationTracker.Event.toProbeReply(): ProbeReply? = when (this) {
        is com.flockyou.scanner.flipper.FlipperProbeOperationTracker.Event.Accepted -> null
        is com.flockyou.scanner.flipper.FlipperProbeOperationTracker.Event.Observed -> null
        is com.flockyou.scanner.flipper.FlipperProbeOperationTracker.Event.LegacyDone ->
            ProbeReply.Done(operation.observations.size, operation.observationsDropped)
        is com.flockyou.scanner.flipper.FlipperProbeOperationTracker.Event.LegacyRefused ->
            ProbeReply.Refused(error.code, error.message)
        is com.flockyou.scanner.flipper.FlipperProbeOperationTracker.Event.Interrupted -> ProbeReply.Interrupted
        is com.flockyou.scanner.flipper.FlipperProbeOperationTracker.Event.Terminal -> when (result.result) {
            FlipperProbeResultCode.COMPLETED -> ProbeReply.Done(operation.observations.size, operation.observationsDropped)
            FlipperProbeResultCode.REFUSED -> ProbeReply.Refused(result.errorCode, result.detail)
            FlipperProbeResultCode.CANCELLED -> ProbeReply.Cancelled
            FlipperProbeResultCode.TIMEOUT -> ProbeReply.Refused(result.errorCode, "Probe timed out on the Flipper")
            FlipperProbeResultCode.INTERRUPTED -> ProbeReply.Interrupted
            FlipperProbeResultCode.ACCEPTED -> null
        }
    }

    private data class GenerationChange(val generation: Long)

    private fun legacyProbeFrame(probe: ProbeDefinition, probeSettings: ActiveProbeSettings): ByteArray? = when (probe.id) {
        "tire_kicker" -> FlipperProtocol.createLfProbeRequest(probeSettings.maxLfDurationMs)
        "opticom_verifier" -> FlipperProtocol.createIrStrobeRequest(14, probeSettings.maxIrStrobeDurationMs)
        "honey_potter" -> FlipperProtocol.createWifiProbeRequest("NETMOTION")
        "blueforce_handshake" -> FlipperProtocol.createBleActiveScanRequest(true)
        "zigbee_knocker" -> FlipperProtocol.createZigbeeBeaconRequest(0)
        "ghost_car" -> FlipperProtocol.createGpioLoopPulseRequest(40000, 500)
        "sleep_denial" -> null.also { _toastMessage.tryEmit("Sleep Denial requires captured signal data") }
        "replay_injector" -> null.also { _toastMessage.tryEmit("Replay Injector requires captured card data") }
        "magspoof" -> null.also { _toastMessage.tryEmit("MagSpoof requires track data input") }
        "master_key" -> null.also { _toastMessage.tryEmit("Master Key requires iButton key data") }
        "mousejacker" -> null.also { _toastMessage.tryEmit("MouseJacker requires target address and payload") }
        else -> null.also {
            Log.w(TAG, "Probe execution not implemented: ${probe.id}")
            _toastMessage.tryEmit("Probe not implemented: ${probe.name}")
        }
    }

    // ========================================================================
    // Safety Limits
    // ========================================================================

    suspend fun setSafetyLimits(
        maxLfDurationMs: Int? = null,
        maxIrStrobeDurationMs: Int? = null,
        maxReplayCount: Int? = null
    ) {
        settingsRepository.setSafetyLimits(maxLfDurationMs, maxIrStrobeDurationMs, maxReplayCount)
    }

    suspend fun setProbeConsent(probeId: String, granted: Boolean) {
        if (granted) settingsRepository.grantProbeConsent(probeId)
        else settingsRepository.revokeProbeConsent(probeId)
    }

    suspend fun setConsentedProbes(probeIds: Set<String>) = settingsRepository.setConsentedProbes(probeIds)

    suspend fun setAuthorizationGeofence(geofence: ActiveProbeSettingsRepository.GeofenceBounds?) =
        settingsRepository.setAuthorizationGeofence(geofence)

    suspend fun clearAuthorization() {
        settingsRepository.clearAuthorization()
    }
}

sealed class ProbeExecutionState {
    object Idle : ProbeExecutionState()
    data class Executing(
        val probeId: String,
        val probeName: String,
        val cancellable: Boolean = false
    ) : ProbeExecutionState()
    data class Cancelling(val probeId: String, val probeName: String, val operationId: Long?) : ProbeExecutionState()
    data class Success(
        val probeId: String,
        val probeName: String,
        val observationCount: Int = 0,
        val observationsDropped: Boolean = false
    ) : ProbeExecutionState()
    data class Error(val probeId: String, val message: String) : ProbeExecutionState()
}
