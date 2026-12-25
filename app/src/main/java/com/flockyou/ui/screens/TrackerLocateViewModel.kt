package com.flockyou.ui.screens

import android.content.Context
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.locate.FollowResult
import com.flockyou.locate.LocateAdvert
import com.flockyou.locate.LocateCandidate
import com.flockyou.locate.LocateFeedback
import com.flockyou.locate.LocateReading
import com.flockyou.locate.LocateScanException
import com.flockyou.locate.LocateScanner
import com.flockyou.locate.LocateSignalTracker
import com.flockyou.locate.LocateTarget
import com.flockyou.locate.LocateTargetFollower
import com.flockyou.locate.SignalState
import com.flockyou.locate.LocateGuidance
import com.flockyou.detection.handler.TagFacts
import com.flockyou.locate.TagIdentityClient
import com.flockyou.locate.TagIdentityMemory
import com.flockyou.locate.TagIdentityState
import com.flockyou.locate.TrackerLocate
import com.flockyou.locate.TrackerSoundClient
import com.flockyou.locate.TrackerSoundState
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

enum class LocateStatus {
    /** Opened without a usable Bluetooth address. */
    INVALID_TARGET,
    NEEDS_PERMISSION,
    BLUETOOTH_OFF,
    SCAN_FAILED,
    /** Scanning, target not heard yet. */
    SEARCHING,
    /** Scanning for a while and the recorded address is silent: it has probably rotated. */
    NOT_HEARD,
    TRACKING,
    /** No advertisement for a few seconds. */
    SIGNAL_WEAK,
    LOST
}

data class TrackerLocateUiState(
    val target: LocateTarget? = null,
    val currentAddress: String? = null,
    val rotationCount: Int = 0,
    val status: LocateStatus = LocateStatus.SEARCHING,
    val reading: LocateReading? = null,
    val candidates: List<LocateCandidate> = emptyList(),
    val scanError: String? = null,
    val hapticEnabled: Boolean = true,
    val audioEnabled: Boolean = false,
    val hasVibrator: Boolean = true,
    val soundState: TrackerSoundState = TrackerSoundState.Idle,
    /** What the target's latest broadcast says; null until heard or when it is no known tag. */
    val tag: TagFacts? = null,
    val identityState: TagIdentityState = TagIdentityState.Idle
)

/**
 * Drives "Locate tracker": a foreground low-latency BLE scan in the UI process, the proximity
 * maths in `com.flockyou.locate`, haptic/audio ticks and the play-sound GATT client. Nothing is
 * stored and nothing is sent anywhere except the GATT write to the tracker itself.
 */
@HiltViewModel
class TrackerLocateViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    @ApplicationContext context: Context
) : ViewModel() {

    private val target: LocateTarget? = TrackerLocate.targetFromArgs(
        savedStateHandle.get<String>(TrackerLocate.ARG_ADDRESS),
        savedStateHandle.get<String>(TrackerLocate.ARG_NAME),
        savedStateHandle.get<String>(TrackerLocate.ARG_TYPE)
    )

    private val scanner = LocateScanner(context)
    private val feedback = LocateFeedback(context)
    private val soundClient = TrackerSoundClient(context)
    private val identityClient = TagIdentityClient(context)
    @Volatile private var identityAddress: String? = null

    // Guarded by [lock]: adverts are processed off the main thread.
    private val lock = Any()
    private val follower = LocateTargetFollower(target?.address)
    private val signal = LocateSignalTracker()

    private val _uiState = MutableStateFlow(
        TrackerLocateUiState(
            target = target,
            currentAddress = target?.address,
            status = if (target == null) LocateStatus.INVALID_TARGET else LocateStatus.SEARCHING,
            hasVibrator = feedback.hasVibrator,
            hapticEnabled = feedback.hasVibrator
        )
    )
    val uiState: StateFlow<TrackerLocateUiState> = _uiState.asStateFlow()

    @Volatile private var scanJob: Job? = null
    @Volatile private var refreshJob: Job? = null
    @Volatile private var tickJob: Job? = null
    private var scanStartedAtMs = 0L

    init {
        viewModelScope.launch {
            soundClient.state.collect { sound -> _uiState.update { it.copy(soundState = sound) } }
        }
        viewModelScope.launch {
            identityClient.state.collect { identity ->
                val address = identityAddress
                if (identity is TagIdentityState.Done && address != null) TagIdentityMemory.put(address, identity.identity)
                _uiState.update { it.copy(identityState = identity) }
            }
        }
    }

    val requiredPermissions: Array<String> get() = scanner.requiredPermissions()

    /** Start (or restart) scanning. Called when the screen is visible and after a permission grant. */
    fun start() {
        if (target == null || scanJob?.isActive == true) return
        if (!scanner.hasPermissions()) {
            _uiState.update { it.copy(status = LocateStatus.NEEDS_PERMISSION, scanError = null) }
            return
        }
        if (!scanner.isBluetoothEnabled()) {
            _uiState.update { it.copy(status = LocateStatus.BLUETOOTH_OFF, scanError = null) }
            return
        }
        scanStartedAtMs = LocateScanner.nowMs()
        _uiState.update { it.copy(status = LocateStatus.SEARCHING, scanError = null) }

        scanJob = viewModelScope.launch(Dispatchers.Default) {
            try {
                while (isActive) {
                    // Android demotes a long-running unfiltered scan to opportunistic after
                    // 30 minutes; restart well before that so the gauge keeps updating.
                    withTimeoutOrNull(SCAN_RESTART_MS) {
                        scanner.adverts()
                            .buffer(ADVERT_BUFFER, BufferOverflow.DROP_OLDEST)
                            .collect { onAdvert(it) }
                    }
                }
            } catch (e: LocateScanException) {
                _uiState.update { it.copy(status = LocateStatus.SCAN_FAILED, scanError = e.message) }
                stopLoops()
            }
        }
        refreshJob = viewModelScope.launch {
            var sinceBluetoothCheck = 0L
            while (isActive) {
                refresh()
                delay(REFRESH_MS)
                sinceBluetoothCheck += REFRESH_MS
                if (sinceBluetoothCheck >= BLUETOOTH_CHECK_MS) {
                    sinceBluetoothCheck = 0
                    if (!scanner.isBluetoothEnabled()) {
                        _uiState.update { it.copy(status = LocateStatus.BLUETOOTH_OFF) }
                        scanJob?.cancel()
                        stopLoops()
                    }
                }
            }
        }
        tickJob = viewModelScope.launch {
            while (isActive) {
                val state = _uiState.value
                val interval = state.reading?.tickIntervalMs
                // Stay quiet while the tracker itself is being asked to ring.
                if (interval == null || state.soundState.isActive || !(state.hapticEnabled || state.audioEnabled)) {
                    delay(IDLE_TICK_POLL_MS)
                } else {
                    feedback.tick(state.hapticEnabled, state.audioEnabled)
                    delay(interval)
                }
            }
        }
    }

    /** Stop scanning (screen no longer visible). The scan never runs in the background. */
    fun stop() {
        scanJob?.cancel()
        scanJob = null
        stopLoops()
    }

    private fun stopLoops() {
        refreshJob?.cancel()
        refreshJob = null
        tickJob?.cancel()
        tickJob = null
    }

    private fun onAdvert(advert: LocateAdvert) {
        synchronized(lock) {
            when (follower.onAdvert(advert)) {
                FollowResult.TARGET, FollowResult.TARGET_ROTATED -> signal.onSample(advert.timestampMs, advert.rssi)
                FollowResult.OTHER -> Unit
            }
        }
    }

    private fun refresh() {
        // A failed or stopped scan keeps the status it reported.
        if (scanJob?.isActive != true) return
        val now = LocateScanner.nowMs()
        val soundActive = _uiState.value.soundState.isActive || _uiState.value.identityState == TagIdentityState.Reading
        val reading: LocateReading
        val candidates: List<LocateCandidate>
        val address: String?
        val rotations: Int
        synchronized(lock) {
            // A tag does not advertise while a phone is connected to it; that gap is not a lost signal.
            if (soundActive) signal.touch(now)
            reading = signal.reading(now)
            candidates = follower.candidates(now)
            address = follower.currentAddress
            rotations = follower.rotationCount
        }
        val status = when (reading.state) {
            SignalState.WAITING ->
                if (now - scanStartedAtMs > NOT_HEARD_AFTER_MS) LocateStatus.NOT_HEARD else LocateStatus.SEARCHING
            SignalState.LIVE -> LocateStatus.TRACKING
            SignalState.STALE -> LocateStatus.SIGNAL_WEAK
            SignalState.LOST -> LocateStatus.LOST
        }
        _uiState.update {
            it.copy(
                status = status,
                reading = reading,
                candidates = candidates,
                currentAddress = address,
                rotationCount = rotations,
                tag = address?.let(scanner::tagFacts)
            )
        }
    }

    /** The user picked another nearby device as the tracker to locate. */
    fun selectCandidate(address: String) {
        synchronized(lock) {
            follower.selectTarget(address)
            signal.reset()
        }
        identityClient.close()
        scanStartedAtMs = LocateScanner.nowMs()
        if (refreshJob?.isActive == true) refresh()
    }

    fun setHapticEnabled(enabled: Boolean) = _uiState.update { it.copy(hapticEnabled = enabled) }

    fun setAudioEnabled(enabled: Boolean) = _uiState.update { it.copy(audioEnabled = enabled) }

    /** Ask the tag who made it. Only ever called by the user's tap. */
    fun readIdentity() {
        if (_uiState.value.soundState.isActive) return
        val address = synchronized(lock) { follower.currentAddress }
        val device = address?.let { scanner.deviceFor(it) }
        val problem = when {
            device == null -> "The tracker has not been heard yet, so there is nothing to connect to. Wait for a signal first."
            scanner.isConnectable(address) == false ->
                "This device isn't accepting connections right now, so it can't be asked."
            else -> null
        }
        if (problem != null || device == null) {
            _uiState.update { it.copy(identityState = TagIdentityState.Failed(problem.orEmpty())) }
            return
        }
        identityAddress = address
        identityClient.read(device)
    }

    fun cancelReadIdentity() = identityClient.close()

    fun playSound() {
        if (_uiState.value.identityState == TagIdentityState.Reading) return
        val address = synchronized(lock) { follower.currentAddress }
        val device = address?.let { scanner.deviceFor(it) }
        if (device == null) {
            _uiState.update {
                it.copy(
                    soundState = TrackerSoundState.Failed(
                        "The tracker has not been heard yet, so there is nothing to connect to. Wait for a signal first."
                    )
                )
            }
            return
        }
        val connectable = scanner.isConnectable(address)
        Log.i(TAG, "Play sound: connectable=$connectable")
        if (connectable == false) {
            _uiState.update { it.copy(soundState = TrackerSoundState.Failed(LocateGuidance.NOT_CONNECTABLE)) }
            return
        }
        soundClient.play(device)
    }

    fun stopSound() = soundClient.stop()

    fun dismissSoundResult() {
        soundClient.acknowledge()
        _uiState.update { it.copy(soundState = soundClient.state.value) }
    }

    override fun onCleared() {
        stop()
        soundClient.close()
        identityClient.close()
        feedback.release()
    }

    companion object {
        private const val TAG = "TrackerLocate"
        private const val REFRESH_MS = 250L
        private const val IDLE_TICK_POLL_MS = 200L
        private const val BLUETOOTH_CHECK_MS = 2_000L
        private const val NOT_HEARD_AFTER_MS = 10_000L
        private const val SCAN_RESTART_MS = 20 * 60 * 1000L
        private const val ADVERT_BUFFER = 512
    }
}
