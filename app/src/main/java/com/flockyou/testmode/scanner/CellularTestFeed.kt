package com.flockyou.testmode.scanner

import android.content.Context
import android.telephony.TelephonyManager
import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionSource
import com.flockyou.detection.handler.CellularDetectionHandler
import com.flockyou.detection.handler.CellularReportRateLimiter
import com.flockyou.service.CellularMonitor
import com.flockyou.service.CellularMonitor.CellSnapshot
import com.flockyou.testmode.CellularAnomalyType
import com.flockyou.testmode.MockCellularState
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Replays a test scenario's serving cell through the production [CellularMonitor] and
 * [CellularDetectionHandler].
 *
 * Test mode used to store a detection for every mock anomaly directly, whatever the detector
 * would have made of the cell. Here the monitor's own analysis decides whether there is an
 * anomaly, and the handler (the user's cellular switches, severity gate and rate limit)
 * decides whether it becomes a detection. The feed only supplies serving-cell snapshots with
 * a simulated clock. The monitor runs as a replay session: no telephony listener, no cell
 * info request, nothing read from or written to the cellular tables.
 *
 * A scenario describes one cell, and most cellular rules look at a change. So the first
 * [feed] of a scenario is preceded by [BASELINE_STEPS] snapshots of an ordinary 4G cell of
 * the same network: a scenario on 2G is then seen as the downgrade it is meant to be.
 */
class CellularTestFeed(private val context: Context) {

    companion object {
        private const val TAG = "CellularTestFeed"
        const val BASELINE_STEPS = 3
        const val STEP_INTERVAL_MS = 10_000L
        /**
         * Step before the scenario cell of a SIGNAL_SPIKE scenario: inside the monitor's spike
         * window (CellularMonitor.SIGNAL_SPIKE_TIME_WINDOW, 5 s). With 10 s steps a spike
         * scenario could never produce a spike.
         */
        const val SPIKE_STEP_MS = 3_000L
        /** How much weaker the baseline cell of a SIGNAL_SPIKE scenario is than the scenario cell. */
        const val SPIKE_BASELINE_DROP_DB = 35
        /**
         * Hops of a RAPID_TOWER_SWITCHING scenario, [RAPID_STEP_MS] apart, each to another made-up
         * cell next to the scenario's: more cell changes in a minute than the monitor's
         * stricter (standing still) threshold of 5. Distinct cells, because hopping straight
         * back to a cell is read as network optimisation. The user stands still at a made-up
         * position ([RAPID_LATITUDE], [RAPID_LONGITUDE]) with fresh fixes.
         */
        const val RAPID_HOPS = 8
        const val RAPID_STEP_MS = 4_000L
        const val RAPID_LATITUDE = 50.0005
        const val RAPID_LONGITUDE = 13.0005
        const val RAPID_FIX_ACCURACY_M = 10f

        /** Made-up identity and level of the ordinary cell the phone was on before the scenario. */
        const val BASELINE_CELL_ID = 20_481_537L
        const val BASELINE_TAC = 4100
        const val BASELINE_SIGNAL_DBM = -95

        /** Network type of a scenario's `networkType` text; unknown names stay unknown. */
        fun networkTypeOf(name: String): Int = when (name.trim().uppercase()) {
            "GSM", "EDGE", "GPRS", "2G" -> TelephonyManager.NETWORK_TYPE_GSM
            "UMTS", "WCDMA", "HSPA", "HSPA+", "3G" -> TelephonyManager.NETWORK_TYPE_UMTS
            "LTE", "4G" -> TelephonyManager.NETWORK_TYPE_LTE
            "NR", "5G" -> TelephonyManager.NETWORK_TYPE_NR
            else -> TelephonyManager.NETWORK_TYPE_UNKNOWN
        }

        // The scenario holds the codes as numbers: leading zeros are restored (MCC three
        // digits, MNC at least two), so a test network such as 001-01 is recognised.
        private fun mccOf(state: MockCellularState) = state.mcc.toString().padStart(3, '0')
        private fun mncOf(state: MockCellularState) = state.mnc.toString().padStart(2, '0')

        /**
         * The ordinary cell of [state]'s network that precedes the scenario: 4G, except for a
         * SIGNAL_SPIKE scenario, whose baseline is a weaker cell of the scenario's own radio
         * technology (a jump is only measured within one technology).
         */
        fun baselineSnapshot(state: MockCellularState, timeMs: Long): CellSnapshot {
            val spike = state.anomalyType == CellularAnomalyType.SIGNAL_SPIKE
            val scenarioType = networkTypeOf(state.networkType)
            val networkType = if (spike && scenarioType != TelephonyManager.NETWORK_TYPE_UNKNOWN) scenarioType
            else TelephonyManager.NETWORK_TYPE_LTE
            val packetArea = networkType == TelephonyManager.NETWORK_TYPE_LTE || networkType == TelephonyManager.NETWORK_TYPE_NR
            return CellSnapshot(
                timestamp = timeMs,
                cellId = BASELINE_CELL_ID,
                lac = if (packetArea) null else BASELINE_TAC,
                tac = if (packetArea) BASELINE_TAC else null,
                mcc = mccOf(state),
                mnc = mncOf(state),
                signalStrength = if (spike) state.signalStrength - SPIKE_BASELINE_DROP_DB else BASELINE_SIGNAL_DBM,
                networkType = networkType,
                latitude = null,
                longitude = null,
                cellInfoAgeMs = 0L
            )
        }

        /** The scenario's own cell as a serving-cell snapshot. */
        fun scenarioSnapshot(state: MockCellularState, timeMs: Long): CellSnapshot {
            val networkType = networkTypeOf(state.networkType)
            val packetArea = networkType == TelephonyManager.NETWORK_TYPE_LTE ||
                networkType == TelephonyManager.NETWORK_TYPE_NR
            return CellSnapshot(
                timestamp = timeMs,
                cellId = state.cellId.toLong(),
                lac = if (packetArea) null else state.lac,
                tac = if (packetArea) state.lac else null,
                mcc = mccOf(state),
                mnc = mncOf(state),
                signalStrength = state.signalStrength,
                networkType = networkType,
                latitude = null,
                longitude = null,
                cellInfoAgeMs = 0L
            )
        }
    }

    private val mutex = Mutex()
    private var monitor: CellularMonitor? = null
    /** The replay monitor, for tests of what a scenario makes the detector raise. */
    internal val replayMonitor: CellularMonitor? get() = monitor
    private var simTimeMs = 3_600_000L
    private var baselineFed = false
    private val reportedIds = HashSet<String>()
    // Test traffic has its own report rate limit: it must never defer a real detection, which
    // recording into the live handler's limiter did
    private var testLimiter = CellularReportRateLimiter { simTimeMs }

    @Volatile private var resetRequested = false

    /** Start over: a new scenario gets a detector with no history (applied by the next [feed]). */
    fun reset() {
        resetRequested = true
    }

    private fun applyReset() {
        resetRequested = false
        try {
            monitor?.cancelPersistence()
        } catch (e: Exception) {
            Log.w(TAG, "Could not close the replay monitor: ${e.javaClass.simpleName}")
        }
        monitor = null
        simTimeMs = 3_600_000L
        baselineFed = false
        reportedIds.clear()
        testLimiter = CellularReportRateLimiter { simTimeMs }
    }

    /** [snapshot] at the made-up standing position of the rapid-switching scenario, with a fresh fix. */
    private fun CellularMonitor.locatedAt(snapshot: CellSnapshot): CellSnapshot {
        updateLocation(RAPID_LATITUDE, RAPID_LONGITUDE, fixElapsedRealtimeMs = simTimeMs, accuracyM = RAPID_FIX_ACCURACY_M)
        return snapshot.copy(latitude = RAPID_LATITUDE, longitude = RAPID_LONGITUDE, locationAccuracyM = RAPID_FIX_ACCURACY_M)
    }

    /**
     * Replay one emission of [state].
     *
     * @return the detections the production monitor and handler produced during this
     *         emission, marked `[TEST_MODE]`; empty when the detector found nothing, when
     *         the user's settings switch the finding off, or without a [handler]
     */
    suspend fun feed(state: MockCellularState, handler: CellularDetectionHandler?): List<Detection> = mutex.withLock {
        if (resetRequested) applyReset()
        val m = monitor ?: try {
            CellularMonitor(context, null).also {
                it.beginReplaySession { simTimeMs }
                monitor = it
            }
        } catch (e: Exception) {
            // No telephony service on this device: nothing to replay into
            Log.w(TAG, "Cellular replay unavailable: ${e.javaClass.simpleName}")
            return@withLock emptyList()
        }

        if (!baselineFed) {
            repeat(BASELINE_STEPS) {
                simTimeMs += STEP_INTERVAL_MS
                m.processSnapshot(baselineSnapshot(state, simTimeMs))
            }
            baselineFed = true
            // Shape the arrival so that the scenario can produce what it is named for
            when (state.anomalyType) {
                CellularAnomalyType.SIGNAL_SPIKE -> {
                    simTimeMs += SPIKE_STEP_MS
                    m.processSnapshot(scenarioSnapshot(state, simTimeMs))
                }
                CellularAnomalyType.RAPID_TOWER_SWITCHING -> {
                    m.processSnapshot(m.locatedAt(baselineSnapshot(state, simTimeMs)))
                    repeat(RAPID_HOPS) { hop ->
                        simTimeMs += RAPID_STEP_MS
                        val hopCell = scenarioSnapshot(state, simTimeMs)
                        m.processSnapshot(m.locatedAt(hopCell.copy(cellId = (hopCell.cellId ?: 0L) + hop + 1)))
                    }
                }
                else -> Unit
            }
        }
        if (state.anomalyType == CellularAnomalyType.RAPID_TOWER_SWITCHING) {
            simTimeMs += RAPID_STEP_MS
            m.processSnapshot(m.locatedAt(scenarioSnapshot(state, simTimeMs)))
        } else {
            simTimeMs += STEP_INTERVAL_MS
            m.processSnapshot(scenarioSnapshot(state, simTimeMs))
        }

        val fresh = m.anomalies.value.filter { reportedIds.add(it.id) }
        val detections = ArrayList<Detection>()
        for (anomaly in fresh) {
            m.markAnomalyHandled(anomaly.id)
            val detection = handler?.evaluateAnomaly(anomaly, testLimiter)?.detectionOrNull ?: continue
            detections += detection.copy(
                matchedPatterns = "[TEST_MODE,${anomaly.type.name}]",
                detectionSource = DetectionSource.CELLULAR
            )
        }
        detections
    }
}
