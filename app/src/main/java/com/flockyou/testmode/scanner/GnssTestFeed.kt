package com.flockyou.testmode.scanner

import android.content.Context
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionSource
import com.flockyou.monitoring.GnssSatelliteMonitor
import com.flockyou.monitoring.GnssSatelliteMonitor.ConstellationType
import com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo
import com.flockyou.monitoring.processSatelliteFrame
import com.flockyou.testmode.MockGnssState
import com.flockyou.testmode.MockSatellite

/**
 * Replays a test scenario's satellite sky through the production [GnssSatelliteMonitor].
 *
 * Test mode used to build GNSS detections straight from the scenario's `isJammed` /
 * `isSpoofed` flags, so it showed a detection whether or not the detector would have raised
 * one. Here the monitor's own frame analysis, confirmation and cooldown decide: the feed only
 * supplies frames (and receiver gain samples) with a simulated clock, and returns what the
 * monitor reported. The monitor is never started, so no receiver, location request or sensor
 * is touched.
 *
 * Each [feed] call stands for [FRAMES_PER_FEED] seconds of 1 Hz reception. A scenario with a
 * "before" sky ([MockGnssState.baselineSatellites]) gets [BASELINE_FRAMES] seconds of it
 * first, once, because the jamming check looks for a change.
 */
class GnssTestFeed(private val context: Context) {

    companion object {
        // Longer than the spoofing run of GnssReportGate (30 counted frames)
        const val FRAMES_PER_FEED = 35
        const val BASELINE_FRAMES = 30
        const val FRAME_INTERVAL_MS = 1_000L

        /** Band key and level of the simulated receiver gain. */
        private const val AGC_BAND = "GPS L1"
        private const val AGC_BASELINE_DB = 0.0
    }

    private var monitor: GnssSatelliteMonitor? = null
    private var simTimeMs = 0L
    private var baselineFed = false
    private val reportedIds = HashSet<String>()

    /** Start over: a new scenario gets a detector with no history. */
    @Synchronized
    fun reset() {
        monitor = null
        simTimeMs = 0L
        baselineFed = false
        reportedIds.clear()
    }

    /**
     * Replay one emission of [state].
     *
     * @return the detections the production monitor raised during this emission, marked
     *         `[TEST_MODE]`; empty when the detector found nothing
     */
    @Synchronized
    fun feed(state: MockGnssState, latitude: Double? = null, longitude: Double? = null): List<Detection> {
        val m = monitor ?: GnssSatelliteMonitor(context).also {
            it.clock = { simTimeMs }
            monitor = it
        }
        if (latitude != null && longitude != null) m.updateLocation(latitude, longitude)

        val hasAgc = state.agcDropDb != null
        if (!baselineFed && state.baselineSatellites.isNotEmpty()) {
            val healthy = state.baselineSatellites.map { it.toSatelliteInfo() }
            repeat(BASELINE_FRAMES) {
                step(m, healthy)
                if (hasAgc) m.recordAgcSample(AGC_BAND, AGC_BASELINE_DB, simTimeMs, receptionHealthy = true)
            }
        }
        baselineFed = true

        val sky = state.satellites.map { it.toSatelliteInfo() }
        val agcDrop = state.agcDropDb
        repeat(FRAMES_PER_FEED) {
            step(m, sky)
            if (agcDrop != null) {
                m.recordAgcSample(AGC_BAND, AGC_BASELINE_DB - agcDrop, simTimeMs, receptionHealthy = false)
            }
        }

        return m.anomalies.value.filter { reportedIds.add(it.id) }.map { anomaly ->
            m.anomalyToDetection(anomaly).copy(
                // Synthetic key so repeat reports of one anomaly type update one row
                macAddress = "test_gnss_${anomaly.type.name}",
                matchedPatterns = "[TEST_MODE,${anomaly.type.name}]",
                rawData = anomaly.description,
                detectionSource = DetectionSource.GNSS
            )
        }
    }

    private fun step(m: GnssSatelliteMonitor, satellites: List<SatelliteInfo>) {
        simTimeMs += FRAME_INTERVAL_MS
        m.processSatelliteFrame(satellites, satellites.count { it.usedInFix }, simTimeMs)
    }

    private fun MockSatellite.toSatelliteInfo(): SatelliteInfo = SatelliteInfo(
        svid = svid,
        constellation = ConstellationType.values().firstOrNull { it.name.equals(constellation, ignoreCase = true) }
            ?: ConstellationType.UNKNOWN,
        cn0DbHz = cn0DbHz.toFloat(),
        elevationDegrees = elevation,
        azimuthDegrees = azimuth,
        hasEphemeris = true,
        hasAlmanac = true,
        usedInFix = hasGoodSignal()
    )
}
