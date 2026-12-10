package com.flockyou.scanner.monitor

import com.flockyou.scanner.monitor.MonitorTestFrames as F
import com.flockyou.scanner.monitor.RawFrameTestFrames as R
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Dot11FrameRawFieldsTest {

    private val ap = "AA:BB:CC:00:00:01"
    private val sta = "10:20:30:40:50:60"

    private fun parse(frame: ByteArray, end: Int = frame.size) = Dot11Frame.parse(frame, 0, end)

    @Test
    fun `rts and cts carry their reservation`() {
        assertEquals(32767, parse(R.rts(sta, ap, 32767))!!.durationMicros)
        assertEquals(248, parse(R.cts(ap, 248))!!.durationMicros)
        assertEquals(0, parse(F.rts(sta, ap))!!.durationMicros)
    }

    @Test
    fun `an association id in the duration field is not a reservation`() {
        val frame = parse(R.psPoll(sta, ap))!!
        assertEquals(Dot11Frame.Kind.OTHER_CONTROL, frame.kind)
        assertNull(frame.durationMicros)
    }

    @Test
    fun `association and reassociation requests name the network`() {
        val assoc = parse(R.associationRequest(sta, ap, "Secret"))!!
        assertEquals(Dot11Frame.Kind.OTHER_MANAGEMENT, assoc.kind)
        assertEquals(Dot11Frame.SUBTYPE_ASSOCIATION_REQUEST, assoc.managementSubtype)
        assertEquals("Secret", assoc.ssid)
        assertEquals(ap, assoc.bssid)
        val reassoc = parse(R.associationRequest(sta, ap, "Secret", reassociation = true))!!
        assertEquals("Secret", reassoc.ssid)
    }

    @Test
    fun `association request cut before its elements has no name and does not throw`() {
        val frame = R.associationRequest(sta, ap, "Secret")
        for (end in 10..frame.size) {
            val parsed = Dot11Frame.parse(frame, 0, end)
            if (end < frame.size) assertTrue(parsed == null || parsed.ssid != "Secret")
        }
    }

    @Test
    fun `beacon body gives a vendor element by prefix`() {
        val wanted = byteArrayOf(0xFA.toByte(), 0x0B, 0xBC.toByte(), 0x0D, 1, 2, 3)
        val other = byteArrayOf(0x00, 0x50, 0xF2.toByte(), 0x02, 9)
        val frame = parse(F.beacon(ap, "Net", dsChannel = 6, extra = R.element(221, other) + R.element(221, wanted)))!!
        val body = frame.body
        assertNotNull(body)
        assertArrayEquals(wanted, body!!.vendorElement(intArrayOf(0xFA, 0x0B, 0xBC, 0x0D)))
        assertNull(body.vendorElement(intArrayOf(0xFA, 0x0B, 0xBC, 0x0E)))
        // The fields the frame already had are unchanged
        assertEquals("Net", frame.ssid)
        assertEquals(6, frame.dsChannel)
    }

    @Test
    fun `vendor element cut by the snap length is not returned`() {
        val wanted = byteArrayOf(0xFA.toByte(), 0x0B, 0xBC.toByte(), 0x0D, 1, 2, 3)
        val frame = F.beacon(ap, "Net", extra = R.element(221, wanted))
        val cut = Dot11Frame.parse(frame, 0, frame.size - 2)!!
        assertNull(cut.body!!.vendorElement(intArrayOf(0xFA, 0x0B, 0xBC, 0x0D)))
    }

    @Test
    fun `body accessors are bounds checked`() {
        val body = Dot11Body.of(byteArrayOf(1, 2, 3))
        assertEquals(3, body.size)
        assertEquals(-1, body.byteAt(-1))
        assertEquals(-1, body.byteAt(3))
        assertEquals(2, body.byteAt(1))
        assertFalse(body.matches(2, intArrayOf(3, 4)))
        assertTrue(body.matches(1, intArrayOf(2, 3)))
        assertNull(body.copyOfRange(1, 4))
        assertNull(body.copyOfRange(2, 1))
        assertArrayEquals(byteArrayOf(2, 3), body.copyOfRange(1, 3))
    }

    @Test
    fun `a body of empty elements stops`() {
        var seen = 0
        Dot11Body.of(ByteArray(4000)).forEachElement { _, _, _ -> seen++ }
        assertTrue(seen in 1..128)
    }

    @Test
    fun `data frames have no body view`() {
        assertNull(parse(F.dataToAp(sta, ap))!!.body)
    }

    @Test
    fun `action frame exposes its body without elements`() {
        val frame = parse(R.action(sta, byteArrayOf(0x04, 0x09, 0x50)))!!
        assertEquals(Dot11Frame.SUBTYPE_ACTION, frame.managementSubtype)
        assertEquals(0x09, frame.body!!.byteAt(1))
        var seen = 0
        frame.body!!.forEachElement { _, _, _ -> seen++ }
        assertEquals(0, seen)
    }
}
