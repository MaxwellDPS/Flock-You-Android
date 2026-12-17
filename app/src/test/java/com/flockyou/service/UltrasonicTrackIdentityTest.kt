package com.flockyou.service

import android.content.Context
import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.ThreatScoring
import com.flockyou.detection.config.DetectionConstants
import com.flockyou.service.UltrasonicBeaconLogic.Hold
import com.flockyou.service.UltrasonicDetector.AnomalyConfidence
import com.flockyou.service.UltrasonicDetector.BeaconDetection
import com.flockyou.service.UltrasonicDetector.LocationEntry
import com.flockyou.service.UltrasonicDetector.UltrasonicAnomalyType
import com.flockyou.service.UltrasonicFrameAnalysis.FramePeak
import com.flockyou.service.UltrasonicFrameAnalysis.Modulation
import com.flockyou.service.UltrasonicRecurrencePolicy.Action
import com.flockyou.service.UltrasonicTestSignals.heard
import com.flockyou.service.UltrasonicTestSignals.pcm
import com.flockyou.service.UltrasonicTestSignals.scan
import com.flockyou.service.UltrasonicTestSignals.tone
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Which tracked carrier a signal belongs to, wideband energy and "following", the stored
 * score, silence measured from the last hearing, purge / retention, unknown (clipped)
 * frames and the noise-floor warm-up. Against production code.
 */
class UltrasonicTrackIdentityTest {

    private val floorDb = -94.0
    private val t0 = 1_700_000_000_000L

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun signalOf(vararg tones: UltrasonicTestSignals.Tone) =
        heard(scan(pcm(6.0, tones.toList()))).single()

    private fun scanOf(vararg signals: UltrasonicFrameAnalysis.Signal) =
        UltrasonicFrameAnalysis.ScanAnalysis(signals.first().totalFrames, signals.first().frameMs, signals.toList())

    private fun detector(): UltrasonicDetector {
        val d = UltrasonicDetector(mockk<Context>(relaxed = true))
        d.elapsedClock = { 0L }
        d.noiseFloorDb = floorDb
        return d
    }

    private fun merged(signal: UltrasonicFrameAnalysis.Signal, existing: BeaconDetection? = null, at: Long = t0, place: LocationEntry? = null) =
        UltrasonicBeaconLogic.merge(existing, signal, at, place, null, null)

    /** Jingling keys / rustle: toneless energy across the band for two seconds. */
    private val noise by lazy {
        val audio = pcm(6.0, emptyList())
        val random = java.util.Random(5)
        for (i in 2 * 48_000 until 4 * 48_000) {
            audio[i] = (random.nextGaussian() * 2_500.0).toInt().coerceIn(-32768, 32767).toShort()
        }
        heard(scan(audio)).single()
    }
    private val burst by lazy { signalOf(tone(1.5, 4.5, 18_500.0)) }
    private val steady by lazy { signalOf(tone(0.0, 9.0, 20_000.0)) }
    private val alternating by lazy {
        signalOf(*(0 until 23).map { k -> tone(k * 0.27, (k + 1) * 0.27, if (k % 2 == 0) 18_000.0 else 18_400.0) }.toTypedArray())
    }

    // region Track identity

    @Test
    fun `a burst of noise does not swallow a later tone on a shared bucket`() {
        assertEquals(Modulation.WIDEBAND, noise.modulation)
        assertTrue("precondition: the noise covers the tone's bucket", burst.keyBucketHz in noise.memberBucketsHz)

        val d = detector()
        // Keys jingle in three scans: a wideband track over the band
        repeat(3) { i -> d.processScan(scanOf(noise), t0 + i * 20_000L) }
        val noiseTrack = d.beaconsDetected.value.single()
        assertTrue(UltrasonicBeaconLogic.isWideband(noiseTrack))
        assertTrue(d.anomalies.value.isEmpty())

        // 40 s later a 3 s tone burst on one of its buckets
        d.processScan(scanOf(burst), t0 + 80_000L)
        val tracks = d.beaconsDetected.value
        assertEquals(2, tracks.size)
        val toneTrack = tracks.single { !UltrasonicBeaconLogic.isWideband(it) }
        assertTrue(toneTrack.confirmed)
        assertEquals(1, toneTrack.detectionCount)
        assertEquals(3, tracks.single { UltrasonicBeaconLogic.isWideband(it) }.detectionCount)

        val report = d.anomalies.value.single()
        assertEquals(UltrasonicAnomalyType.ADVERTISING_BEACON, report.type)
        assertEquals(burst.keyBucketHz, report.frequency)
        // Its own "signal detected" event was written
        assertTrue(d.events.value.any { it.title == "Signal at ${burst.keyBucketHz} Hz" })
    }

    @Test
    fun `noise neither joins nor relabels a tonal carrier`() {
        val d = detector()
        d.processScan(scanOf(steady), t0)
        assertTrue("precondition", steady.keyBucketHz in noise.memberBucketsHz)
        d.processScan(scanOf(noise), t0 + 20_000L)
        val tracks = d.beaconsDetected.value
        assertEquals(2, tracks.size)
        val tone = tracks.single { !UltrasonicBeaconLogic.isWideband(it) }
        assertEquals(Modulation.NONE, tone.modulation)
        assertEquals(1, tone.detectionCount)
        assertNull(UltrasonicBeaconLogic.findExisting(listOf(merged(steady)), noise))
        assertNull(UltrasonicBeaconLogic.findExisting(listOf(merged(noise)), steady))
    }

    @Test
    fun `a new tone next to a tone set joins only on a shared tone`() {
        val set = merged(alternating)
        val offTone = signalOf(tone(0.0, 9.0, 18_448.0))
        assertTrue("precondition: same bucket", set.memberFrequencies.any { it in offTone.memberBucketsHz })
        assertNull(UltrasonicBeaconLogic.findExisting(listOf(set), offTone))
        val ownTone = signalOf(tone(0.0, 9.0, 18_400.0))
        assertEquals(set, UltrasonicBeaconLogic.findExisting(listOf(set), ownTone))
    }

    @Test
    fun `which carrier a signal joins does not depend on iteration order`() {
        val older = merged(steady).copy(trackId = "hz:20000", lastDetected = t0)
        val newer = merged(steady).copy(trackId = "hz:20000#2", lastDetected = t0 + 5_000L)
        assertEquals(newer, UltrasonicBeaconLogic.findExisting(listOf(older, newer), steady))
        assertEquals(newer, UltrasonicBeaconLogic.findExisting(listOf(newer, older), steady))
    }

    // endregion

    // region Wideband energy and following

    @Test
    fun `toneless energy heard at three places is not following and stays unreported`() {
        fun place(i: Int, at: Long) = LocationEntry(at, 47.0 + i * 0.01, -122.0)
        var beacon = merged(noise, at = t0, place = place(0, t0))
        for (i in 1..4) {
            val at = t0 + i * 60_000L
            beacon = merged(noise, beacon, at, place(i, at))
        }
        val analysis = UltrasonicBeaconLogic.analyze(beacon, floorDb, 0)
        assertTrue(analysis.locationsDetected >= 3)
        assertFalse(analysis.followingUser)
        assertTrue(analysis.trackingLikelihood < UltrasonicDetector.TRACKING_LIKELIHOOD_LOW)
        val decision = UltrasonicBeaconLogic.decide(beacon, analysis)
        assertTrue(decision.reports.isEmpty())
        assertEquals(Hold.LOW_LIKELIHOOD, decision.hold)
    }

    // endregion

    // region Stored score

    @Test
    fun `the stored score is the likelihood inside the decided level's band`() {
        val d = detector()
        d.processScan(scanOf(steady), t0)
        d.processScan(scanOf(alternating), t0 + 1)
        for (anomaly in d.anomalies.value) {
            val row = d.anomalyToDetection(anomaly)
            val likelihood = Math.round(anomaly.analysis!!.trackingLikelihood)
            assertEquals(ThreatScoring.alignScore(likelihood, anomaly.severity), row.threatScore)
            assertTrue(row.threatScore in ThreatScoring.scoreBand(row.threatLevel))
        }
        val jammer = UltrasonicDetector.UltrasonicAnomaly(
            type = UltrasonicAnomalyType.MICROPHONE_JAMMER,
            severity = ThreatLevel.HIGH,
            confidence = AnomalyConfidence.HIGH,
            description = "d",
            technicalDetails = "t",
            frequency = null,
            amplitudeDb = -40.0,
            latitude = null,
            longitude = null
        )
        assertTrue(d.anomalyToDetection(jammer).threatScore in ThreatScoring.scoreBand(ThreatLevel.HIGH))
    }

    // endregion

    // region Silence measured from the last hearing

    private fun row(lastSeen: Long) = Detection(
        deviceType = DeviceType.ULTRASONIC_BEACON,
        protocol = DetectionProtocol.AUDIO,
        detectionMethod = DetectionMethod.ULTRASONIC_UNKNOWN,
        ssid = "20000Hz",
        rssi = -40,
        signalStrength = SignalStrength.GOOD,
        threatLevel = ThreatLevel.MEDIUM,
        threatScore = 55,
        timestamp = lastSeen,
        lastSeenTimestamp = lastSeen
    )

    @Test
    fun `a carrier heard for two hours that drops out for three minutes is not back after a long silence`() {
        val d = detector()
        d.processScan(scanOf(steady), t0)
        val first = d.anomalies.value.first()
        assertEquals(t0, first.trackStartedAt)
        assertNull(first.heardBeforeAt)

        // Heard every 100 s for two hours: one track, reported once at t0
        val end = t0 + 7_200_000L
        var at = t0
        while (at < end) {
            at += 100_000L
            d.processScan(scanOf(steady), at)
        }
        // Drops out: the track expires, then the carrier is back three minutes after it was last heard
        val empty = UltrasonicFrameAnalysis.ScanAnalysis(70, 85.3, emptyList())
        d.processScan(empty, at + DetectionConstants.Ultrasonic.BEACON_EXPIRY_MS + 1)
        assertTrue(d.beaconsDetected.value.isEmpty())
        val back = at + 180_000L
        d.processScan(scanOf(steady), back)
        val track = d.beaconsDetected.value.single()
        assertEquals(back, track.firstDetected)
        assertEquals(at, track.heardBeforeAt)

        val stored = row(t0) // last seen moved only when it was reported
        val incoming = row(back + 5_000L)
        assertEquals(Action.RESIGHT, UltrasonicRecurrencePolicy.decide(stored, incoming, track.firstDetected, track.heardBeforeAt))
        // Measured from the report instead, as before, it looked two hours silent
        assertEquals(Action.RESIGHT_AND_ALERT, UltrasonicRecurrencePolicy.decide(stored, incoming))
        // Silent for longer than the gap before this track: alerts again
        val gap = DetectionConstants.Ultrasonic.RECURRENCE_ALERT_GAP_MS
        assertEquals(Action.RESIGHT_AND_ALERT, UltrasonicRecurrencePolicy.decide(stored, row(back + gap + 1), back + gap, back - 1))
    }

    // endregion

    // region Purge and retention

    @Test
    fun `clearing history drops anomalies, places, timeline and location`() {
        val d = detector()
        d.updateLocation(47.0, -122.0, 0L)
        d.processScan(scanOf(steady), t0)
        assertEquals(47.0, d.anomalies.value.single().latitude!!, 0.0)
        assertTrue(d.events.value.isNotEmpty())

        d.clearHistory()
        assertTrue(d.anomalies.value.isEmpty())
        assertTrue(d.events.value.isEmpty())
        assertTrue(d.beaconsDetected.value.isEmpty())
        assertTrue(d.lastHeardByRowKey.isEmpty())
        assertNull(d.currentLatitude)
        assertNull(d.currentLongitude)
        assertNull(d.freshLocation())

        // Cooldowns went too: the same carrier heard after the purge is reported again, without a place
        d.processScan(scanOf(steady), t0 + 20_000L)
        val again = d.anomalies.value.single()
        assertNull(again.latitude)
        assertNull(again.heardBeforeAt)
    }

    @Test
    fun `retention drops anomalies, events and places older than the cutoff`() {
        val d = detector()
        d.updateLocation(47.0, -122.0, 0L)
        d.processScan(scanOf(steady), t0)
        assertFalse("nothing is older than the epoch", d.pruneOlderThan(0L))
        assertTrue(d.beaconsDetected.value.single().locationHistory.isNotEmpty())

        // Anomalies and events carry the wall clock; the carrier's places the scan time t0
        assertTrue(d.pruneOlderThan(System.currentTimeMillis() + 1))
        assertTrue(d.anomalies.value.isEmpty())
        assertTrue(d.events.value.isEmpty())
        assertTrue(d.beaconsDetected.value.single().locationHistory.isEmpty())
    }

    // endregion

    // region Unknown frames and the noise floor

    @Test
    fun `frames that could not be analysed are unknown, not silent`() {
        val on = listOf(FramePeak(20_000, 20_000, -30.0))
        // A steady tone with two clipped frames every six
        val clipped: List<List<FramePeak>?> = List(36) { if (it % 6 >= 4) null else on }
        val signal = UltrasonicFrameAnalysis.analyze(clipped, 85.3).signals.single()
        assertEquals(listOf(36), signal.burstFrames)
        assertEquals(1f, signal.dutyCycle, 0.0001f)
        assertFalse(signal.startsInsideScan)
        assertFalse(signal.endsInsideScan)

        // The same frames read as silence split the tone into pulses (the old behaviour)
        val silent = UltrasonicFrameAnalysis.analyze(clipped.map { it ?: emptyList() }, 85.3).signals.single()
        assertTrue(silent.burstFrames.size > 1)

        // A tone that is off on one side of an unknown run is not stretched over it
        val ended: List<List<FramePeak>?> = List(10) { on } + listOf(null, null) + List(10) { emptyList() }
        assertEquals(listOf(10), UltrasonicFrameAnalysis.analyze(ended, 85.3).signals.single().burstFrames)
        // Unknown frames at the end of the scan after the tone: not known to have ended
        val tail: List<List<FramePeak>?> = List(12) { on } + List(6) { null }
        assertFalse(UltrasonicFrameAnalysis.analyze(tail, 85.3).signals.single().endsInsideScan)

        // One-frame splatter on both edges of a clipped run is not stretched into a carrier
        val splatter = FramePeak(21_000, 21_000, -50.0, tonal = false)
        val edges: List<List<FramePeak>?> =
            List(10) { on } + listOf(on + splatter) + List(4) { null } + listOf(on + splatter) + List(10) { on }
        val signals = UltrasonicTestSignals.heard(UltrasonicFrameAnalysis.analyze(edges, 85.3))
        assertEquals(listOf(20_000), signals.map { it.keyBucketHz })
        assertEquals(listOf(26), signals.single().burstFrames)

        // A long overload is not bridged: nothing is known about the carrier over seconds
        val long: List<List<FramePeak>?> = List(10) { on } + List(20) { null } + List(10) { on }
        assertEquals(2, UltrasonicFrameAnalysis.analyze(long, 85.3).signals.single().burstCount)
    }

    @Test
    fun `a loud first frame does not hold the noise floor up`() {
        // Seeded from a transient, the next quiet frame wins during the warm-up
        assertEquals(-94.0, UltrasonicCapture.updatedNoiseFloor(-50.0, seeded = true, frameMedianDb = -94.0, warmingUp = true), 0.0)
        assertEquals(-94.0, UltrasonicCapture.updatedNoiseFloor(-94.0, seeded = true, frameMedianDb = -50.0, warmingUp = true), 0.0)
        // After it, the slow average as before
        assertEquals(-54.4, UltrasonicCapture.updatedNoiseFloor(-50.0, seeded = true, frameMedianDb = -94.0), 1e-9)
    }

    // endregion
}
