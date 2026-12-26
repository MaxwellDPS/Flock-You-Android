package com.flockyou.ui.screens

import com.flockyou.data.DangerZone
import com.flockyou.data.NukeSettings
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NukeArmingPolicyTest {

    private fun zonesJson(vararg zones: DangerZone): String = Gson().toJson(zones.toList())

    private val zone = DangerZone(id = "z1", name = "Office", latitude = 47.6, longitude = -122.3, radiusMeters = 300f)

    private val allTriggers = NukeSettings(
        usbTriggerEnabled = true,
        failedAuthTriggerEnabled = true,
        deadManSwitchEnabled = true,
        networkIsolationTriggerEnabled = true,
        simRemovalTriggerEnabled = true,
        rapidRebootTriggerEnabled = true,
        geofenceTriggerEnabled = true,
        dangerZonesJson = zonesJson(zone),
        duressPinEnabled = true,
        duressPinHash = "aGFzaA==",
        duressPinSalt = "c2FsdA=="
    )

    // ---- Arming ----

    @Test
    fun `no trigger cannot be armed`() {
        val s = NukeSettings()
        assertEquals(emptyList<String>(), NukeArmingPolicy.enabledTriggerLabels(s, pinLock = true))
        assertFalse(NukeArmingPolicy.canArm(s, pinLock = true))
        assertNotNull(NukeArmingPolicy.armBlockedReason(s, pinLock = true))
    }

    @Test
    fun `one trigger can be armed and is listed`() {
        val s = NukeSettings(deadManSwitchEnabled = true)
        assertEquals(listOf(NukeArmingPolicy.LABEL_DEAD_MAN), NukeArmingPolicy.enabledTriggerLabels(s, pinLock = true))
        assertTrue(NukeArmingPolicy.canArm(s, pinLock = true))
        assertNull(NukeArmingPolicy.armBlockedReason(s, pinLock = true))
    }

    @Test
    fun `configuring does not depend on being armed`() {
        // A trigger set up while disarmed counts for arming; nukeEnabled is the result of arming, not a precondition
        assertTrue(NukeArmingPolicy.canArm(NukeSettings(nukeEnabled = false, usbTriggerEnabled = true), pinLock = true))
    }

    @Test
    fun `unlock triggers cannot be the reason to arm without a PIN lock`() {
        val s = NukeSettings(failedAuthTriggerEnabled = true, duressPinEnabled = true, duressPinHash = "aA==", duressPinSalt = "aA==")
        assertFalse(NukeArmingPolicy.canArm(s, pinLock = false))
        assertEquals(2, NukeArmingPolicy.incompleteTriggers(s, pinLock = false).size)
        assertTrue(NukeArmingPolicy.incompleteTriggers(s, pinLock = false).all { it.contains("App lock with a PIN") })
        assertTrue(NukeArmingPolicy.canArm(s, pinLock = true))
    }

    @Test
    fun `a failed unlock threshold that lockouts never allow is reported`() {
        // 30 s doubling to 1 h: the 11th attempt is possible after 31.5 minutes, the 12th after 63.5
        assertEquals(11, NukeArmingPolicy.maxFailedUnlocksWithin(1))
        val s = NukeSettings(failedAuthTriggerEnabled = true, failedAuthThreshold = 12, failedAuthResetHours = 1)
        assertFalse(NukeArmingPolicy.canArm(s, pinLock = true))
        assertTrue(NukeArmingPolicy.incompleteTriggers(s, pinLock = true).single().contains("at most 11"))
        assertTrue(NukeArmingPolicy.canArm(s.copy(failedAuthThreshold = 11), pinLock = true))
        // The defaults, and every threshold with the longest reset time, can be reached
        assertTrue(NukeArmingPolicy.canArm(NukeSettings(failedAuthTriggerEnabled = true), pinLock = true))
        assertTrue(NukeArmingPolicy.maxFailedUnlocksWithin(168) >= 50)
    }

    @Test
    fun `all triggers are listed in screen order`() {
        assertEquals(
            listOf(
                NukeArmingPolicy.LABEL_USB,
                NukeArmingPolicy.LABEL_FAILED_AUTH,
                NukeArmingPolicy.LABEL_DEAD_MAN,
                NukeArmingPolicy.LABEL_NETWORK,
                NukeArmingPolicy.LABEL_SIM,
                NukeArmingPolicy.LABEL_REBOOT,
                NukeArmingPolicy.LABEL_GEOFENCE,
                NukeArmingPolicy.LABEL_DURESS
            ),
            NukeArmingPolicy.enabledTriggerLabels(allTriggers, pinLock = true)
        )
        assertTrue(NukeArmingPolicy.canArm(allTriggers, pinLock = true))
        assertEquals(emptyList<String>(), NukeArmingPolicy.incompleteTriggers(allTriggers, pinLock = true))
    }

    @Test
    fun `triggers that cannot fire do not allow arming`() {
        val s = NukeSettings(
            geofenceTriggerEnabled = true,
            dangerZonesJson = zonesJson(zone.copy(enabled = false)),
            duressPinEnabled = true,
            usbTriggerEnabled = true,
            usbTriggerOnDataConnection = false,
            usbTriggerOnAdbConnection = false
        )
        assertFalse(NukeArmingPolicy.canArm(s, pinLock = true))
        assertEquals(3, NukeArmingPolicy.incompleteTriggers(s, pinLock = true).size)
    }

    @Test
    fun `arm confirmation lists triggers and wipe scope`() {
        val message = NukeArmingPolicy.armConfirmationMessage(NukeSettings(simRemovalTriggerEnabled = true), pinLock = true)
        assertTrue(message.contains(NukeArmingPolicy.LABEL_SIM))
        assertTrue(message.contains("detection database"))
        assertTrue(message.contains("overwritten 3 times"))
    }

    // ---- Danger zone validation ----

    @Test
    fun `valid zone passes`() {
        assertNull(NukeArmingPolicy.validateDangerZone(47.6, -122.3, 300f))
        assertNull(NukeArmingPolicy.validateDangerZone(-90.0, 180.0, 10f))
        assertNull(NukeArmingPolicy.validateDangerZone(90.0, -180.0, 50_000f))
    }

    @Test
    fun `invalid latitude is rejected`() {
        assertEquals("Invalid latitude", NukeArmingPolicy.validateDangerZone(null, 0.0, 300f))
        assertEquals("Invalid latitude", NukeArmingPolicy.validateDangerZone(90.5, 0.0, 300f))
        assertEquals("Invalid latitude", NukeArmingPolicy.validateDangerZone(Double.NaN, 0.0, 300f))
    }

    @Test
    fun `invalid longitude is rejected`() {
        assertEquals("Invalid longitude", NukeArmingPolicy.validateDangerZone(0.0, null, 300f))
        assertEquals("Invalid longitude", NukeArmingPolicy.validateDangerZone(0.0, -180.1, 300f))
        assertEquals("Invalid longitude", NukeArmingPolicy.validateDangerZone(0.0, Double.POSITIVE_INFINITY, 300f))
    }

    @Test
    fun `invalid radius is rejected`() {
        assertNotNull(NukeArmingPolicy.validateDangerZone(0.0, 0.0, null))
        assertNotNull(NukeArmingPolicy.validateDangerZone(0.0, 0.0, 9f))
        assertNotNull(NukeArmingPolicy.validateDangerZone(0.0, 0.0, 50_001f))
        assertNotNull(NukeArmingPolicy.validateDangerZone(0.0, 0.0, Float.NaN))
    }

    // ---- Technical details ----

    @Test
    fun `technical fields mask secrets and parse zones`() {
        val fields = NukeArmingPolicy.technicalFields(allTriggers).associate { it.key to it.value }
        assertEquals("set", fields["duressPinHash"])
        assertEquals("set", fields["duressPinSalt"])
        assertFalse(fields.values.any { it.contains("aGFzaA==") || it.contains("c2FsdA==") })
        assertFalse(fields.containsKey("dangerZonesJson"))
        assertEquals("1", fields["dangerZones.count"])
        assertEquals("Office", fields["dangerZones[0].name"])
        // Every other field is still present
        assertEquals("true", fields["usbTriggerEnabled"])
        assertEquals("3", fields["secureWipePasses"])
    }

    @Test
    fun `unset secrets show not set`() {
        val fields = NukeArmingPolicy.technicalFields(NukeSettings()).associate { it.key to it.value }
        assertEquals("not set", fields["duressPinHash"])
        assertEquals("not set", fields["duressPinSalt"])
        assertEquals("0", fields["dangerZones.count"])
    }

    @Test
    fun `zone summary is coarse and coordinates have four decimals`() {
        assertEquals("Zone 1 · 300 m", NukeArmingPolicy.zoneSummary(0, zone))
        assertEquals("Zone 2 · 1.5 km", NukeArmingPolicy.zoneSummary(1, zone.copy(radiusMeters = 1500f)))
        assertEquals("47.6000, -122.3000", NukeArmingPolicy.zoneCoordinates(zone))
    }
}
