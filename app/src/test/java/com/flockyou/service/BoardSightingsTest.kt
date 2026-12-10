package com.flockyou.service

import com.flockyou.scanner.monitor.MonitorAccessPoint
import com.flockyou.scanner.monitor.MonitorBatch
import com.flockyou.scanner.monitor.MonitorStation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * The presence check transmits only where the phone itself has just heard a device. What a
 * USB sniffer board heard must never count as that.
 */
class BoardSightingsTest {
    private val ap = "02:11:22:33:44:55"
    private val client = "00:11:22:33:44:66"

    private fun batch() = MonitorBatch(
        windowStartMs = 0, windowEndMs = 10_000, framesParsed = 2, framesDropped = 0,
        accessPoints = listOf(MonitorAccessPoint(ap, "Net", 2437, -50, "[ESS]", false)),
        stations = listOf(MonitorStation(client, -60, ap, emptySet(), 3, randomized = false, frequencyMhz = 2437)),
        deauthBursts = emptyList(), frequenciesMhz = setOf(2437)
    )

    @Before fun setUp() = WifiChannelMemory.clear()
    @After fun tearDown() = WifiChannelMemory.clear()

    @Test
    fun `a board-only sighting leaves the device not recently seen`() {
        val board = RawFrameSource("USB sniffer board", replacesPlatformScan = false)
        noteHeardChannels(batch(), board)
        assertNull(WifiChannelMemory.lastSighting(ap))
        assertNull(WifiChannelMemory.lastSighting(client))
    }

    @Test
    fun `the phone's own monitor capture is remembered`() {
        noteHeardChannels(batch(), RawFrameSource.MONITOR_MODE)
        assertEquals(2437, WifiChannelMemory.lastSighting(ap)!!.frequencyMhz)
        assertEquals(2437, WifiChannelMemory.lastSighting(client)!!.frequencyMhz)
    }
}
