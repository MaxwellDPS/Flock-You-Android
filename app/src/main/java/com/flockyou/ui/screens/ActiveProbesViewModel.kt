package com.flockyou.ui.screens

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.scanner.flipper.FlipperClient
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.flipper.FlipperProtocol
import com.flockyou.scanner.flipper.FlipperScannerManager
import com.flockyou.scanner.probes.*
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * True when the active-probe consent is missing or has expired, i.e. when the
 * authorisation dialog must be shown again before probes can run. Basing this on
 * the note alone meant the dialog never came back after the 24 h expiry.
 */
internal fun needsProbeReauthorization(settings: ActiveProbeSettings): Boolean =
    !settings.hasGlobalConsent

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
    object Done : ProbeReply()
    data class Refused(val code: Int, val message: String) : ProbeReply()
    object Silence : ProbeReply()
}

/**
 * Whether [message] settles the probe whose command has message type [probeType].
 * Only a ProbeDone naming that probe is success. Error frames with a negative code are the
 * phone's own parse errors (see FlipperProtocol.parseMessage), not a verdict of the Flipper.
 */
internal fun probeReplyFor(probeType: Int, message: FlipperMessage): ProbeReply? = when {
    message is FlipperMessage.ProbeDone && message.probeType == probeType -> ProbeReply.Done
    message is FlipperMessage.Error && message.code >= 0 -> ProbeReply.Refused(message.code, message.message)
    else -> null
}

/** The outcome shown to the user. Nothing but [ProbeReply.Done] is reported as success. */
internal fun probeOutcome(probe: ProbeDefinition, sent: Boolean, reply: ProbeReply): ProbeExecutionState = when {
    !sent -> ProbeExecutionState.Error(probe.id, "Failed to execute ${probe.name}")
    reply is ProbeReply.Done -> ProbeExecutionState.Success(probe.id, probe.name)
    reply is ProbeReply.Refused -> ProbeExecutionState.Error(
        probe.id, probeReplyErrorMessage(probe.name, reply.code, reply.message)
    )
    else -> ProbeExecutionState.Error(
        probe.id,
        "${probe.name}: no confirmation from the Flipper. It may not have run; " +
            "check the connection and that Flock Bridge on the Flipper is up to date."
    )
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

    /**
     * Most recent last-known location (lat, lon) from any provider, or null when there is no
     * permission or no recent fix. Used for the active-probe geofence check, which fails
     * closed on null.
     */
    private fun currentLocation(): Pair<Double, Double>? {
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
                ?.let { it.latitude to it.longitude }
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
        val location = if (currentSettings.hasGeofence) currentLocation() else null
        val result = settingsRepository.isProbeAllowed(
            currentSettings,
            probeId,
            currentLatitude = location?.first,
            currentLongitude = location?.second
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
        if (!isFlipperConnected) {
            viewModelScope.launch { _toastMessage.emit("Flipper Zero not connected") }
            return
        }

        val flipperClient = flipperScannerManager.client
        if (flipperClient == null) {
            viewModelScope.launch { _toastMessage.emit("Flipper client not initialized") }
            return
        }

        // One probe at a time: a second tap while one is in flight is ignored
        if (_probeExecutionState.value is ProbeExecutionState.Executing) {
            viewModelScope.launch { _toastMessage.emit("A probe is already running") }
            return
        }

        resetStateJob?.cancel()
        _probeExecutionState.value = ProbeExecutionState.Executing(probe.id, probe.name)
        val probeSettings = settings.value

        viewModelScope.launch {
            val probeType = probeMessageType(probe.id)
            // Listen before sending, so a fast reply is not missed. The state stays
            // Executing until the Flipper has answered (or the wait runs out), so a second
            // probe cannot be started while this one is still transmitting and a late reply
            // cannot be taken for the next probe's.
            val replyWait = async(start = CoroutineStart.UNDISPATCHED) {
                if (probeType == null) return@async ProbeReply.Silence
                withTimeoutOrNull(PROBE_REPLY_TIMEOUT_MS) {
                    flipperClient.messages.mapNotNull { probeReplyFor(probeType, it) }.first()
                } ?: ProbeReply.Silence
            }
            // The USB/BLE write can block; keep it off the main thread.
            val sent = withContext(Dispatchers.IO) { sendProbe(flipperClient, probe, probeSettings) }
            val reply = if (sent) replyWait.await() else ProbeReply.Silence
            replyWait.cancel()

            val outcome = probeOutcome(probe, sent, reply)
            if (sent && probeSettings.logActiveProbeUsage) {
                // Usage record (same switch as the WiFi presence check): which probe, and
                // what the Flipper said. No target data is involved in these probes.
                Log.w(TAG, "Active probe ${probe.id} requested, result ${outcome::class.simpleName}")
            }
            _probeExecutionState.value = outcome

            // Reset to idle after a delay so the result stays visible to the user
            val showFor = if (outcome is ProbeExecutionState.Error) {
                PROBE_ERROR_DISPLAY_DURATION_MS
            } else {
                PROBE_RESULT_DISPLAY_DURATION_MS
            }
            resetStateJob = viewModelScope.launch {
                kotlinx.coroutines.delay(showFor)
                _probeExecutionState.value = ProbeExecutionState.Idle
            }
        }
    }

    /** Sends the probe's command. Runs on Dispatchers.IO. Returns true if it was written. */
    private fun sendProbe(
        flipperClient: FlipperClient,
        probe: ProbeDefinition,
        probeSettings: ActiveProbeSettings
    ): Boolean {
        return when (probe.id) {
            // Public Safety & Fleet
            "tire_kicker" -> flipperClient.sendTpmsWakeupSignal(probeSettings.maxLfDurationMs)
            "opticom_verifier" -> flipperClient.sendTrafficInfraTest(
                emergencyPriority = true,
                durationMs = probeSettings.maxIrStrobeDurationMs
            )
            "honey_potter" -> flipperClient.sendWifiHoneyPot("NETMOTION")
            "blueforce_handshake" -> flipperClient.sendBleActiveScan(true)

            // Infrastructure
            "zigbee_knocker" -> flipperClient.sendZigbeeBeacon(0)
            "ghost_car" -> flipperClient.sendInductiveLoopPulse(frequencyHz = 40000, durationMs = 500)

            // Physical Access
            "sleep_denial" -> {
                // Requires captured signal data - show message
                _toastMessage.tryEmit("Sleep Denial requires captured signal data")
                false
            }
            "replay_injector" -> {
                _toastMessage.tryEmit("Replay Injector requires captured card data")
                false
            }
            "magspoof" -> {
                _toastMessage.tryEmit("MagSpoof requires track data input")
                false
            }
            "master_key" -> {
                _toastMessage.tryEmit("Master Key requires iButton key data")
                false
            }

            // Digital
            "mousejacker" -> {
                _toastMessage.tryEmit("MouseJacker requires target address and payload")
                false
            }

            else -> {
                Log.w(TAG, "Probe execution not implemented: ${probe.id}")
                _toastMessage.tryEmit("Probe not implemented: ${probe.name}")
                false
            }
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

    suspend fun clearAuthorization() {
        settingsRepository.clearAuthorization()
    }
}

sealed class ProbeExecutionState {
    object Idle : ProbeExecutionState()
    data class Executing(val probeId: String, val probeName: String) : ProbeExecutionState()
    data class Success(val probeId: String, val probeName: String) : ProbeExecutionState()
    data class Error(val probeId: String, val message: String) : ProbeExecutionState()
}
