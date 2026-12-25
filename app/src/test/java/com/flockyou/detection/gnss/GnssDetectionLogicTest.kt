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

    /** Six satellites from 10 to 70 degrees: [offsets] around [base], no elevation trend. */
    private fun group(constellation: String, base: Double, offsets: List<Double>) =
        offsets.mapIndexed { i, o -> Sample(base + o, 10.0 + i * 12, "L1", constellation) }

    /** A scrambled sky (roof, car): about 2.2 dB of scatter, strength falling slightly with elevation. */
    private val scrambled = listOf(3.0, -2.0, 1.0, -3.0, 2.0, -1.0)

    /** Under 1 dB of scatter: what a six-satellite group shows by chance in about one frame in six. */
    private val flatByChance = listOf(1.0, -1.0, 0.5, -1.5, 1.0, 0.0)

    @Test
    fun `one small group flat by chance in a scrambled sky is not a flat sky`() {
        val sky = group("GPS", 40.0, scrambled) + group("Galileo", 37.0, scrambled) +
            group("GLONASS", 43.0, flatByChance) + group("BeiDou", 39.0, scrambled)
        val result = GnssCn0Flatness.assess(sky)
        assertEquals(Verdict.NEAR_FLAT, result.verdict)
        assertEquals("still listed as flat on its own", setOf("GLONASS"), result.flatConstellations)

        // With the weak indicators a roof also produces, it stays below a report
        val score = GnssSpoofingScorer.score(
            GnssSpoofingScorer.Evidence(
                flatness = result.verdict,
                missingExpectedConstellations = true,
                dualBand = GnssDualBandCheck.Verdict.SECOND_BAND_MISSING
            )
        )
        assertTrue(score < GnssSpoofingScorer.HIGH_THRESHOLD)
    }

    @Test
    fun `most constellations flat, or one large flat group, is a flat sky`() {
        // A simulator with a different power per constellation: the pooled sky is not flat
        val allFlat = group("GPS", 40.0, flatByChance) + group("Galileo", 37.0, flatByChance) +
            group("GLONASS", 43.0, flatByChance) + group("BeiDou", 39.0, scrambled)
        assertEquals(Verdict.FLAT, GnssCn0Flatness.assess(allFlat).verdict)

        // A GPS-only spoofer with ten GPS satellites next to real Galileo signals
        val gpsOnly = sky(constellation = "GPS") { i -> 45.0 + (i % 2) * 0.3 } +
            group("Galileo", 33.0, listOf(-4.0, -1.0, 0.0, 2.0, 4.0, 6.0))
        assertEquals(Verdict.FLAT, GnssCn0Flatness.assess(gpsOnly).verdict)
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
        val flatAndClock = GnssSpoofingScorer.score(
            GnssSpoofingScorer.Evidence(flatness = Verdict.FLAT, recentClockStep = true)
        )
        assertTrue(flatAndClock >= GnssSpoofingScorer.CRITICAL_THRESHOLD)
        val flatAndSecondBand = GnssSpoofingScorer.score(
            GnssSpoofingScorer.Evidence(flatness = Verdict.FLAT, dualBand = GnssDualBandCheck.Verdict.SECOND_BAND_MISSING)
        )
        assertTrue(flatAndSecondBand >= GnssSpoofingScorer.CRITICAL_THRESHOLD)
        // A second flat constellation is the same observation, a mock app is common: HIGH, not CRITICAL
        val twoConstellations = GnssSpoofingScorer.score(
            GnssSpoofingScorer.Evidence(flatness = Verdict.FLAT, flatConstellations = 2)
        )
        assertEquals(70f, twoConstellations, 0.001f)
        val flatAndMock = GnssSpoofingScorer.score(GnssSpoofingScorer.Evidence(flatness = Verdict.FLAT, mockProvider = true))
        assertEquals(70f, flatAndMock, 0.001f)
    }

    @Test
    fun `weak indicators together are capped below the report threshold`() {
        val roof = GnssSpoofingScorer.score(
            GnssSpoofingScorer.Evidence(
                flatness = Verdict.NEAR_FLAT,
                dualBand = GnssDualBandCheck.Verdict.SECOND_BAND_MISSING,
                missingExpectedConstellations = true
            )
        )
        assertEquals("30 + 20 + 10 used to be a HIGH alert", 50f, roof, 0.001f)
        val everythingWeak = GnssSpoofingScorer.score(
            GnssSpoofingScorer.Evidence(
                flatness = Verdict.NEAR_FLAT, noEphemeris = true, missingExpectedConstellations = true,
                mockProvider = true, agcDropWithHealthyFix = true, dopplerCommonMode = true,
                codeCarrierMismatch = true, dualBand = GnssDualBandCheck.Verdict.SECOND_BAND_MISSING,
                altitudeMismatch = true, networkPosition = GnssPositionCrossCheck.State.DIVERGENT
            )
        )
        assertEquals(GnssSpoofingScorer.WEAK_INDICATORS_MAX, everythingWeak, 0.001f)
        assertTrue(everythingWeak < GnssSpoofingScorer.HIGH_THRESHOLD)
        // A strong indicator is added in full on top
        val withJump = GnssSpoofingScorer.score(
            GnssSpoofingScorer.Evidence(flatness = Verdict.NEAR_FLAT, recentPositionJump = true, dualBand = GnssDualBandCheck.Verdict.SECOND_BAND_MISSING)
        )
        assertEquals(80f, withJump, 0.001f)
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
    fun `gain that did not fall on a moving device is going under cover and not reported`() {
        for (kind in Kind.values()) {
            assertNull(kind.name, grade(kind, agcDropDb = 0.5, stationary = false).type)
            // Any one of the two missing, and it is still reported
            assertNotNull(kind.name, grade(kind, agcDropDb = 0.5, stationary = null).type)
            assertNotNull(kind.name, grade(kind, agcDropDb = 0.5, stationary = true).type)
            assertNotNull(kind.name, grade(kind, agcDropDb = 0.5, agcResponsive = false, stationary = false).type)
            assertNotNull(kind.name, grade(kind, stationary = false).type)
            assertEquals(GnssAnomalyType.JAMMING_DETECTED, grade(kind, agcDropDb = 8.0, stationary = false).type)
        }
    }

    @Test
    fun `a gain reading that never moves is not counter-evidence`() {
        val stuck = grade(Kind.TOTAL_LOSS, durationMs = 600_000L, agcDropDb = 0.0, agcResponsive = false)
        // Not counter-evidence, not evidence either: a signal loss at MEDIUM, not LOW
        assertEquals(GnssAnomalyType.SUDDEN_SIGNAL_LOSS, stuck.type)
        assertEquals(AnomalyConfidence.MEDIUM, stuck.confidence)
        assertFalse(stuck.agcCounterEvidence)
    }

    @Test
    fun `without gain evidence only a stationary device reaches HIGH`() {
        assertEquals(AnomalyConfidence.HIGH, grade(Kind.TOTAL_LOSS, 25_000L, stationary = true).confidence)
        assertEquals(AnomalyConfidence.MEDIUM, grade(Kind.TOTAL_LOSS, 5_000L, stationary = true).confidence)
        assertEquals(GnssAnomalyType.JAMMING_DETECTED, grade(Kind.TOTAL_LOSS, 5_000L, stationary = true).type)
        assertEquals(AnomalyConfidence.MEDIUM, grade(Kind.TOTAL_LOSS, 600_000L, stationary = false).confidence)
        assertEquals(AnomalyConfidence.MEDIUM, grade(Kind.TOTAL_LOSS, 600_000L, stationary = null).confidence)
        // No interference evidence: reported at the same level, as a signal loss (stored as
        // GNSS_SIGNAL_LOSS, which the broadband jamming rule takes as supporting only)
        assertEquals(GnssAnomalyType.SUDDEN_SIGNAL_LOSS, grade(Kind.TOTAL_LOSS, 600_000L, stationary = false).type)
        assertEquals(GnssAnomalyType.SUDDEN_SIGNAL_LOSS, grade(Kind.TOTAL_LOSS, 600_000L, stationary = null).type)
    }

    @Test
    fun `motion is judged in the seconds before the onset and through the loss`() {
        // Thirty seconds at a barrier, then driving in: the last fixes are moving
        assertEquals(false, GnssSignalLossClassifier.stationaryAtOnset(listOf(0.0, 2.5, 3.0), null, 100_000L))
        assertEquals(true, GnssSignalLossClassifier.stationaryAtOnset(listOf(0.1, 0.0, 0.2), null, 100_000L))
        // Too few fixes: the accelerometer decides, otherwise unknown
        assertEquals(true, GnssSignalLossClassifier.stationaryAtOnset(listOf(0.0), 80_000L, 100_000L))
        assertNull(GnssSignalLossClassifier.stationaryAtOnset(emptyList(), 95_000L, 100_000L))
        assertNull(GnssSignalLossClassifier.stationaryAtOnset(emptyList(), null, 100_000L))

        // At rest since before the onset: not moved. Rest began after it, or moving now: moved
        assertFalse(GnssSignalLossClassifier.movedDuringLoss(true, 50_000L, 100_000L))
        assertTrue(GnssSignalLossClassifier.movedDuringLoss(true, 104_000L, 100_000L))
        assertTrue(GnssSignalLossClassifier.movedDuringLoss(true, null, 100_000L))
        assertFalse("no accelerometer data, no judgement", GnssSignalLossClassifier.movedDuringLoss(false, null, 100_000L))

        val tracker = InertialStillnessTracker()
        assertFalse(tracker.isReporting(0L))
        tracker.addSample(1_000L, 0f, 0f, 9.81f)
        assertTrue(tracker.isReporting(2_000L))
        assertFalse(tracker.isReporting(10_000L))
    }

    @Test
    fun `receiver gain falling with a moderate signal fall is reported as interference`() {
        val moderate = GnssSignalLossClassifier.assess(
            Evidence(Kind.PARTIAL_COLLAPSE, 10_000L, 6.0, 7.0, true, null, belowCollapseThreshold = true)
        )
        assertEquals(GnssAnomalyType.JAMMING_DETECTED, moderate.type)
        assertEquals(AnomalyConfidence.MEDIUM, moderate.confidence)
    }

    @Test
    fun `a small gain fall on a moving device is held at medium and a large one is not`() {
        // The Pixel case: signal fell 8 dB, gain 5.3 dB, as the phone was carried indoors
        val indoors = GnssSignalLossClassifier.assess(Evidence(Kind.PARTIAL_COLLAPSE, 30_000L, 8.0, 5.3, true, false))
        assertEquals(GnssAnomalyType.JAMMING_DETECTED, indoors.type)
        assertEquals(AnomalyConfidence.MEDIUM, indoors.confidence)
        assertTrue(indoors.description.contains("going under cover"))
        // Twice the limit: HIGH whatever the motion
        assertEquals(AnomalyConfidence.HIGH, grade(Kind.PARTIAL_COLLAPSE, agcDropDb = 10.0, stationary = false).confidence)
        // Not moving, or motion unknown: HIGH as before
        assertEquals(AnomalyConfidence.HIGH, grade(Kind.PARTIAL_COLLAPSE, agcDropDb = 5.3, stationary = true).confidence)
        assertEquals(AnomalyConfidence.HIGH, grade(Kind.PARTIAL_COLLAPSE, agcDropDb = 5.3).confidence)
        // A total loss with a gain fall stays CRITICAL on a moving device
        assertEquals(AnomalyConfidence.CRITICAL, grade(Kind.TOTAL_LOSS, agcDropDb = 5.3, stationary = false).confidence)
    }

    @Test
    fun `partial collapse is graded too`() {
        val jammed = grade(Kind.PARTIAL_COLLAPSE, agcDropDb = 6.0)
        assertEquals(GnssAnomalyType.JAMMING_DETECTED, jammed.type)
        assertEquals(AnomalyConfidence.HIGH, jammed.confidence)

        // Gain unchanged: almost certainly obstruction, still kept as a LOW signal loss
        val obstructed = grade(Kind.PARTIAL_COLLAPSE, agcDropDb = 0.0)
        assertEquals(GnssAnomalyType.SUDDEN_SIGNAL_LOSS, obstructed.type)
        assertEquals(AnomalyConfidence.LOW, obstructed.confidence)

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
    fun `a receiver that just started again has not lost its signals`() {
        val timeline = GnssSignalTimeline()
        for (s in 1..20) timeline.add(healthy(s * 1_000L))
        // Engine off for 20 s, then the first frames with nothing acquired yet
        for (s in 40..44) {
            timeline.add(lost(s * 1_000L))
            assertEquals("at $s s", ChangeKind.NONE, timeline.assessChange(s * 1_000L, 4, 10.0).kind)
        }
        // Still nothing after the whole recent window: now it is a loss
        timeline.add(lost(45_000L))
        assertEquals(ChangeKind.TOTAL_LOSS, timeline.assessChange(45_000L, 4, 10.0).kind)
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
    fun `the collapse threshold compares median with median`() {
        val timeline = GnssSignalTimeline()
        for (s in 1..30) timeline.add(healthy(s * 1_000L))
        // A true 10 dB collapse with estimator noise; the best frame is only 9.5 dB down
        listOf(32.5, 31.5, 31.9, 31.8, 32.0, 32.1).forEachIndexed { i, strong ->
            timeline.add(Frame((31 + i) * 1_000L, 12, 10, 26.0, strong, emptyMap()))
        }
        val change = timeline.assessChange(36_000L, 4, 10.0)
        assertEquals(ChangeKind.PARTIAL_COLLAPSE, change.kind)
        assertEquals(10.05, change.dropDb, 0.01)
    }

    @Test
    fun `a slow ramp under a receiver gain drop is not learnt into the baseline`() {
        fun ramp(agcDepressed: Boolean): ChangeKind {
            val timeline = GnssSignalTimeline()
            for (s in 1..30) timeline.add(healthy(s * 1_000L))
            // 0.25 dB per second for a minute
            for (s in 31..90) {
                timeline.add(Frame(s * 1_000L, 12, 12, 36.0, 42.0 - (s - 30) * 0.25, emptyMap(), agcDepressed))
            }
            return timeline.assessChange(90_000L, 4, 10.0).kind
        }
        assertEquals("learnt as the new normal", ChangeKind.NONE, ramp(agcDepressed = false))
        assertEquals(ChangeKind.PARTIAL_COLLAPSE, ramp(agcDepressed = true))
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
    fun `flatness-driven reports need an unbroken run of frames`() {
        val gate = GnssReportGate()
        // Flat in every other frame for two minutes, as a scrambled sky can be: never confirmed
        for (s in 0 until 120) {
            if (s % 2 == 0) {
                assertFalse(gate.confirm(GnssAnomalyType.SPOOFING_DETECTED, false, s * 1_000L))
            } else {
                gate.miss(GnssAnomalyType.SPOOFING_DETECTED)
            }
        }
        // A transmitter: thirty frames in a row, about thirty seconds
        var confirmedAt = -1
        for (s in 0 until 40) {
            if (gate.confirm(GnssAnomalyType.SPOOFING_DETECTED, false, 200_000L + s * 1_000L)) {
                confirmedAt = s
                break
            }
        }
        assertEquals(29, confirmedAt)
        assertFalse("a run with non-critical frames is not CRITICAL", gate.lastRunAllCritical(GnssAnomalyType.SPOOFING_DETECTED))

        // CRITICAL confidence does not shorten the run (three seconds of a flat indoor sky
        // raised a CRITICAL alert on a phone lying still), and the run is CRITICAL only when
        // every frame was
        val crit = GnssReportGate()
        for (s in 0 until 29) assertFalse(crit.confirm(GnssAnomalyType.SPOOFING_DETECTED, true, s * 1_000L))
        assertTrue(crit.confirm(GnssAnomalyType.SPOOFING_DETECTED, true, 29_000L))
        assertTrue(crit.lastRunAllCritical(GnssAnomalyType.SPOOFING_DETECTED))

        // Estimator noise: a real flat sky drops the odd frame; rare, short misses keep the run
        val noisy = GnssReportGate()
        var noisyAt = -1
        for (s in 0 until 60) {
            if (s == 12 || s == 13 || s == 25) { noisy.miss(GnssAnomalyType.SPOOFING_DETECTED); continue }
            if (noisy.confirm(GnssAnomalyType.SPOOFING_DETECTED, false, s * 1_000L)) { noisyAt = s; break }
        }
        assertEquals(32, noisyAt)
        // Three misses in a row break it
        val broken = GnssReportGate()
        for (s in 0 until 20) broken.confirm(GnssAnomalyType.SPOOFING_DETECTED, false, s * 1_000L)
        repeat(3) { broken.miss(GnssAnomalyType.SPOOFING_DETECTED) }
        assertEquals(0, broken.pendingCount(GnssAnomalyType.SPOOFING_DETECTED))

        // Other conditions still count any observations in their window
        val jam = GnssReportGate()
        jam.confirm(GnssAnomalyType.JAMMING_DETECTED, false, 0L)
        jam.miss(GnssAnomalyType.JAMMING_DETECTED)
        assertEquals(1, jam.pendingCount(GnssAnomalyType.JAMMING_DETECTED))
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
    fun `without the receiver's own timestamp GNSS time is not checked against the phone clock`() {
        val analyzer = GnssClockAnalyzer()
        val found = ArrayList<GnssClockAnalyzer.Step>()
        for (k in 0..6) {
            found += analyzer.addSample(
                timeNanos = k * 1_000_000_000L,
                fullBiasNanos = -1_000_000_000_000L - if (k == 6) 2_000_000_000L else 0L,
                biasNanos = 0.0,
                discontinuityCount = 0,
                elapsedRealtimeNanos = null,
                hasFix = true,
                nowMs = 5_000L + k * 1_000L
            )
        }
        assertFalse(found.any { it.kind == GnssClockAnalyzer.StepKind.GNSS_TIME_STEP })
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

    /** Feeds one sample per second whose bias grows by [deltasNs] and returns every step found. */
    private fun stepsFor(analyzer: GnssClockAnalyzer, deltasNs: List<Long>): List<GnssClockAnalyzer.Step> {
        val found = ArrayList<GnssClockAnalyzer.Step>()
        var bias = -1_300_000_000_000_000_000L
        for (k in 0..deltasNs.size) {
            if (k > 0) bias += deltasNs[k - 1]
            found += analyzer.addSample(k * 1_000_000_000L, bias, 0.0, 0, null, hasFix = true, nowMs = k * 1_000L)
        }
        return found
    }

    @Test
    fun `a clock rate that differs from the first estimate is learnt, not a step every second`() {
        // Seen on a Pixel 9 Pro XL: "stepped 61 times within a minute (latest: 1.6 ms)", for good
        val settling = GnssClockAnalyzer()
        assertTrue(stepsFor(settling, List(4) { 1_600_000L } + List(300) { 100L }).isEmpty())
        assertEquals(100.0, settling.rateNsPerSecond()!!, 1.0)

        val changing = GnssClockAnalyzer()
        assertTrue(stepsFor(changing, List(60) { 100L } + List(300) { 1_600_000L }).isEmpty())
        assertEquals(1_600_000.0, changing.rateNsPerSecond()!!, 1.0)
    }

    @Test
    fun `a step is still found after the rate was learnt again`() {
        val deltas = List(4) { 1_600_000L } + List(30) { 100L } + 5_000_000L + List(5) { 100L }
        val steps = stepsFor(GnssClockAnalyzer(), deltas)
        assertEquals(1, steps.size)
        assertEquals(5_000_000.0, steps[0].magnitudeNs.toDouble(), 1_000.0)
    }

    @Test
    fun `steps in a row that end at the old rate are all found`() {
        // The receiver is pulled about for four seconds and then runs at its own rate again
        val deltas = List(30) { 100L } + listOf(5_000_000L, -2_000_000L, 900_000L, 3_000_000L) + List(5) { 100L }
        assertEquals(4, stepsFor(GnssClockAnalyzer(), deltas).size)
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
