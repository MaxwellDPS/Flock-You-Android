package com.flockyou.scanner.monitor

import com.flockyou.scanner.monitor.MonitorTestFrames as F
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Dot11FrameTest {

    private val ap = "AA:BB:CC:00:00:01"
    private val sta = "10:20:30:40:50:60"

    private fun parse(frame: ByteArray) = Dot11Frame.parse(frame, 0, frame.size)

    @Test
    fun `radiotap gives channel, signal and flags with and without TSFT alignment`() {
        for (tsft in listOf(false, true)) {
            val h = RadiotapHeader.parse(F.radiotap(5180, -47, flags = 0x10, withTsft = tsft) + ByteArray(4))!!
            assertEquals(5180, h.frequencyMhz)
            assertEquals(-47, h.signalDbm)
            assertTrue(h.hasFcs)
            assertFalse(h.badFcs)
            assertEquals(if (tsft) 23 else 15, h.length)
        }
    }

    @Test
    fun `radiotap without a signal reading reports unknown, not zero`() {
        val h = RadiotapHeader.parse(F.radiotap(2412, signal = 0))!!
        assertNull(h.signalDbm)
        assertNull(RadiotapHeader.parse(byteArrayOf(0, 0, 9, 0)))
        // Declared length longer than the data
        assertNull(RadiotapHeader.parse(byteArrayOf(0, 0, 64, 0, 0, 0, 0, 0)))
    }

    @Test
    fun `beacon carries ssid, channel and security`() {
        val f = parse(F.beacon(ap, "Flock-1A2B", dsChannel = 6, extra = F.rsn(2)))!!
        assertEquals(Dot11Frame.Kind.BEACON, f.kind)
        assertEquals(ap, f.bssid)
        assertEquals("Flock-1A2B", f.ssid)
        assertEquals(6, f.dsChannel)
        assertEquals("[WPA2-PSK-CCMP][ESS]", f.capabilities)
    }

    @Test
    fun `security string covers open, WEP, SAE and enterprise`() {
        assertEquals("[ESS]", parse(F.beacon(ap, "open", capability = 0x0001))!!.capabilities)
        assertEquals("[WEP][ESS]", parse(F.beacon(ap, "wep", capability = 0x0011))!!.capabilities)
        assertEquals("[RSN-SAE-CCMP][ESS]", parse(F.beacon(ap, "sae", extra = F.rsn(8)))!!.capabilities)
        assertEquals("[WPA2-EAP-CCMP][ESS]", parse(F.beacon(ap, "eap", extra = F.rsn(1)))!!.capabilities)
    }

    @Test
    fun `hidden network names are empty whether zero length or zero filled`() {
        assertEquals("", parse(F.beacon(ap, ""))!!.ssid)
        assertEquals("", parse(F.beacon(ap, "", ssidBytes = ByteArray(8)))!!.ssid)
    }

    @Test
    fun `truncated elements do not break the frame`() {
        val whole = F.beacon(ap, "Truncated", extra = F.rsn(2))
        val cut = whole.copyOf(whole.size - 5)
        val f = Dot11Frame.parse(cut, 0, cut.size)!!
        assertEquals("Truncated", f.ssid)
        // RSN element was cut off: encrypted, scheme unknown. Not WEP.
        assertEquals("[RSN?][ESS]", f.capabilities)
    }

    @Test
    fun `privacy bit with the whole element list and no RSN is WEP`() {
        val whole = F.beacon(ap, "Old", dsChannel = 6, capability = 0x0011)
        assertEquals("[WEP][ESS]", Dot11Frame.parse(whole, 0, whole.size)!!.capabilities)
    }

    @Test
    fun `an open network stays open when its elements are cut`() {
        val whole = F.beacon(ap, "Open", dsChannel = 6, capability = 0x0001, extra = ByteArray(40) { 0x7F })
        val cut = whole.copyOf(whole.size - 5)
        assertEquals("[ESS]", Dot11Frame.parse(cut, 0, cut.size)!!.capabilities)
    }

    @Test
    fun `probe request, deauth, data and control frames`() {
        val probe = parse(F.probeRequest(sta, "UNIT_WIFI"))!!
        assertEquals(Dot11Frame.Kind.PROBE_REQUEST, probe.kind)
        assertEquals(sta, probe.transmitter)
        assertEquals("UNIT_WIFI", probe.ssid)

        val deauth = parse(F.deauth(ap, sta, ap, reason = 7, retry = true))!!
        assertEquals(Dot11Frame.Kind.DEAUTH, deauth.kind)
        assertEquals(7, deauth.reasonCode)
        assertTrue(deauth.retry)
        assertEquals(Dot11Frame.Kind.DISASSOC, parse(F.deauth(ap, sta, ap, disassoc = true))!!.kind)

        val data = parse(F.dataToAp(sta, ap))!!
        assertTrue(data.toAp)
        assertEquals(ap, data.bssid)
        assertEquals(sta, data.transmitter)

        val rts = parse(F.rts(sta, ap))!!
        assertEquals(Dot11Frame.Kind.RTS, rts.kind)
        assertEquals(sta, rts.transmitter)
        val cts = parse(F.cts(sta))!!
        assertEquals(Dot11Frame.Kind.CTS, cts.kind)
        assertEquals(sta, cts.receiver)
        assertNull(cts.transmitter)
    }

    @Test
    fun `garbage is rejected`() {
        assertNull(parse(ByteArray(5)))
        assertNull(parse(byteArrayOf(0x03) + ByteArray(30))) // protocol version 3
        assertNotNull(parse(F.cts(sta)))
    }

    @Test
    fun `address bits`() {
        assertTrue(Dot11Frame.isGroupAddress("FF:FF:FF:FF:FF:FF"))
        assertTrue(Dot11Frame.isGroupAddress("01:00:5E:00:00:01"))
        assertFalse(Dot11Frame.isGroupAddress(ap))
        assertTrue(Dot11Frame.isLocallyAdministered("DA:A1:19:00:00:01"))
        assertFalse(Dot11Frame.isLocallyAdministered("10:20:30:40:50:60"))
    }

    @Test
    fun `encrypted deauthentication has no readable reason code`() {
        val frame = F.deauth(ap, sta, ap, reason = 7)
        assertEquals(7, parse(frame)!!.reasonCode)
        frame[1] = 0x40
        val protectedFrame = parse(frame)!!
        assertEquals(Dot11Frame.Kind.DEAUTH, protectedFrame.kind)
        assertNull(protectedFrame.reasonCode)
    }
}
