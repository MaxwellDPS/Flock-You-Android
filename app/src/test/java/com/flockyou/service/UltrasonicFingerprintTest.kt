package com.flockyou.service

import android.content.Context
import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.config.DetectionConstants
import com.flockyou.service.UltrasonicDetector.BeaconDetection
import com.flockyou.service.UltrasonicDetector.LocationEntry
import com.flockyou.service.UltrasonicDetector.UltrasonicAnomalyType
import com.flockyou.service.UltrasonicFrameAnalysis.Modulation
import com.flockyou.service.UltrasonicTestSignals.Tone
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.math.abs

/**
 * Coded-signal fingerprint: measured on synthetic PCM through the production spectrum and
 * frame analysis, and used as the identity of a tracked carrier.
 */
class UltrasonicFingerprintTest {

    private val floorDb = -94.0
    private val t0 = 1_700_000_000_000L

    /** Three frames at 48 kHz: symbols that fall on frame boundaries. */
    private val symbolS = 3 * 4096 / 48_000.0

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    /** A signal that plays [sequenceHz] over and over, one tone per symbol. */
    private fun keyed(sequenceHz: List<Double>, symbol: Double = symbolS, seed: Long = 1L, seconds: Double = 6.0): UltrasonicFrameAnalysis.Signal {
        val count = (seconds / symbol).toInt()
        val tones: List<Tone> = (0 until count).map { k ->
            tone(k * symbol, (k + 1) * symbol, sequenceHz[k % sequenceHz.size])
        }
        return heard(scan(pcm(seconds, tones, seed = seed))).single()
    }

    private val emitterA by lazy { keyed(listOf(18_000.0, 18_400.0)) }
    private val emitterB by lazy { keyed(listOf(18_000.0, 18_800.0)) }

    private fun scanOf(signal: UltrasonicFrameAnalysis.Signal) =
        UltrasonicFrameAnalysis.ScanAnalysis(signal.totalFrames, signal.frameMs, listOf(signal))

    private fun merged(signal: UltrasonicFrameAnalysis.Signal, at: Long = t0, place: LocationEntry? = null) =
        UltrasonicBeaconLogic.merge(null, signal, at, place, null, null)

    // region Measurement

    @Test
    fun `alternating tones give their tone set, symbol duration and repeating sequence`() {
        val coding = emitterA.coding
        assertEquals(Modulation.ALTERNATING_TONES, emitterA.modulation)
        assertNotNull(coding)
        assertEquals(2, coding!!.toneFrequenciesHz.size)
        assertTrue(abs(coding.toneFrequenciesHz[0] - 18_000) <= 6)
        assertTrue(abs(coding.toneFrequenciesHz[1] - 18_400) <= 6)
        assertTrue("symbol ${coding.symbolMs}", coding.symbolMs!! in 230L..285L)
        assertEquals(2, coding.repeatingUnitHz.size)
        assertTrue(coding.timingResolved)
        assertEquals(12, coding.id.length)
    }

    @Test
    fun `the same signal in another scan has the same fingerprint`() {
        val again = keyed(listOf(18_000.0, 18_400.0), seed = 7L)
        assertEquals(emitterA.coding!!.id, again.coding!!.id)
        assertTrue(UltrasonicFingerprint.sameEmitter(emitterA.coding!!, again.coding!!))
    }

    @Test
    fun `symbols that do not fall on frame boundaries still match within a frame`() {
        // 270 ms symbols, 3.16 frames: every switch falls inside a frame
        val offGrid = keyed(listOf(18_000.0, 18_400.0), symbol = 0.27)
        val coding = offGrid.coding
        assertNotNull(coding)
        assertTrue("symbol ${coding!!.symbolMs}", coding.symbolMs!! in 225L..320L)
        assertTrue(UltrasonicFingerprint.sameEmitter(emitterA.coding!!, coding))
    }

    @Test
    fun `a different tone set, symbol duration or sequence is a different fingerprint`() {
        val a = emitterA.coding!!
        // Other second tone
        assertFalse(UltrasonicFingerprint.sameEmitter(a, emitterB.coding!!))
        assertNotEquals(a.id, emitterB.coding!!.id)
        // Same tones, symbols twice as long
        val slow = keyed(listOf(18_000.0, 18_400.0), symbol = 2 * symbolS).coding!!
        assertTrue("slow symbol ${slow.symbolMs}", slow.symbolMs!! in 480L..545L)
        assertFalse(UltrasonicFingerprint.sameEmitter(a, slow))
        assertNotEquals(a.id, slow.id)
        // Same three tones, same timing, another order
        val first = keyed(listOf(18_000.0, 18_400.0, 18_000.0, 18_800.0)).coding!!
        val second = keyed(listOf(18_000.0, 18_400.0, 18_800.0, 18_400.0)).coding!!
        assertEquals(4, first.repeatingUnitHz.size)
        assertEquals(4, second.repeatingUnitHz.size)
        assertFalse(UltrasonicFingerprint.sameEmitter(first, second))
        assertNotEquals(first.id, second.id)
    }

    @Test
    fun `a plain carrier and a pulsed carrier have no fingerprint`() {
        assertNull(heard(scan(pcm(6.0, listOf(tone(0.0, 9.0, 20_000.0))))).single().coding)
        val pulsed = (0 until 10).map { tone(it * 0.6, it * 0.6 + 0.3, 19_000.0) }
        assertNull(heard(scan(pcm(6.0, pulsed))).single().coding)
    }

    @Test
    fun `tones sounding together are fingerprinted by their tone set only`() {
        val together = heard(
            scan(pcm(6.0, listOf(tone(2.0, 4.5, 18_300.0, rampS = 0.005), tone(2.0, 4.5, 18_900.0, rampS = 0.005))))
        ).single()
        assertEquals(Modulation.MULTI_TONE, together.modulation)
        val coding = together.coding!!
        assertNull(coding.symbolMs)
        assertFalse(coding.timingResolved)
        assertTrue(coding.repeatingUnitHz.isEmpty())
    }

    @Test
    fun `symbol length comes from the shortest common run and ignores a straddled frame`() {
        val tones = listOf(18_000, 18_400)
        // Runs of 3, 3, 6 (two equal symbols), 3, a one-frame glitch, 3, 3
        val track = intArrayOf(0, 0, 0, 1, 1, 1, 0, 0, 0, 0, 0, 0, 1, 1, 1, 0, 1, 1, 1, 0, 0, 0)
        val coding = UltrasonicFingerprint.measure(tones, track, 85.3, Modulation.ALTERNATING_TONES, 1f)!!
        assertTrue("symbol ${coding.symbolMs}", coding.symbolMs!! in 250L..300L)
        // 0 1 0 0 1 (glitch dropped) 1 0: the double symbol is counted twice
        assertTrue(coding.symbolsObserved >= 7)
    }

    @Test
    fun `keying at about one frame is reported as not resolved`() {
        val tones = listOf(18_000, 18_400)
        val track = IntArray(24) { it % 2 }
        val coding = UltrasonicFingerprint.measure(tones, track, 85.3, Modulation.ALTERNATING_TONES, 1f)!!
        assertNull(coding.symbolMs)
        assertTrue(coding.repeatingUnitHz.isEmpty())
    }

    @Test
    fun `too little signal, noise and sweeps are not fingerprinted`() {
        val tones = listOf(18_000, 18_400)
        val short = intArrayOf(0, 0, 1, 1, 0, -1, -1, -1)
        assertNull(UltrasonicFingerprint.measure(tones, short, 85.3, Modulation.ALTERNATING_TONES, 1f))
        val track = IntArray(24) { (it / 3) % 2 }
        assertNull(UltrasonicFingerprint.measure(tones, track, 85.3, Modulation.ALTERNATING_TONES, 0.3f))
        assertNull(UltrasonicFingerprint.measure(tones, track, 85.3, Modulation.SWEPT, 1f))
        assertNull(UltrasonicFingerprint.measure(tones, track, 85.3, Modulation.WIDEBAND, 1f))
        assertNull(UltrasonicFingerprint.measure(listOf(18_000), track, 85.3, Modulation.ALTERNATING_TONES, 1f))
    }

    @Test
    fun `a scan that caught part of the tone set still matches, and the fuller coding is kept`() {
        val full = UltrasonicFingerprint.Coding(listOf(18_000, 18_400, 18_800), 256L, emptyList(), 12, "full")
        val part = UltrasonicFingerprint.Coding(listOf(18_010, 18_390), 260L, emptyList(), 6, "part")
        assertTrue(UltrasonicFingerprint.sameEmitter(full, part))
        assertEquals(full, UltrasonicFingerprint.richer(part, full))
        assertEquals(full, UltrasonicFingerprint.richer(full, part))
        assertEquals(part, UltrasonicFingerprint.richer(null, part))
    }

    // endregion

    // region Identity

    @Test
    fun `two coded emitters on one frequency are tracked and reported apart`() {
        assertEquals(emitterA.keyBucketHz, emitterB.keyBucketHz)
        val detector = UltrasonicDetector(mockk<Context>(relaxed = true))
        detector.elapsedClock = { 0L }
        detector.noiseFloorDb = floorDb
        detector.processScan(scanOf(emitterA), t0)
        detector.processScan(scanOf(emitterB), t0 + 20_000L)

        val tracked = detector.beaconsDetected.value
        assertEquals(2, tracked.size)
        assertEquals(2, tracked.map { it.trackId }.toSet().size)
        assertEquals(setOf(18_000), tracked.map { it.frequency }.toSet())

        val anomalies = detector.anomalies.value
        assertEquals(listOf(UltrasonicAnomalyType.TRACKING_BEACON, UltrasonicAnomalyType.TRACKING_BEACON), anomalies.map { it.type })
        val rows = anomalies.map { detector.anomalyToDetection(it) }
        assertEquals(2, rows.map { it.macAddress }.toSet().size)
        assertTrue(rows.all { it.macAddress!!.startsWith("ultrasonic:fp:") })
        // The frequency stays readable where it always was
        assertTrue(rows.all { it.ssid == "18000Hz" })
        assertTrue(rows.all { com.flockyou.data.model.DetectionAddress.isSyntheticKey(it.macAddress) })
    }

    @Test
    fun `the same coded emitter heard again stays one carrier with one row key`() {
        val detector = UltrasonicDetector(mockk<Context>(relaxed = true))
        detector.elapsedClock = { 0L }
        detector.noiseFloorDb = floorDb
        detector.processScan(scanOf(emitterA), t0)
        detector.processScan(scanOf(keyed(listOf(18_000.0, 18_400.0), seed = 7L)), t0 + 20_000L)
        val tracked = detector.beaconsDetected.value.single()
        assertEquals(2, tracked.detectionCount)
        assertEquals(emitterA.coding!!.id, tracked.emitterId)
        assertTrue(tracked.emitterIdFixed)
        assertEquals("ultrasonic:fp:${emitterA.coding!!.id}", detector.anomalies.value.single().rowKey)
    }

    @Test
    fun `a scan that caught one tone of a coded carrier is still that carrier`() {
        val beacon = merged(emitterA)
        val oneTone = heard(scan(pcm(6.0, listOf(tone(0.0, 9.0, 18_400.0))))).single()
        assertNull(oneTone.coding)
        assertEquals(beacon, UltrasonicBeaconLogic.findExisting(listOf(beacon), oneTone))
        val after = UltrasonicBeaconLogic.merge(beacon, oneTone, t0 + 20_000L, null, null, null)
        assertEquals(beacon.emitterId, after.emitterId)
        assertEquals(beacon.trackId, after.trackId)
        assertNotNull(after.coding)
    }

    @Test
    fun `a plain carrier is keyed by its bucket and its report carries that key`() {
        val detector = UltrasonicDetector(mockk<Context>(relaxed = true))
        detector.elapsedClock = { 0L }
        detector.noiseFloorDb = floorDb
        val steady = heard(scan(pcm(6.0, listOf(tone(0.0, 9.0, 20_000.0))))).single()
        detector.processScan(scanOf(steady), t0)
        val row = detector.anomalyToDetection(detector.anomalies.value.single())
        assertEquals("ultrasonic:hz:20000", row.macAddress)
        assertEquals("20000Hz", row.ssid)
        assertNull(detector.beaconsDetected.value.single().emitterId)
    }

    @Test
    fun `only a plain carrier takes over a row stored by frequency alone`() {
        fun row(key: String?) = Detection(
            deviceType = DeviceType.ULTRASONIC_BEACON,
            protocol = DetectionProtocol.AUDIO,
            detectionMethod = DetectionMethod.ULTRASONIC_UNKNOWN,
            macAddress = key,
            ssid = "18000Hz",
            rssi = -40,
            signalStrength = SignalStrength.GOOD,
            threatLevel = ThreatLevel.MEDIUM,
            threatScore = 60
        )
        assertTrue(UltrasonicRecurrencePolicy.mayAdoptFrequencyRow(row(null)))
        assertTrue(UltrasonicRecurrencePolicy.mayAdoptFrequencyRow(row("ultrasonic:hz:18000")))
        assertFalse(UltrasonicRecurrencePolicy.mayAdoptFrequencyRow(row("ultrasonic:fp:0123456789ab")))
        assertFalse(UltrasonicRecurrencePolicy.mayAdoptFrequencyRow(row(UltrasonicBeaconLogic.JAMMER_ROW_KEY)))
    }

    // endregion

    // region Places across sightings

    private fun place(index: Int, at: Long) = LocationEntry(at, 47.0 + index * 0.01, -122.0) // about 1.1 km apart

    /** The beacon as it would be tracked on a new sighting at [index], given what was remembered before. */
    private fun sighting(index: Int, memory: List<UltrasonicBeaconLogic.Remembered>): BeaconDetection {
        val at = t0 + index * 3_600_000L
        val fresh = merged(emitterA, at, place(index, at))
        return UltrasonicBeaconLogic.recall(memory, fresh, at) ?: fresh
    }

    @Test
    fun `a fingerprint heard at three places on separate sightings raises its own report, not a following report`() {
        val first = sighting(0, emptyList())
        assertFalse(first.recalledPlaces)
        val second = sighting(1, listOf(UltrasonicBeaconLogic.remember(first)!!))
        assertTrue(second.recalledPlaces)
        assertEquals(first.emitterId, second.emitterId)
        val twoPlaces = UltrasonicBeaconLogic.analyze(second, floorDb, 0)
        assertFalse(twoPlaces.placesByFingerprint)

        val third = sighting(2, listOf(UltrasonicBeaconLogic.remember(second)!!))
        val analysis = UltrasonicBeaconLogic.analyze(third, floorDb, 0)
        assertEquals(3, analysis.locationsDetected)
        assertTrue(analysis.placesByFingerprint)
        // Not the "following you" kind: the same broadcast or installed system gives the same fingerprint
        assertFalse(analysis.followingUser)
        assertEquals(UltrasonicAnomalyType.TRACKING_BEACON, analysis.signalType)
        assertEquals(listOf(UltrasonicAnomalyType.TRACKING_BEACON), UltrasonicBeaconLogic.decide(third, analysis).reports)
        assertTrue(analysis.trackingLikelihood > twoPlaces.trackingLikelihood)
        assertTrue(analysis.trackingLikelihood < UltrasonicDetector.TRACKING_LIKELIHOOD_HIGH)
        assertEquals(ThreatLevel.HIGH, UltrasonicBeaconLogic.confidence(analysis).toThreatLevel())
        // Same stored row as the first sighting
        assertEquals(UltrasonicBeaconLogic.rowKey(first), UltrasonicBeaconLogic.rowKey(third))
        val text = UltrasonicText.description(analysis)
        assertTrue(text, text.contains("3 separate places"))
        assertTrue(text, text.contains("not a decoded message"))
        assertTrue(UltrasonicText.technicalDetails(analysis).contains("Fingerprint: ${first.emitterId}"))
    }

    @Test
    fun `a recalled carrier that is then heard at three places without a break is following as before`() {
        val first = sighting(0, emptyList())
        var beacon = sighting(1, listOf(UltrasonicBeaconLogic.remember(first)!!))
        val start = beacon.lastDetected
        for (i in 2..3) {
            val at = start + (i - 1) * 60_000L
            beacon = UltrasonicBeaconLogic.merge(beacon, emitterA, at, place(i, at), null, null)
        }
        val analysis = UltrasonicBeaconLogic.analyze(beacon, floorDb, 0)
        assertTrue(analysis.followingUser)
        assertFalse(analysis.placesByFingerprint)
        assertEquals(UltrasonicAnomalyType.CROSS_DEVICE_TRACKING, analysis.signalType)
    }

    @Test
    fun `places are remembered for fingerprints with a measured symbol duration only, and not for ever`() {
        val steady = merged(heard(scan(pcm(6.0, listOf(tone(0.0, 9.0, 20_000.0))))).single(), t0, place(0, t0))
        assertNull(UltrasonicBeaconLogic.remember(steady))
        val toneSetOnly = merged(emitterA, t0, place(0, t0)).let {
            it.copy(coding = it.coding!!.copy(symbolMs = null, repeatingUnitHz = emptyList()))
        }
        assertNull(UltrasonicBeaconLogic.remember(toneSetOnly))

        val remembered = UltrasonicBeaconLogic.remember(merged(emitterA, t0, place(0, t0)))!!
        val late = t0 + DetectionConstants.Ultrasonic.FINGERPRINT_MEMORY_MS + 1
        assertNull(UltrasonicBeaconLogic.recall(listOf(remembered), merged(emitterA, late, place(1, late)), late))
        // Another emitter does not inherit the places
        assertNull(UltrasonicBeaconLogic.recall(listOf(remembered), merged(emitterB, t0 + 60_000L), t0 + 60_000L))
    }

    @Test
    fun `the detector remembers an expired fingerprint in memory and clearing history wipes it`() {
        val detector = UltrasonicDetector(mockk<Context>(relaxed = true))
        var clock = 0L
        detector.elapsedClock = { clock }
        detector.noiseFloorDb = floorDb
        detector.updateLocation(47.0, -122.0, clock)
        detector.processScan(scanOf(emitterA), t0)
        assertTrue(detector.fingerprintMemory.isEmpty())

        val empty = UltrasonicFrameAnalysis.ScanAnalysis(70, 85.3, emptyList())
        val gone = t0 + DetectionConstants.Ultrasonic.BEACON_EXPIRY_MS + 1
        detector.processScan(empty, gone)
        assertTrue(detector.beaconsDetected.value.isEmpty())
        assertEquals(1, detector.fingerprintMemory.size)

        // Heard again elsewhere: tracked anew, with the earlier place
        clock = 600_000L
        detector.updateLocation(47.01, -122.0, clock)
        detector.processScan(scanOf(emitterA), gone + 600_000L)
        val back = detector.beaconsDetected.value.single()
        assertTrue(back.recalledPlaces)
        assertEquals(2, UltrasonicBeaconLogic.distinctLocations(back.locationHistory))

        detector.clearHistory()
        assertTrue(detector.fingerprintMemory.isEmpty())
        assertTrue(detector.beaconsDetected.value.isEmpty())
    }

    // endregion
}
