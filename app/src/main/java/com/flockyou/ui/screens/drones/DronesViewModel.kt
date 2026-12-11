package com.flockyou.ui.screens.drones

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.SystemClock
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.data.repository.DroneFlightRepository
import com.flockyou.data.repository.DroneFlightSummary
import com.flockyou.detection.remoteid.DroneFlightReplay
import com.flockyou.detection.remoteid.DroneInfo
import com.flockyou.detection.remoteid.GroundPosition
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * A recorded flight opened for replay: everything that stays the same while it plays. The
 * replay position is a separate flow ([DronesViewModel.replayPositionMs]) so that a playing
 * replay redraws the map marker and the few texts that follow it, not the screen.
 */
@Immutable
data class DroneReplayUi(
    val flightId: String,
    val droneKey: String,
    val uasId: String?,
    val replay: DroneFlightReplay,
    val operator: GroundPosition?,
    val pathLengthM: Double,
    val maxHeightM: Double?,
    /** The flight's vertical values are altitudes, not heights (the drone sent no height). */
    val verticalIsAltitude: Boolean,
    val maxSpeedMps: Double?,
    /** Greatest distance from the operator / take-off position, when that is known. */
    val farthestFromOperatorM: Double?,
    val playing: Boolean = false,
    /** Playback speed, times real time (one of [DroneFlightReplay.SPEEDS]). */
    val speed: Int = DEFAULT_SPEED
) {
    companion object {
        const val DEFAULT_SPEED = 4
    }
}

/**
 * Drones map: the list of recorded flights, the replay of one of them and the phone's own
 * position. The live drones come from [com.flockyou.ui.screens.LiveDroneMapViewModel], as on
 * the Map tab.
 *
 * Flights are read from the `drone_flights` table, which the scanning service (another process)
 * writes; Room's multi-instance invalidation keeps the list current while a flight is recorded.
 */
@HiltViewModel
class DronesViewModel @Inject constructor(
    private val flights: DroneFlightRepository,
    @ApplicationContext private val appContext: Context
) : ViewModel() {

    /** Recorded flights, most recent first. */
    val summaries: StateFlow<List<DroneFlightSummary>> = flights.observeSummaries()
        .catch { e ->
            // Database locked / wiped: show no flights rather than fail the screen
            android.util.Log.w(TAG, "Could not load drone flights: ${e.message}")
            emit(emptyList())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _replay = MutableStateFlow<DroneReplayUi?>(null)
    val replay: StateFlow<DroneReplayUi?> = _replay.asStateFlow()

    /** Where the open replay is, ms since the start of the flight. Changes every frame while playing. */
    private val _replayPositionMs = MutableStateFlow(0L)
    val replayPositionMs: StateFlow<Long> = _replayPositionMs.asStateFlow()

    /** Set when a flight could not be opened (deleted meanwhile, or no usable positions). */
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    /**
     * The phone's position, for the "you are here" dot and the distances: the platform's last
     * known fix, read again every few seconds while the screen is shown. Nothing is requested
     * from the location hardware here (the scanning service already keeps a fix current) and
     * nothing is stored. Null without the location permission or a recent fix.
     */
    val userPosition: StateFlow<GroundPosition?> = flow {
        while (true) {
            emit(lastKnownPosition())
            delay(USER_POSITION_REFRESH_MS)
        }
    }
        .distinctUntilChanged()
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(2_000), null)

    private var playback: Job? = null

    fun open(flightId: String) {
        viewModelScope.launch {
            val record = try {
                flights.get(flightId)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            val replay = record?.let { DroneFlightReplay(it.points) }
            if (record == null || replay == null || replay.isEmpty) {
                _message.value = "This flight can no longer be opened"
                return@launch
            }
            val operator = if (record.operatorLatitude != null && record.operatorLongitude != null) {
                GroundPosition(record.operatorLatitude, record.operatorLongitude)
            } else null
            stopPlayback()
            _replayPositionMs.value = 0L
            _replay.value = DroneReplayUi(
                flightId = record.id,
                droneKey = record.droneKey,
                uasId = record.uasId,
                replay = replay,
                operator = operator,
                pathLengthM = record.pathLengthM,
                maxHeightM = record.maxHeightM,
                verticalIsAltitude = record.verticalIsAltitude,
                maxSpeedMps = DroneInfo.maxSpeedMps(replay.points),
                farthestFromOperatorM = operator?.let { DroneInfo.farthestFromM(replay.points, it) }
            )
        }
    }

    fun close() {
        stopPlayback()
        _replay.value = null
        _replayPositionMs.value = 0L
    }

    fun messageShown() {
        _message.value = null
    }

    fun togglePlay() {
        val current = _replay.value ?: return
        if (current.playing) {
            pause()
            return
        }
        val duration = current.replay.durationMs
        // Play from the start again when the replay has run to its end
        if (_replayPositionMs.value >= duration) _replayPositionMs.value = 0L
        _replay.update { it?.copy(playing = true) }
        playback?.cancel()
        playback = viewModelScope.launch {
            var last = SystemClock.elapsedRealtime()
            while (isActive) {
                delay(FRAME_MS)
                val ui = _replay.value
                if (ui == null || !ui.playing) break
                val now = SystemClock.elapsedRealtime()
                val next = (_replayPositionMs.value + (now - last) * ui.speed).coerceAtMost(duration)
                last = now
                _replayPositionMs.value = next
                if (next >= duration) {
                    _replay.update { it?.copy(playing = false) }
                    break
                }
            }
        }
    }

    /** Stop playing where the replay is (also when the screen goes to the background). */
    fun pause() {
        stopPlayback()
        if (_replay.value?.playing == true) _replay.update { it?.copy(playing = false) }
    }

    /** Move the replay to [elapsedMs] since the start of the flight. */
    fun seek(elapsedMs: Long) {
        val duration = _replay.value?.replay?.durationMs ?: return
        _replayPositionMs.value = elapsedMs.coerceIn(0L, duration)
    }

    /** Jump by [deltaMs] of flight time (negative: back). */
    fun skip(deltaMs: Long) = seek(_replayPositionMs.value + deltaMs)

    fun setSpeed(speed: Int) {
        if (speed !in DroneFlightReplay.SPEEDS) return
        _replay.update { it?.copy(speed = speed) }
    }

    fun delete(flightId: String) {
        viewModelScope.launch {
            if (_replay.value?.flightId == flightId) close()
            try {
                flights.delete(flightId)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = "The flight could not be deleted"
            }
        }
    }

    override fun onCleared() {
        stopPlayback()
    }

    private fun stopPlayback() {
        playback?.cancel()
        playback = null
    }

    @SuppressLint("MissingPermission") // checked first
    private fun lastKnownPosition(): GroundPosition? {
        val fine = ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (fine != PackageManager.PERMISSION_GRANTED && coarse != PackageManager.PERMISSION_GRANTED) return null
        val manager = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val now = System.currentTimeMillis()
        val providers = try {
            manager.getProviders(true)
        } catch (e: Exception) {
            emptyList<String>()
        }
        return providers.mapNotNull { provider ->
            try {
                manager.getLastKnownLocation(provider)
            } catch (e: Exception) {
                null
            }
        }
            .filter { now - it.time in 0..USER_POSITION_MAX_AGE_MS }
            .maxByOrNull { it.time }
            ?.let { GroundPosition(it.latitude, it.longitude) }
    }

    private companion object {
        const val TAG = "DronesViewModel"
        /** One step per display frame at 60 Hz; only the marker and a few texts follow it. */
        const val FRAME_MS = 16L
        const val USER_POSITION_REFRESH_MS = 5_000L
        /** An older fix says too little about where the phone is now. */
        const val USER_POSITION_MAX_AGE_MS = 5 * 60_000L
    }
}
