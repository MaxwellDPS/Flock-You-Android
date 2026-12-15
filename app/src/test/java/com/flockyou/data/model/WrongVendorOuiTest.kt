package com.flockyou.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Prefixes that were attributed to the wrong vendor. The bundled IEEE list (assets/oui.csv)
 * assigns them to SparkLAN, Intel, Laseranimation Sollinger, Arcadyan and Apple.
 */
class WrongVendorOuiTest {

    @Test
    fun `prefixes of other vendors are not fleet routers or Axon equipment`() {
        for (prefix in listOf("00:0E:8E", "00:11:75", "00:10:8B", "EC:F4:51", "C0:A5:3E", "F0:5C:D5")) {
            assertNull(prefix, DetectionPatterns.matchMacPrefix("$prefix:12:34:56"))
        }
    }

    @Test
    fun `the vendors' own prefixes still match`() {
        assertEquals(DeviceType.FLEET_VEHICLE, DetectionPatterns.matchMacPrefix("00:30:44:12:34:56")?.deviceType)
        assertEquals(DeviceType.FLEET_VEHICLE, DetectionPatterns.matchMacPrefix("00:A0:D5:12:34:56")?.deviceType)
        assertEquals(DeviceType.FLEET_VEHICLE, DetectionPatterns.matchMacPrefix("00:14:3E:12:34:56")?.deviceType)
        assertEquals(DeviceType.AXON_POLICE_TECH, DetectionPatterns.matchMacPrefix("00:25:DF:12:34:56")?.deviceType)
    }

    @Test
    fun `a chip maker's prefix is not a police vendor`() {
        // F4:CE:36 is Nordic Semiconductor ASA (IEEE, assets/oui.csv); Axon's block is 00:25:DF
        val nordic = DetectionPatterns.matchMacPrefix("F4:CE:36:12:34:56")
        assertEquals(DeviceType.UNKNOWN_SURVEILLANCE, nordic?.deviceType)
        assertEquals(true, nordic!!.threatScore < 50)
        val axon = DetectionPatterns.matchMacPrefix("00:25:DF:12:34:56")
        assertEquals(true, axon!!.threatScore >= 70)
    }
}
