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
import com.flockyou.security.LegacyAudioKeySweep
import com.flockyou.service.UltrasonicBeaconLogic.Hold
import com.flockyou.service.UltrasonicDetector.AnomalyConfidence
import com.flockyou.service.UltrasonicDetector.BeaconDetection
import com.flockyou.service.UltrasonicDetector.LocationEntry
import com.flockyou.service.UltrasonicDetector.UltrasonicAnomalyType
import com.flockyou.service.UltrasonicFrameAnalysis.Modulation
import com.flockyou.service.UltrasonicRecurrencePolicy.Action
import com.flockyou.service.UltrasonicTestSignals.AMPLITUDE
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Confirmation, classification, scoring, reporting and recurrence of ultrasonic carriers,
 * against production code. Signals come from synthetic PCM run through the production
 * spectrum and frame analysis (see [UltrasonicTestSignals]).
 */
class UltrasonicDetectorTest {

    private val floorDb = -94.0
    private val t0 = 1_700_000_000_000L

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun signalOf(vararg tones: Tone, seconds: Double = 6.0) = heard(scan(pcm(seconds, tones.toList()))).single()

    private fun merged(signal: UltrasonicFrameAnalysis.Signal, existing: BeaconDetection? = null, now: Long = t0) =
        UltrasonicBeaconLogic.merge(existing, signal, now, null, null, null)

    private fun analysisOf(beacon: BeaconDetection) = UltrasonicBeaconLogic.analyze(beacon, floorDb, 0)

    private val burst by lazy { signalOf(tone(1.5, 4.5, 18_500.0)) }
    private val steady by lazy { signalOf(tone(0.0, 9.0, 20_000.0)) }
    private val pulsed by lazy { signalOf(*(0 until 10).map { tone(it * 0.6, it * 0.6 + 0.3, 19_000.0) }.toTypedArray()) }
    private val alternating by lazy {
        signalOf(*(0 until 23).map { k -> tone(k * 0.27, (k + 1) * 0.27, if (k % 2 == 0) 18_000.0 else 18_400.0) }.toTypedArray())
    }

    // region Confirmation

    @Test
    fun `a three second burst is confirmed by the one scan that caught it`() {
        val beacon = merged(burst)
        assertTrue(beacon.confirmed)
        assertTrue(beacon.confirmedInScan)
        assertEquals(1, beacon.detectionCount)
        assertTrue(beacon.activeMs in 2_800L..3_300L)

        val analysis = analysisOf(beacon)
        assertEquals(UltrasonicAnomalyType.ADVERTISING_BEACON, analysis.signalType)
        assertEquals(UltrasonicDetector.AmplitudeProfile.BURST, analysis.amplitudeProfile)
        val decision = UltrasonicBeaconLogic.decide(beacon, analysis)
        assertEquals(listOf(UltrasonicAnomalyType.ADVERTISING_BEACON), decision.reports)
        assertNull(decision.hold)
    }

    @Test
    fun `a blip is not confirmed by one scan but is after five`() {
        val blip = scan(pcm(6.0, listOf(tone(2.0, 2.3, 19_200.0)))).signals.maxByOrNull { it.activeFrames }!!
        assertTrue(UltrasonicBeaconLogic.heardInScan(blip))
        var beacon = merged(blip)
        assertFalse(beacon.confirmed)
        assertEquals(Hold.NOT_CONFIRMED, UltrasonicBeaconLogic.decide(beacon, analysisOf(beacon)).hold)
        repeat(DetectionConstants.Ultrasonic.MIN_SCANS_TO_CONFIRM - 1) { i ->
            beacon = merged(blip, beacon, t0 + (i + 1) * 20_000L)
        }
        assertTrue(beacon.confirmed)
        assertFalse(beacon.confirmedInScan)
        assertEquals(5, beacon.detectionCount)
    }

    @Test
    fun `a signal in fewer than three frames is not counted as heard`() {
        val on = listOf(UltrasonicFrameAnalysis.FramePeak(20_000, 20_000, -30.0))
        val analysis = UltrasonicFrameAnalysis.analyze(List(2) { on } + List(20) { emptyList() }, 85.3)
        assertFalse(UltrasonicBeaconLogic.heardInScan(analysis.signals.single()))
    }

    // endregion

    // region Classification: every anomaly type has a producer

    @Test
    fun `a pulsed carrier is a repeating beacon`() {
        val analysis = analysisOf(merged(pulsed))
        assertEquals(UltrasonicAnomalyType.RETAIL_BEACON, analysis.signalType)
        assertEquals(UltrasonicDetector.AmplitudeProfile.PULSING, analysis.amplitudeProfile)
        assertTrue(analysis.burstCount >= 9)
        assertNull("no modulation is claimed for on/off keying", analysis.modulationPatternType)
    }

    @Test
    fun `a burst that keeps returning scan after scan is a repeating beacon`() {
        var beacon = merged(burst)
        beacon = merged(burst, beacon, t0 + 20_000L)
        beacon = merged(burst, beacon, t0 + 40_000L)
        assertEquals(UltrasonicAnomalyType.RETAIL_BEACON, analysisOf(beacon).signalType)
    }

    @Test
    fun `alternating tones are a coded signal and are not penalised as noise`() {
        val beacon = merged(alternating)
        assertEquals(Modulation.ALTERNATING_TONES, beacon.modulation)
        val analysis = analysisOf(beacon)
        assertEquals(UltrasonicAnomalyType.TRACKING_BEACON, analysis.signalType)
        assertEquals(Modulation.ALTERNATING_TONES.label, analysis.modulationPatternType)
        assertFalse(analysis.isLikelyAmbientNoise)
        assertEquals(0f, analysis.falsePositiveLikelihood, 0.001f)
        assertEquals(AnomalyConfidence.HIGH, UltrasonicBeaconLogic.confidence(analysis))
        assertEquals(2, analysis.toneFrequenciesHz.size)
    }

    @Test
    fun `a sweep is a coded signal with its rate and is not called unstable or noise`() {
        val sweep = signalOf(Tone(2.0, 4.0, AMPLITUDE) { t -> 18_000.0 + 1_000.0 * (t - 2.0) })
        val beacon = merged(sweep)
        val analysis = analysisOf(beacon)
        assertEquals(Modulation.SWEPT.label, analysis.modulationPatternType)
        assertTrue(analysis.sweepRateHzPerSec!! in 800.0..1_200.0)
        assertFalse(analysis.isLikelyAmbientNoise)
        assertTrue("fp ${analysis.falsePositiveLikelihood}", analysis.falsePositiveLikelihood <= 20f)
        // A two second sweep that stopped: reported as a short burst, with the sweep in its details
        assertEquals(UltrasonicAnomalyType.ADVERTISING_BEACON, analysis.signalType)
        assertEquals(listOf(UltrasonicAnomalyType.ADVERTISING_BEACON), UltrasonicBeaconLogic.decide(beacon, analysis).reports)
    }

    @Test
    fun `a steady plain tone is a near-ultrasonic carrier at medium confidence`() {
        val beacon = merged(steady)
        val analysis = analysisOf(beacon)
        assertEquals(UltrasonicAnomalyType.UNKNOWN_ULTRASONIC, analysis.signalType)
        assertNull("nothing about modulation is claimed", analysis.modulationPatternType)
        assertTrue(analysis.isFrequencyStable)
        assertTrue(analysis.isLikelyDeviceArtifact)
        assertEquals(AnomalyConfidence.MEDIUM, UltrasonicBeaconLogic.confidence(analysis))
        assertEquals(listOf(UltrasonicAnomalyType.UNKNOWN_ULTRASONIC), UltrasonicBeaconLogic.decide(beacon, analysis).reports)
    }

    @Test
    fun `a steady carrier present for five minutes is also reported as continuous, once`() {
        var beacon = merged(steady)
        beacon = UltrasonicBeaconLogic.markReported(beacon, UltrasonicAnomalyType.UNKNOWN_ULTRASONIC)
        beacon = merged(steady, beacon, t0 + DetectionConstants.Ultrasonic.CONTINUOUS_MIN_MS - 1_000L)
        assertTrue(UltrasonicBeaconLogic.decide(beacon, analysisOf(beacon)).reports.isEmpty())

        beacon = merged(steady, beacon, t0 + DetectionConstants.Ultrasonic.CONTINUOUS_MIN_MS)
        assertEquals(
            listOf(UltrasonicAnomalyType.CONTINUOUS_ULTRASONIC),
            UltrasonicBeaconLogic.decide(beacon, analysisOf(beacon)).reports
        )
        beacon = UltrasonicBeaconLogic.markReported(beacon, UltrasonicAnomalyType.CONTINUOUS_ULTRASONIC)
        assertTrue(UltrasonicBeaconLogic.decide(beacon, analysisOf(beacon)).reports.isEmpty())
    }

    @Test
    fun `broadband noise is held back as noise`() {
        val audio = pcm(6.0, emptyList())
        val random = java.util.Random(5)
        for (i in 2 * 48_000 until 4 * 48_000) {
            audio[i] = (random.nextGaussian() * 2_500.0).toInt().coerceIn(-32768, 32767).toShort()
        }
        val noise = heard(scan(audio)).single()
        assertEquals(Modulation.WIDEBAND, noise.modulation)
        var beacon = merged(noise)
        assertTrue(analysisOf(beacon).isLikelyAmbientNoise)
        assertFalse(analysisOf(beacon).isFrequencyStable)
        assertTrue(UltrasonicBeaconLogic.decide(beacon, analysisOf(beacon)).reports.isEmpty())
        // However often it comes back, toneless energy is never reported
        repeat(6) { i -> beacon = merged(noise, beacon, t0 + (i + 1) * 20_000L) }
        assertTrue(beacon.confirmed)
        val decision = UltrasonicBeaconLogic.decide(beacon, analysisOf(beacon))
        assertTrue(decision.reports.isEmpty())
        assertEquals(Hold.LOW_LIKELIHOOD, decision.hold)
    }

    // endregion

    // region Following

    private fun place(index: Int, at: Long) = LocationEntry(at, 47.0 + index * 0.01, -122.0) // about 1.1 km apart

    @Test
    fun `fixes within a hundred metres are one place`() {
        val near = listOf(
            LocationEntry(0, 47.0, -122.0), LocationEntry(1, 47.0003, -122.0), LocationEntry(2, 47.0005, -122.0003)
        )
        assertEquals(1, UltrasonicBeaconLogic.distinctLocations(near))
        assertEquals(3, UltrasonicBeaconLogic.distinctLocations(listOf(place(0, 0), place(1, 1), place(2, 2), place(0, 3))))
        assertEquals(0, UltrasonicBeaconLogic.distinctLocations(emptyList()))
    }

    @Test
    fun `a carrier already reported is escalated once it has been heard at three places`() {
        var beacon = UltrasonicBeaconLogic.merge(null, steady, t0, place(0, t0), null, null)
        assertEquals(listOf(UltrasonicAnomalyType.UNKNOWN_ULTRASONIC), UltrasonicBeaconLogic.decide(beacon, analysisOf(beacon)).reports)
        beacon = UltrasonicBeaconLogic.markReported(beacon, UltrasonicAnomalyType.UNKNOWN_ULTRASONIC)

        beacon = UltrasonicBeaconLogic.merge(beacon, steady, t0 + 60_000L, place(1, t0 + 60_000L), null, null)
        assertTrue("two places are not following", UltrasonicBeaconLogic.decide(beacon, analysisOf(beacon)).reports.isEmpty())

        beacon = UltrasonicBeaconLogic.merge(beacon, steady, t0 + 120_000L, place(2, t0 + 120_000L), null, null)
        val analysis = analysisOf(beacon)
        assertTrue(analysis.followingUser)
        assertEquals(3, analysis.locationsDetected)
        assertEquals(UltrasonicAnomalyType.CROSS_DEVICE_TRACKING, analysis.signalType)
        assertEquals(listOf(UltrasonicAnomalyType.CROSS_DEVICE_TRACKING), UltrasonicBeaconLogic.decide(beacon, analysis).reports)
        assertTrue(UltrasonicBeaconLogic.confidence(analysis).toThreatLevel().severity >= ThreatLevel.HIGH.severity)

        beacon = UltrasonicBeaconLogic.markReported(beacon, UltrasonicAnomalyType.CROSS_DEVICE_TRACKING)
        assertTrue(beacon.followingReported)
        assertTrue(UltrasonicBeaconLogic.decide(beacon, analysisOf(beacon)).reports.isEmpty())
    }

    @Test
    fun `the detector reports following after its first report of the same carrier`() {
        val detector = UltrasonicDetector(mockk<Context>(relaxed = true))
        var clock = 0L
        detector.elapsedClock = { clock }
        detector.noiseFloorDb = floorDb
        val analysis = UltrasonicFrameAnalysis.ScanAnalysis(steady.totalFrames, steady.frameMs, listOf(steady))

        for (i in 0 until 3) {
            clock = i * 70_000L
            detector.updateLocation(47.0 + i * 0.01, -122.0, clock)
            detector.processScan(analysis, t0 + i * 70_000L)
        }

        val types = detector.anomalies.value.map { it.type }
        assertEquals(
            listOf(UltrasonicAnomalyType.UNKNOWN_ULTRASONIC, UltrasonicAnomalyType.CROSS_DEVICE_TRACKING),
            types
        )
        val following = detector.anomalies.value.last()
        assertEquals(20_000, following.frequency)
        assertTrue(following.severity.severity >= ThreatLevel.HIGH.severity)
        assertEquals(DetectionMethod.ULTRASONIC_CROSS_DEVICE, detector.anomalyToDetection(following).detectionMethod)
        // Both reports store under the same carrier key
        assertEquals("20000Hz", detector.anomalyToDetection(detector.anomalies.value.first()).ssid)
        assertEquals("20000Hz", detector.anomalyToDetection(following).ssid)

        val tracked = detector.beaconsDetected.value.single()
        assertTrue(tracked.anomalyReported && tracked.followingReported)
        assertEquals(3, tracked.detectionCount)
    }

    @Test
    fun `a stale location fix is not counted as a place the carrier was heard`() {
        val detector = UltrasonicDetector(mockk<Context>(relaxed = true))
        var clock = 0L
        detector.elapsedClock = { clock }
        detector.noiseFloorDb = floorDb
        detector.updateLocation(47.0, -122.0, 0L)
        clock = UltrasonicDetector.LOCATION_STALENESS_THRESHOLD_MS + 1
        detector.processScan(UltrasonicFrameAnalysis.ScanAnalysis(steady.totalFrames, steady.frameMs, listOf(steady)), t0)
        assertTrue(detector.beaconsDetected.value.single().locationHistory.isEmpty())
    }

    @Test
    fun `tracked carriers are immutable snapshots replaced on every scan`() {
        val detector = UltrasonicDetector(mockk<Context>(relaxed = true))
        detector.elapsedClock = { 0L }
        detector.noiseFloorDb = floorDb
        val analysis = UltrasonicFrameAnalysis.ScanAnalysis(steady.totalFrames, steady.frameMs, listOf(steady))
        detector.processScan(analysis, t0)
        val first = detector.beaconsDetected.value.single()
        detector.processScan(analysis, t0 + 20_000L)
        val second = detector.beaconsDetected.value.single()
        // The snapshot handed out earlier (to the IPC broadcaster) did not change underneath it
        assertEquals(1, first.detectionCount)
        assertEquals(1, first.amplitudeHistory.size)
        assertEquals(2, second.detectionCount)
        assertEquals(2, second.amplitudeHistory.size)
    }

    @Test
    fun `a carrier not heard for two minutes is dropped`() {
        val detector = UltrasonicDetector(mockk<Context>(relaxed = true))
        detector.elapsedClock = { 0L }
        detector.noiseFloorDb = floorDb
        detector.processScan(UltrasonicFrameAnalysis.ScanAnalysis(steady.totalFrames, steady.frameMs, listOf(steady)), t0)
        assertEquals(1, detector.beaconsDetected.value.size)
        val empty = UltrasonicFrameAnalysis.ScanAnalysis(70, 85.3, emptyList())
        detector.processScan(empty, t0 + DetectionConstants.Ultrasonic.BEACON_EXPIRY_MS - 1)
        assertEquals(1, detector.beaconsDetected.value.size)
        detector.processScan(empty, t0 + DetectionConstants.Ultrasonic.BEACON_EXPIRY_MS + 1)
        assertTrue(detector.beaconsDetected.value.isEmpty())
    }

    @Test
    fun `a report for one carrier does not hold back a report for another`() {
        val detector = UltrasonicDetector(mockk<Context>(relaxed = true))
        fun report(frequency: Int) = detector.reportAnomaly(
            UltrasonicAnomalyType.UNKNOWN_ULTRASONIC, "d", "t", frequency, -30.0, AnomalyConfidence.MEDIUM, emptyList()
        )
        assertTrue(report(18_000))
        assertTrue(report(19_000))
        assertFalse("same kind, same carrier, within the cooldown", report(18_000))
    }

    // endregion

    // region Scoring and wording

    @Test
    fun `confidence follows the likelihood and drops one step on a raised false positive estimate`() {
        val base = analysisOf(merged(steady))
        fun with(likelihood: Float, fp: Float) =
            UltrasonicBeaconLogic.confidence(base.copy(trackingLikelihood = likelihood, falsePositiveLikelihood = fp))
        assertEquals(AnomalyConfidence.CRITICAL, with(80f, 0f))
        assertEquals(AnomalyConfidence.HIGH, with(60f, 0f))
        assertEquals(AnomalyConfidence.MEDIUM, with(40f, 40f))
        assertEquals(AnomalyConfidence.LOW, with(39f, 0f))
        assertEquals(AnomalyConfidence.HIGH, with(80f, 41f))
        assertEquals(AnomalyConfidence.LOW, with(40f, 41f))
    }

    @Test
    fun `level steadiness is an absolute spread, the same for a loud and a quiet carrier`() {
        val loud = merged(steady).copy(levelStdDb = 2.0, amplitudeHistory = listOf(-20.0))
        val quiet = loud.copy(amplitudeHistory = listOf(-70.0), peakAmplitudeDb = -70.0)
        assertEquals(analysisOf(loud).amplitudeProfile, analysisOf(quiet).amplitudeProfile)
        assertEquals(analysisOf(loud).amplitudeVariance, analysisOf(quiet).amplitudeVariance, 0.0001f)
        val wobbling = loud.copy(levelStdDb = DetectionConstants.Ultrasonic.ERRATIC_LEVEL_STD_DB + 1.0)
        assertEquals(UltrasonicDetector.AmplitudeProfile.ERRATIC, analysisOf(wobbling).amplitudeProfile)
    }

    @Test
    fun `no wording names a company or claims what the signal is doing`() {
        val brands = listOf("SilverPush", "Alphonso", "Shopkick", "LISNR", "Signal360", "Zapr", "Samba", "TVision", "Realeyes")
        val beacons = listOf(merged(burst), merged(steady), merged(pulsed), merged(alternating))
        for (beacon in beacons) {
            val analysis = analysisOf(beacon)
            for (type in UltrasonicAnomalyType.values()) {
                val a = analysis.copy(signalType = type)
                val text = listOf(
                    beacon.possibleSource, type.displayName, UltrasonicText.description(a),
                    UltrasonicText.technicalDetails(a), UltrasonicText.recommendedAction(a)
                ).joinToString("\n")
                for (brand in brands) assertFalse("$brand in: $text", text.contains(brand, ignoreCase = true))
                assertFalse(text, text.contains("FSK") || text.contains("PSK"))
            }
            assertTrue(UltrasonicText.technicalDetails(analysis).contains("Not decoded"))
        }
        assertEquals("Short burst", merged(burst).possibleSource)
        assertEquals("Steady tone", merged(steady).possibleSource)
        assertEquals("Pulsed carrier", merged(pulsed).possibleSource)
        assertEquals("Alternating tones", merged(alternating).possibleSource)
    }

    // endregion

    // region Stored recurrences

    private fun stored(method: DetectionMethod, level: ThreatLevel, lastSeen: Long) = Detection(
        deviceType = DeviceType.ULTRASONIC_BEACON,
        protocol = DetectionProtocol.AUDIO,
        detectionMethod = method,
        ssid = "20000Hz",
        rssi = -40,
        signalStrength = SignalStrength.GOOD,
        threatLevel = level,
        threatScore = 60,
        timestamp = lastSeen,
        lastSeenTimestamp = lastSeen,
        seenCount = 4,
        userNote = "mine"
    )

    @Test
    fun `a new carrier is stored and a quick repeat only refreshes the row`() {
        val incoming = stored(DetectionMethod.ULTRASONIC_UNKNOWN, ThreatLevel.MEDIUM, t0 + 60_000L)
        assertEquals(Action.INSERT, UltrasonicRecurrencePolicy.decide(null, incoming))
        val existing = stored(DetectionMethod.ULTRASONIC_UNKNOWN, ThreatLevel.MEDIUM, t0)
        assertEquals(Action.RESIGHT, UltrasonicRecurrencePolicy.decide(existing, incoming))
    }

    @Test
    fun `a carrier back after a long silence alerts again`() {
        val gap = DetectionConstants.Ultrasonic.RECURRENCE_ALERT_GAP_MS
        val existing = stored(DetectionMethod.ULTRASONIC_AD_BEACON, ThreatLevel.HIGH, t0)
        val soon = stored(DetectionMethod.ULTRASONIC_AD_BEACON, ThreatLevel.HIGH, t0 + gap - 1)
        val later = stored(DetectionMethod.ULTRASONIC_AD_BEACON, ThreatLevel.HIGH, t0 + gap)
        assertEquals(Action.RESIGHT, UltrasonicRecurrencePolicy.decide(existing, soon))
        assertEquals(Action.RESIGHT_AND_ALERT, UltrasonicRecurrencePolicy.decide(existing, later))
        assertTrue(UltrasonicRecurrencePolicy.alerts(ThreatLevel.HIGH))
        assertTrue(UltrasonicRecurrencePolicy.alerts(ThreatLevel.CRITICAL))
        assertFalse(UltrasonicRecurrencePolicy.alerts(ThreatLevel.MEDIUM))
    }

    @Test
    fun `following and a higher level raise the stored row and never lower it`() {
        val existing = stored(DetectionMethod.ULTRASONIC_UNKNOWN, ThreatLevel.MEDIUM, t0)
        val following = stored(DetectionMethod.ULTRASONIC_CROSS_DEVICE, ThreatLevel.HIGH, t0 + 60_000L)
        assertEquals(Action.ESCALATE, UltrasonicRecurrencePolicy.decide(existing, following))
        val raised = UltrasonicRecurrencePolicy.escalated(existing, following)
        assertEquals(existing.id, raised.id)
        assertEquals(DetectionMethod.ULTRASONIC_CROSS_DEVICE, raised.detectionMethod)
        assertEquals(ThreatLevel.HIGH, raised.threatLevel)
        assertEquals(5, raised.seenCount)
        assertEquals(t0 + 60_000L, raised.lastSeenTimestamp)
        assertEquals(t0, raised.timestamp)
        assertEquals("mine", raised.userNote)

        // Following at a lower level than the stored row still becomes following; the level stays
        val critical = stored(DetectionMethod.ULTRASONIC_TRACKING_BEACON, ThreatLevel.CRITICAL, t0)
        assertEquals(Action.ESCALATE, UltrasonicRecurrencePolicy.decide(critical, following))
        assertEquals(ThreatLevel.CRITICAL, UltrasonicRecurrencePolicy.escalated(critical, following).threatLevel)

        // Already following: a repeat is a re-sighting, not another escalation
        val alreadyFollowing = stored(DetectionMethod.ULTRASONIC_CROSS_DEVICE, ThreatLevel.HIGH, t0)
        assertEquals(Action.RESIGHT, UltrasonicRecurrencePolicy.decide(alreadyFollowing, following))

        // A lower-level repeat never lowers the stored row
        val lower = stored(DetectionMethod.ULTRASONIC_UNKNOWN, ThreatLevel.LOW, t0 + 60_000L)
        assertEquals(Action.RESIGHT, UltrasonicRecurrencePolicy.decide(existing, lower))

        // A plain carrier that turned out to be continuous
        val continuous = stored(DetectionMethod.ULTRASONIC_CONTINUOUS, ThreatLevel.MEDIUM, t0 + 60_000L)
        assertEquals(Action.ESCALATE, UltrasonicRecurrencePolicy.decide(existing, continuous))
    }

    // endregion

    @Test
    fun `only the former audio buffer keys are swept from the keystore`() {
        val aliases = listOf("secure_audio_buffer_1b2c", "flockyou_db_key", "secure_audio_buffer_", "other_secure_audio_buffer_x")
        assertEquals(
            listOf("secure_audio_buffer_1b2c", "secure_audio_buffer_"),
            LegacyAudioKeySweep.legacyAliases(aliases)
        )
    }
}
