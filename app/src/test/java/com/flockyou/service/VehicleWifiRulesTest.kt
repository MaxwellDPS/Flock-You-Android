package com.flockyou.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Test drive item 5 (surveillance van / fleet vehicle): a single weak indicator must not keep
 * the high score, and the corroborated cases must keep it. Fixture MACs are made up; the fleet
 * prefix is a Cradlepoint OUI from the identity tables.
 */
class VehicleWifiRulesTest {

    private val randomizedMac = "E6:3A:10:F7:22:01" // locally administered
    private val globalMac = "C8:3A:10:F7:22:01"
    private val cradlepointMac = "00:30:44:5A:6B:7C"

    // ==================== Surveillance van ====================

    @Test
    fun `generic car name on a randomized MAC seen once is recorded LOW, not 85`() {
        val verdict = VehicleWifiRules.surveillanceVanVerdict("Car-8812", randomizedMac, spreadMeters = 0.0)!!
        assertFalse(verdict.corroborated)
        assertEquals(VehicleWifiRules.GENERIC_VEHICLE_SSID_RANDOMIZED_MAC_SCORE, verdict.threatScore)
        assertTrue(verdict.threatScore!! in 30..49)
        assertTrue(verdict.factors.any { it.contains("Randomized MAC") })
    }

    @Test
    fun `generic name on a burned-in MAC without corroboration is also LOW`() {
        val verdict = VehicleWifiRules.surveillanceVanVerdict("unit42", globalMac, spreadMeters = 200.0)!!
        assertFalse(verdict.corroborated)
        assertEquals(VehicleWifiRules.GENERIC_VEHICLE_SSID_ONLY_SCORE, verdict.threatScore)
    }

    @Test
    fun `generic name on a fleet router OUI keeps the old level`() {
        val verdict = VehicleWifiRules.surveillanceVanVerdict("Car-8812", cradlepointMac, spreadMeters = 0.0)!!
        assertTrue(verdict.corroborated)
        assertNull("null score = the type's base score, as before", verdict.threatScore)
    }

    @Test
    fun `generic name that travelled with the user keeps the old level`() {
        val verdict = VehicleWifiRules.surveillanceVanVerdict("van007", randomizedMac, spreadMeters = 1500.0)!!
        assertTrue(verdict.corroborated)
        assertNull(verdict.threatScore)
    }

    @Test
    fun `fleet router default SSID is enough on its own`() {
        val verdict = VehicleWifiRules.surveillanceVanVerdict("MP70_1A2B3C", randomizedMac, spreadMeters = 0.0)!!
        assertTrue(verdict.corroborated)
        assertNull(verdict.threatScore)
    }

    @Test
    fun `non-vehicle SSID gives no verdict`() {
        assertNull(VehicleWifiRules.surveillanceVanVerdict("Hollis742", globalMac, 5000.0))
        assertNull(VehicleWifiRules.surveillanceVanVerdict("Carmen-5G", globalMac, 0.0))
    }

    @Test
    fun `monitor pattern list still covers every strong and weak pattern`() {
        assertEquals(
            VehicleWifiRules.FLEET_ROUTER_DEFAULT_SSID_PATTERNS.size + VehicleWifiRules.GENERIC_VEHICLE_SSID_PATTERNS.size,
            RogueWifiMonitor.SURVEILLANCE_VAN_PATTERNS.size
        )
    }

    // ==================== Fleet OUI ====================

    @Test
    fun `fleet OUI with hidden SSID and no movement is LOW`() {
        val verdict = VehicleWifiRules.fleetOuiVerdict(tableScore = 85, ssid = "", spreadMeters = 0.0)
        assertFalse(verdict.corroborated)
        assertEquals(VehicleWifiRules.FLEET_OUI_ONLY_SCORE, verdict.threatScore)
    }

    @Test
    fun `fleet OUI with a vehicle router SSID keeps the table score`() {
        val verdict = VehicleWifiRules.fleetOuiVerdict(tableScore = 85, ssid = "IBR900-3c1", spreadMeters = 0.0)
        assertTrue(verdict.corroborated)
        assertEquals(85, verdict.threatScore)
    }

    @Test
    fun `fleet OUI that moved with the user keeps the table score`() {
        val verdict = VehicleWifiRules.fleetOuiVerdict(tableScore = 80, ssid = "", spreadMeters = 1200.0)
        assertTrue(verdict.corroborated)
        assertEquals(80, verdict.threatScore)
    }

    // ==================== Geometry ====================

    @Test
    fun `spread of points about 1_1 km apart`() {
        val points = listOf(32.7000 to -117.1000, 32.7050 to -117.1000, 32.7100 to -117.1000)
        val spread = VehicleWifiRules.spreadMeters(points)
        assertTrue("spread=$spread", spread in 1050.0..1170.0)
        assertEquals(0.0, VehicleWifiRules.spreadMeters(listOf(32.7 to -117.1)), 0.0)
    }

    @Test
    fun `randomized MAC detection uses the locally administered bit`() {
        assertTrue(VehicleWifiRules.isRandomizedMac(randomizedMac))
        assertFalse(VehicleWifiRules.isRandomizedMac(globalMac))
        assertTrue(VehicleWifiRules.isFleetRouterOui(cradlepointMac))
        assertFalse(VehicleWifiRules.isFleetRouterOui(globalMac))
    }

    @Test
    fun `a vendor default SSID alone is not supported beyond its name`() {
        // Stored at MEDIUM without a notification: the same routers sit in shops and buses
        val verdict = VehicleWifiRules.surveillanceVanVerdict("MP70_1A2B3C", randomizedMac, spreadMeters = 0.0)!!
        assertTrue(verdict.corroborated)
        assertFalse(verdict.supportedBeyondName)
    }

    @Test
    fun `movement with the user supports a vehicle name beyond the name`() {
        val moving = VehicleWifiRules.surveillanceVanVerdict(
            "MP70_1A2B3C", randomizedMac, spreadMeters = VehicleWifiRules.MOBILE_MIN_SPREAD_M + 1
        )!!
        assertTrue(moving.supportedBeyondName)
        val generic = VehicleWifiRules.surveillanceVanVerdict(
            "unit42", randomizedMac, spreadMeters = VehicleWifiRules.MOBILE_MIN_SPREAD_M + 1
        )!!
        assertTrue(generic.corroborated)
        assertTrue(generic.supportedBeyondName)
    }

    // ==================== Police / emergency vehicle ====================
    // SSIDs follow the shape of ones a drive recorded on Cradlepoint routers (stored LOW, no alert).

    @Test
    fun `agency name on a fleet router OUI is a corroborated emergency vehicle in the HIGH band`() {
        for (ssid in listOf("CALFIRE_AVL", "CITYFD_EMS", "Engine-MDT", "County Sheriff 12", "PD-204")) {
            val verdict = VehicleWifiRules.emergencyVehicleVerdict(ssid, cradlepointMac, spreadMeters = 0.0)
            assertTrue("$ssid should match", verdict != null && verdict.corroborated)
            assertEquals(VehicleWifiRules.EMERGENCY_VEHICLE_CORROBORATED_SCORE, verdict!!.threatScore)
            assertTrue(verdict.threatScore in 70..89)
            assertEquals(com.flockyou.data.model.DeviceType.POLICE_VEHICLE, verdict.toPattern().deviceType)
        }
    }

    @Test
    fun `agency name that travelled with the user is corroborated without a fleet OUI`() {
        val verdict = VehicleWifiRules.emergencyVehicleVerdict("MEDIC12", globalMac, spreadMeters = 1500.0)!!
        assertTrue(verdict.corroborated)
    }

    @Test
    fun `agency name alone is MEDIUM on a burned-in MAC and LOW on a randomized one`() {
        val fixed = VehicleWifiRules.emergencyVehicleVerdict("CITYFD_EMS", globalMac, spreadMeters = 0.0)!!
        assertFalse(fixed.corroborated)
        assertTrue(fixed.threatScore in 50..69)
        val phone = VehicleWifiRules.emergencyVehicleVerdict("CITYFD_EMS", randomizedMac, spreadMeters = 0.0)!!
        assertFalse(phone.corroborated)
        assertTrue(phone.threatScore in 30..49)
    }

    @Test
    fun `words that only contain an agency token are not emergency vehicles`() {
        for (ssid in listOf("SYSTEMS", "NETGEAR-Systems", "PoliceVan", "FBI Surveillance Van", "Fireplace",
            "HOME-AVLON", "Smith Family", "", "IBR600C-0b3", "IBR200-0c4")) {
            assertNull("$ssid should not match", VehicleWifiRules.emergencyVehicleVerdict(ssid, cradlepointMac, 0.0))
        }
    }

    @Test
    fun `Cradlepoint AER default SSID is a fleet router default name`() {
        assertTrue(VehicleWifiRules.isFleetRouterDefaultSsid("AER2200-1a2"))
        assertTrue(VehicleWifiRules.isFleetRouterDefaultSsid("AER1600-0ff-5g"))
        assertTrue(VehicleWifiRules.isFleetRouterDefaultSsid("IBR1100-1a2-5g"))
        assertFalse(VehicleWifiRules.isFleetRouterDefaultSsid("AERO-guest"))
    }

    @Test
    fun `vehicle grade router on its maker MAC is a vehicle in the HIGH band, operator unknown`() {
        for (ssid in listOf("IBR1100-1a2-5g", "IBR900-0f3", "IBR1700-abc", "R1900-12d-5g")) {
            val verdict = VehicleWifiRules.emergencyVehicleVerdict(ssid, cradlepointMac, spreadMeters = 0.0)!!
            assertTrue(ssid, verdict.corroborated)
            assertFalse(verdict.agencyNamed)
            assertTrue(verdict.threatScore in 70..89)
            assertTrue(verdict.toPattern().description.contains("Fleet vehicle router"))
            assertNull("not also a surveillance van", VehicleWifiRules.surveillanceVanVerdict(ssid, cradlepointMac, 0.0))
        }
    }

    @Test
    fun `vehicle grade router name on another vendor MAC is not a vehicle verdict`() {
        assertNull(VehicleWifiRules.emergencyVehicleVerdict("IBR1100-1a2", globalMac, spreadMeters = 0.0))
        // and it is still a fleet router default name for the surveillance-van check
        assertTrue(VehicleWifiRules.surveillanceVanVerdict("IBR1100-1a2", globalMac, 0.0)!!.corroborated)
    }
}
