package com.flockyou.baseline

import com.flockyou.data.AlertPolicy
import com.flockyou.data.DeviceAlertMode
import com.flockyou.data.NotificationSettings
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** How the place baseline effect is applied by [AlertPolicy.decide]. */
class PlaceBaselineAlertPolicyTest {

    private val allLevels = NotificationSettings(lowAlertsEnabled = true, infoAlertsEnabled = true)

    private fun decide(
        effect: BaselineAlertEffect,
        level: ThreatLevel = ThreatLevel.MEDIUM,
        settings: NotificationSettings = allLevels,
        deviceType: String = "RING_DOORBELL"
    ) = AlertPolicy.decide(
        settings = settings,
        threatLevel = level,
        deviceTypeName = deviceType,
        protocolName = "WIFI",
        isOwnDevice = false,
        inQuietHours = false,
        dndActive = false,
        canShowPopup = true,
        baselineEffect = effect
    )

    @Test
    fun `no baseline effect leaves the decision unchanged`() {
        for (level in ThreatLevel.entries) {
            val without = AlertPolicy.decide(allLevels, level, "RING_DOORBELL", "WIFI", false, false, false, true)
            assertEquals(without, decide(BaselineAlertEffect.NONE, level))
        }
    }

    @Test
    fun `silent effect posts a silent notification`() {
        for (level in listOf(ThreatLevel.INFO, ThreatLevel.LOW, ThreatLevel.MEDIUM, ThreatLevel.HIGH)) {
            val d = decide(BaselineAlertEffect.SILENT, level)
            assertTrue("$level", d.notify)
            assertTrue("$level", d.silent)
            assertFalse("$level", d.vibrate)
            assertFalse("$level", d.popup)
            assertEquals("baseline at saved place", d.reason)
        }
    }

    @Test
    fun `suppress effect drops the notification below high`() {
        for (level in listOf(ThreatLevel.INFO, ThreatLevel.LOW, ThreatLevel.MEDIUM)) {
            val d = decide(BaselineAlertEffect.SUPPRESS, level)
            assertFalse("$level", d.notify)
            assertEquals("baseline at saved place", d.reason)
        }
    }

    @Test
    fun `suppress effect only silences a high alert`() {
        val d = decide(BaselineAlertEffect.SUPPRESS, ThreatLevel.HIGH)
        assertTrue(d.notify)
        assertTrue(d.silent)
    }

    @Test
    fun `a critical alert ignores the baseline effect`() {
        val normal = decide(BaselineAlertEffect.NONE, ThreatLevel.CRITICAL)
        assertTrue(normal.notify && normal.popup && !normal.silent)
        for (effect in BaselineAlertEffect.entries) {
            assertEquals("$effect", normal, decide(effect, ThreatLevel.CRITICAL))
        }
    }

    @Test
    fun `a level forced to critical by the user ignores the baseline effect`() {
        val forced = allLevels.copy(deviceTypeAlertModes = mapOf("RING_DOORBELL" to DeviceAlertMode.FORCE_CRITICAL))
        for (effect in BaselineAlertEffect.entries) {
            val d = decide(effect, ThreatLevel.LOW, forced)
            assertTrue("$effect", d.notify)
            assertFalse("$effect", d.silent)
            assertEquals(ThreatLevel.CRITICAL, d.alertLevel)
        }
    }

    @Test
    fun `a level forced to high is silenced, not dropped`() {
        val forced = allLevels.copy(deviceTypeAlertModes = mapOf("RING_DOORBELL" to DeviceAlertMode.FORCE_HIGH))
        val d = decide(BaselineAlertEffect.SUPPRESS, ThreatLevel.LOW, forced)
        assertTrue(d.notify)
        assertTrue(d.silent)
    }

    @Test
    fun `the baseline never turns a disabled alert on`() {
        val off = NotificationSettings(enabled = false)
        assertFalse(decide(BaselineAlertEffect.SILENT, settings = off).notify)
        // LOW alerts are off by default
        assertFalse(decide(BaselineAlertEffect.SILENT, ThreatLevel.LOW, NotificationSettings()).notify)
        val muted = allLevels.copy(deviceTypeAlertModes = mapOf("RING_DOORBELL" to DeviceAlertMode.MUTE))
        assertFalse(decide(BaselineAlertEffect.SILENT, settings = muted).notify)
    }
}
