package com.flockyou.testmode.scanner

import android.util.Log
import com.flockyou.testmode.MockGnssState
import com.flockyou.testmode.MockSatellite
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * GNSS status information.
 */
data class GnssStatus(
    val satelliteCount: Int,
    val usedInFix: Int,
    val cn0Average: Double,
    val hdop: Double,
    val isJammed: Boolean,
    val isSpoofed: Boolean
)

/**
 * Mock GNSS scanner for test mode.
 *
 * Emits the scenario's satellite sky at the emission interval. It does no analysis of its
 * own: the frames are replayed into the production GnssSatelliteMonitor by [GnssTestFeed],
 * so test mode exercises the real spoofing/jamming detection.
 */
class MockGnssScanner {

    companion object {
        private const val TAG = "MockGnssScanner"
        private const val DEFAULT_EMISSION_INTERVAL_MS = 3000L
    }

    private var scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var emissionJob: Job? = null

    // Scanner state
    private val _isActive = MutableStateFlow(false)
    val isActive: StateFlow<Boolean> = _isActive.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    // Mock data flows
    private val _measurements = MutableSharedFlow<List<MockSatellite>>(replay = 1, extraBufferCapacity = 10)
    val measurements: Flow<List<MockSatellite>> = _measurements.asSharedFlow()

    private val _status = MutableSharedFlow<GnssStatus>(replay = 1, extraBufferCapacity = 10)
    val status: Flow<GnssStatus> = _status.asSharedFlow()

    /** The scenario state, once per emission, for [GnssTestFeed]. */
    private val _frames = MutableSharedFlow<MockGnssState>(replay = 0, extraBufferCapacity = 10)
    val frames: Flow<MockGnssState> = _frames.asSharedFlow()

    // Mock state
    private var mockState: MockGnssState? = null
    private var emissionIntervalMs: Long = DEFAULT_EMISSION_INTERVAL_MS

    /**
     * Set the mock GNSS state to simulate.
     */
    fun setMockData(state: MockGnssState) {
        Log.d(TAG, "Setting mock GNSS state: ${state.satellites.size} satellites, jammed=${state.isJammed}, spoofed=${state.isSpoofed}")
        mockState = state

        // If scanner is active, immediately emit the new state
        if (_isActive.value) {
            scope.launch {
                emitMockData()
            }
        }
    }

    /**
     * Configure the emission interval for mock data.
     */
    fun setEmissionInterval(intervalMs: Long) {
        emissionIntervalMs = intervalMs.coerceIn(1000L, 30000L)
    }

    /** Forget the scenario's state and replayed emissions. Call while stopped. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class) // resetReplayCache
    fun reset() {
        mockState = null
        _measurements.resetReplayCache()
        _status.resetReplayCache()
    }

    fun start(): Boolean {
        if (_isActive.value) {
            Log.d(TAG, "Mock scanner already active")
            return true
        }

        Log.d(TAG, "Starting mock GNSS scanner")

        // Recreate scope if needed
        if (!scope.isActive) {
            scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        }

        _isActive.value = true
        _lastError.value = null

        // Start periodic emission
        emissionJob = scope.launch {
            emitMockData()
            while (isActive) {
                delay(emissionIntervalMs)
                if (_isActive.value) {
                    emitMockData()
                }
            }
        }

        return true
    }

    fun stop() {
        Log.d(TAG, "Stopping mock GNSS scanner")
        emissionJob?.cancel()
        emissionJob = null
        _isActive.value = false
    }

    private suspend fun emitMockData() {
        val state = mockState ?: return

        // Emit satellite measurements
        _measurements.emit(state.satellites)

        // Calculate and emit status
        val usedInFix = state.satellites.count { it.hasGoodSignal() }
        val gnssStatus = GnssStatus(
            satelliteCount = state.satellites.size,
            usedInFix = usedInFix,
            cn0Average = state.cn0Average,
            hdop = state.hdop,
            isJammed = state.isJammed,
            isSpoofed = state.isSpoofed
        )
        _status.emit(gnssStatus)

        _frames.emit(state)
    }
}
