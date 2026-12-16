package com.flockyou.adsb.decode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Test vectors: J. Sun, "The 1090 Megahertz Riddle", 2nd ed., TU Delft OPEN, 2021,
 * chapter "Error control" (https://mode-s.org/1090mhz/content/ads-b/8-error-control.html):
 * message A has remainder 0, message B remainder 16.
 */
class Crc24Test {

    private fun frame(hex: String) = requireNotNull(ModeSFrame.fromHex(hex))

    @Test
    fun `intact frame has remainder zero`() {
        assertEquals(0, Crc24.remainder(frame("8D406B902015A678D4D220AA4BDA")))
    }

    @Test
    fun `corrupted frame has the published remainder`() {
        assertEquals(16, Crc24.remainder(frame("8D4CA251204994B1C36E60A5343D")))
    }

    @Test
    fun `every other published frame is intact`() {
        listOf(
            "8D4840D6202CC371C32CE0576098",
            "8D40621D58C382D690C8AC2863A7",
            "8D40621D58C386435CC412692AD6",
            "8D485020994409940838175B284F",
            "8DA05F219B06B6AF189400CBC33F",
            "8C4841753AAB238733C8CD4020B1",
            "8C4841753A8A35323FAEBDAC702D",
            "8C4841753A9A153237AEF0F275BE",
        ).forEach { assertEquals(it, 0, Crc24.remainder(frame(it))) }
    }

    @Test
    fun `one wrong bit is repaired`() {
        val good = frame("8D4840D6202CC371C32CE0576098")
        for (bit in 5 until ModeSFrame.LONG_BITS) {
            val repaired = Crc24.repairSingleBit(good.withBitFlipped(bit))
            assertEquals("bit $bit", good, repaired)
        }
    }

    @Test
    fun `the published corrupted frame repairs to a valid frame`() {
        val repaired = Crc24.repairSingleBit(frame("8D4CA251204994B1C36E60A5343D"))
        assertNotNull(repaired)
        repaired!!
        assertEquals(0, Crc24.remainder(repaired))
        assertEquals(0x4CA251, repaired.announcedAddress)
    }

    @Test
    fun `downlink format bits and two wrong bits are not repaired`() {
        val good = frame("8D4840D6202CC371C32CE0576098")
        for (bit in 0 until 5) assertNull("bit $bit", Crc24.repairSingleBit(good.withBitFlipped(bit)))
        assertNull(Crc24.repairSingleBit(good.withBitFlipped(40).withBitFlipped(77)))
    }

    @Test
    fun `short frames are never repaired`() {
        assertNull(Crc24.repairSingleBit(frame("5D4840D6123456")))
    }
}
