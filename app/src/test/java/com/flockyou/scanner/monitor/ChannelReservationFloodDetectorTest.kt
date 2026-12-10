package com.flockyou.scanner.monitor

import com.flockyou.detection.config.DetectionConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelReservationFloodDetectorTest {

    private fun seen(frequency: Int, long: Int, rts: Int = 0, cts: Int = long, signal: Int? = -45) =
        MonitorReservations(frequency, rts, cts, long, long * 32767L, signal)

    @Test
    fun `twenty long reservations on one channel are a flood`() {
        val detector = ChannelReservationFloodDetector()
        val flood = detector.onWindow(listOf(seen(2437, 20)), 10_000).single()
        assertEquals(2437, flood.frequencyMhz)
        assertEquals(20, flood.frames)
        assertEquals(20 * 32767L / 1000, flood.reservedMs)
        assertFalse(flood.high)
        assertEquals(-45, flood.signalDbm)
    }

    @Test
    fun `one hundred is high confidence`() {
        assertTrue(ChannelReservationFloodDetector().onWindow(listOf(seen(2437, 100)), 10_000).single().high)
    }

    @Test
    fun `a busy network with many ordinary RTS and CTS frames is not a flood`() {
        val detector = ChannelReservationFloodDetector()
        // Thousands of frames, none with a long reservation
        assertTrue(detector.onWindow(listOf(seen(2437, long = 0, rts = 4000, cts = 4000)), 10_000).isEmpty())
    }

    @Test
    fun `a few long reservations are not a flood`() {
        val detector = ChannelReservationFloodDetector()
        assertTrue(detector.onWindow(listOf(seen(2437, DetectionConstants.Wifi.RESERVATION_MIN_FRAMES - 1)), 10_000).isEmpty())
    }

    @Test
    fun `long reservations spread over channels do not add up`() {
        val detector = ChannelReservationFloodDetector()
        val spread = listOf(2412, 2437, 2462, 5180).map { seen(it, 6) }
        assertTrue(detector.onWindow(spread, 10_000).isEmpty())
    }

    @Test
    fun `frames older than the window no longer count`() {
        val detector = ChannelReservationFloodDetector()
        assertTrue(detector.onWindow(listOf(seen(2437, 12)), 10_000).isEmpty())
        // Adds up with the batch right before it ...
        assertEquals(24, detector.onWindow(listOf(seen(2437, 12)), 20_000).single().frames)
        // ... but not with one from half a minute earlier
        assertTrue(detector.onWindow(listOf(seen(2437, 12)), 50_000).isEmpty())
        assertTrue(detector.onWindow(emptyList(), 100_000).isEmpty())
    }

    @Test
    fun `forged frequencies do not grow the table`() {
        val detector = ChannelReservationFloodDetector()
        val floods = detector.onWindow((1..1000).map { seen(it, 50) }, 10_000)
        assertEquals(ChannelReservationFloodDetector.MAX_TRACKED_FREQUENCIES, floods.size)
    }
}
