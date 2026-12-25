package com.flockyou.service

import com.flockyou.scanner.monitor.KarmaResponder
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** One report per device, passed only by a higher rating. Addresses are made up. */
class WifiDeviceReportsTest {

    private val base = "C4:55:66:77:88:10"

    @Test
    fun `other band is a repeat, a higher rating and the end of the cooldown are not`() {
        val reports = WifiDeviceReports(60_000L, sameDevice = WifiSameDevice::sameRadio)
        assertTrue(reports.tryReport("Car", base, 1, 1_000L))
        assertFalse(reports.tryReport("Car", "C4:55:66:77:88:14", 1, 2_000L))
        assertFalse(reports.tryReport("Car", base, 0, 2_000L))
        assertTrue(reports.tryReport("Car", "C4:55:66:77:88:14", 2, 3_000L))
        assertFalse(reports.tryReport("Car", base, 2, 62_999L))
        assertTrue(reports.tryReport("Car", base, 2, 63_000L))
        // Clock set back
        assertTrue(reports.tryReport("Car", base, 2, 10L))
    }

    @Test
    fun `other names and other hardware are other devices`() {
        val reports = WifiDeviceReports(60_000L, sameDevice = WifiSameDevice::sameRadio)
        assertTrue(reports.tryReport("Car", base, 1, 0L))
        assertTrue(reports.tryReport("Car", "C4:55:66:01:02:03", 1, 0L))
        assertTrue(reports.tryReport("Van", "C4:55:66:77:88:11", 1, 0L))
        // Mesh nodes count as one only for the looser rule, and hidden names never do
        assertTrue(WifiSameDevice.sameNetworkAndMaker("Car", base, "Car", "C4:55:66:01:02:03"))
        assertFalse(WifiSameDevice.sameNetworkAndMaker("", base, "", "C4:55:66:77:88:11"))
        assertFalse(WifiSameDevice.sameNetworkAndMaker("Car", base, "Car", "A0:11:22:33:44:80"))
    }

    @Test
    fun `karma report of a higher rating has its own cooldown`() {
        val few = WifiRawFrameReports.karma(KarmaResponder(base, listOf("a", "b", "c"), -50, high = false))
        val many = WifiRawFrameReports.karma(KarmaResponder(base, (1..9).map { "n$it" }, -50, high = true))
        assertNotEquals(few.cooldownKey, many.cooldownKey)
    }
}
