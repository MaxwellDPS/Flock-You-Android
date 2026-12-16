package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.scanner.flipper.FlipperLoopMeasurement
import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.flipper.FlipperNrf24Device
import com.flockyou.scanner.flipper.Nrf24DeviceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Nrf24DeviceAnalyzerTest {

    private val analyzer = Nrf24DeviceAnalyzer()

    private fun device(
        last: Int = 1, channel: Int = 5, packets: Int = 3,
        type: Nrf24DeviceType = Nrf24DeviceType.UNKNOWN, flags: Int = 0, length: Int = 5
    ): FlipperMessage.Nrf24Device {
        val address = byteArrayOf(0xA1.toByte(), 0xB2.toByte(), 0xC3.toByte(), (last shr 8).toByte(), last.toByte())
        return FlipperMessage.Nrf24Device(FlipperNrf24Device(address.copyOf(length), length, channel, packets, type, flags))
    }

    @Test
    fun `a new address is one hit with channel, packets and no claim about its type`() {
        val hit = analyzer.onMessage(device(), 700).single()
        assertEquals("promiscuous_scan", hit.probeId)
        assertEquals(700, hit.timestampMs)
        assertEquals("A1:B2:C3:00:01", hit.identifier)
        assertEquals("nRF24 device A1:B2:C3:00:01", hit.title)
        assertTrue(hit.detail.contains("Channel 5."))
        assertTrue(hit.detail.contains("Packets reported by the board: 3"))
        assertTrue(hit.detail.contains("not identified"))
        assertFalse(hit.detail.contains("keystrokes"))
    }

    @Test
    fun `the same address on the same channel is not repeated`() {
        analyzer.onMessage(device(), 0)
        repeat(20) { assertTrue(analyzer.onMessage(device(packets = 4 + it), 1_000L + it).isEmpty()) }
    }

    @Test
    fun `a new channel reports the device again with all channels`() {
        analyzer.onMessage(device(channel = 32), 0)
        val hit = analyzer.onMessage(device(channel = 5), 10).single()
        assertTrue(hit.detail, hit.detail.contains("Channels 5, 32."))
        assertTrue(analyzer.onMessage(device(channel = 32), 20).isEmpty())
    }

    @Test
    fun `the keystroke note appears only when the flag bit is set, and then once`() {
        analyzer.onMessage(device(type = Nrf24DeviceType.MICROSOFT), 0)
        // Other flag bits are not the keystroke flag
        assertTrue(analyzer.onMessage(device(type = Nrf24DeviceType.MICROSOFT, flags = 0xFE), 1).isEmpty())
        val hit = analyzer.onMessage(device(type = Nrf24DeviceType.MICROSOFT, flags = 0x01), 2).single()
        assertTrue(hit.detail.contains("Unencrypted keystrokes were seen"))
        assertTrue(hit.title.startsWith("Microsoft wireless device"))
        assertTrue(analyzer.onMessage(device(type = Nrf24DeviceType.MICROSOFT, flags = 0x01), 3).isEmpty())
        // Once seen it stays in later hits even if the board stops setting the bit
        val later = analyzer.onMessage(device(type = Nrf24DeviceType.MICROSOFT, channel = 9), 4).single()
        assertTrue(later.detail.contains("Unencrypted keystrokes were seen"))
    }

    @Test
    fun `a type learned later reports again and is not lost to a later unknown`() {
        analyzer.onMessage(device(), 0)
        val known = analyzer.onMessage(device(type = Nrf24DeviceType.LOGITECH_UNIFYING), 1).single()
        assertTrue(known.title.startsWith("Logitech Unifying device"))
        assertTrue(analyzer.onMessage(device(type = Nrf24DeviceType.UNKNOWN), 2).isEmpty())
        val next = analyzer.onMessage(device(channel = 70), 3).single()
        assertTrue(next.title.startsWith("Logitech Unifying device"))
    }

    @Test
    fun `after the refresh interval a moving packet count is reported, a still one is not`() {
        analyzer.onMessage(device(packets = 3), 0)
        val t = Nrf24DeviceAnalyzer.REFRESH_INTERVAL_MS
        assertTrue(analyzer.onMessage(device(packets = 3), t).isEmpty())
        val hit = analyzer.onMessage(device(packets = 40), t + 1).single()
        assertTrue(hit.detail.contains("Packets reported by the board: 40"))
        assertTrue(analyzer.onMessage(device(packets = 41), t + 2).isEmpty())
    }

    @Test
    fun `addresses are deduplicated separately, short addresses included`() {
        assertEquals(1, analyzer.onMessage(device(last = 1), 0).size)
        assertEquals(1, analyzer.onMessage(device(last = 2), 0).size)
        val short = analyzer.onMessage(device(last = 1, length = 3), 0).single()
        assertEquals("A1:B2:C3", short.identifier)
    }

    @Test
    fun `an empty address and other messages are ignored`() {
        assertTrue(analyzer.onMessage(device(length = 0), 0).isEmpty())
        val loop = FlipperMessage.LoopMeasurement(FlipperLoopMeasurement(1, 1, 500, true))
        assertTrue(analyzer.onMessage(loop, 0).isEmpty())
    }

    @Test
    fun `the device memory is bounded`() {
        for (i in 0 until Nrf24DeviceAnalyzer.MAX_DEVICES) analyzer.onMessage(device(last = i), i.toLong())
        assertEquals(1, analyzer.onMessage(device(last = 5000), 10_000).size)
        // Address 0 was heard longest ago and was forgotten: it is new again
        assertEquals(1, analyzer.onMessage(device(last = 0), 10_001).size)
    }

    @Test
    fun `reset forgets the devices`() {
        analyzer.onMessage(device(), 0)
        analyzer.reset()
        assertEquals(1, analyzer.onMessage(device(), 1).size)
    }
}
