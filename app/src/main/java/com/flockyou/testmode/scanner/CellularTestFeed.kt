package com.flockyou.testmode.scanner

import android.content.Context
import android.telephony.TelephonyManager
import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionSource
import com.flockyou.detection.handler.CellularDetectionHandler
import com.flockyou.service.CellularMonitor
import com.flockyou.service.CellularMonitor.CellSnapshot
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

        /** The ordinary 4G cell of [state]'s network that precedes the scenario. */
        fun baselineSnapshot(state: MockCellularState, timeMs: Long): CellSnapshot = CellSnapshot(
            timestamp = timeMs,
            cellId = BASELINE_CELL_ID,
            lac = null,
            tac = BASELINE_TAC,
            mcc = mccOf(state),
            mnc = mncOf(state),
            signalStrength = BASELINE_SIGNAL_DBM,
            networkType = TelephonyManager.NETWORK_TYPE_LTE,
            latitude = null,
            longitude = null,
            cellInfoAgeMs = 0L
        )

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
    private var simTimeMs = 3_600_000L
    private var baselineFed = false
    private val reportedIds = HashSet<String>()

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
        }
        simTimeMs += STEP_INTERVAL_MS
        m.processSnapshot(scenarioSnapshot(state, simTimeMs))

        val fresh = m.anomalies.value.filter { reportedIds.add(it.id) }
        val detections = ArrayList<Detection>()
        for (anomaly in fresh) {
            m.markAnomalyHandled(anomaly.id)
            val detection = handler?.evaluateAnomaly(anomaly)?.detectionOrNull ?: continue
            detections += detection.copy(
                matchedPatterns = "[TEST_MODE,${anomaly.type.name}]",
                detectionSource = DetectionSource.CELLULAR
            )
        }
        detections
    }
}
