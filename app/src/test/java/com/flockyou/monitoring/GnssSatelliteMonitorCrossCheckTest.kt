package com.flockyou.monitoring

import android.util.Log
import com.flockyou.data.GnssPattern
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.gnss.GnssPositionCrossCheck
import com.flockyou.detection.gnss.GnssPositionJumpDetector
import com.flockyou.detection.gnss.GnssRawConsistency
import com.flockyou.monitoring.GnssSatelliteMonitor.ConstellationType
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomalyType
import com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo
import com.flockyou.monitoring.GnssSatelliteMonitor.SpoofingRiskLevel
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * The independent cross-checks driven through [GnssSatelliteMonitor]'s production entry
 * points (frames, fixes, network fixes, raw epochs, pressure), one frame per second.
 */
class GnssSatelliteMonitorCrossCheckTest {

    private lateinit var monitor: GnssSatelliteMonitor
    private var now = 1_000_000L

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        monitor = GnssSatelliteMonitor(mockk(relaxed = true))
        monitor.clock = { now }
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun sat(i: Int, cn0: Float, elevation: Float, carrierHz: Float? = null) = SatelliteInfo(
        svid = i + 1,
        constellation = if (i % 2 == 0) ConstellationType.GPS else ConstellationType.GALILEO,
        cn0DbHz = cn0,
        elevationDegrees = elevation,
        azimuthDegrees = (i * 30f) % 360f,
        hasEphemeris = true,
        hasAlmanac = true,
        usedInFix = true,
        carrierFrequencyHz = carrierHz
    )

    /** Healthy open sky: 12 satellites, strength rising with elevation from 30 to 43 dB-Hz. */
    private fun outdoorSky(frame: Int, carrierHz: Float? = null): List<SatelliteInfo> =
        List(12) { i -> sat(i, 30f + i + (frame % 3), 15f + i * 6, carrierHz) }

    private var frameNo = 0

    /** One second: a healthy frame and a GNSS fix at the same place. */
    private fun step(sky: List<SatelliteInfo> = outdoorSky(frameNo)) {
        now += 1_000L
        frameNo++
        monitor.processSatelliteFrame(sky, sky.count { it.usedInFix }, now)
        monitor.processFix(GnssPositionJumpDetector.Fix(now, 52.0, 13.0, 5f, 1f, 0.2f))
    }

    /** A network-derived fix [offsetM] north of the GNSS position, 30 m accuracy. */
    private fun networkFix(offsetM: Double) =
        monitor.processNetworkFix(GnssPositionCrossCheck.Fix(now, 52.0 + offsetM / 111_195.0, 13.0, 30f))

    /** Four network fixes 25 s apart, all 8 km from the GNSS position, then ten more seconds. */
    private fun feedDivergence() {
        repeat(4) {
            repeat(25) { step() }
            networkFix(8_000.0)
        }
        repeat(10) { step() }
    }

    private fun reports(type: GnssAnomalyType) = monitor.anomalies.value.filter { it.type == type }

    // ---------- GNSS against network position ----------

    @Test
    fun `network position agreeing with GNSS raises nothing`() {
        repeat(6) {
            repeat(25) { step() }
            networkFix(40.0)
        }
        assertTrue(monitor.anomalies.value.isEmpty())
        val state = monitor.gnssStatus.value!!.detectorState!!
        assertEquals("CONSISTENT", state.positionCrossCheck["State"])
        assertEquals("yes", state.positionCrossCheck["Agreed shortly before at this place"])
    }

    @Test
    fun `GNSS leaving the network position after agreeing with it is reported as spoofing`() {
        repeat(20) { step() }
        networkFix(40.0)
        feedDivergence()
        // the spoofing report needs about thirty seconds of the condition
        repeat(20) { step() }
        networkFix(8_000.0)
        repeat(10) { step() }

        val spoofing = reports(GnssAnomalyType.SPOOFING_DETECTED)
        assertEquals(1, spoofing.size)
        assertEquals(ThreatLevel.HIGH, spoofing[0].severity)
        assertTrue(spoofing[0].contributingFactors.any { it.contains("network-derived position") })
        val analysis = spoofing[0].analysis!!
        assertTrue(analysis.networkPositionChecked)
        assertTrue(analysis.networkPositionSustained)
        assertEquals(8_000.0, analysis.networkPositionOffsetM!!, 50.0)
        assertTrue(spoofing[0].technicalDetails.contains("Independent Cross-Checks"))
        // the disagreement is the spoofing report; it is not stored a second time
        assertTrue(reports(GnssAnomalyType.POSITION_MISMATCH).isEmpty())

        val state = monitor.gnssStatus.value!!.detectorState!!
        assertEquals("SUSTAINED", state.positionCrossCheck["State"])
        assertEquals(SpoofingRiskLevel.HIGH, monitor.gnssStatus.value!!.spoofingRiskLevel)
    }

    @Test
    fun `with the combined spoofing alert off the disagreement is reported by itself`() {
        monitor.applyEnabledPatterns(GnssPattern.values().toSet() - GnssPattern.SPOOFING)
        repeat(20) { step() }
        networkFix(40.0)
        feedDivergence()

        assertTrue(reports(GnssAnomalyType.SPOOFING_DETECTED).isEmpty())
        val mismatch = reports(GnssAnomalyType.POSITION_MISMATCH)
        assertEquals(1, mismatch.size)
        assertEquals(ThreatLevel.HIGH, mismatch[0].severity)
        val detection = monitor.anomalyToDetection(mismatch[0])
        assertEquals(DetectionMethod.GNSS_POSITION_MISMATCH, detection.detectionMethod)
        assertEquals(DeviceType.GNSS_SPOOFER, detection.deviceType)
    }

    @Test
    fun `a disagreement there from the first comparison is MEDIUM and not a spoofing report`() {
        repeat(5) { step() }
        feedDivergence()

        assertTrue(reports(GnssAnomalyType.SPOOFING_DETECTED).isEmpty())
        val mismatch = reports(GnssAnomalyType.POSITION_MISMATCH)
        assertEquals(1, mismatch.size)
        assertEquals(ThreatLevel.MEDIUM, mismatch[0].severity)
        assertTrue(mismatch[0].contributingFactors.any { it.contains("access point that was moved") })
        assertEquals(SpoofingRiskLevel.MEDIUM, monitor.gnssStatus.value!!.spoofingRiskLevel)
    }

    @Test
    fun `one divergent network fix raises nothing`() {
        repeat(20) { step() }
        networkFix(8_000.0)
        repeat(60) { step() }
        assertTrue(monitor.anomalies.value.isEmpty())
    }

    @Test
    fun `network cross-check toggle off compares nothing`() {
        monitor.applyEnabledPatterns(GnssPattern.values().toSet() - GnssPattern.NETWORK_POSITION_CROSSCHECK)
        repeat(20) { step() }
        networkFix(40.0)
        feedDivergence()

        assertTrue(monitor.anomalies.value.isEmpty())
        assertTrue(monitor.gnssStatus.value!!.detectorState!!.positionCrossCheck.isEmpty())
    }

    // ---------- raw measurements ----------

    /** Every "satellite" shows the same changing Doppler: one transmitter, phone being moved. */
    private fun commonModeEpoch(t: Int) = GnssRawConsistency.Epoch(
        nowMs = now,
        timeNanos = 1_000_000_000L * (t + 10),
        discontinuityCount = 0,
        measurements = List(8) { i ->
            GnssRawConsistency.Measurement(
                key = "G${i + 1} L1",
                receivedSvTimeNanos = 0L,
                receivedSvTimeUncertaintyNanos = 10L,
                timeOffsetNanos = 0.0,
                pseudorangeRateMps = 100.0 * (i - 3) + 1.5 * sin(2 * PI / 3.3 * t),
                pseudorangeRateUncertaintyMps = 0.05,
                timeValid = false,
                azimuthDeg = i * 45.0,
                elevationDeg = 15.0 + i * 9.0
            )
        }
    )

    @Test
    fun `Doppler changes common to every satellite alone are evidence but not a stored finding`() {
        repeat(40) { t ->
            step()
            monitor.processRawEpoch(commonModeEpoch(t))
        }

        // One raw check alone (an oscillator, reflections, a receiver fault can do this) is no
        // detection of its own; it stays visible in the detector state and the spoofing evidence
        assertTrue(reports(GnssAnomalyType.SPOOFING_DETECTED).isEmpty())
        assertTrue(reports(GnssAnomalyType.MEASUREMENT_INCONSISTENCY).isEmpty())
        assertEquals("COMMON_ONLY", monitor.gnssStatus.value!!.detectorState!!.rawMeasurements["Doppler common mode"])
    }

    @Test
    fun `common Doppler together with a position disagreement is reported`() {
        var t = 0
        fun rawStep() {
            step()
            monitor.processRawEpoch(commonModeEpoch(t++))
        }
        repeat(4) {
            repeat(25) { rawStep() }
            networkFix(8_000.0)
        }
        repeat(10) { rawStep() }
        // Together the two checks lift the combined spoofing score over its threshold, and the
        // frame-by-frame findings are then listed in that report instead of stored on their own
        // (runAnomalyDetection). The spoofing report needs about thirty seconds of the condition
        // (GnssReportGate.SPOOFING_CONFIRMATION_COUNT), so keep it going that long.
        repeat(20) { rawStep() }
        networkFix(8_000.0)
        repeat(10) { rawStep() }

        val inconsistency = reports(GnssAnomalyType.MEASUREMENT_INCONSISTENCY)
        val spoofingWithDoppler = reports(GnssAnomalyType.SPOOFING_DETECTED)
            .filter { s -> s.contributingFactors.any { it.startsWith("Doppler changes are the same") } }
        assertTrue(
            "anomalies: ${monitor.anomalies.value.map { it.type }}",
            inconsistency.isNotEmpty() || spoofingWithDoppler.isNotEmpty()
        )
        inconsistency.firstOrNull()?.let { finding ->
            assertTrue(finding.analysis!!.dopplerCommonMode)
            assertTrue(finding.contributingFactors.any { it.startsWith("Agrees with another GNSS check") })
            assertEquals(
                DetectionMethod.GNSS_MEASUREMENT_INCONSISTENCY,
                monitor.anomalyToDetection(finding).detectionMethod
            )
        }
    }

    @Test
    fun `raw measurement toggle off assesses nothing`() {
        monitor.applyEnabledPatterns(GnssPattern.values().toSet() - GnssPattern.RAW_MEASUREMENT_CONSISTENCY)
        repeat(40) { t ->
            step()
            monitor.processRawEpoch(commonModeEpoch(t))
        }
        assertTrue(monitor.anomalies.value.isEmpty())
        assertTrue(monitor.gnssStatus.value!!.detectorState!!.rawMeasurements.isEmpty())
    }

    // ---------- dual frequency ----------

    private val l1Hz = 1_575_420_000f
    private val l5Hz = 1_176_450_000f

    /** Every satellite on L1 and, 4 dB weaker, on L5. */
    private fun dualBandSky(frame: Int): List<SatelliteInfo> =
        outdoorSky(frame, l1Hz) + outdoorSky(frame, l5Hz).map { it.copy(cn0DbHz = it.cn0DbHz - 4f) }

    @Test
    fun `second frequency disappearing alone is evidence but not a stored finding`() {
        repeat(40) { step(dualBandSky(frameNo)) }
        assertTrue(reports(GnssAnomalyType.DUAL_BAND_MISMATCH).isEmpty())

        repeat(20) { step(outdoorSky(frameNo, l1Hz)) }

        assertTrue(monitor.anomalies.value.isEmpty())
        assertEquals("SECOND_BAND_MISSING", monitor.gnssStatus.value!!.detectorState!!.dualBand["Verdict"])
    }

    @Test
    fun `second frequency disappearing with a Doppler common mode is a LOW finding`() {
        var t = 0
        fun both(sky: List<SatelliteInfo>) {
            step(sky)
            monitor.processRawEpoch(commonModeEpoch(t++))
        }
        repeat(40) { both(dualBandSky(frameNo)) }
        repeat(20) { both(outdoorSky(frameNo, l1Hz)) }

        val findings = reports(GnssAnomalyType.DUAL_BAND_MISMATCH)
        assertEquals(1, findings.size)
        assertEquals(ThreatLevel.LOW, findings[0].severity)
        assertEquals("SECOND_BAND_MISSING", findings[0].analysis!!.dualBandFinding)
        assertEquals(DetectionMethod.GNSS_DUAL_BAND_MISMATCH, monitor.anomalyToDetection(findings[0]).detectionMethod)
        assertTrue(reports(GnssAnomalyType.SPOOFING_DETECTED).isEmpty())
    }

    @Test
    fun `dual frequency toggle off reports nothing`() {
        monitor.applyEnabledPatterns(GnssPattern.values().toSet() - GnssPattern.DUAL_FREQUENCY)
        repeat(40) { step(dualBandSky(frameNo)) }
        repeat(20) { step(outdoorSky(frameNo, l1Hz)) }
        assertTrue(reports(GnssAnomalyType.DUAL_BAND_MISMATCH).isEmpty())
    }

    // ---------- barometer ----------

    @Test
    fun `GNSS altitude stepping under a flat barometer is stored only with a second check`() {
        repeat(100) { t ->
            step()
            monitor.processPressure(now, 1000.0)
            monitor.processAltitude(now, if (t < 60) 100.0 else 190.0, 5f, 1f)
        }
        assertTrue(monitor.anomalies.value.isEmpty())
        assertEquals("MISMATCH", monitor.gnssStatus.value!!.detectorState!!.barometer["Verdict"])

        monitor.clearHistory()
        repeat(100) { t ->
            step()
            monitor.processPressure(now, 1000.0)
            monitor.processAltitude(now, if (t < 60) 100.0 else 190.0, 5f, 1f)
            monitor.processRawEpoch(commonModeEpoch(t))
        }

        val findings = reports(GnssAnomalyType.ALTITUDE_MISMATCH)
        assertEquals(1, findings.size)
        assertEquals(ThreatLevel.LOW, findings[0].severity)
        assertEquals(90.0, findings[0].analysis!!.altitudeMismatchM!!, 0.5)
        assertEquals(DetectionMethod.GNSS_ALTITUDE_MISMATCH, monitor.anomalyToDetection(findings[0]).detectionMethod)
        assertTrue(reports(GnssAnomalyType.SPOOFING_DETECTED).isEmpty())
    }

    @Test
    fun `barometer toggle off reports nothing`() {
        monitor.applyEnabledPatterns(GnssPattern.values().toSet() - GnssPattern.BARO_ALTITUDE)
        repeat(100) { t ->
            step()
            monitor.processPressure(now, 1000.0)
            monitor.processAltitude(now, if (t < 60) 100.0 else 190.0, 5f, 1f)
        }
        assertTrue(monitor.anomalies.value.isEmpty())
    }

    // ---------- interference episode for the cross-domain analysis ----------

    @Test
    fun `a reported loss is published as an episode while it lasts`() {
        repeat(30) { step() }
        assertNull(monitor.interferenceEpisode.value)

        repeat(14) {
            now += 1_000L
            monitor.processSatelliteFrame(emptyList(), 0, now)
        }
        // Moving at 1 m/s, no receiver gain: a signal loss, not jamming (nothing measured says jamming)
        val loss = reports(GnssAnomalyType.SUDDEN_SIGNAL_LOSS)
        assertEquals(1, loss.size)
        assertTrue(reports(GnssAnomalyType.JAMMING_DETECTED).isEmpty())
        val episode = monitor.interferenceEpisode.value
        assertNotNull(episode)
        assertEquals(loss[0].id, episode!!.anomalyId)
        assertEquals(GnssAnomalyType.SUDDEN_SIGNAL_LOSS, episode.type)
        assertTrue(episode.startedAt <= episode.lastSeenAt)

        // signals return: the episode is over
        repeat(10) { step() }
        assertNull(monitor.interferenceEpisode.value)
    }

    @Test
    fun `the detector state is published with every frame, anomaly or not`() {
        repeat(10) { step() }
        val state = monitor.gnssStatus.value!!.detectorState
        assertNotNull(state)
        assertTrue(state!!.spoofing.containsKey("Score"))
        assertTrue("no interference in progress", state.interference.isEmpty())
        assertEquals(POSITION_WAITING_TEXT, state.positionCrossCheck["State"])
    }

    @Test
    fun `no network fix, or only a stale one, means the position check does not assess`() {
        // GNSS fixes for two minutes and no network fix at all
        repeat(120) { step() }
        var state = monitor.gnssStatus.value!!.detectorState!!
        assertEquals(POSITION_WAITING_TEXT, state.positionCrossCheck["State"])
        assertEquals("nothing but the waiting note", 1, state.positionCrossCheck.size)
        assertTrue(monitor.anomalies.value.isEmpty())

        // One far-off network fix, then none for longer than a result stays current
        networkFix(8_000.0)
        repeat((GnssPositionCrossCheck.RESULT_FRESH_MS / 1_000L).toInt() + 5) { step() }
        state = monitor.gnssStatus.value!!.detectorState!!
        assertEquals(POSITION_WAITING_TEXT, state.positionCrossCheck["State"])
        assertTrue(reports(GnssAnomalyType.POSITION_MISMATCH).isEmpty())
        assertTrue(reports(GnssAnomalyType.SPOOFING_DETECTED).isEmpty())
    }
}
