package com.flockyou.data

import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertPolicyTest {

    private val quiet = NotificationSettings(quietHoursEnabled = true, quietHoursStart = 22, quietHoursEnd = 7)

    private fun decide(
        settings: NotificationSettings = NotificationSettings(),
        level: ThreatLevel = ThreatLevel.CRITICAL,
        deviceType: String = "STINGRAY_IMSI",
        protocol: String = "CELLULAR",
        own: Boolean = false,
        inQuietHours: Boolean = false,
        dnd: Boolean = false,
        canPopup: Boolean = true
    ) = AlertPolicy.decide(settings, level, deviceType, protocol, own, inQuietHours, dnd, canPopup)

    // ---- quiet hours window ----

    @Test
    fun `quiet hours wrap past midnight`() {
        assertTrue(AlertPolicy.isInQuietHours(quiet, 23))
        assertTrue(AlertPolicy.isInQuietHours(quiet, 0))
        assertTrue(AlertPolicy.isInQuietHours(quiet, 6))
        assertFalse(AlertPolicy.isInQuietHours(quiet, 7))
        assertFalse(AlertPolicy.isInQuietHours(quiet, 21))
    }

    @Test
    fun `quiet hours same day window and disabled`() {
        val day = quiet.copy(quietHoursStart = 9, quietHoursEnd = 17)
        assertTrue(AlertPolicy.isInQuietHours(day, 9))
        assertFalse(AlertPolicy.isInQuietHours(day, 17))
        assertFalse(AlertPolicy.isInQuietHours(day.copy(quietHoursStart = 5, quietHoursEnd = 5), 5))
        assertFalse(AlertPolicy.isInQuietHours(quiet.copy(quietHoursEnabled = false), 23))
    }

    // ---- popup decision ----

    @Test
    fun `critical outside quiet hours shows popup`() {
        val d = decide()
        assertTrue(d.notify)
        assertTrue(d.popup)
        assertFalse(d.silent)
    }

    @Test
    fun `critical in quiet hours gets audible notification but no popup by default`() {
        val d = decide(settings = quiet, inQuietHours = true)
        assertTrue(d.notify)
        assertFalse(d.popup)
        assertFalse(d.silent)
        assertTrue(d.vibrate)
    }

    @Test
    fun `critical in quiet hours shows popup when user allows it`() {
        val d = decide(settings = quiet.copy(emergencyPopupDuringQuietHours = true), inQuietHours = true)
        assertTrue(d.popup)
    }

    @Test
    fun `non critical in quiet hours is silent`() {
        val d = decide(settings = quiet, level = ThreatLevel.HIGH, inQuietHours = true)
        assertTrue(d.notify)
        assertTrue(d.silent)
        assertFalse(d.vibrate)
        assertFalse(d.popup)
    }

    @Test
    fun `popup needs overlay permission master switch and allowed protocol`() {
        assertFalse(decide(canPopup = false).popup)
        assertFalse(decide(settings = NotificationSettings(emergencyPopupEnabled = false)).popup)
        val noCell = NotificationSettings(emergencyPopupDisabledProtocols = setOf("CELLULAR"))
        val blocked = decide(settings = noCell)
        assertFalse(blocked.popup)
        assertTrue(blocked.notify)
        assertFalse(blocked.silent)
        assertTrue(decide(settings = noCell, protocol = "WIFI").popup)
    }

    @Test
    fun `non critical never shows popup`() {
        assertFalse(decide(level = ThreatLevel.HIGH).popup)
    }

    // ---- master switch, level toggles, DND ----

    @Test
    fun `master switch and level toggles suppress`() {
        assertFalse(decide(settings = NotificationSettings(enabled = false)).notify)
        assertFalse(decide(settings = NotificationSettings(criticalAlertsEnabled = false)).notify)
        assertFalse(decide(level = ThreatLevel.LOW).notify) // low alerts are off by default
    }

    @Test
    fun `do not disturb silences unless critical with bypass`() {
        val high = decide(level = ThreatLevel.HIGH, dnd = true)
        assertTrue(high.notify)
        assertTrue(high.silent)
        assertFalse(high.vibrate)

        assertTrue(decide(dnd = true).popup) // critical + bypassDnd (default on)

        val noBypass = decide(settings = NotificationSettings(bypassDnd = false), dnd = true)
        assertTrue(noBypass.notify)
        assertTrue(noBypass.silent)
        assertFalse(noBypass.popup)
    }

    // ---- per device type override ----

    @Test
    fun `mute override suppresses alert entirely`() {
        val s = NotificationSettings(deviceTypeAlertModes = mapOf("RING_DOORBELL" to DeviceAlertMode.MUTE))
        assertFalse(decide(settings = s, level = ThreatLevel.HIGH, deviceType = "RING_DOORBELL").notify)
        // other types unaffected
        assertTrue(decide(settings = s, level = ThreatLevel.HIGH, deviceType = "AIRTAG").notify)
    }

    @Test
    fun `silent override posts silently even for critical`() {
        val s = NotificationSettings(deviceTypeAlertModes = mapOf("STINGRAY_IMSI" to DeviceAlertMode.SILENT))
        val d = decide(settings = s)
        assertTrue(d.notify)
        assertTrue(d.silent)
        assertFalse(d.popup)
        assertFalse(d.vibrate)
    }

    @Test
    fun `forced level replaces the alerting level only`() {
        val down = NotificationSettings(deviceTypeAlertModes = mapOf("STINGRAY_IMSI" to DeviceAlertMode.FORCE_MEDIUM))
        val d = decide(settings = down)
        assertEquals(ThreatLevel.MEDIUM, d.alertLevel)
        assertTrue(d.notify)
        assertFalse(d.popup)

        // forced to a level whose alerts are disabled -> no alert
        val toLow = NotificationSettings(deviceTypeAlertModes = mapOf("STINGRAY_IMSI" to DeviceAlertMode.FORCE_LOW))
        assertFalse(decide(settings = toLow).notify)

        // forced up to critical -> popup, and enabled even though INFO alerts are off
        val up = NotificationSettings(deviceTypeAlertModes = mapOf("AIRTAG" to DeviceAlertMode.FORCE_CRITICAL))
        val u = decide(settings = up, level = ThreatLevel.INFO, deviceType = "AIRTAG", protocol = "BLUETOOTH_LE")
        assertTrue(u.notify)
        assertTrue(u.popup)
        assertEquals(ThreatLevel.CRITICAL, u.alertLevel)
    }

    @Test
    fun `own device alerts silently without popup`() {
        val d = decide(own = true)
        assertTrue(d.notify)
        assertTrue(d.silent)
        assertFalse(d.popup)
        assertFalse(d.vibrate)
    }

    // ---- vibration pattern + persistence ----

    @Test
    fun `user vibration pattern wins over level default`() {
        val sos = NotificationSettings(vibratePattern = VibratePattern.SOS)
        assertArrayEquals(VibratePattern.SOS.pattern, AlertPolicy.vibrationPattern(sos, ThreatLevel.LOW))
        assertArrayEquals(
            longArrayOf(0, 200, 100, 200, 100, 200),
            AlertPolicy.vibrationPattern(NotificationSettings(), ThreatLevel.CRITICAL)
        )
    }

    @Test
    fun `alert modes round trip and ignore garbage`() {
        val modes = mapOf(
            "AIRTAG" to DeviceAlertMode.MUTE,
            "RING_DOORBELL" to DeviceAlertMode.FORCE_LOW,
            "TILE_TRACKER" to DeviceAlertMode.DEFAULT
        )
        val encoded = AlertPolicy.encodeModes(modes)
        assertEquals("AIRTAG=MUTE;RING_DOORBELL=FORCE_LOW", encoded)
        assertEquals(modes - "TILE_TRACKER", AlertPolicy.decodeModes(encoded))
        assertEquals(emptyMap<String, DeviceAlertMode>(), AlertPolicy.decodeModes(null))
        assertEquals(
            mapOf("AIRTAG" to DeviceAlertMode.SILENT),
            AlertPolicy.decodeModes("junk;=MUTE;X=NOPE;AIRTAG=SILENT")
        )
    }
}
