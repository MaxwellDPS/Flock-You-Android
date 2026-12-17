package com.flockyou.service

import android.content.Context
import android.util.Log
import com.flockyou.data.DetectionSettings
import com.flockyou.data.UltrasonicPattern
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.config.DetectionConstants
import com.flockyou.service.UltrasonicDetector.AnomalyConfidence
import com.flockyou.service.UltrasonicDetector.UltrasonicAnomalyType
import com.flockyou.service.UltrasonicJammerLogic.Frame
import com.flockyou.service.UltrasonicJammerLogic.Level
import com.flockyou.service.UltrasonicJammerLogic.State
import com.flockyou.service.UltrasonicTestSignals.jammerFrames
import com.flockyou.service.UltrasonicTestSignals.jammerTones
import com.flockyou.service.UltrasonicTestSignals.pcm
import com.flockyou.service.UltrasonicTestSignals.tone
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
 * Microphone-jammer signature: band levels from synthetic PCM through the production
 * spectrum code, and the decision logic on those and on stated band levels.
 */
class UltrasonicJammerTest {

    private val t0 = 1_700_000_000_000L
    private val bands = UltrasonicJammerLogic.bands(48_000)!!

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private val quiet by lazy { jammerFrames(pcm(6.0, emptyList())) }
    private val jammed by lazy { jammerFrames(pcm(6.0, jammerTones(0.0, 9.0), seed = 2L)) }
    private val jammedAgain by lazy { jammerFrames(pcm(6.0, jammerTones(0.0, 9.0), seed = 3L)) }

    /** Folds [scans] in one after the other and returns every outcome. */
    private fun run(start: State, vararg scans: List<Frame>): List<UltrasonicJammerLogic.Outcome> {
        var state = start
        return scans.mapIndexed { index, frames ->
            val outcome = UltrasonicJammerLogic.step(state, frames, t0 + index * 20_000L)
            state = outcome.state
            outcome
        }
    }

    private fun frames(top: Double, reference: Double, audible: Double, count: Int = 60) =
        List(count) { Frame(top, reference, audible) }

    // region From PCM

    @Test
    fun `the top band exists at 48 kHz and not at 44_1 kHz`() {
        assertEquals(22_000, bands.top.first)
        assertEquals(23_800, bands.top.last)
        assertNull(UltrasonicJammerLogic.unavailableReason(48_000))
        assertNull(UltrasonicJammerLogic.bands(44_100))
        assertTrue(UltrasonicJammerLogic.unavailableReason(44_100)!!.contains("44100"))
        assertTrue(jammerFrames(pcm(1.0, emptyList(), rate = 44_100), rate = 44_100).isEmpty())
    }

    @Test
    fun `a quiet room has no signature and teaches the baselines`() {
        val outcome = run(State(), quiet).single()
        val summary = outcome.summary!!
        assertFalse(summary.signature)
        assertEquals(0, summary.signatureFrames)
        assertTrue("contrast ${summary.contrastDb}", kotlin.math.abs(summary.contrastDb) < 6.0)
        assertNull(outcome.due)
        assertNotNull(outcome.state.tiltDb)
        assertNotNull(outcome.state.audibleBaselineDb)
    }

    @Test
    fun `swept multi-tone energy at the top of the band is reported after two scans`() {
        val outcomes = run(State(), quiet, jammed, jammedAgain)
        val first = outcomes[1]
        assertTrue(first.summary!!.signature)
        assertTrue("share ${first.summary!!.frameShare}", first.summary!!.frameShare >= 0.9f)
        assertTrue("contrast ${first.summary!!.contrastDb}", first.summary!!.contrastDb >= 30.0)
        assertNull("one scan is not enough", first.due)

        val second = outcomes[2]
        // White noise in the audible range did not change: top-band evidence only
        assertEquals(Level.POSSIBLE, second.due)
        assertFalse(second.summary!!.audibleCorroborates)
        assertEquals(AnomalyConfidence.LOW, UltrasonicJammerLogic.confidence(second.due!!))
        // The jammer did not become the baseline
        assertEquals(outcomes[0].state.tiltDb, second.state.tiltDb)
    }

    @Test
    fun `loud broadband noise is not the signature`() {
        val loud = jammerFrames(pcm(6.0, emptyList(), noiseLsb = 2_500.0, seed = 4L))
        val louder = jammerFrames(pcm(6.0, emptyList(), noiseLsb = 5_000.0, seed = 5L))
        val outcomes = run(State(), quiet, loud, louder)
        assertTrue(outcomes.all { it.due == null })
        assertTrue(outcomes.all { !it.summary!!.signature })
        assertEquals(0, outcomes[2].summary!!.signatureFrames)
        assertEquals(0, outcomes.last().state.signatureScans)
    }

    @Test
    fun `steady tones in the top band are not the signature`() {
        val tones = listOf(
            tone(0.0, 9.0, 22_400.0, amplitude = 8_000.0),
            tone(0.0, 9.0, 23_000.0, amplitude = 8_000.0),
            tone(0.0, 9.0, 23_500.0, amplitude = 8_000.0)
        )
        val scanFrames = jammerFrames(pcm(6.0, tones))
        val outcomes = run(State(), scanFrames, scanFrames, scanFrames)
        assertTrue(outcomes.all { it.due == null && !it.summary!!.signature })
    }

    @Test
    fun `energy that is there for half of each scan is not reported and does not teach the baseline`() {
        val half = jammerFrames(pcm(6.0, jammerTones(0.0, 3.0), seed = 6L))
        val outcomes = run(State(), quiet, half, half, half)
        assertTrue(outcomes.all { it.due == null })
        val share = outcomes[1].summary!!.frameShare
        assertTrue("share $share", share in 0.35f..0.65f)
        assertEquals(outcomes[0].state.tiltDb, outcomes.last().state.tiltDb)
        assertEquals(outcomes[0].state.audibleBaselineDb, outcomes.last().state.audibleBaselineDb)
    }

    @Test
    fun `band medians read a filled band and ignore a single tone`() {
        val frame = pcm(0.1, listOf(tone(0.0, 9.0, 23_000.0, amplitude = 8_000.0)))
        val withTone = UltrasonicSpectrum.bandMedians(frame, 4096, 48_000, bands.asList(), 48)
        val noiseOnly = UltrasonicSpectrum.bandMedians(pcm(0.1, emptyList()), 4096, 48_000, bands.asList(), 48)
        assertEquals(3, withTone.size)
        assertTrue(kotlin.math.abs(withTone[0]!! - noiseOnly[0]!!) < 6.0)
        val louder = UltrasonicSpectrum.bandMedians(pcm(0.1, emptyList(), noiseLsb = 200.0), 4096, 48_000, bands.asList(), 48)
        assertEquals(20.0, louder[0]!! - noiseOnly[0]!!, 5.0)
        // A band above the Nyquist limit has no data
        assertNull(UltrasonicSpectrum.bandMedians(frame, 4096, 44_100, listOf(23_000..23_800), 48).single())
    }

    // endregion

    // region Decision on band levels

    private val baseline = frames(top = -94.0, reference = -94.0, audible = -80.0)

    @Test
    fun `steady audible noise that rose with the top band corroborates`() {
        val jam = frames(top = -50.0, reference = -94.0, audible = -65.0)
        val outcomes = run(State(), baseline, jam, jam)
        assertEquals(Level.CORROBORATED, outcomes.last().due)
        val summary = outcomes.last().summary!!
        assertTrue(summary.audibleCorroborates)
        assertEquals(15.0, summary.audibleRiseDb!!, 0.001)
        assertEquals(AnomalyConfidence.MEDIUM, UltrasonicJammerLogic.confidence(Level.CORROBORATED))
    }

    @Test
    fun `audible sound that varies like speech does not corroborate`() {
        val jam = List(60) { Frame(-50.0, -94.0, if (it % 2 == 0) -80.0 else -50.0) }
        val outcomes = run(State(), baseline, jam, jam)
        assertEquals(Level.POSSIBLE, outcomes.last().due)
        assertFalse(outcomes.last().summary!!.audibleCorroborates)
    }

    @Test
    fun `without an earlier audible level the report says it could not be compared`() {
        val jam = frames(top = -50.0, reference = -94.0, audible = -65.0)
        val outcomes = run(State(), jam, jam)
        val last = outcomes.last()
        assertEquals(Level.POSSIBLE, last.due)
        assertNull(last.summary!!.audibleRiseDb)
        val text = UltrasonicJammerLogic.description(Level.POSSIBLE, last.summary!!, last.state, bands)
        assertTrue(text, text.contains("could not be compared"))
    }

    @Test
    fun `a report is made once per level and again in a new episode`() {
        val jam = frames(top = -50.0, reference = -94.0, audible = -80.0)
        val corroborating = frames(top = -50.0, reference = -94.0, audible = -65.0)
        var state = run(State(), baseline, jam, jam).last().let {
            assertEquals(Level.POSSIBLE, it.due)
            UltrasonicJammerLogic.markReported(it.state, Level.POSSIBLE)
        }
        // Still there: nothing new to say
        var outcome = UltrasonicJammerLogic.step(state, jam, t0)
        assertNull(outcome.due)
        // The audible band joins in: raised once it has done so in two scans
        outcome = UltrasonicJammerLogic.step(outcome.state, corroborating, t0)
        assertNull(outcome.due)
        outcome = UltrasonicJammerLogic.step(outcome.state, corroborating, t0)
        assertEquals(Level.CORROBORATED, outcome.due)
        state = UltrasonicJammerLogic.markReported(outcome.state, Level.CORROBORATED)

        // One scan without it does not end the episode; three do
        outcome = UltrasonicJammerLogic.step(state, baseline, t0)
        assertEquals(Level.CORROBORATED, outcome.state.reportedLevel)
        outcome = UltrasonicJammerLogic.step(outcome.state, baseline, t0)
        outcome = UltrasonicJammerLogic.step(outcome.state, baseline, t0)
        assertNull(outcome.state.reportedLevel)
        assertEquals(0, outcome.state.signatureScans)
        val again = run(outcome.state, jam, jam).last()
        assertEquals(Level.POSSIBLE, again.due)
    }

    @Test
    fun `an unreported level stays due until the caller confirms it`() {
        val jam = frames(top = -50.0, reference = -94.0, audible = -80.0)
        val outcomes = run(State(), baseline, jam, jam, jam)
        assertEquals(Level.POSSIBLE, outcomes[2].due)
        assertEquals("deferred by the cooldown: tried again", Level.POSSIBLE, outcomes[3].due)
    }

    @Test
    fun `the learnt difference between the bands adjusts the level needed, within limits`() {
        // A device whose top band sits 15 dB below the reference band: 6 dB above it is a 21 dB rise
        val rolledOff = frames(top = -109.0, reference = -94.0, audible = -80.0)
        val risen = frames(top = -88.0, reference = -94.0, audible = -80.0)
        assertTrue(run(State(), rolledOff, risen).last().summary!!.signature)
        // The same reading on a device not learnt yet is not enough
        assertFalse(run(State(), risen).single().summary!!.signature)
        // However the baseline was learnt, a learnt difference above the cap cannot hide a strong one
        val odd = State(tiltDb = 25.0)
        val strong = frames(top = -62.0, reference = -94.0, audible = -80.0)
        assertTrue(UltrasonicJammerLogic.step(odd, strong, t0).summary!!.signature)
        // Too few frames: not judged, nothing changes
        val few = UltrasonicJammerLogic.step(odd, strong.take(DetectionConstants.Ultrasonic.JAMMER_MIN_FRAMES - 1), t0)
        assertNull(few.summary)
        assertEquals(odd, few.state)
    }

    // endregion

    // region Detector, storage, toggle, wording

    @Test
    fun `the detector reports the signature once as its own kind of finding`() {
        val detector = UltrasonicDetector(mockk<Context>(relaxed = true))
        detector.processJammerScan(quiet, 48_000, t0)
        detector.processJammerScan(jammed, 48_000, t0 + 20_000L)
        assertTrue(detector.anomalies.value.isEmpty())
        detector.processJammerScan(jammedAgain, 48_000, t0 + 40_000L)
        detector.processJammerScan(jammed, 48_000, t0 + 60_000L)

        val anomaly = detector.anomalies.value.single()
        assertEquals(UltrasonicAnomalyType.MICROPHONE_JAMMER, anomaly.type)
        assertEquals(ThreatLevel.LOW, anomaly.severity)
        assertNull(anomaly.frequency)
        assertTrue(detector.jammerCheckText!!.contains("Signature present"))

        val row = detector.anomalyToDetection(anomaly)
        assertEquals(DeviceType.ULTRASONIC_JAMMER, row.deviceType)
        assertEquals(DetectionMethod.ULTRASONIC_MIC_JAMMER, row.detectionMethod)
        assertEquals(UltrasonicBeaconLogic.JAMMER_ROW_KEY, row.macAddress)
        assertNull(row.ssid)
        assertEquals(ThreatLevel.LOW, row.threatLevel)

        detector.clearHistory()
        assertEquals(State(), detector.jammerState)
    }

    @Test
    fun `the check says when it is off and when the capture rate cannot show the band`() {
        val detector = UltrasonicDetector(mockk<Context>(relaxed = true))
        detector.processJammerScan(emptyList(), 44_100, t0)
        assertTrue(detector.jammerCheckText!!.contains("44100"))
        detector.jammerCheckEnabled = false
        detector.processJammerScan(jammed, 48_000, t0)
        detector.processJammerScan(jammedAgain, 48_000, t0 + 20_000L)
        assertEquals("Off", detector.jammerCheckText)
        assertTrue(detector.anomalies.value.isEmpty())
    }

    @Test
    fun `the finding has its own toggle`() {
        assertEquals(UltrasonicPattern.MIC_JAMMER, DetectionSettingsGate.ultrasonicAnomalyPattern("MICROPHONE_JAMMER"))
        assertEquals(UltrasonicPattern.MIC_JAMMER, DetectionSettingsGate.ultrasonicPatternForMethod(DetectionMethod.ULTRASONIC_MIC_JAMMER))
        val on = DetectionSettings(enabledUltrasonicPatterns = setOf(UltrasonicPattern.MIC_JAMMER))
        val off = DetectionSettings(enabledUltrasonicPatterns = UltrasonicPattern.values().toSet() - UltrasonicPattern.MIC_JAMMER)
        assertTrue(DetectionSettingsGate.isPatternEnabled(UltrasonicPattern.MIC_JAMMER, on))
        assertFalse(DetectionSettingsGate.isPatternEnabled(UltrasonicPattern.MIC_JAMMER, off))
    }

    @Test
    fun `the wording states the limits and names nothing`() {
        val jam = frames(top = -50.0, reference = -94.0, audible = -65.0)
        val last = run(State(), baseline, jam, jam).last()
        val summary = last.summary!!
        for (level in Level.values()) {
            val text = listOf(
                UltrasonicJammerLogic.description(level, summary, last.state, bands),
                UltrasonicJammerLogic.technicalDetails(level, summary, last.state, bands, 48_000),
                UltrasonicJammerLogic.factors(level, summary, last.state).joinToString("\n")
            ).joinToString("\n")
            assertTrue(text, text.contains("not identified", ignoreCase = true))
            assertTrue(text, text.contains("24.0 kHz"))
            assertTrue(text, text.contains("22.0 kHz to 23.8 kHz"))
        }
        assertTrue(
            UltrasonicJammerLogic.description(Level.CORROBORATED, summary, last.state, bands).contains("15 dB above its earlier level")
        )
    }

    // endregion
}
