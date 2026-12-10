package com.flockyou.detection.tpms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TpmsFrameParserTest {

    @Test
    fun `reads id pressure and temperature from decoder text`() {
        val r = TpmsFrameParser.parse(0, "Schrader GG4", "Schrader GG4\r\nId:0x1A2B3C4D\r\nBat:0\r\nTemp:21 C Bar:2.3")
        assertNotNull(r)
        assertEquals("1A2B3C4D", r!!.sensorId)
        assertEquals("Schrader GG4", r.protocol)
        assertEquals(230.0, r.pressureKpa!!, 0.01)
        assertEquals(21.0, r.temperatureC!!, 0.01)
    }

    @Test
    fun `pads short ids and accepts lower case without 0x`() {
        val r = TpmsFrameParser.parse(TpmsFrameParser.FLIPPER_PROTOCOL_ID_TPMS, "TPMS", "ID: abc1234")
        assertEquals("0ABC1234", r!!.sensorId)
        assertNull(r.pressureKpa)
    }

    @Test
    fun `converts psi and fahrenheit and value-first units`() {
        val r = TpmsFrameParser.parse(0, "Some Sensor", "Id=00F00BA4 Temperature: 68 F 32 PSI")
        assertEquals("00F00BA4", r!!.sensorId)
        assertEquals(32 * 6.894757, r.pressureKpa!!, 0.01)
        assertEquals(20.0, r.temperatureC!!, 0.01)
    }

    @Test
    fun `kpa label first`() {
        val r = TpmsFrameParser.parse(0, "X", "Id:0x00C0FFEE kPa:245")
        assertEquals(245.0, r!!.pressureKpa!!, 0.01)
    }

    @Test
    fun `firmware tpms protocol id is enough without a pressure`() {
        assertNotNull(TpmsFrameParser.parse(TpmsFrameParser.FLIPPER_PROTOCOL_ID_TPMS, "Unknown", "Id:0x12345678"))
    }

    @Test
    fun `weather sensor with an id but no tyre pressure is not tpms`() {
        assertNull(TpmsFrameParser.parse(16, "Oregon2", "Oregon2\r\nId:0x1A2D\r\nTemp:21.5 C Hum:40"))
        assertNull(TpmsFrameParser.parse(0, "Acurite 592TXR", "Id:0x00ABCDEF Ch:1 Temp:18.2 C Hum:55%"))
    }

    @Test
    fun `remote control keys are not tpms`() {
        assertNull(TpmsFrameParser.parse(2, "Princeton", "Princeton 24bit\r\nKey:0x00A1B2C3\r\nYek:0x00C34D85\r\nSn:0x0A1B2 Btn:3"))
        assertNull(TpmsFrameParser.parse(1, "KeeLoq", "KeeLoq 64bit\r\nKey:1122334455667788\r\nFix:0x12345678 Cnt:0x0012"))
    }

    @Test
    fun `frame without readable id is dropped`() {
        assertNull(TpmsFrameParser.parse(TpmsFrameParser.FLIPPER_PROTOCOL_ID_TPMS, "TPMS", "Bar:2.3 Temp:20 C"))
        assertNull(TpmsFrameParser.parse(TpmsFrameParser.FLIPPER_PROTOCOL_ID_TPMS, "TPMS", ""))
        // "Valid:" must not be read as an "id" field
        assertNull(TpmsFrameParser.parse(TpmsFrameParser.FLIPPER_PROTOCOL_ID_TPMS, "TPMS", "Valid:0x1A2B3C4D"))
    }

    @Test
    fun `all-zero and all-one ids are noise`() {
        assertNull(TpmsFrameParser.parse(0, "Schrader", "Id:0x00000000 Bar:2.1"))
        assertNull(TpmsFrameParser.parse(0, "Schrader", "Id:0xFFFFFFFF Bar:2.1"))
    }

    @Test
    fun `implausible values are discarded but the sensor is kept`() {
        val r = TpmsFrameParser.parse(0, "Schrader", "Id:0x1A2B3C4D Temp:900 C Bar:99")
        assertEquals("1A2B3C4D", r!!.sensorId)
        assertNull(r.pressureKpa)
        assertNull(r.temperatureC)
    }

    @Test
    fun `barometer and battery labels are not pressures`() {
        assertNull(TpmsFrameParser.parse(0, "WS", "Id:0x00001234 Barometer:1013 Bat:1"))
    }
}
