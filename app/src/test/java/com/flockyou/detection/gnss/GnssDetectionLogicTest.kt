package com.flockyou.detection.gnss

import com.flockyou.data.GnssPattern
import com.flockyou.data.GnssThresholds
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.config.ThresholdMapping
import com.flockyou.detection.gnss.GnssCn0Flatness.Sample
import com.flockyou.detection.gnss.GnssCn0Flatness.Verdict
import com.flockyou.detection.gnss.GnssPositionJumpDetector.Fix
import com.flockyou.detection.gnss.GnssPositionJumpDetector.JumpKind
import com.flockyou.detection.gnss.GnssSignalLossClassifier.Evidence
import com.flockyou.detection.gnss.GnssSignalLossClassifier.Kind
import com.flockyou.detection.gnss.GnssSignalTimeline.ChangeKind
import com.flockyou.detection.gnss.GnssSignalTimeline.ConstellationState
import com.flockyou.detection.gnss.GnssSignalTimeline.Frame
import com.flockyou.monitoring.GnssSatelliteMonitor.AnomalyConfidence
import com.flockyou.monitoring.GnssSatelliteMonitor.ConstellationType
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomalyType
import com.flockyou.monitoring.GnssSatelliteMonitor.SpoofingRiskLevel
import com.flockyou.service.DetectionSettingsGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The time-injected GNSS detection logic in `detection/gnss/`, without Android. */
class GnssDetectionLogicTest {

    // ==================== C/N0 flatness ====================

    /** Ten satellites from 10 to 82 degrees of elevation. */
    private fun sky(band: String = "L1", constellation: String = "GPS", cn0: (Int) -> Double): List<Sample> =
        List(10) { i -> Sample(cn0(i), 10.0 + i * 8, band, constellation) }

    @Test
    fun `an open sky whose strength rises with elevation is normal`() {
        val result = GnssCn0Flatness.assess(sky { i -> 29.8 + i * 1.44 })
        assertEquals(Verdict.NORMAL, result.verdict)
        assertFalse(result.isSuspicious)
    }

    @Test
    fun `the same strength from horizon to zenith is flat`() {
        val result = GnssCn0Flatness.assess(sky { i -> 45.0 + (i % 2) * 0.3 })
        assertEquals(Verdict.FLAT, result.verdict)
        assertTrue(result.isSuspicious)
        assertEquals(setOf("GPS"), result.flatConstellations)
    }

    @Test
    fun `two decibels of scatter with no elevation trend is near flat`() {
        assertEquals(Verdict.NEAR_FLAT, GnssCn0Flatness.assess(sky { i -> 44.0 + (i % 2) * 4.0 }).verdict)
    }

    @Test
    fun `a small spread that still follows elevation is a real sky`() {
        // 3.6 dB from the lowest to the highest satellite: tight, but ordered as physics orders it
        assertEquals(Verdict.NORMAL, GnssCn0Flatness.assess(sky { i -> 40.0 + i * 0.4 }).verdict)
    }

    @Test
    fun `flat but weak is attenuation, and too little sky is not assessable`() {
        val weak = GnssCn0Flatness.assess(sky { 18.0 })
        assertEquals(Verdict.WEAK_UNIFORM, weak.verdict)
        assertFalse(weak.isSuspicious)

        val oneElevation = List(10) { Sample(45.0, 40.0, "L1", "GPS") }
        assertEquals(Verdict.NOT_ASSESSABLE, GnssCn0Flatness.assess(oneElevation).verdict)
        assertEquals(Verdict.NOT_ASSESSABLE, GnssCn0Flatness.assess(sky { 45.0 }.take(5)).verdict)
    }

    @Test
    fun `bands are compared separately`() {
        // L5 is received several dB below L1 on a phone: pooled the two would look "varied"
        val both = sky("L1") { 45.0 } + sky("L5") { 38.0 }
        assertEquals(Verdict.FLAT, GnssCn0Flatness.assess(both).verdict)
    }

    // ==================== Spoofing score ====================

    @Test
    fun `a flat sky alone reaches the report threshold`() {
        val score = GnssSpoofingScorer.score(GnssSpoofingScorer.Evidence(flatness = Verdict.FLAT))
        assertTrue(score >= GnssSpoofingScorer.HIGH_THRESHOLD)
        assertEquals(SpoofingRiskLevel.HIGH, GnssSpoofingScorer.riskLevel(score, assessable = true))
    }

    @Test
    fun `corroboration raises the score to critical`() {
        val flatAndJump = GnssSpoofingScorer.score(
            GnssSpoofingScorer.Evidence(flatness = Verdict.FLAT, recentPositionJump = true)
        )
        assertTrue(flatAndJump >= GnssSpoofingScorer.CRITICAL_THRESHOLD)
        val twoConstellations = GnssSpoofingScorer.score(
            GnssSpoofingScorer.Evidence(flatness = Verdict.FLAT, flatConstellations = 2)
        )
        assertEquals(70f, twoConstellations, 0.001f)
    }

    @Test
    fun `weak indicators alone stay below the report threshold`() {
        val nearFlat = GnssSpoofingScorer.score(GnssSpoofingScorer.Evidence(flatness = Verdict.NEAR_FLAT))
        assertTrue(nearFlat < GnssSpoofingScorer.MEDIUM_THRESHOLD)
        val nearFlatAndClock = GnssSpoofingScorer.score(
            GnssSpoofingScorer.Evidence(flatness = Verdict.NEAR_FLAT, recentClockStep = true)
        )
        assertTrue(nearFlatAndClock >= GnssSpoofingScorer.MEDIUM_THRESHOLD)
        assertTrue(nearFlatAndClock < GnssSpoofingScorer.HIGH_THRESHOLD)

        assertEquals(0f, GnssSpoofingScorer.score(GnssSpoofingScorer.Evidence(lowElevHighSignalCount = 2)), 0.001f)
        assertEquals(30f, GnssSpoofingScorer.score(GnssSpoofingScorer.Evidence(lowElevHighSignalCount = 3)), 0.001f)
        assertEquals(40f, GnssSpoofingScorer.score(GnssSpoofingScorer.Evidence(lowElevHighSignalCount = 9)), 0.001f)
        // A GNSS time step includes the clock step: counted once
        assertEquals(
            40f,
            GnssSpoofingScorer.score(GnssSpoofingScorer.Evidence(recentClockStep = true, recentGnssTimeStep = true)),
            0.001f
        )
    }

    @Test
    fun `no score and nothing tracked is unknown, not none`() {
        assertEquals(SpoofingRiskLevel.UNKNOWN, GnssSpoofingScorer.riskLevel(0f, assessable = false))
        assertEquals(SpoofingRiskLevel.NONE, GnssSpoofingScorer.riskLevel(0f, assessable = true))
    }

    // ==================== Loss grading ====================

    private fun grade(
        kind: Kind,
        durationMs: Long = 30_000L,
        agcDropDb: Double? = null,
        agcResponsive: Boolean = true,
        stationary: Boolean? = null
    ) = GnssSignalLossClassifier.assess(Evidence(kind, durationMs, 20.0, agcDropDb, agcResponsive, stationary))

    @Test
    fun `total loss is graded by receiver gain first`() {
        val jammed = grade(Kind.TOTAL_LOSS, agcDropDb = 8.0)
        assertEquals(GnssAnomalyType.JAMMING_DETECTED, jammed.type)
        assertEquals(AnomalyConfidence.CRITICAL, jammed.confidence)
        assertTrue(jammed.agcEvidence)

        val blocked = grade(Kind.TOTAL_LOSS, agcDropDb = 0.5, stationary = true)
        assertEquals(GnssAnomalyType.SUDDEN_SIGNAL_LOSS, blocked.type)
        assertEquals(AnomalyConfidence.LOW, blocked.confidence)
        assertTrue(blocked.agcCounterEvidence)
    }

    @Test
    fun `a gain reading that never moves is not counter-evidence`() {
        val stuck = grade(Kind.TOTAL_LOSS, durationMs = 600_000L, agcDropDb = 0.0, agcResponsive = false)
        assertEquals(GnssAnomalyType.JAMMING_DETECTED, stuck.type)
        assertEquals(AnomalyConfidence.MEDIUM, stuck.confidence)
        assertFalse(stuck.agcCounterEvidence)
    }

    @Test
    fun `without gain evidence only a stationary device reaches HIGH`() {
        assertEquals(AnomalyConfidence.HIGH, grade(Kind.TOTAL_LOSS, 25_000L, stationary = true).confidence)
        assertEquals(AnomalyConfidence.MEDIUM, grade(Kind.TOTAL_LOSS, 5_000L, stationary = true).confidence)
        assertEquals(AnomalyConfidence.MEDIUM, grade(Kind.TOTAL_LOSS, 600_000L, stationary = false).confidence)
        assertEquals(AnomalyConfidence.MEDIUM, grade(Kind.TOTAL_LOSS, 600_000L, stationary = null).confidence)
        // Still jamming in every one of them: a real jammer stays detectable
        assertEquals(GnssAnomalyType.JAMMING_DETECTED, grade(Kind.TOTAL_LOSS, 600_000L, stationary = false).type)
    }

    @Test
    fun `partial collapse is graded too`() {
        val jammed = grade(Kind.PARTIAL_COLLAPSE, agcDropDb = 6.0)
        assertEquals(GnssAnomalyType.JAMMING_DETECTED, jammed.type)
        assertEquals(AnomalyConfidence.HIGH, jammed.confidence)

        assertNull(grade(Kind.PARTIAL_COLLAPSE, agcDropDb = 0.0).type)

        val still = grade(Kind.PARTIAL_COLLAPSE, stationary = true)
        assertEquals(GnssAnomalyType.JAMMING_DETECTED, still.type)
        assertEquals(AnomalyConfidence.MEDIUM, still.confidence)

        val unknown = grade(Kind.PARTIAL_COLLAPSE)
        assertEquals(GnssAnomalyType.SUDDEN_SIGNAL_LOSS, unknown.type)
        assertEquals(AnomalyConfidence.LOW, unknown.confidence)
    }

    // ==================== AGC ====================

    @Test
    fun `gain is tracked per band and stale samples are not evidence`() {
        val agc = GnssAgcTracker()
        for (i in 1..10) {
            agc.record("GPS L1", 10.0, i * 1_000L, receptionHealthy = true)
            agc.record("GPS L5", 20.0, i * 1_000L, receptionHealthy = true)
        }
        agc.record("GPS L1", 3.0, 11_000L, receptionHealthy = false)
        agc.record("GPS L5", 20.0, 11_000L, receptionHealthy = false)

        val evidence = agc.evidence(11_000L)
        assertEquals(7.0, evidence.maxDropDb!!, 1e-6)
        assertEquals("GPS L1", evidence.droppedBand)
        assertEquals(2, evidence.freshBands)
        assertTrue(evidence.responsive)

        // Interference does not drag the baseline down with it
        for (i in 12..60) agc.record("GPS L1", 3.0, i * 1_000L, receptionHealthy = false)
        assertEquals(7.0, agc.evidence(60_000L).maxDropDb!!, 1e-6)

        val stale = agc.evidence(60_000L + GnssAgcTracker.SAMPLE_MAX_AGE_MS + 1)
        assertNull(stale.maxDropDb)
        assertEquals(0, stale.freshBands)
    }

    @Test
    fun `no baseline, no evidence - and bands are told apart by frequency`() {
        val agc = GnssAgcTracker()
        assertNull(agc.evidence(0L).maxDropDb)
        agc.record("GPS L1", 10.0, 1_000L, receptionHealthy = true)
        agc.record("GPS L1", 2.0, 2_000L, receptionHealthy = false)
        assertNull("one healthy sample is not a baseline", agc.evidence(2_000L).maxDropDb)

        assertEquals("L1", GnssAgcTracker.bandOf(1_575_420_000.0))
        assertEquals("L1", GnssAgcTracker.bandOf(1_602_000_000.0))
        assertEquals("L2", GnssAgcTracker.bandOf(1_227_600_000.0))
        assertEquals("L5", GnssAgcTracker.bandOf(1_176_450_000.0))
        assertEquals("L1", GnssAgcTracker.bandOf(null))
        assertEquals("GPS L5", GnssAgcTracker.bandKey("GPS", 1_176_450_000.0))
    }

    // ==================== Frame history ====================

    private fun healthy(timeMs: Long) = Frame(timeMs, 12, 12, 36.0, 42.0, emptyMap())
    private fun lost(timeMs: Long) = Frame(timeMs, 0, 0, 0.0, 0.0, emptyMap())

    @Test
    fun `a loss is sudden only against frames from the last minute`() {
        val timeline = GnssSignalTimeline()
        for (s in 1..30) timeline.add(healthy(s * 1_000L))
        for (s in 31..35) timeline.add(lost(s * 1_000L))
        // One healthy frame is still inside the recent window
        assertEquals(ChangeKind.NONE, timeline.assessChange(35_000L, 4, 10.0).kind)

        timeline.add(lost(36_000L))
        val change = timeline.assessChange(36_000L, 4, 10.0)
        assertEquals(ChangeKind.TOTAL_LOSS, change.kind)
        assertEquals(42.0, change.dropDb, 1e-6)

        // The same frames with five minutes of silence in between: nothing to compare with
        val gap = GnssSignalTimeline()
        for (s in 1..30) gap.add(healthy(s * 1_000L))
        for (s in 330..336) gap.add(lost(s * 1_000L))
        assertEquals(ChangeKind.NONE, gap.assessChange(336_000L, 4, 10.0).kind)
    }

    @Test
    fun `weaker signals with satellites still tracked are a partial collapse`() {
        val timeline = GnssSignalTimeline()
        for (s in 1..30) timeline.add(healthy(s * 1_000L))
        for (s in 31..36) timeline.add(Frame(s * 1_000L, 12, 10, 24.0, 28.0, emptyMap()))

        val change = timeline.assessChange(36_000L, 4, 10.0)
        assertEquals(ChangeKind.PARTIAL_COLLAPSE, change.kind)
        assertEquals(14.0, change.dropDb, 1e-6)
        // The user's slider: a 20 dB threshold does not call 14 dB a collapse
        assertEquals(ChangeKind.NONE, timeline.assessChange(36_000L, 4, 20.0).kind)
    }

    @Test
    fun `steps are counted between consecutive frames only`() {
        val apart = GnssSignalTimeline()
        apart.add(Frame(1_000L, 10, 10, 40.0, 44.0, emptyMap()))
        apart.add(Frame(100_000L, 10, 10, 25.0, 30.0, emptyMap()))
        assertEquals(0 to 0, apart.countSteps(100_000L, 120_000L, 10.0))

        val adjacent = GnssSignalTimeline()
        adjacent.add(Frame(1_000L, 10, 10, 40.0, 44.0, emptyMap()))
        adjacent.add(Frame(2_000L, 10, 10, 25.0, 30.0, emptyMap()))
        assertEquals(0 to 1, adjacent.countSteps(2_000L, 120_000L, 10.0))
    }

    @Test
    fun `one constellation gone with another unchanged is a dropout`() {
        val before = mapOf(
            ConstellationType.GPS to ConstellationState(8, 38.0),
            ConstellationType.GLONASS to ConstellationState(6, 35.0)
        )
        val glonassGone = GnssConstellationDropout.detect(
            before,
            mapOf(ConstellationType.GPS to ConstellationState(8, 37.5), ConstellationType.GLONASS to ConstellationState(0, 0.0))
        )
        assertEquals(listOf(ConstellationType.GLONASS), glonassGone.map { it.constellation })
        assertEquals(setOf(ConstellationType.GPS), glonassGone[0].witnesses)

        // Everything gone is a loss, not a dropout
        val allGone = mapOf(
            ConstellationType.GPS to ConstellationState(0, 0.0),
            ConstellationType.GLONASS to ConstellationState(0, 0.0)
        )
        assertTrue(GnssConstellationDropout.detect(before, allGone).isEmpty())
    }

    // ==================== Confirmation and cooldown ====================

    @Test
    fun `confirmation counts seconds of the condition, not callbacks`() {
        val gate = GnssReportGate()
        var firstTrue = -1L
        var t = 0L
        while (firstTrue < 0 && t <= 10_000L) {
            if (gate.confirm(GnssAnomalyType.JAMMING_DETECTED, critical = false, nowMs = t)) firstTrue = t
            t += 100L
        }
        // Six observations at least 800 ms apart
        assertEquals(4_000L, firstTrue)

        val critical = GnssReportGate()
        assertFalse(critical.confirm(GnssAnomalyType.JAMMING_DETECTED, true, 0L))
        assertFalse(critical.confirm(GnssAnomalyType.JAMMING_DETECTED, true, 1_000L))
        assertTrue(critical.confirm(GnssAnomalyType.JAMMING_DETECTED, true, 2_000L))

        assertTrue("a position jump is an event", GnssReportGate().confirm(GnssAnomalyType.POSITION_JUMP, false, 0L))
    }

    @Test
    fun `cooldown is five minutes whatever the scan interval, and escalations pass`() {
        assertEquals(300_000L, GnssReportGate.DEFAULT_COOLDOWN_MS)
        val gate = GnssReportGate()
        assertTrue(gate.allow(GnssAnomalyType.JAMMING_DETECTED, ThreatLevel.MEDIUM, 0L))
        assertFalse(gate.allow(GnssAnomalyType.JAMMING_DETECTED, ThreatLevel.MEDIUM, 60_000L))
        assertFalse(gate.allow(GnssAnomalyType.JAMMING_DETECTED, ThreatLevel.LOW, 120_000L))
        assertTrue(gate.allow(GnssAnomalyType.JAMMING_DETECTED, ThreatLevel.HIGH, 121_000L))
        assertFalse(gate.allow(GnssAnomalyType.JAMMING_DETECTED, ThreatLevel.HIGH, 400_000L))
        assertTrue(gate.allow(GnssAnomalyType.JAMMING_DETECTED, ThreatLevel.HIGH, 421_000L))
        // Another type has its own cooldown
        assertTrue(gate.allow(GnssAnomalyType.SPOOFING_DETECTED, ThreatLevel.HIGH, 421_000L))
    }

    @Test
    fun `an episode is reported once however long it lasts`() {
        val gate = GnssReportGate()
        assertTrue(gate.allow(GnssAnomalyType.JAMMING_DETECTED, ThreatLevel.MEDIUM, 0L, episodeId = 7L))
        assertFalse(gate.allow(GnssAnomalyType.JAMMING_DETECTED, ThreatLevel.MEDIUM, 3_600_000L, episodeId = 7L))
        assertTrue(gate.allow(GnssAnomalyType.JAMMING_DETECTED, ThreatLevel.HIGH, 3_601_000L, episodeId = 7L))
        assertTrue(gate.allow(GnssAnomalyType.JAMMING_DETECTED, ThreatLevel.MEDIUM, 7_200_000L, episodeId = 8L))
    }

    // ==================== Receiver clock ====================

    @Test
    fun `GNSS time stepping against the monotonic clock is found only while a fix is held`() {
        fun run(hasFix: Boolean): List<GnssClockAnalyzer.Step> {
            val analyzer = GnssClockAnalyzer()
            val found = ArrayList<GnssClockAnalyzer.Step>()
            for (k in 0..6) {
                // At k = 6 the time decoded from the satellites is two seconds further on
                val fullBias = -1_000_000_000_000L - if (k == 6) 2_000_000_000L else 0L
                found += analyzer.addSample(
                    timeNanos = k * 1_000_000_000L,
                    fullBiasNanos = fullBias,
                    biasNanos = 0.0,
                    discontinuityCount = 0,
                    elapsedRealtimeNanos = 5_000_000_000L + k * 1_000_000_000L,
                    hasFix = hasFix,
                    nowMs = 5_000L + k * 1_000L
                )
            }
            return found
        }
        assertTrue(run(hasFix = true).any { it.kind == GnssClockAnalyzer.StepKind.GNSS_TIME_STEP })
        assertFalse(run(hasFix = false).any { it.kind == GnssClockAnalyzer.StepKind.GNSS_TIME_STEP })
    }

    @Test
    fun `steady oscillator drift is not a step`() {
        val analyzer = GnssClockAnalyzer()
        for (k in 0..120) {
            val steps = analyzer.addSample(
                k * 1_000_000_000L, -1_000_000_000_000L + k * 2_000L, 0.0, 0,
                k * 1_000_000_000L, hasFix = true, nowMs = k * 1_000L
            )
            assertTrue(steps.isEmpty())
        }
        assertEquals(2_000.0, analyzer.rateNsPerSecond()!!, 1.0)
    }

    // ==================== Position ====================

    private fun at(second: Int, latitude: Double, speed: Float? = 0f, accuracy: Float? = 5f) =
        Fix(second * 1_000L, latitude, 13.0, accuracy, speed, 0.2f)

    @Test
    fun `speed that changes faster than any vehicle is a speed step`() {
        val detector = GnssPositionJumpDetector()
        assertNull(detector.onFix(at(1, 52.0, speed = 0f)))
        assertEquals(JumpKind.SPEED_STEP, detector.onFix(at(2, 52.0, speed = 60f))!!.kind)
    }

    @Test
    fun `poor accuracy and the threshold slider absorb a jump`() {
        val vague = GnssPositionJumpDetector()
        vague.onFix(at(1, 52.0, accuracy = 200f))
        assertNull("300 m with 200 m accuracy on both fixes", vague.onFix(at(2, 52.0027, accuracy = 200f)))

        val lax = GnssPositionJumpDetector().apply { thresholdM = 10_000.0 }
        lax.onFix(at(1, 52.0))
        assertNull(lax.onFix(at(2, 52.045)))

        val strict = GnssPositionJumpDetector()
        strict.onFix(at(1, 52.0))
        assertEquals(JumpKind.TELEPORT, strict.onFix(at(2, 52.045))!!.kind)
    }

    @Test
    fun `a position that walks away while the accelerometer shows rest is reported`() {
        fun drift(stillSinceMs: Long?): GnssPositionJumpDetector.Jump? {
            val detector = GnssPositionJumpDetector()
            for (s in 1..20) assertNull(detector.onFix(at(s, 52.0), stillSinceMs))
            // A spoofer with consistent kinematics: 20 m every second at a reported 20 m/s
            for (n in 1..15) {
                detector.onFix(at(20 + n, 52.0 + n * 0.00018, speed = 20f), stillSinceMs)?.let { return it }
            }
            return null
        }
        val jump = drift(stillSinceMs = 0L)
        assertNotNull(jump)
        assertEquals(JumpKind.MOVING_WHILE_AT_REST, jump!!.kind)
        assertNull("without accelerometer data the same track is plausible driving", drift(stillSinceMs = null))
    }

    @Test
    fun `stillness needs a quiet accelerometer and ends with the first shake`() {
        val tracker = InertialStillnessTracker()
        var t = 10_000L
        repeat(100) {            // 20 s at 5 Hz, lying on a table
            tracker.addSample(t, 0f, 0f, 9.81f)
            t += 200L
        }
        assertEquals(10_000L, tracker.stillSinceMs(t))

        repeat(20) {             // picked up
            tracker.addSample(t, if (it % 2 == 0) 4f else 0f, 0f, 9.81f)
            t += 200L
        }
        assertNull(tracker.stillSinceMs(t))
        assertNull("no data for a while is not stillness", InertialStillnessTracker().stillSinceMs(t))
    }

    // ==================== Geometry ====================

    @Test
    fun `DOP needs four satellites and a geometry that is not degenerate`() {
        val ring = listOf(0.0 to 20.0, 90.0 to 20.0, 180.0 to 20.0, 270.0 to 20.0)
        assertNull(GnssDop.compute(ring.take(3)))
        assertNull("all at one elevation: height and clock cannot be separated", GnssDop.compute(ring))

        val withZenith = GnssDop.compute(ring + (0.0 to 90.0))!!
        assertTrue(withZenith.hdop > 0f && withZenith.vdop > 0f)
        assertEquals(
            (withZenith.hdop * withZenith.hdop + withZenith.vdop * withZenith.vdop).toDouble(),
            (withZenith.pdop * withZenith.pdop).toDouble(),
            1e-2
        )

        val more = GnssDop.compute(ring + (0.0 to 90.0) + listOf(45.0 to 50.0, 135.0 to 50.0, 225.0 to 50.0, 315.0 to 50.0))!!
        assertTrue(more.pdop < withZenith.pdop)
    }

    // ==================== Settings wiring ====================

    @Test
    fun `every anomaly type and GNSS method is behind a pattern toggle`() {
        for (type in GnssAnomalyType.values()) {
            assertNotNull(type.name, DetectionSettingsGate.gnssAnomalyPattern(type.name))
        }
        for (method in DetectionMethod.values().filter { it.name.startsWith("GNSS_") }) {
            assertNotNull(method.name, DetectionSettingsGate.gnssPatternForMethod(method))
        }
        assertEquals(GnssPattern.POSITION_JUMP, DetectionSettingsGate.gnssAnomalyPattern("POSITION_JUMP"))
        assertEquals(
            GnssPattern.CONSTELLATION_CROSSCHECK,
            DetectionSettingsGate.gnssAnomalyPattern("CONSTELLATION_DROPOUT")
        )
        // ... and every toggle has at least one anomaly type behind it
        val used = GnssAnomalyType.values().mapNotNull { DetectionSettingsGate.gnssAnomalyPattern(it.name) }.toSet()
        assertEquals(GnssPattern.values().toSet(), used)
    }

    @Test
    fun `position jump slider maps onto the detector threshold`() {
        assertEquals(100.0, ThresholdMapping.gnss(GnssThresholds()).positionJumpThresholdM, 1e-9)
        assertEquals(250.0, ThresholdMapping.gnss(GnssThresholds(positionJumpThreshold = 250.0)).positionJumpThresholdM, 1e-9)
    }
}
