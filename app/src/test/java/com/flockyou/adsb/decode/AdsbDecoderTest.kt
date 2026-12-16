package com.flockyou.adsb.decode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Test vectors and expected values: J. Sun, "The 1090 Megahertz Riddle", 2nd ed.,
 * TU Delft OPEN, 2021 (https://mode-s.org/1090mhz/), chapters "Aircraft identification",
 * "Airborne position", "Surface position" and "Airborne velocity".
 */
class AdsbDecoderTest {

    private fun decode(hex: String): AdsbMessage = requireNotNull(AdsbDecoder.decode(requireNotNull(ModeSFrame.fromHex(hex))))

    @Test
    fun `identification gives callsign and category`() {
        val msg = decode("8D4840D6202CC371C32CE0576098") as AdsbMessage.Identification
        assertEquals(0x4840D6, msg.icao)
        assertEquals(4, msg.typeCode)
        assertEquals("A0", msg.category)
        assertEquals("KLM1023", msg.callsign)
    }

    @Test
    fun `airborne position gives altitude and CPR fields`() {
        val even = decode("8D40621D58C382D690C8AC2863A7") as AdsbMessage.AirbornePosition
        assertEquals(0x40621D, even.icao)
        assertEquals(11, even.typeCode)
        assertEquals(38_000, even.altitudeFt)
        assertEquals(AltitudeSource.BAROMETRIC, even.altitudeSource)
        assertEquals(CprPosition(CprFormat.EVEN, 93_000, 51_372), even.cpr)

        val odd = decode("8D40621D58C386435CC412692AD6") as AdsbMessage.AirbornePosition
        assertEquals(38_000, odd.altitudeFt)
        assertEquals(CprPosition(CprFormat.ODD, 74_158, 50_194), odd.cpr)
    }

    @Test
    fun `velocity subtype 1 gives ground speed, track and vertical rate`() {
        val msg = decode("8D485020994409940838175B284F") as AdsbMessage.Velocity
        assertEquals(0x485020, msg.icao)
        assertEquals(19, msg.typeCode)
        assertEquals(1, msg.subtype)
        assertEquals(159.20, msg.groundSpeedKt!!, 0.01)
        assertEquals(182.88, msg.trackDeg!!, 0.01)
        assertEquals(-832, msg.verticalRateFpm)
        assertEquals(VerticalRateSource.GNSS, msg.verticalRateSource)
        assertNull(msg.airspeedKt)
    }

    @Test
    fun `velocity subtype 3 gives heading, true airspeed and vertical rate`() {
        val msg = decode("8DA05F219B06B6AF189400CBC33F") as AdsbMessage.Velocity
        assertEquals(0xA05F21, msg.icao)
        assertEquals(3, msg.subtype)
        assertEquals(243.98, msg.headingDeg!!, 0.01)
        assertEquals(375, msg.airspeedKt)
        assertEquals(AirspeedType.TRUE, msg.airspeedType)
        assertEquals(-2_304, msg.verticalRateFpm)
        assertEquals(VerticalRateSource.BAROMETRIC, msg.verticalRateSource)
        assertNull(msg.gnssBaroDifferenceFt)
        assertNull(msg.groundSpeedKt)
    }

    @Test
    fun `surface position gives speed, track and CPR fields`() {
        val even = decode("8C4841753AAB238733C8CD4020B1") as AdsbMessage.SurfacePosition
        assertEquals(0x484175, even.icao)
        assertEquals(7, even.typeCode)
        assertEquals(CprPosition(CprFormat.EVEN, 115_609, 116_941), even.cpr)

        val local = decode("8C4841753A9A153237AEF0F275BE") as AdsbMessage.SurfacePosition
        assertEquals(17.0, local.groundSpeedKt!!, 1e-9)
        assertEquals(92.8125, local.trackDeg!!, 1e-9)
        assertEquals(CprPosition(CprFormat.ODD, 39_195, 110_320), local.cpr)
    }

    @Test
    fun `surface movement quantisation`() {
        assertNull(AdsbDecoder.surfaceSpeed(0))
        assertEquals(0.0, AdsbDecoder.surfaceSpeed(1)!!, 0.0)
        assertEquals(0.125, AdsbDecoder.surfaceSpeed(2)!!, 0.0)
        assertEquals(1.0, AdsbDecoder.surfaceSpeed(9)!!, 0.0)
        assertEquals(2.0, AdsbDecoder.surfaceSpeed(13)!!, 0.0)
        assertEquals(15.0, AdsbDecoder.surfaceSpeed(39)!!, 0.0)
        assertEquals(70.0, AdsbDecoder.surfaceSpeed(94)!!, 0.0)
        assertEquals(100.0, AdsbDecoder.surfaceSpeed(109)!!, 0.0)
        assertEquals(175.0, AdsbDecoder.surfaceSpeed(124)!!, 0.0)
        assertNull(AdsbDecoder.surfaceSpeed(125))
    }

    @Test
    fun `altitude field without Q bit or empty is unknown`() {
        assertNull(AdsbDecoder.barometricAltitude(0))
        assertNull(AdsbDecoder.barometricAltitude(0xFEF)) // Q bit (0x10) clear: Gillham code
        assertEquals(-1_000, AdsbDecoder.barometricAltitude(0x010))
    }

    @Test
    fun `non ADS-B formats are not decoded`() {
        assertNull(AdsbDecoder.decode(ModeSFrame.fromHex("5D4840D6123456")!!)) // DF 11, short
        assertNull(AdsbDecoder.decode(ModeSFrame.fromHex("A0001838CA3E51F0A8000047A36A")!!)) // DF 20
    }

    @Test
    fun `DF 18 with a non-ICAO control field is not decoded`() {
        // Same payload as the identification vector, but DF 18 with CF = 1 (bits 5-7).
        val bytes = ModeSFrame.fromHex("8D4840D6202CC371C32CE0576098")!!.toByteArray()
        bytes[0] = ((18 shl 3) or 1).toByte()
        assertNull(AdsbDecoder.decode(ModeSFrame.of(bytes)))
        bytes[0] = (18 shl 3).toByte()
        assertTrue(AdsbDecoder.decode(ModeSFrame.of(bytes)) is AdsbMessage.Identification)
    }

    @Test
    fun `aircraft status gives emergency state and squawk`() {
        // Published frame and values: pyModeS tests/test_bds61.py (state 0, squawk 6513)
        val msg = decode("8DA2C1B6E112B600000000760759") as AdsbMessage.AircraftStatus
        assertEquals(0xA2C1B6, msg.icao)
        assertEquals(28, msg.typeCode)
        assertEquals(0, msg.emergencyState)
        assertEquals("6513", msg.squawk)
    }

    @Test
    fun `identity code to squawk`() {
        // pyModeS _idcode.py docstring and tests/test_surv.py
        assertEquals("1200", AdsbDecoder.squawk(0x0808))
        assertEquals("7500", AdsbDecoder.squawk(0x0AA2))
        assertEquals("0000", AdsbDecoder.squawk(0))
    }

    @Test
    fun `aircraft status subtype 2 is passed on undecoded`() {
        val bytes = ModeSFrame.fromHex("8DA2C1B6E112B600000000760759")!!.toByteArray()
        bytes[4] = 0xE2.toByte() // type code 28, subtype 2
        assertEquals(AdsbMessage.Other(0xA2C1B6, 28), AdsbDecoder.decode(ModeSFrame.of(bytes)))
    }
}
