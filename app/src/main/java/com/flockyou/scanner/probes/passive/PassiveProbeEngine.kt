package com.flockyou.scanner.probes.passive

import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.flipper.FlipperPassiveStatus
import com.flockyou.scanner.flipper.FlipperProtocol
import com.flockyou.scanner.flipper.PassiveStatusCode
import com.flockyou.scanner.flipper.SubGhzProbeType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Runs the passive probes (UI process, in memory only).
 *
 * A Flipper-backed probe is started by sending its config message and waiting for the
 * Flipper's [FlipperMessage.PassiveStatus]; while it is [PassiveProbeState.Listening] every
 * message from the Flipper goes through its analyzer and the hits are kept, newest first, in
 * a ring of [MAX_HITS_PER_PROBE]. Nothing here transmits, and nothing needs the active-probe
 * arm.
 *
 * - One Sub-GHz probe at a time (one radio): starting another stops the first.
 * - When the Flipper disconnects every Flipper-backed probe goes back to Idle. The Flipper is
 *   not told, so on every (re)connect a Sub-GHz stop is sent to clear a profile left behind.
 * - Phone-detection probes start nothing; they mirror [PhoneDetectionHitSource].
 */
@Singleton
class PassiveProbeEngine internal constructor(
    private val link: PassiveProbeLink,
    private val phoneSource: PhoneDetectionHitSource,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val clock: () -> Long,
    private val confirmTimeoutMs: Long,
    specs: List<PassiveProbeSpec>
) {
    @Inject
    constructor(link: PassiveProbeLink, phoneSource: PhoneDetectionHitSource) : this(
        link = link,
        phoneSource = phoneSource,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        ioDispatcher = Dispatchers.IO,
        clock = System::currentTimeMillis,
        confirmTimeoutMs = CONFIRM_TIMEOUT_MS,
        specs = PassiveProbeRegistry.specs
    )

    private val specsById: Map<String, PassiveProbeSpec> = specs.associateBy { it.probeId }

    private val _states = MutableStateFlow(specsById.mapValues { initialState(it.value) })
    val states: StateFlow<Map<String, PassiveProbeState>> = _states.asStateFlow()

    private val _hits = MutableStateFlow<Map<String, List<PassiveProbeHit>>>(emptyMap())

    /** Hits per probe, newest first, at most [MAX_HITS_PER_PROBE] each. */
    val hits: StateFlow<Map<String, List<PassiveProbeHit>>> = _hits.asStateFlow()

    private class Pending(val reply: CompletableDeferred<FlipperPassiveStatus?>)

    /** Guards everything below and serialises the analyzers. */
    private val mutex = Mutex()
    private val pending = HashMap<String, Pending>()
    private val analyzers = HashMap<String, PassiveProbeAnalyzer>()
    private val phoneJobs = HashMap<String, Job>()
    private var connected = false

    init {
        scope.launch {
            link.messages.collect { message -> mutex.withLock { onMessage(message) } }
        }
        scope.launch {
            link.connected.distinctUntilChanged().collect { isConnected -> onConnectionChanged(isConnected) }
        }
    }

    fun spec(probeId: String): PassiveProbeSpec? = specsById[probeId]

    /**
     * Start listening. Returns at once; follow [states]. Does nothing for an unknown probe,
     * a permanently unavailable one, or one already starting or listening.
     */
    fun start(probeId: String): Job = scope.launch {
        val spec = specsById[probeId] ?: return@launch
        if (spec.unavailableReason != null) return@launch
        when (spec.backend) {
            PassiveProbeBackend.NONE -> Unit
            PassiveProbeBackend.PHONE_DETECTIONS -> startPhone(spec)
            else -> startFlipper(spec)
        }
    }

    /** Stop listening (or clear an error). The hits are kept; see [clearHits]. */
    fun stop(probeId: String): Job = scope.launch {
        val spec = specsById[probeId] ?: return@launch
        if (spec.unavailableReason != null) return@launch
        val stopFrame = mutex.withLock {
            phoneJobs.remove(probeId)?.cancel()
            val wasActive = isActive(probeId)
            deactivate(probeId)
            setState(probeId, PassiveProbeState.Idle)
            if (wasActive && connected && spec.backend.needsFlipper) configFrame(spec, enable = false) else null
        }
        if (stopFrame != null) withContext(ioDispatcher) { link.send(stopFrame) }
    }

    fun clearHits(probeId: String) {
        _hits.update { it - probeId }
    }

    // ---- Flipper-backed probes ----

    private suspend fun startFlipper(spec: PassiveProbeSpec) {
        val probeId = spec.probeId
        val frame = configFrame(spec, enable = true) ?: return
        val mine = Pending(CompletableDeferred())
        val proceed = mutex.withLock {
            if (isActive(probeId)) return@withLock false
            if (!connected) {
                setState(probeId, PassiveProbeState.Error(NO_FLIPPER))
                return@withLock false
            }
            if (spec.backend == PassiveProbeBackend.FLIPPER_SUBGHZ) {
                // One radio: the new profile replaces the old one on the Flipper as well
                specsById.values
                    .filter { it.backend == PassiveProbeBackend.FLIPPER_SUBGHZ && it.probeId != probeId }
                    .filter { isActive(it.probeId) }
                    .forEach {
                        deactivate(it.probeId)
                        setState(it.probeId, PassiveProbeState.Idle)
                    }
            }
            analyzers[probeId] = spec.analyzerFactory().also { it.reset() }
            pending[probeId] = mine
            setState(probeId, PassiveProbeState.Starting)
            true
        }
        if (!proceed) return

        val sent = withContext(ioDispatcher) { link.send(frame) }
        val reply = if (sent) withTimeoutOrNull(confirmTimeoutMs) { mine.reply.await() } else null

        mutex.withLock {
            if (pending[probeId] !== mine) return@withLock // stopped or superseded meanwhile
            pending.remove(probeId)
            val state = when {
                !sent -> PassiveProbeState.Error(SEND_FAILED)
                reply == null -> PassiveProbeState.Error(NO_CONFIRMATION)
                else -> stateFor(spec, reply)
            }
            if (state != PassiveProbeState.Listening) analyzers.remove(probeId)
            setState(probeId, state)
        }
    }

    /** The config message that starts or stops [spec]'s listener; null for non-Flipper probes. */
    private fun configFrame(spec: PassiveProbeSpec, enable: Boolean): ByteArray? = when (spec.backend) {
        PassiveProbeBackend.FLIPPER_SUBGHZ -> {
            val type = spec.subGhzProbeType
            when {
                !enable -> FlipperProtocol.createSubGhzConfigRequest(SubGhzProbeType.STOP)
                type == null || !SubGhzProbeType.isValid(type) || type == SubGhzProbeType.STOP -> null
                else -> FlipperProtocol.createSubGhzConfigRequest(type, spec.subGhzFrequencyHz)
            }
        }
        PassiveProbeBackend.FLIPPER_IR -> FlipperProtocol.createIrConfigRequest(enable)
        PassiveProbeBackend.EXT_NRF24 -> FlipperProtocol.createNrf24ConfigRequest(enable)
        PassiveProbeBackend.FLIPPER_GPIO -> FlipperProtocol.createGpioLoopMeasureRequest(enable)
        PassiveProbeBackend.FLIPPER_NFC -> FlipperProtocol.createNfcVConfigRequest(enable)
        PassiveProbeBackend.PHONE_DETECTIONS, PassiveProbeBackend.NONE -> null
    }

    private fun configMessageType(backend: PassiveProbeBackend): Int? = when (backend) {
        PassiveProbeBackend.FLIPPER_SUBGHZ -> FlipperProtocol.MSG_SUBGHZ_CONFIG
        PassiveProbeBackend.FLIPPER_IR -> FlipperProtocol.MSG_IR_CONFIG
        PassiveProbeBackend.EXT_NRF24 -> FlipperProtocol.MSG_NRF24_CONFIG
        PassiveProbeBackend.FLIPPER_GPIO -> FlipperProtocol.MSG_GPIO_LOOP_MEASURE
        PassiveProbeBackend.FLIPPER_NFC -> FlipperProtocol.MSG_NFCV_CONFIG
        PassiveProbeBackend.PHONE_DETECTIONS, PassiveProbeBackend.NONE -> null
    }

    /** True if [status] is the Flipper's answer about [spec]'s listener. */
    private fun matches(spec: PassiveProbeSpec, status: FlipperPassiveStatus): Boolean {
        if (configMessageType(spec.backend) != status.configMessageType) return false
        if (spec.backend != PassiveProbeBackend.FLIPPER_SUBGHZ) return true
        return status.probeType == spec.subGhzProbeType ||
            (status.probeType == SubGhzProbeType.STOP && status.status == PassiveStatusCode.STOPPED)
    }

    private fun stateFor(spec: PassiveProbeSpec, reply: FlipperPassiveStatus): PassiveProbeState =
        when (reply.status) {
            PassiveStatusCode.LISTENING -> PassiveProbeState.Listening
            PassiveStatusCode.STOPPED -> PassiveProbeState.Idle
            PassiveStatusCode.FREQUENCY_NOT_SUPPORTED -> PassiveProbeState.Unavailable(FREQUENCY_NOT_SUPPORTED)
            PassiveStatusCode.HARDWARE_MISSING -> PassiveProbeState.Unavailable(hardwareMissing(spec.backend))
            PassiveStatusCode.NOT_IMPLEMENTED -> PassiveProbeState.Unavailable(FIRMWARE_NOT_IMPLEMENTED)
            PassiveStatusCode.BUSY -> PassiveProbeState.Error(FLIPPER_BUSY)
            PassiveStatusCode.INVALID_REQUEST -> PassiveProbeState.Error(INVALID_REQUEST)
            PassiveStatusCode.UNKNOWN -> PassiveProbeState.Error("Unknown reply from the Flipper (status ${reply.rawStatus}).")
        }

    private fun hardwareMissing(backend: PassiveProbeBackend): String = when (backend) {
        PassiveProbeBackend.EXT_NRF24 -> "No ESP32 board with an nRF24 module is connected to the Flipper."
        PassiveProbeBackend.FLIPPER_SUBGHZ -> "The Flipper's Sub-GHz radio is switched off or missing."
        else -> "The hardware this listener needs is switched off or missing on the Flipper."
    }

    /** Runs under [mutex]. */
    private fun onMessage(message: FlipperMessage) {
        if (message is FlipperMessage.PassiveStatus) onPassiveStatus(message.status)
        if (analyzers.isEmpty()) return
        val now = clock()
        for ((probeId, analyzer) in analyzers) {
            if (_states.value[probeId] != PassiveProbeState.Listening) continue
            // A faulty analyzer must not stop the others or the message collector
            val found = runCatching { analyzer.onMessage(message, now) }.getOrDefault(emptyList())
            if (found.isNotEmpty()) addHits(probeId, found)
        }
    }

    private fun onPassiveStatus(status: FlipperPassiveStatus) {
        val stopped = status.status == PassiveStatusCode.STOPPED
        for (spec in specsById.values) {
            if (!spec.backend.needsFlipper || !matches(spec, status)) continue
            val probeId = spec.probeId
            val waiting = pending[probeId]
            when {
                // "stopped" answers an earlier stop, never a start: it must not settle a start
                waiting != null && !stopped -> waiting.reply.complete(status)
                waiting == null && stopped && _states.value[probeId] == PassiveProbeState.Listening -> {
                    deactivate(probeId)
                    setState(probeId, PassiveProbeState.Idle)
                }
            }
        }
    }

    private suspend fun onConnectionChanged(isConnected: Boolean) {
        val clearProfile = mutex.withLock {
            connected = isConnected
            if (isConnected) {
                // A profile set before a link loss would still be running on the Flipper
                specsById.values.none { it.backend == PassiveProbeBackend.FLIPPER_SUBGHZ && isActive(it.probeId) }
            } else {
                for (spec in specsById.values) {
                    if (!spec.backend.needsFlipper || spec.unavailableReason != null) continue
                    deactivate(spec.probeId)
                    setState(spec.probeId, PassiveProbeState.Idle)
                }
                false
            }
        }
        if (clearProfile) {
            withContext(ioDispatcher) {
                link.send(FlipperProtocol.createSubGhzConfigRequest(SubGhzProbeType.STOP))
            }
        }
    }

    // ---- phone-detection probes ----

    private suspend fun startPhone(spec: PassiveProbeSpec) {
        val probeId = spec.probeId
        mutex.withLock {
            if (phoneJobs[probeId]?.isActive == true) return
            setState(probeId, PassiveProbeState.Starting)
            phoneJobs[probeId] = scope.launch {
                launch {
                    phoneSource.status(probeId).collect { status ->
                        setState(
                            probeId,
                            when (status) {
                                PhoneSourceStatus.ScannerOn -> PassiveProbeState.Listening
                                // Switched off is not "impossible here": its own state
                                is PhoneSourceStatus.ScannerOff -> PassiveProbeState.ScannerOff(status.reason)
                                is PhoneSourceStatus.Unavailable -> PassiveProbeState.Unavailable(status.reason)
                            }
                        )
                    }
                }
                launch {
                    phoneSource.hits(probeId).collect { found ->
                        _hits.update { it + (probeId to found.take(MAX_HITS_PER_PROBE)) }
                    }
                }
            }
        }
    }

    // ---- helpers (under mutex unless noted) ----

    private fun isActive(probeId: String): Boolean {
        val state = _states.value[probeId]
        return state == PassiveProbeState.Starting || state == PassiveProbeState.Listening
    }

    /** Drop the probe's analyzer and release anyone waiting for its confirmation. */
    private fun deactivate(probeId: String) {
        analyzers.remove(probeId)
        pending.remove(probeId)?.reply?.complete(null)
    }

    /** Safe without the mutex: an atomic update of one key. */
    private fun setState(probeId: String, state: PassiveProbeState) {
        _states.update { it + (probeId to state) }
    }

    private fun addHits(probeId: String, found: List<PassiveProbeHit>) {
        _hits.update { all ->
            val merged = found.asReversed() + all[probeId].orEmpty()
            all + (probeId to merged.take(MAX_HITS_PER_PROBE))
        }
    }

    private fun initialState(spec: PassiveProbeSpec): PassiveProbeState =
        spec.unavailableReason?.let { PassiveProbeState.Unavailable(it) } ?: PassiveProbeState.Idle

    companion object {
        const val MAX_HITS_PER_PROBE = 200
        const val CONFIRM_TIMEOUT_MS = 3_000L

        const val NO_FLIPPER = "No Flipper connected."
        const val NO_CONFIRMATION = "No confirmation from the Flipper. It may run an older Flock Bridge app."
        const val SEND_FAILED = "Could not send to the Flipper."
        const val FLIPPER_BUSY = "The Flipper is busy. Try again."
        const val INVALID_REQUEST = "The Flipper did not accept the request."
        const val FREQUENCY_NOT_SUPPORTED = "The Flipper's radio cannot tune to this frequency."
        const val FIRMWARE_NOT_IMPLEMENTED = "The Flock Bridge app on the Flipper does not implement this listener yet."
    }
}
