package com.flockyou.scanner.esp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class EspProtocolTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun `hello response is parsed and unknown keys are ignored`() {
        val info = EspBoardInfo.parse("proto=1 fw=1.2.0 chip=esp32c5 bands=2g,5g caps=wifi,ble,ble_ext,ieee154 tx=0 future=x".toByteArray())!!
        assertEquals(1, info.protocol)
        assertEquals("esp32c5", info.chip)
        assertTrue(info.fiveGhz && info.wifi && info.ble && info.bleExtended && info.ieee154)
        assertFalse(info.subGhz || info.nrf24 || info.transmits)
    }

    @Test
    fun `a board that does not say tx=0 counts as transmitting`() {
        assertTrue(EspBoardInfo.parse("proto=1 caps=wifi tx=1".toByteArray())!!.transmits)
        assertTrue(EspBoardInfo.parse("proto=1 caps=wifi".toByteArray())!!.transmits)
        assertNull(EspBoardInfo.parse("hello world".toByteArray()))
    }

    @Test
    fun `start payload only carries what is asked for, within bounds`() {
        assertEquals("", String(EspCaptureConfig().toPayload()))
        val text = String(
            EspCaptureConfig(
                wifi = true, frequenciesMhz = listOf(2412, 5180), dwellMs = 10, snapLength = 9000,
                ble = true, bleWindowPercent = 30, ieee154 = true, subGhzHz = listOf(433_920_000L), nrf24 = true
            ).toPayload()
        )
        assertEquals(
            "wifi=1 channels=2412,5180 dwell_ms=50 snaplen=512 ble=1 ble_window_pct=30 ieee154=1 subghz=433920000 nrf24=1",
            text
        )
        assertFalse(EspCaptureConfig().capturesAnything)
    }

    @Test
    fun `wifi frame layout`() {
        val frame = bytes(0x80, 0x00, 1, 2, 3)
        val p = bytes(0x10, 0x27, 0, 0, /*freq 5180*/ 0x3C, 0x14, /*rssi -61*/ 0xC3, /*noise -95*/ 0xA1, /*flags*/ 0x05, 7, /*len 300*/ 0x2C, 0x01) + frame
        val w = EspWifiFrame.parse(p)!!
        assertEquals(10_000L, w.timestampMs)
        assertEquals(5180, w.frequencyMhz)
        assertEquals(-61, w.rssiDbm)
        assertEquals(-95, w.noiseDbm)
        assertTrue(w.hasFcs); assertFalse(w.badFcs); assertTrue(w.truncated)
        assertEquals(7, w.heldBack)
        assertEquals(300, w.onAirLength)
        assertArrayEquals(frame, w.frame)
        assertNull(EspWifiFrame.parse(ByteArray(11)))
        assertNull(EspWifiFrame.parse(p.copyOf(12).also { it[7] = 0 })!!.noiseDbm)
    }

    @Test
    fun `ble advert layout`() {
        val ad = bytes(2, 0x01, 0x06)
        val p = bytes(1, 0, 0, 0, 0xAA, 0xBB, 0xCC, 0x11, 0x22, 0x33, /*type*/ 1, /*props*/ 0x11, /*rssi*/ 0xB0, /*tx*/ 127,
            /*phy*/ 3, 3, 255, /*len*/ 3, 0, /*held*/ 4) + ad + bytes(9, 9)
        val a = EspBleAdvert.parse(p)!!
        assertEquals("AA:BB:CC:11:22:33", a.address)
        assertTrue(a.randomAddress && a.connectable && a.legacy && a.codedPhy)
        assertFalse(a.scanResponse)
        assertEquals(-80, a.rssiDbm)
        assertNull(a.txPowerDbm)
        assertEquals(4, a.heldBack)
        assertArrayEquals(ad, a.data)
        // A length that runs past the packet is cut, not trusted
        val short = p.copyOf(21).also { it[17] = 50 }
        assertEquals(1, EspBleAdvert.parse(short)!!.data.size)
        assertNull(EspBleAdvert.parse(ByteArray(19)))
        assertTrue(a.rssiKnown)
        assertFalse(a.partial)
    }

    @Test
    fun `rssi 127 means not available and the partial flag is read`() {
        val p = bytes(1, 0, 0, 0, 0xAA, 0xBB, 0xCC, 0x11, 0x22, 0x33, /*type*/ 0, /*props*/ 0x20, /*rssi*/ 127, /*tx*/ 127,
            /*phy*/ 1, 2, 3, /*len*/ 0, 0, /*held*/ 0)
        val a = EspBleAdvert.parse(p)!!
        // Not +127 dBm: that read as the closest device possible
        assertFalse(a.rssiKnown)
        assertEquals(EspBleAdvert.RSSI_UNKNOWN_SUBSTITUTE_DBM, a.rssiDbm)
        assertTrue(a.rssiDbm > -90 && a.rssiDbm < -50)
        assertTrue(a.partial)
        assertFalse(a.legacy)
    }

    @Test
    fun `other record layouts`() {
        val f = EspIeee154Frame.parse(bytes(5, 0, 0, 0, 15, 0xC4, 200, 2, 0x41, 0x88, 0x77))!!
        assertEquals(15, f.channel); assertEquals(-60, f.rssiDbm); assertEquals(200, f.linkQuality)
        assertArrayEquals(bytes(0x41, 0x88), f.frame)

        val s = EspSubGhzLevel.parse(bytes(0, 0, 0, 0, 0x00, 0x18, 0xDD, 0x19, 0xD8, 0xA6, 0x64, 0x00))!!
        assertEquals(433_920_000L, s.frequencyHz); assertEquals(-40, s.peakDbm); assertEquals(-90, s.averageDbm); assertEquals(100, s.dwellMs)

        val n = EspNrf24Energy.parse(bytes(0, 0, 0, 0, 2, 3, 10, 0, 5, 10))!!
        assertEquals(2, n.firstChannel); assertEquals(10, n.sweeps); assertArrayEquals(intArrayOf(0, 5, 10), n.hits)

        val st = EspStats.parse(ByteArray(30).also { it[4] = 9; it[8] = 2; it[24] = 0x6C; it[25] = 0x09; it[26] = 0xA0.toByte(); it[28] = 120 })!!
        assertEquals(9L, st.wifiReceived); assertEquals(2L, st.wifiDropped); assertEquals(2412, st.wifiFrequencyMhz)
        assertEquals(-96, st.noiseDbm); assertEquals(120, st.freeHeapKb)
        assertNull(EspStats.parse(ByteArray(29)))

        val ack = EspAck.parse(bytes(0x81, 2) + "no 5g".toByteArray())!!
        assertEquals(EspProtocol.START, ack.answeredType); assertEquals(EspProtocol.ACK_UNSUPPORTED, ack.status); assertEquals("no 5g", ack.detail)
    }

    @Test
    fun `advertising data is read like a platform scan record`() {
        val uuid128 = UUID.fromString("7DFC9000-7D1C-4951-86AA-8D9728F8D66C")
        val le128 = ByteArray(16).also {
            for (i in 0 until 8) it[i] = (uuid128.leastSignificantBits ushr (8 * i)).toByte()
            for (i in 0 until 8) it[8 + i] = (uuid128.mostSignificantBits ushr (8 * i)).toByte()
        }
        val data = bytes(2, 0x01, 0x06) +
            bytes(5, 0x03, 0xED, 0xFE, 0x2C, 0xFE) +
            bytes(17, 0x07) + le128 +
            bytes(5, 0x08, 'T'.code, 'i'.code, 'l'.code, 'e'.code) +
            bytes(7, 0x09, 'T'.code, 'i'.code, 'l'.code, 'e'.code, ' '.code, '2'.code) +
            bytes(2, 0x0A, 0xFC) +
            bytes(5, 0xFF, 0x4C, 0x00, 0x12, 0x19) +
            bytes(6, 0x16, 0x2C, 0xFE, 0x00, 0xAB, 0xCD)
        val ad = EspBleAdData.parse(data)
        assertEquals("Tile 2", ad.name)
        assertEquals(
            listOf(UUID.fromString("0000FEED-0000-1000-8000-00805F9B34FB"), UUID.fromString("0000FE2C-0000-1000-8000-00805F9B34FB"), uuid128),
            ad.serviceUuids
        )
        assertEquals(mapOf(0x004C to "1219"), ad.manufacturerData)
        assertEquals(mapOf(0xFE2C to "00ABCD"), ad.serviceData16)
        assertEquals(-4, ad.txPowerDbm)
    }

    @Test
    fun `broken advertising data keeps what was readable and never throws`() {
        val ad = EspBleAdData.parse(bytes(3, 0x09, 'A'.code, 'B'.code, 200, 0x09, 'X'.code))
        assertEquals("AB", ad.name)
        assertNull(EspBleAdData.parse(bytes(0, 0, 0)).name)
        assertNull(EspBleAdData.parse(bytes(3, 0x09, 0x01, 0x02)).name)
        for (seed in 0 until 200) {
            val r = java.util.Random(seed.toLong())
            EspBleAdData.parse(ByteArray(r.nextInt(64)).also { r.nextBytes(it) })
        }
    }
}
