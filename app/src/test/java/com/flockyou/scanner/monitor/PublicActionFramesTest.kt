package com.flockyou.scanner.monitor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PublicActionFramesTest {

    @Test
    fun `presence check body is a GAS initial response with an empty answer`() {
        // Byte for byte what hostap's gas_anqp_build_initial_resp(0, 59, 0, 0) writes:
        // category 4, action 11, dialog token 0, status 59 LE, comeback delay 0,
        // Advertisement Protocol element (108, len 2, 0x7f, ANQP 0), response length 0
        assertArrayEquals(
            byteArrayOf(4, 11, 0, 59, 0, 0, 0, 108, 2, 0x7f, 0, 0, 0),
            PublicActionFrames.presenceCheckBody()
        )
    }

    @Test
    fun `body starts with the public action category and fits the daemon limit`() {
        val body = PublicActionFrames.presenceCheckBody()
        assertEquals(4, body[0].toInt())
        assert(body.size <= MonitorDaemonProtocol.MAX_ACTION_BODY_BYTES)
    }

    @Test
    fun `a single device address is accepted in any spelling`() {
        assertEquals("aa:bb:cc:00:11:22", UnicastMac.parse("AA:BB:CC:00:11:22")!!.text)
        assertEquals("aa:bb:cc:00:11:22", UnicastMac.parse(" aa-bb-cc-00-11-22 ")!!.text)
        // A private (locally administered) address is still one device
        assertNotNull(UnicastMac.parse("02:00:00:00:00:01"))
        assertEquals("aa:bb:cc", UnicastMac.parse("AA:BB:CC:00:11:22")!!.prefix)
    }

    @Test
    fun `group, broadcast, zero and malformed addresses are refused`() {
        assertNull(UnicastMac.parse("ff:ff:ff:ff:ff:ff"))
        assertNull(UnicastMac.parse("01:00:5e:00:00:01")) // multicast
        assertNull(UnicastMac.parse("33:33:00:00:00:01")) // IPv6 multicast
        assertNull(UnicastMac.parse("03:00:00:00:00:01")) // group bit set
        assertNull(UnicastMac.parse("00:00:00:00:00:00"))
        assertNull(UnicastMac.parse("aa:bb:cc:00:11"))
        assertNull(UnicastMac.parse("aa:bb:cc:00:11:22:33"))
        assertNull(UnicastMac.parse("aa:bb:cc:xx:11:22"))
        assertNull(UnicastMac.parse("AA:BB:CC:**:**:**"))
        assertNull(UnicastMac.parse(""))
        assertNull(UnicastMac.parse(null))
    }
}
