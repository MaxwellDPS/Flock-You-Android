package com.flockyou.ui.screens.drones

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.data.repository.DroneFlightRepository
import com.flockyou.data.repository.DroneFlightSummary
import com.flockyou.detection.remoteid.DroneFlightReplay
import com.flockyou.detection.remoteid.DroneReplayState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

/** A recorded flight opened for replay. */
data class DroneReplayUi(
    val flightId: String,
    val droneKey: String,
    val uasId: String?,
    val replay: DroneFlightReplay,
    val operator: Pair<Double, Double>?,
    val pathLengthM: Double,
    val maxHeightM: Double?,
    /** The flight's vertical values are altitudes, not heights (the drone sent no height). */
    val verticalIsAltitude: Boolean,
    val elapsedMs: Long = 0L,
    val playing: Boolean = false,
    /** Playback speed, times real time (one of [DroneFlightReplay.SPEEDS]). */
    val speed: Int = DEFAULT_SPEED
) {
    val state: DroneReplayState? get() = replay.stateAt(elapsedMs)
    val atEnd: Boolean get() = elapsedMs >= replay.durationMs

    companion object {
        const val DEFAULT_SPEED = 4
    }
}

/**
 * Drones map: the list of recorded flights and the replay of one of them. The live drones come
 * from [com.flockyou.ui.screens.LiveDroneMapViewModel], as on the Map tab.
 *
 * Flights are read from the `drone_flights` table, which the scanning service (another process)
 * writes; Room's multi-instance invalidation keeps the list current while a flight is recorded.
 */
@HiltViewModel
class DronesViewModel @Inject constructor(
    private val flights: DroneFlightRepository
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

    /** Set when a flight could not be opened (deleted meanwhile, or no usable positions). */
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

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
            stopPlayback()
            _replay.value = DroneReplayUi(
                flightId = record.id,
                droneKey = record.droneKey,
                uasId = record.uasId,
                replay = replay,
                operator = if (record.operatorLatitude != null && record.operatorLongitude != null) {
                    record.operatorLatitude to record.operatorLongitude
                } else null,
                pathLengthM = record.pathLengthM,
                maxHeightM = record.maxHeightM,
                verticalIsAltitude = record.verticalIsAltitude
            )
        }
    }

    fun close() {
        stopPlayback()
        _replay.value = null
    }

    fun messageShown() {
        _message.value = null
    }

    fun togglePlay() {
        val current = _replay.value ?: return
        if (current.playing) {
            stopPlayback()
            _replay.update { it?.copy(playing = false) }
            return
        }
        // Play from the start again when the replay has run to its end
        _replay.update { it?.copy(playing = true, elapsedMs = if (current.atEnd) 0L else current.elapsedMs) }
        playback?.cancel()
        playback = viewModelScope.launch {
            var last = SystemClock.elapsedRealtime()
            while (isActive) {
                delay(FRAME_MS)
                val now = SystemClock.elapsedRealtime()
                val step = now - last
                last = now
                var ended = false
                _replay.update { ui ->
                    if (ui == null || !ui.playing) return@update ui
                    val next = (ui.elapsedMs + step * ui.speed).coerceAtMost(ui.replay.durationMs)
                    ended = next >= ui.replay.durationMs
                    ui.copy(elapsedMs = next, playing = !ended)
                }
                if (ended || _replay.value?.playing != true) break
            }
        }
    }

    /** Stop playing where the replay is (the screen went to the background). */
    fun pause() {
        if (_replay.value?.playing != true) return
        stopPlayback()
        _replay.update { it?.copy(playing = false) }
    }

    /** Move the replay to [elapsedMs] since the start of the flight. */
    fun seek(elapsedMs: Long) {
        _replay.update { it?.copy(elapsedMs = elapsedMs.coerceIn(0L, it.replay.durationMs)) }
    }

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

    private companion object {
        const val TAG = "DronesViewModel"
        /** About 30 frames a second: smooth on the map without a draw per display frame. */
        const val FRAME_MS = 33L
    }
}
