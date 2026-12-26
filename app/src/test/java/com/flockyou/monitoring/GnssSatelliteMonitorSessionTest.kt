package com.flockyou.monitoring

import android.util.Log
import com.flockyou.data.GnssPattern
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.gnss.GnssPositionJumpDetector
import com.flockyou.monitoring.GnssSatelliteMonitor.ConstellationType
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomalyType
import com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo
import com.flockyou.monitoring.GnssSatelliteMonitor.SpoofingRiskLevel
import com.flockyou.testmode.MockGnssState
import com.flockyou.testmode.TestScenarioProvider
import com.flockyou.testmode.scanner.GnssTestFeed
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [GnssSatelliteMonitor] driven through its production entry points (frames, fixes, clock
 * samples, AGC samples) with a simulated clock: one frame per second.
 */
class GnssSatelliteMonitorSessionTest {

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

    // ---------- frame builders ----------

    private fun sat(i: Int, cn0: Float, elevation: Float, used: Boolean = true) = SatelliteInfo(
        svid = i + 1,
        constellation = if (i % 2 == 0) ConstellationType.GPS else ConstellationType.GALILEO,
        cn0DbHz = cn0,
        elevationDegrees = elevation,
        azimuthDegrees = (i * 30f) % 360f,
        hasEphemeris = true,
        hasAlmanac = true,
        usedInFix = used
    )

    /** Healthy open sky: 12 satellites, strength rising with elevation from 30 to 43 dB-Hz. */
    private fun outdoorSky(frame: Int): List<SatelliteInfo> =
        List(12) { i -> sat(i, 30f + i + (frame % 3), 15f + i * 6) }

    /** One transmitter: [count] satellites from 10 degrees upwards, all at 45 dB-Hz. */
    private fun flatSky(count: Int = 12, cn0: Float = 45f): List<SatelliteInfo> =
        List(count) { i -> sat(i, cn0 + (i % 3) * 0.2f, 10f + i * (66f / (count - 1))) }

    private fun frame(satellites: List<SatelliteInfo>) {
        now += 1_000L
        monitor.processSatelliteFrame(satellites, satellites.count { it.usedInFix }, now)
    }

    /**
     * @param agcDb receiver gain reported with every frame, or null for a device without AGC
     * @param speedMps speed of the GNSS fix delivered with every frame, or null for no fixes
     */
    private fun feedOutdoor(frames: Int = 30, agcDb: ((Int) -> Double)? = null, speedMps: Float? = null) {
        repeat(frames) {
            frame(outdoorSky(it))
            if (agcDb != null) monitor.recordAgcSample("GPS L1", agcDb(it), now, receptionHealthy = true)
            if (speedMps != null) {
                monitor.processFix(GnssPositionJumpDetector.Fix(now, 52.0, 13.0, 5f, speedMps, 0.2f))
            }
        }
    }

    /** Every signal gone (tunnel, garage, lift - or a jammer). */
    private fun feedTotalLoss(frames: Int, agcDb: Double? = null) {
        repeat(frames) {
            frame(emptyList())
            if (agcDb != null) monitor.recordAgcSample("GPS L1", agcDb, now, receptionHealthy = false)
        }
    }

    private fun reports(type: GnssAnomalyType) = monitor.anomalies.value.filter { it.type == type }

    private fun setMonitoring(value: Boolean) {
        GnssSatelliteMonitor::class.java.getDeclaredField("isMonitoring").apply {
            isAccessible = true
            setBoolean(monitor, value)
        }
    }

    // ---------- session state reset ----------

    @Test
    fun `stop clears session history so an indoor restart raises no jamming alert`() {
        feedOutdoor()
        setMonitoring(true)
        monitor.stopMonitoring()

        feedTotalLoss(20)

        assertTrue(monitor.anomalies.value.isEmpty())
    }

    @Test
    fun `stop clears the live readings`() {
        feedOutdoor()
        setMonitoring(true)
        assertTrue(monitor.gnssStatus.value != null && monitor.satellites.value.isNotEmpty())

        monitor.stopMonitoring()

        assertEquals(null, monitor.gnssStatus.value)
        assertTrue(monitor.satellites.value.isEmpty())
        assertEquals(null, monitor.measurements.value)
    }

    @Test
    fun `start clears session history too`() {
        feedOutdoor()
        // Registration fails in a unit test (no platform), but the reset runs first
        monitor.startMonitoring()

        feedTotalLoss(20)

        assertTrue(monitor.anomalies.value.isEmpty())
    }

    @Test
    fun `healthy open sky raises nothing and publishes a fix with DOP`() {
        feedOutdoor(120)

        assertTrue(monitor.anomalies.value.isEmpty())
        val status = monitor.gnssStatus.value!!
        assertTrue(status.hasFix)
        assertEquals(SpoofingRiskLevel.NONE, status.spoofingRiskLevel)
        assertFalse(status.jammingDetected)
        assertFalse("no raw measurement event was delivered", status.hasRawMeasurements)
        val hdop = status.hdop
        val pdop = status.pdop
        assertNotNull(hdop)
        assertNotNull(pdop)
        assertTrue(hdop!! > 0f && pdop!! >= hdop)
    }

    // ---------- spoofing ----------

    @Test
    fun `uniform signal strength across the sky is reported as spoofing despite a healthy fix`() {
        repeat(35) { frame(flatSky()) }

        val spoofing = reports(GnssAnomalyType.SPOOFING_DETECTED)
        assertEquals(1, spoofing.size)
        assertEquals(ThreatLevel.HIGH, spoofing[0].severity)
        assertEquals(SpoofingRiskLevel.HIGH, monitor.gnssStatus.value!!.spoofingRiskLevel)
        val analysis = spoofing[0].analysis!!
        assertTrue(analysis.cn0TooUniform)
        assertTrue(analysis.spoofingLikelihood >= 60f)
        assertTrue("a healthy fix must not make it a false positive", analysis.falsePositiveLikelihood < 50f)
        // The uniformity is the spoofing report; it is not stored a second time
        assertTrue(reports(GnssAnomalyType.SIGNAL_UNIFORMITY).isEmpty())

        val detection = monitor.anomalyToDetection(spoofing[0])
        assertEquals(DeviceType.GNSS_SPOOFER, detection.deviceType)
        assertEquals(DetectionMethod.GNSS_SPOOFING, detection.detectionMethod)
    }

    @Test
    fun `the worked spoof case is HIGH after thirty seconds, not before`() {
        repeat(29) { frame(flatSky()) }
        assertTrue(reports(GnssAnomalyType.SPOOFING_DETECTED).isEmpty())
        frame(flatSky())
        val spoofing = reports(GnssAnomalyType.SPOOFING_DETECTED)
        assertEquals(1, spoofing.size)
        assertEquals(ThreatLevel.HIGH, spoofing[0].severity)
    }

    @Test
    fun `a sky that is flat only in scattered frames is not reported`() {
        // Under a roof: the scrambled sky comes out flat now and then, never for long
        repeat(120) { if (it % 2 == 0) frame(flatSky()) else frame(outdoorSky(it)) }

        assertTrue(reports(GnssAnomalyType.SPOOFING_DETECTED).isEmpty())
        assertTrue(reports(GnssAnomalyType.SIGNAL_UNIFORMITY).isEmpty())
    }

    @Test
    fun `more satellites in the fix do not lower the spoofing score`() {
        repeat(35) { frame(flatSky(count = 34)) }

        assertEquals(1, reports(GnssAnomalyType.SPOOFING_DETECTED).size)
    }

    @Test
    fun `uniformly weak signals are indoor attenuation, not spoofing`() {
        repeat(30) { frame(flatSky(cn0 = 18f)) }

        assertTrue(monitor.anomalies.value.isEmpty())
    }

    @Test
    fun `equal strength at one elevation is not assessable`() {
        // What the old variance test flagged: a few satellites that happen to match
        repeat(30) { frame(List(6) { i -> sat(i, 40f, 45f) }) }

        assertTrue(monitor.anomalies.value.isEmpty())
    }

    @Test
    fun `spoofing toggle off leaves the uniformity report, both off report nothing`() {
        monitor.applyEnabledPatterns(setOf(GnssPattern.SIGNAL_ANOMALY))
        repeat(12) { frame(flatSky()) }
        assertTrue(reports(GnssAnomalyType.SPOOFING_DETECTED).isEmpty())
        assertEquals(1, reports(GnssAnomalyType.SIGNAL_UNIFORMITY).size)
        assertEquals(ThreatLevel.MEDIUM, reports(GnssAnomalyType.SIGNAL_UNIFORMITY)[0].severity)

        val other = GnssSatelliteMonitor(mockk(relaxed = true))
        other.applyEnabledPatterns(setOf(GnssPattern.JAMMING, GnssPattern.CLOCK_ANOMALY))
        repeat(12) { other.processSatelliteFrame(flatSky(), 12, 5_000_000L + it * 1_000L) }
        assertTrue(other.anomalies.value.isEmpty())
        assertEquals(SpoofingRiskLevel.NONE, other.gnssStatus.value!!.spoofingRiskLevel)
    }

    // ---------- jamming versus going indoors ----------

    @Test
    fun `sudden total loss with no gain or motion information is a MEDIUM signal loss, not jamming`() {
        feedOutdoor()
        feedTotalLoss(14)

        assertTrue(reports(GnssAnomalyType.JAMMING_DETECTED).isEmpty())
        val loss = reports(GnssAnomalyType.SUDDEN_SIGNAL_LOSS)
        assertEquals(1, loss.size)
        assertEquals(ThreatLevel.MEDIUM, loss[0].severity)
        assertTrue(loss[0].description.contains("environmental"))
        assertFalse(monitor.gnssStatus.value!!.jammingDetected)

        val detection = monitor.anomalyToDetection(loss[0])
        // An observation below HIGH, not a jammer (ObservationDeviceTypes)
        assertEquals(DeviceType.GNSS_ANOMALY, detection.deviceType)
        assertEquals(DetectionMethod.GNSS_SIGNAL_LOSS, detection.detectionMethod)
        // Supporting evidence only for the cross-detector rule, never a jamming band
        val stored = detection.copy(protocol = com.flockyou.data.model.DetectionProtocol.GNSS)
        assertNull(com.flockyou.ai.correlation.BroadbandJammingRule.bandOf(stored))
        assertEquals(
            com.flockyou.ai.correlation.BroadbandJammingRule.Support.GNSS_LOSS,
            com.flockyou.ai.correlation.BroadbandJammingRule.supportOf(stored)
        )
    }

    @Test
    fun `an ongoing loss is one report, not one per minute`() {
        feedOutdoor()
        feedTotalLoss(900)

        assertEquals(1, reports(GnssAnomalyType.SUDDEN_SIGNAL_LOSS).size)
        assertEquals(ThreatLevel.MEDIUM, reports(GnssAnomalyType.SUDDEN_SIGNAL_LOSS)[0].severity)
    }

    @Test
    fun `loss while moving stays MEDIUM however long it lasts`() {
        feedOutdoor(speedMps = 14f)
        feedTotalLoss(120)

        assertTrue(reports(GnssAnomalyType.JAMMING_DETECTED).isEmpty())
        val loss = reports(GnssAnomalyType.SUDDEN_SIGNAL_LOSS)
        assertEquals(1, loss.size)
        assertEquals(ThreatLevel.MEDIUM, loss[0].severity)
    }

    @Test
    fun `loss while standing still escalates to HIGH after twenty seconds, in the same row`() {
        feedOutdoor(speedMps = 0f)
        feedTotalLoss(14)
        val first = reports(GnssAnomalyType.JAMMING_DETECTED).single()
        assertEquals(ThreatLevel.MEDIUM, first.severity)

        feedTotalLoss(26)
        val jamming = reports(GnssAnomalyType.JAMMING_DETECTED)
        assertEquals("the escalation replaces the first report", 1, jamming.size)
        assertEquals(ThreatLevel.HIGH, jamming[0].severity)
        assertEquals("stored in the first report's row", first.id, jamming[0].storedRowKey)
        assertEquals(first.id, monitor.interferenceEpisode.value!!.anomalyId)
    }

    @Test
    fun `a few lost seconds in a long weak spell are not twenty seconds of total loss`() {
        feedOutdoor(speedMps = 0f)
        val weak = outdoorSky(0).map { it.copy(cn0DbHz = it.cn0DbHz - 14f) }
        repeat(60) { frame(weak) }
        assertEquals(ThreatLevel.MEDIUM, reports(GnssAnomalyType.JAMMING_DETECTED).single().severity)

        feedTotalLoss(8)
        repeat(3) { frame(weak) }
        assertEquals(ThreatLevel.MEDIUM, reports(GnssAnomalyType.JAMMING_DETECTED).single().severity)

        // The signals really stay away: HIGH after twenty seconds, as from an open sky
        feedTotalLoss(40)
        assertEquals(ThreatLevel.HIGH, reports(GnssAnomalyType.JAMMING_DETECTED).single().severity)
    }

    @Test
    fun `waiting at a barrier and then driving in is not graded stationary`() {
        feedOutdoor(speedMps = 0f)
        // The last seconds before the loss: rolling in at walking pace
        repeat(3) {
            frame(outdoorSky(it))
            monitor.processFix(GnssPositionJumpDetector.Fix(now, 52.0, 13.0, 5f, 3f, 0.2f))
        }
        feedTotalLoss(40)

        assertTrue(reports(GnssAnomalyType.JAMMING_DETECTED).isEmpty())
        val loss = reports(GnssAnomalyType.SUDDEN_SIGNAL_LOSS)
        assertEquals(1, loss.size)
        assertEquals(ThreatLevel.MEDIUM, loss[0].severity)
    }

    /** Ten accelerometer samples over the last second: at rest, or shaken. */
    private fun accelerometer(still: Boolean) {
        for (k in 0 until 10) {
            val t = now - 900L + k * 100L
            monitor.stillness.addSample(t, if (!still && k % 2 == 0) 3f else 0f, 0f, 9.81f)
        }
    }

    @Test
    fun `the accelerometer showing motion through the loss withdraws the stationary grading`() {
        // Lying still the whole time: the stationary jammer case stays HIGH
        feedOutdoor(speedMps = 0f)
        repeat(40) { frame(emptyList()); accelerometer(still = true) }
        assertEquals(ThreatLevel.HIGH, reports(GnssAnomalyType.JAMMING_DETECTED).single().severity)

        // GNSS speed zero at the onset, but the device is carried through the loss (a lift)
        setUp()
        feedOutdoor(speedMps = 0f)
        repeat(40) { frame(emptyList()); accelerometer(still = false) }
        assertTrue(reports(GnssAnomalyType.JAMMING_DETECTED).none { it.severity == ThreatLevel.HIGH })
    }

    @Test
    fun `receiver gain falling with signals 6 dB weaker is reported as interference`() {
        feedOutdoor(agcDb = { 10.0 })
        repeat(14) {
            frame(outdoorSky(it).map { s -> s.copy(cn0DbHz = s.cn0DbHz - 6f) })
            monitor.recordAgcSample("GPS L1", 3.0, now, receptionHealthy = false)
        }

        val jamming = reports(GnssAnomalyType.JAMMING_DETECTED)
        assertEquals(1, jamming.size)
        assertEquals(ThreatLevel.MEDIUM, jamming[0].severity)
    }

    @Test
    fun `clear history drops the anomaly and event lists and the fix buffers`() {
        monitor.updateLocation(52.0, 13.0)
        monitor.processFix(fix(52.0))
        monitor.processFix(fix(52.045))
        assertTrue(reports(GnssAnomalyType.POSITION_JUMP).isNotEmpty())
        monitor.addTimelineEvent(GnssSatelliteMonitor.GnssEventType.FIX_LOST, "t", "d")

        monitor.clearHistory()

        assertTrue(monitor.anomalies.value.isEmpty())
        assertTrue(monitor.events.value.isEmpty())
        assertNull(monitor.jumpDetector.lastFix)
        assertNull(monitor.currentLatitude)
        assertEquals(
            com.flockyou.detection.gnss.GnssPositionCrossCheck.State.NOT_ASSESSABLE,
            monitor.positionCrossCheck.assess(now).state
        )
    }

    @Test
    fun `stop is idempotent`() {
        monitor.stopMonitoring()
        monitor.stopMonitoring()
        monitor.updateScanInterval(10)
        assertTrue(monitor.anomalies.value.isEmpty())
    }

    @Test
    fun `loss with receiver gain not falling is a LOW signal loss, never jamming`() {
        // A working AGC (its level moves) that rises when the sky is blocked
        feedOutdoor(agcDb = { if (it % 2 == 0) 10.0 else 10.6 })
        feedTotalLoss(20, agcDb = 12.0)

        assertTrue(reports(GnssAnomalyType.JAMMING_DETECTED).isEmpty())
        val loss = reports(GnssAnomalyType.SUDDEN_SIGNAL_LOSS)
        assertEquals(1, loss.size)
        assertEquals(ThreatLevel.LOW, loss[0].severity)
        assertFalse(monitor.gnssStatus.value!!.jammingDetected)
        assertEquals(DetectionMethod.GNSS_SIGNAL_LOSS, monitor.anomalyToDetection(loss[0]).detectionMethod)
        assertTrue(loss[0].analysis!!.isLikelyIndoorSignalLoss)
    }

    @Test
    fun `driving under cover is a timeline event, and jamming once the gain falls`() {
        feedOutdoor(agcDb = { if (it % 2 == 0) 10.0 else 10.6 }, speedMps = 12f)
        feedTotalLoss(20, agcDb = 12.0)
        assertTrue(monitor.anomalies.value.isEmpty())
        assertTrue(monitor.events.value.any { it.title == "GNSS Signals Lost" })

        feedTotalLoss(10, agcDb = 2.0)
        assertEquals(listOf(ThreatLevel.CRITICAL), reports(GnssAnomalyType.JAMMING_DETECTED).map { it.severity })
    }

    @Test
    fun `loss with receiver gain falling is CRITICAL jamming`() {
        feedOutdoor(agcDb = { 10.0 })
        feedTotalLoss(10, agcDb = 2.0)

        val jamming = reports(GnssAnomalyType.JAMMING_DETECTED)
        assertEquals(1, jamming.size)
        assertEquals(ThreatLevel.CRITICAL, jamming[0].severity)
        assertEquals(95, monitor.anomalyToDetection(jamming[0]).threatScore)
    }

    @Test
    fun `partial jamming - satellites still tracked but 15 dB weaker with gain down - is HIGH`() {
        feedOutdoor(agcDb = { 10.0 })
        repeat(14) {
            frame(outdoorSky(it).map { s -> s.copy(cn0DbHz = s.cn0DbHz - 15f) })
            monitor.recordAgcSample("GPS L1", 3.0, now, receptionHealthy = false)
        }

        val jamming = reports(GnssAnomalyType.JAMMING_DETECTED)
        assertEquals(1, jamming.size)
        assertEquals(ThreatLevel.HIGH, jamming[0].severity)
        assertTrue(monitor.gnssStatus.value!!.hasFix)
    }

    @Test
    fun `jamming toggle off - a loss reports nothing`() {
        monitor.applyEnabledPatterns(GnssPattern.values().toSet() - GnssPattern.JAMMING)
        feedOutdoor(agcDb = { 10.0 })
        feedTotalLoss(30, agcDb = 2.0)

        assertTrue(reports(GnssAnomalyType.JAMMING_DETECTED).isEmpty())
        assertTrue(reports(GnssAnomalyType.SUDDEN_SIGNAL_LOSS).isEmpty())
        assertFalse(monitor.gnssStatus.value!!.jammingDetected)
    }

    // ---------- geometry, signal ceiling, constellation dropout ----------

    private fun extra(n: Int, cn0: Float, elevation: Float) = List(n) { i ->
        SatelliteInfo(40 + i, ConstellationType.GPS, cn0, elevation, i * 50f, true, true, true)
    }

    @Test
    fun `strong signals at the horizon are an elevation anomaly, gated by the geometry toggle`() {
        repeat(10) { frame(outdoorSky(it) + extra(7, cn0 = 45f, elevation = 2f)) }
        val anomalies = reports(GnssAnomalyType.ELEVATION_ANOMALY)
        assertEquals(1, anomalies.size)
        assertEquals(ThreatLevel.HIGH, anomalies[0].severity)
        assertEquals(DetectionMethod.GNSS_GEOMETRY_ANOMALY, monitor.anomalyToDetection(anomalies[0]).detectionMethod)

        val off = GnssSatelliteMonitor(mockk(relaxed = true))
        off.applyEnabledPatterns(GnssPattern.values().toSet() - GnssPattern.GEOMETRY_ANOMALY)
        repeat(10) {
            off.processSatelliteFrame(outdoorSky(it) + extra(7, 45f, 2f), 19, 9_000_000L + it * 1_000L)
        }
        assertTrue(off.anomalies.value.none { it.type == GnssAnomalyType.ELEVATION_ANOMALY })
    }

    @Test
    fun `tracked satellites below the horizon are impossible geometry`() {
        repeat(8) { frame(outdoorSky(it) + extra(2, cn0 = 40f, elevation = -20f)) }

        val anomalies = reports(GnssAnomalyType.IMPOSSIBLE_GEOMETRY)
        assertEquals(1, anomalies.size)
        assertEquals(ThreatLevel.HIGH, anomalies[0].severity)
    }

    @Test
    fun `signals above what a satellite can deliver are a signal anomaly`() {
        repeat(8) { frame(outdoorSky(it) + extra(2, cn0 = 58f, elevation = 50f)) }

        val anomalies = reports(GnssAnomalyType.CN0_SPIKE)
        assertEquals(1, anomalies.size)
        assertEquals(ThreatLevel.MEDIUM, anomalies[0].severity)
        assertEquals(DetectionMethod.GNSS_SIGNAL_ANOMALY, monitor.anomalyToDetection(anomalies[0]).detectionMethod)
    }

    /** Galileo no longer received, GPS untouched. */
    private fun galileoGone(frame: Int) = outdoorSky(frame).map {
        if (it.constellation == ConstellationType.GALILEO) it.copy(cn0DbHz = 0f, usedInFix = false) else it
    }

    @Test
    fun `one constellation vanishing while another carries on is a dropout, not jamming`() {
        feedOutdoor()
        repeat(16) { frame(galileoGone(it)) }

        assertTrue(reports(GnssAnomalyType.JAMMING_DETECTED).isEmpty())
        val dropouts = reports(GnssAnomalyType.CONSTELLATION_DROPOUT)
        assertEquals(1, dropouts.size)
        assertEquals(ThreatLevel.MEDIUM, dropouts[0].severity)
        assertEquals(listOf(ConstellationType.GALILEO), dropouts[0].affectedConstellations)
        assertEquals(
            DetectionMethod.GNSS_CONSTELLATION_ANOMALY,
            monitor.anomalyToDetection(dropouts[0]).detectionMethod
        )
    }

    @Test
    fun `constellation cross-check toggle off - no dropout report`() {
        monitor.applyEnabledPatterns(GnssPattern.values().toSet() - GnssPattern.CONSTELLATION_CROSSCHECK)
        feedOutdoor()
        repeat(16) { frame(galileoGone(it)) }

        assertTrue(reports(GnssAnomalyType.CONSTELLATION_DROPOUT).isEmpty())
    }

    // ---------- position jump ----------

    private fun fix(lat: Double, speed: Float = 0f): GnssPositionJumpDetector.Fix {
        now += 1_000L
        return GnssPositionJumpDetector.Fix(now, lat, 13.0, 5f, speed, 0.2f)
    }

    @Test
    fun `a five kilometre jump in one second is a position jump`() {
        monitor.processFix(fix(52.0))
        monitor.processFix(fix(52.0))
        monitor.processFix(fix(52.045))   // about 5 km north

        val jumps = reports(GnssAnomalyType.POSITION_JUMP)
        assertEquals(1, jumps.size)
        assertEquals(ThreatLevel.HIGH, jumps[0].severity)
        val detection = monitor.anomalyToDetection(jumps[0])
        assertEquals(DetectionMethod.GNSS_POSITION_JUMP, detection.detectionMethod)
        assertEquals(DeviceType.GNSS_SPOOFER, detection.deviceType)
    }

    @Test
    fun `driving raises no position jump, and the toggle switches the check off`() {
        // 30 m/s: 0.00027 degrees of latitude per second
        repeat(60) { monitor.processFix(fix(52.0 + it * 0.00027, speed = 30f)) }
        assertTrue(monitor.anomalies.value.isEmpty())

        monitor.applyEnabledPatterns(GnssPattern.values().toSet() - GnssPattern.POSITION_JUMP)
        monitor.processFix(fix(53.0, speed = 30f))
        assertTrue(monitor.anomalies.value.isEmpty())
    }

    @Test
    fun `a position jump under a flat sky makes the spoofing report CRITICAL`() {
        monitor.processFix(fix(52.0))
        monitor.processFix(fix(52.045))
        repeat(30) { frame(flatSky()) }

        val spoofing = reports(GnssAnomalyType.SPOOFING_DETECTED)
        assertEquals(1, spoofing.size)
        assertEquals(ThreatLevel.CRITICAL, spoofing[0].severity)
        assertNotNull(spoofing[0].analysis!!.positionJumpMeters)
    }

    // ---------- receiver clock ----------

    /** Sample [k] of a clock drifting 100 ns/s, with [extraBiasNs] added to the bias. */
    private fun clockSample(k: Int, extraBiasNs: Long = 0L, discontinuity: Int = 0) {
        now += 1_000L
        monitor.processClockSample(
            timeNanos = k * 1_000_000_000L,
            fullBiasNanos = -1_300_000_000_000_000_000L + k * 100L + extraBiasNs,
            biasNanos = 0.0,
            discontinuityCount = discontinuity,
            elapsedRealtimeNanos = now * 1_000_000L,
            nowMs = now
        )
    }

    @Test
    fun `a five millisecond clock step with no announced reset is a MEDIUM clock anomaly`() {
        repeat(8) { clockSample(it) }
        assertTrue(monitor.anomalies.value.isEmpty())

        clockSample(8, extraBiasNs = 5_000_000L)
        clockSample(9, extraBiasNs = 5_000_000L)   // back at the old rate: it was a step

        val clock = reports(GnssAnomalyType.CLOCK_ANOMALY)
        assertEquals(1, clock.size)
        assertEquals(ThreatLevel.MEDIUM, clock[0].severity)
        assertEquals(DetectionMethod.GNSS_CLOCK_ANOMALY, monitor.anomalyToDetection(clock[0]).detectionMethod)
    }

    @Test
    fun `three clock steps within a minute are a HIGH clock anomaly`() {
        repeat(30) { clockSample(it, extraBiasNs = 300_000L * (it / 8).coerceAtMost(3)) }

        assertEquals(listOf(ThreatLevel.HIGH), reports(GnssAnomalyType.CLOCK_ANOMALY).map { it.severity })
    }

    @Test
    fun `a condition that goes on is one row, one that came back is another`() {
        // A step every 20 seconds for half an hour: reported every five minutes
        repeat(1_800) { clockSample(it, extraBiasNs = 2_000_000L * (it / 20)) }
        val first = reports(GnssAnomalyType.CLOCK_ANOMALY)
        assertEquals(1, first.size)

        // Quiet for a quarter of an hour, then again
        repeat(900) { clockSample(1_800 + it, extraBiasNs = 2_000_000L * 89) }
        repeat(60) { clockSample(2_700 + it, extraBiasNs = 2_000_000L * (89 + it / 20)) }
        val rows = reports(GnssAnomalyType.CLOCK_ANOMALY).map { it.storedRowKey }.distinct()
        assertEquals(2, rows.size)
        assertTrue(first[0].storedRowKey in rows)
    }

    @Test
    fun `the diagnostics name the clock state and carry no position`() {
        monitor.updateLocation(52.123456, 13.654321)
        repeat(40) { clockSample(it) }
        frame(outdoorSky(0))

        val text = monitor.diagnosticLines().joinToString("\n")
        assertTrue(text, text.contains("clock: rateNsPerS=100 rateChanges=0"))
        assertFalse(text, text.contains("52.1") || text.contains("13.6"))
    }

    @Test
    fun `a clock rate learnt wrongly at the start raises nothing and is no spoofing evidence`() {
        // 1.6 ms/s for four seconds, then a normal oscillator for ten minutes
        repeat(600) { clockSample(it, extraBiasNs = 1_600_000L * it.coerceAtMost(4)) }
        frame(outdoorSky(0))

        assertTrue(monitor.anomalies.value.isEmpty())
        assertEquals(SpoofingRiskLevel.NONE, monitor.gnssStatus.value!!.spoofingRiskLevel)
    }

    @Test
    fun `a clock reset the receiver announces is not an anomaly`() {
        repeat(8) { clockSample(it) }
        clockSample(8, extraBiasNs = 5_000_000L, discontinuity = 1)
        repeat(8) { clockSample(9 + it, extraBiasNs = 5_000_000L, discontinuity = 1) }

        assertTrue(monitor.anomalies.value.isEmpty())
    }

    @Test
    fun `a small clock step is not reported alone, and the toggle switches the check off`() {
        repeat(8) { clockSample(it) }
        clockSample(8, extraBiasNs = 300_000L)   // 300 us: counted, below the 1 ms report level
        clockSample(9, extraBiasNs = 300_000L)
        assertTrue(monitor.anomalies.value.isEmpty())

        val other = GnssSatelliteMonitor(mockk(relaxed = true))
        other.applyEnabledPatterns(GnssPattern.values().toSet() - GnssPattern.CLOCK_ANOMALY)
        repeat(10) { k ->
            other.processClockSample(
                k * 1_000_000_000L, -1_300_000_000_000_000_000L + k * 100L + if (k >= 8) 5_000_000L else 0L,
                0.0, 0, (2_000_000L + k * 1_000L) * 1_000_000L, 2_000_000L + k * 1_000L
            )
        }
        assertTrue(other.anomalies.value.isEmpty())
    }

    // ---------- mapping ----------

    @Test
    fun `interference is stored as a jammer, counterfeit signals as a spoofer`() {
        assertEquals(DeviceType.GNSS_JAMMER, monitor.deviceTypeFor(GnssAnomalyType.JAMMING_DETECTED))
        assertEquals(DeviceType.GNSS_JAMMER, monitor.deviceTypeFor(GnssAnomalyType.SUDDEN_SIGNAL_LOSS))
        assertEquals(DeviceType.GNSS_SPOOFER, monitor.deviceTypeFor(GnssAnomalyType.SPOOFING_DETECTED))
        assertEquals(DeviceType.GNSS_SPOOFER, monitor.deviceTypeFor(GnssAnomalyType.POSITION_JUMP))
    }

    // ---------- test mode runs the real detector ----------

    @Test
    fun `test mode spoofing scenario is detected by the production monitor`() {
        val state = TestScenarioProvider().getScenarioDataById("gnss_spoofing").gnssState!!
        val feed = GnssTestFeed(mockk(relaxed = true))

        val detections = feed.feed(state)

        assertEquals(1, detections.size)
        assertEquals(DetectionMethod.GNSS_SPOOFING, detections[0].detectionMethod)
        assertEquals(DeviceType.GNSS_SPOOFER, detections[0].deviceType)
        assertTrue(detections[0].matchedPatterns!!.contains("TEST_MODE"))
        assertTrue("already reported: nothing new on the next emission", feed.feed(state).isEmpty())
    }

    @Test
    fun `test mode jamming state is detected, a healthy sky is not`() {
        val healthy = TestScenarioProvider().getScenarioDataById("gnss_spoofing").gnssState!!.satellites
            .mapIndexed { i, s -> s.copy(cn0DbHz = 30.0 + i * 2) }
        val jam = MockGnssState(
            satellites = emptyList(),
            cn0Average = 0.0,
            hdop = 99.0,
            isJammed = true,
            baselineSatellites = healthy,
            agcDropDb = 8.0
        )
        val feed = GnssTestFeed(mockk(relaxed = true))
        val detections = feed.feed(jam)
        assertEquals(1, detections.size)
        assertEquals(DetectionMethod.GNSS_JAMMING, detections[0].detectionMethod)
        assertEquals(DeviceType.GNSS_JAMMER, detections[0].deviceType)
        assertEquals(ThreatLevel.CRITICAL, detections[0].threatLevel)

        val quiet = GnssTestFeed(mockk(relaxed = true))
        val calm = MockGnssState(satellites = healthy, cn0Average = 37.0, hdop = 1.0)
        repeat(5) { assertTrue(quiet.feed(calm).isEmpty()) }
        assertNull(quiet.feed(calm).firstOrNull())
    }
}
