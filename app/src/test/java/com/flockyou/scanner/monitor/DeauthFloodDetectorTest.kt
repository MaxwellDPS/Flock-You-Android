package com.flockyou.scanner.monitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeauthFloodDetectorTest {

    private val ap = "AA:BB:CC:00:00:01"

    private fun burst(frames: Int, broadcast: Int = 0, bssid: String = ap) =
        MonitorDeauthBurst(bssid, frames, broadcast, setOf("10:20:30:40:50:60"), setOf(7), -50)

    @Test
    fun `ordinary disconnects are not a flood`() {
        val d = DeauthFloodDetector()
        assertTrue(d.onBursts(listOf(burst(3)), 0).isEmpty())
        assertTrue(d.onBursts(listOf(burst(4)), 5_000).isEmpty())
    }

    @Test
    fun `frames add up across batches inside the window`() {
        val d = DeauthFloodDetector()
        d.onBursts(listOf(burst(6)), 0)
        val flood = d.onBursts(listOf(burst(5, broadcast = 2)), 5_000).single()
        assertEquals(11, flood.frames)
        assertEquals(2, flood.broadcastFrames)
        assertEquals(1, flood.targets)
        assertFalse(flood.high)
    }

    @Test
    fun `old frames leave the window`() {
        val d = DeauthFloodDetector()
        d.onBursts(listOf(burst(9)), 0)
        val expired = DeauthFloodDetector.WINDOW_MS + DeauthFloodDetector.BATCH_SLACK_MS + 1
        assertTrue(d.onBursts(listOf(burst(9)), expired).isEmpty())
    }

    @Test
    fun `a flood split across two consecutive batches is added up`() {
        // Batches come every 10 s plus processing delay; the frames of both can be seconds apart
        val d = DeauthFloodDetector()
        assertTrue(d.onBursts(listOf(burst(6)), 0).isEmpty())
        val flood = d.onBursts(listOf(burst(6)), DeauthFloodDetector.WINDOW_MS + 700).single()
        assertEquals(12, flood.frames)
    }

    @Test
    fun `the batch before last does not count`() {
        val d = DeauthFloodDetector()
        d.onBursts(listOf(burst(6)), 0)
        d.onBursts(listOf(burst(1)), 10_500)
        assertTrue(d.onBursts(listOf(burst(3)), 21_000).isEmpty())
    }

    @Test
    fun `one tool burst is high confidence and networks are separate`() {
        val d = DeauthFloodDetector()
        val floods = d.onBursts(listOf(burst(64), burst(5, bssid = "AA:BB:CC:00:00:02")), 0)
        assertEquals(ap, floods.single().bssid)
        assertTrue(floods.single().high)
    }
}
