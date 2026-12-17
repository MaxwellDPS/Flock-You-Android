package com.flockyou.service

import com.flockyou.service.UltrasonicCapture.Config
import com.flockyou.service.UltrasonicCapture.Source
import com.flockyou.service.UltrasonicCapture.Verdict
import com.flockyou.service.UltrasonicTestSignals.FRAME
import com.flockyou.service.UltrasonicTestSignals.pcm
import com.flockyou.service.UltrasonicTestSignals.tone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Capture configuration order and the silent / clipping / failed verdicts. */
class UltrasonicCaptureTest {

    @Test
    fun `unprocessed at 48 kHz is tried first when the device supports it`() {
        val attempts = UltrasonicCapture.attempts(supportsUnprocessed = true)
        assertEquals(Config(Source.UNPROCESSED, 48_000), attempts.first())
        assertEquals(Config(Source.UNPROCESSED, 44_100), attempts[1])
        assertEquals(Config(Source.MIC, 44_100), attempts.last())
        assertEquals(6, attempts.size)
    }

    @Test
    fun `without unprocessed support the fallback starts at voice recognition`() {
        val attempts = UltrasonicCapture.attempts(supportsUnprocessed = false)
        assertEquals(Config(Source.VOICE_RECOGNITION, 48_000), attempts.first())
        assertTrue(attempts.none { it.source == Source.UNPROCESSED })
    }

    @Test
    fun `the configuration that worked last time is tried first and only once`() {
        val previous = Config(Source.MIC, 44_100)
        val attempts = UltrasonicCapture.attempts(supportsUnprocessed = true, previous = previous)
        assertEquals(previous, attempts.first())
        assertEquals(1, attempts.count { it == previous })
    }

    @Test
    fun `a frame of exact zeros is silence and real audio is not`() {
        assertTrue(UltrasonicCapture.inspect(ShortArray(FRAME), FRAME).allZero)
        val quiet = pcm(0.1, emptyList(), noiseLsb = 1.0)
        val health = UltrasonicCapture.inspect(quiet, FRAME)
        assertFalse(health.allZero)
        assertFalse(health.clipped)
    }

    @Test
    fun `a frame at full scale is clipped`() {
        // An overdriven audible tone: far past full scale, so it is cut off flat
        val overloaded = pcm(0.1, listOf(tone(0.0, 9.0, 1_000.0, amplitude = 100_000.0)))
        assertTrue(UltrasonicCapture.inspect(overloaded, FRAME).clipped)
        // A loud tone that still fits is not
        val loud = pcm(0.1, listOf(tone(0.0, 9.0, 1_000.0, amplitude = 20_000.0)))
        assertFalse(UltrasonicCapture.inspect(loud, FRAME).clipped)
    }

    @Test
    fun `a scan of silent frames is reported silent, not healthy`() {
        val health = UltrasonicCapture.ScanHealth()
        repeat(58) { health.recordFrame(UltrasonicCapture.inspect(ShortArray(FRAME), FRAME)) }
        assertEquals(Verdict.SILENT, health.verdict())
        assertEquals(0, health.analysedFrames)
        assertTrue(UltrasonicCapture.issueText(Verdict.SILENT, health)!!.contains("silence"))
    }

    @Test
    fun `a few silent frames in a working scan do not make it silent`() {
        val health = UltrasonicCapture.ScanHealth()
        val audio = pcm(0.1, emptyList())
        repeat(50) { health.recordFrame(UltrasonicCapture.inspect(audio, FRAME)) }
        repeat(5) { health.recordFrame(UltrasonicCapture.inspect(ShortArray(FRAME), FRAME)) }
        assertEquals(Verdict.OK, health.verdict())
        assertEquals(50, health.analysedFrames)
        assertNull(UltrasonicCapture.issueText(Verdict.OK, health))
    }

    @Test
    fun `negative read results fail the scan`() {
        val health = UltrasonicCapture.ScanHealth()
        // AudioRecord.ERROR_INVALID_OPERATION = -3, ERROR_DEAD_OBJECT = -6
        assertFalse(health.recordReadError(-3))
        assertFalse(health.recordReadError(-3))
        assertTrue("the third failure stops the scan", health.recordReadError(-6))
        assertEquals(Verdict.FAILED, health.verdict())
        assertTrue(UltrasonicCapture.issueText(Verdict.FAILED, health)!!.contains("-6"))
    }

    @Test
    fun `a scan with no frames at all has failed`() {
        val health = UltrasonicCapture.ScanHealth()
        assertEquals(Verdict.FAILED, health.verdict())
        assertNotNull(UltrasonicCapture.issueText(Verdict.FAILED, health))
    }

    @Test
    fun `a mostly clipped scan is flagged`() {
        val health = UltrasonicCapture.ScanHealth()
        val overloaded = pcm(0.1, listOf(tone(0.0, 9.0, 1_000.0, amplitude = 100_000.0)))
        val audio = pcm(0.1, emptyList())
        repeat(40) { health.recordFrame(UltrasonicCapture.inspect(overloaded, FRAME)) }
        repeat(20) { health.recordFrame(UltrasonicCapture.inspect(audio, FRAME)) }
        assertEquals(Verdict.CLIPPING, health.verdict())
        assertEquals(40, health.clippedFrames)
    }

    @Test
    fun `the noise floor is frozen when a frame gives no level`() {
        assertEquals(-80.0, UltrasonicCapture.updatedNoiseFloor(-80.0, seeded = true, frameMedianDb = null), 0.0)
        assertEquals(-80.0, UltrasonicCapture.updatedNoiseFloor(-80.0, true, Double.NEGATIVE_INFINITY), 0.0)
        // First level seeds it, later ones move it slowly
        assertEquals(-90.0, UltrasonicCapture.updatedNoiseFloor(-60.0, seeded = false, frameMedianDb = -90.0), 0.0)
        assertEquals(-81.0, UltrasonicCapture.updatedNoiseFloor(-80.0, seeded = true, frameMedianDb = -90.0), 1e-9)
    }

    @Test
    fun `silent frames in the middle of a scan are not analysed and leave the floor alone`() {
        val audio = pcm(3.0, listOf(tone(0.0, 9.0, 19_000.0)))
        // Mute the second second
        for (i in 48_000 until 96_000) audio[i] = 0
        val analysis = UltrasonicTestSignals.scan(audio)
        val signal = UltrasonicTestSignals.heard(analysis).single()
        assertEquals(19_000, signal.keyBucketHz)
        // The tone is heard before and after the mute, and nothing is invented inside it
        assertEquals(2, signal.burstCount)
        assertTrue("active ${signal.activeFrames}", signal.activeFrames in 22..25)
    }
}
