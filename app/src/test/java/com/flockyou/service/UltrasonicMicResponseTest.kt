package com.flockyou.service

import android.content.Context
import com.flockyou.detection.config.DetectionConstants
import com.flockyou.service.UltrasonicSpectrum.BucketPeak
import com.flockyou.service.UltrasonicTestSignals.heard
import com.flockyou.service.UltrasonicTestSignals.pcm
import com.flockyou.service.UltrasonicTestSignals.scan
import com.flockyou.service.UltrasonicTestSignals.tone
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Per-bucket microphone response: learnt from stated spectra and from synthetic PCM through
 * the production spectrum, and applied by the production frame-peak filter.
 */
class UltrasonicMicResponseTest {

    private val bandFloorDb = -90.0
    private val thresholdDb = 20.0
    private val maxOffset = DetectionConstants.Ultrasonic.RESPONSE_MAX_OFFSET_DB

    /** One frame: [floorByBucket] gives each bucket's own median; peaks are noise (5 dB above it). */
    private fun noiseFrame(floorByBucket: Map<Int, Double>) = UltrasonicSpectrum.Result(
        peaks = floorByBucket.map { (bucket, floor) ->
            BucketPeak(bucketHz = bucket, peakFrequencyHz = bucket, amplitudeDb = floor + 5.0, prominenceDb = 5.0)
        },
        medianDb = bandFloorDb
    )

    private fun learnt(floorByBucket: Map<Int, Double>, frames: Int = 400) =
        UltrasonicMicResponse().also { response -> repeat(frames) { response.learn(noiseFrame(floorByBucket)) } }

    @Test
    fun `a bucket whose floor sits below the band floor learns a negative offset`() {
        val response = learnt(mapOf(18_000 to bandFloorDb, 21_900 to bandFloorDb - 8.0))
        assertEquals(0.0, response.offsetDb(18_000), 0.01)
        assertEquals(-8.0, response.offsetDb(21_900), 0.05)
        assertEquals(400, response.learnedFrames)
        val range = response.range()!!
        assertEquals(8.0, range.second - range.first, 0.05)
        // Not learnt: the band floor
        assertEquals(0.0, response.offsetDb(20_000), 0.0)
    }

    @Test
    fun `learning is slow and bounded`() {
        val oneFrame = learnt(mapOf(21_900 to bandFloorDb - 30.0), frames = 1)
        // The reading is bounded first, then a small share of it is taken
        assertEquals(-maxOffset * DetectionConstants.Ultrasonic.RESPONSE_LEARN_RATE, oneFrame.offsetDb(21_900), 0.001)
        val low = learnt(mapOf(21_900 to bandFloorDb - 30.0))
        assertTrue(low.offsetDb(21_900) >= -maxOffset)
        assertEquals(-maxOffset, low.offsetDb(21_900), 0.05)
        val high = learnt(mapOf(19_000 to bandFloorDb + 30.0))
        assertTrue(high.offsetDb(19_000) <= maxOffset)
    }

    @Test
    fun `tones do not teach the floor`() {
        val response = UltrasonicMicResponse()
        val withTone = UltrasonicSpectrum.Result(
            peaks = listOf(
                BucketPeak(20_000, 20_010, -40.0, prominenceDb = DetectionConstants.Ultrasonic.TONAL_PROMINENCE_DB + 10.0)
            ),
            medianDb = bandFloorDb
        )
        repeat(400) { response.learn(withTone) }
        assertNull(response.range())
        assertEquals(0.0, response.offsetDb(20_000), 0.0)
        // A frame with no band floor teaches nothing either
        response.learn(UltrasonicSpectrum.Result(emptyList(), null))
        assertEquals(0, response.learnedFrames - 400)
    }

    @Test
    fun `buckets next to a tone are not learnt from, buckets farther away are`() {
        val guard = DetectionConstants.Ultrasonic.RESPONSE_TONE_GUARD_HZ
        val skirt = bandFloorDb + 6.0
        val frame = UltrasonicSpectrum.Result(
            peaks = listOf(
                BucketPeak(20_000, 20_000, -30.0, prominenceDb = 40.0),
                BucketPeak(20_100, 20_100, skirt + 5.0, prominenceDb = 5.0),
                BucketPeak(20_000 + guard, 20_000 + guard, skirt + 5.0, prominenceDb = 5.0),
                BucketPeak(20_000 + guard + 100, 20_000 + guard + 100, skirt + 5.0, prominenceDb = 5.0)
            ),
            medianDb = bandFloorDb
        )
        val response = UltrasonicMicResponse()
        repeat(400) { response.learn(frame) }
        assertEquals(0.0, response.offsetDb(20_100), 0.0)
        assertEquals(0.0, response.offsetDb(20_000 + guard), 0.0)
        assertEquals(6.0, response.offsetDb(20_000 + guard + 100), 0.05)
    }

    @Test
    fun `a weak carrier at the rolled-off top of the band is seen once the response is learnt`() {
        val response = learnt(mapOf(18_000 to bandFloorDb, 21_900 to bandFloorDb - 15.0))
        // 18 dB above the band floor, 30 dB above its own bucket's floor
        val carrier = UltrasonicSpectrum.Result(
            peaks = listOf(BucketPeak(21_900, 21_905, bandFloorDb + 18.0, prominenceDb = 25.0)),
            medianDb = bandFloorDb
        )
        assertTrue(UltrasonicFrameAnalysis.framePeaks(carrier, bandFloorDb, thresholdDb).isEmpty())
        val offsets = response.snapshot()
        val seen = UltrasonicFrameAnalysis.framePeaks(carrier, bandFloorDb, thresholdDb) { offsets[it] ?: 0.0 }
        assertEquals(listOf(21_900), seen.map { it.bucketHz })
    }

    @Test
    fun `a raised bucket can hide at most the bounded offset`() {
        val response = learnt(mapOf(19_000 to bandFloorDb + 30.0))
        val offsets = response.snapshot()
        // threshold + the largest offset above the band floor is always seen
        val strong = UltrasonicSpectrum.Result(
            peaks = listOf(BucketPeak(19_000, 19_000, bandFloorDb + thresholdDb + maxOffset + 0.5, prominenceDb = 20.0)),
            medianDb = bandFloorDb
        )
        assertEquals(1, UltrasonicFrameAnalysis.framePeaks(strong, bandFloorDb, thresholdDb) { offsets[it] ?: 0.0 }.size)
    }

    @Test
    fun `white noise learns small offsets and a steady tone stays heard and leaves its bucket alone`() {
        val response = UltrasonicMicResponse()
        val signal = heard(scan(pcm(6.0, listOf(tone(0.0, 9.0, 20_000.0))), response = response)).single()
        assertEquals(20_000, signal.keyBucketHz)
        assertTrue("tone bucket ${response.offsetDb(20_000)}", abs(response.offsetDb(20_000)) < 1.0)
        // White noise has no per-bucket bias beyond about 1 dB (the upper median of the few
        // bins in a band-edge bucket), and 70 frames of slow learning leave well under 1 dB
        // of scatter. The neighbours of the tone must not pick up its window skirt: before
        // they were excluded they learnt +3.5 to +4.7 dB here.
        val (lowest, highest) = response.range()!!
        assertTrue("range $lowest..$highest", lowest > -3.0 && highest < 3.0)
        assertEquals(0.0, response.offsetDb(19_900), 0.0)
        assertEquals(0.0, response.offsetDb(20_100), 0.0)
        assertTrue(response.learnedFrames > 0)
    }

    @Test
    fun `reset and clearing history forget the response`() {
        val response = learnt(mapOf(21_900 to bandFloorDb - 8.0))
        val copy = response.snapshot()
        response.reset()
        assertEquals(0, response.learnedFrames)
        assertNull(response.range())
        assertEquals(0.0, response.offsetDb(21_900), 0.0)
        // The snapshot was a copy
        assertEquals(-8.0, copy.getValue(21_900), 0.05)

        val detector = UltrasonicDetector(mockk<Context>(relaxed = true))
        repeat(10) { detector.micResponse.learn(noiseFrame(mapOf(21_900 to bandFloorDb - 8.0))) }
        assertTrue(detector.micResponse.learnedFrames > 0)
        detector.clearHistory()
        assertEquals(0, detector.micResponse.learnedFrames)
        assertNull(detector.micResponse.range())
    }
}
