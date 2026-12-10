package com.flockyou.surface

import com.flockyou.data.AlertPolicy
import com.flockyou.data.NotificationSettings
import com.flockyou.data.SurfaceSettings
import com.flockyou.data.VibratePattern
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertNotificationPlannerTest {

    private fun plan(
        threatLevel: ThreatLevel = ThreatLevel.HIGH,
        alertLevel: ThreatLevel = threatLevel,
        silent: Boolean = false,
        notification: NotificationSettings = NotificationSettings(),
        surface: SurfaceSettings = SurfaceSettings(),
        appLockEnabled: Boolean = false
    ) = AlertNotificationPlanner.plan(
        deviceLabel = "Flock Safety ALPR",
        protocolLabel = "WiFi",
        threatLevel = threatLevel,
        alertLevel = alertLevel,
        silent = silent,
        notification = notification,
        surface = surface,
        appLockEnabled = appLockEnabled
    )

    private val mutating = listOf(AlertAction.MARK_REVIEWED, AlertAction.MARK_FALSE_POSITIVE)

    // ---- text ----

    @Test
    fun `default alert is short and names device level and protocol`() {
        val plan = plan()
        assertEquals("Flock Safety ALPR", plan.title)
        assertEquals("High threat · WiFi", plan.text)
        assertFalse(plan.redacted)
    }

    @Test
    fun `text shows the real level even when alerting is forced to another level`() {
        val plan = plan(threatLevel = ThreatLevel.LOW, alertLevel = ThreatLevel.CRITICAL)
        assertEquals("Low threat · WiFi", plan.text)
        assertEquals(AlertChannelKind.CRITICAL, plan.channelKind)
    }

    @Test
    fun `discreet alerts carry no detail`() {
        val plan = plan(surface = SurfaceSettings(discreetAlerts = true))
        assertTrue(plan.redacted)
        assertEquals(AlertNotificationPlanner.REDACTED_TITLE, plan.title)
        assertEquals(AlertNotificationPlanner.REDACTED_TEXT, plan.text)
        val text = "${plan.title} ${plan.text}"
        assertFalse(text.contains("Flock"))
        assertFalse(text.contains("WiFi"))
        assertFalse(text.contains("High"))
        // Discreet text alone does not take the buttons away
        assertEquals(mutating, plan.phoneActions)
    }

    @Test
    fun `app lock redacts and removes the mutating buttons`() {
        val plan = plan(appLockEnabled = true)
        assertTrue(plan.redacted)
        assertEquals(AlertNotificationPlanner.REDACTED_TITLE, plan.title)
        assertTrue(plan.phoneActions.isEmpty())
        // The watch can still hand over to the phone, where the app lock applies
        assertEquals(listOf(AlertAction.OPEN_ON_PHONE), plan.wearActions)
    }

    @Test
    fun `app lock with detail allowed is not redacted`() {
        val plan = plan(appLockEnabled = true, surface = SurfaceSettings(showDetailWhenAppLocked = true))
        assertFalse(plan.redacted)
        assertEquals(mutating, plan.phoneActions)
    }

    @Test
    fun `the widget discreet switch does not redact alerts`() {
        assertFalse(plan(surface = SurfaceSettings(discreetSurfaces = true)).redacted)
    }

    // ---- actions ----

    @Test
    fun `watch gets the buttons plus open on phone`() {
        val plan = plan()
        assertEquals(mutating, plan.phoneActions)
        assertEquals(mutating + AlertAction.OPEN_ON_PHONE, plan.wearActions)
    }

    @Test
    fun `buttons can be switched off`() {
        val plan = plan(surface = SurfaceSettings(alertActionsEnabled = false))
        assertTrue(plan.phoneActions.isEmpty())
        assertEquals(listOf(AlertAction.OPEN_ON_PHONE), plan.wearActions)
    }

    // ---- bridging ----

    @Test
    fun `alerts are bridged by default`() {
        assertFalse(plan().localOnly)
        assertFalse(plan(threatLevel = ThreatLevel.INFO).localOnly)
    }

    @Test
    fun `bridging off keeps everything on the phone`() {
        val plan = plan(threatLevel = ThreatLevel.CRITICAL, surface = SurfaceSettings(bridgeToWearables = false))
        assertTrue(plan.localOnly)
        assertTrue(plan.wearActions.isEmpty())
        // Phone behaviour is unchanged
        assertEquals(mutating, plan.phoneActions)
        assertEquals(AlertChannelKind.CRITICAL, plan.channelKind)
    }

    @Test
    fun `watch threshold compares by severity`() {
        val surface = SurfaceSettings(wearMinLevel = ThreatLevel.HIGH)
        assertTrue(plan(threatLevel = ThreatLevel.INFO, surface = surface).localOnly)
        assertTrue(plan(threatLevel = ThreatLevel.MEDIUM, surface = surface).localOnly)
        assertFalse(plan(threatLevel = ThreatLevel.HIGH, surface = surface).localOnly)
        assertFalse(plan(threatLevel = ThreatLevel.CRITICAL, surface = surface).localOnly)
    }

    @Test
    fun `watch threshold uses the alerting level`() {
        val surface = SurfaceSettings(wearMinLevel = ThreatLevel.HIGH)
        // A device type forced to alert as Critical reaches the watch
        assertFalse(plan(threatLevel = ThreatLevel.LOW, alertLevel = ThreatLevel.CRITICAL, surface = surface).localOnly)
    }

    // ---- channel, sound, vibration ----

    @Test
    fun `standard channels by level`() {
        assertEquals(AlertChannelKind.DETECTION, plan(threatLevel = ThreatLevel.HIGH).channelKind)
        assertEquals(AlertChannelKind.CRITICAL, plan(threatLevel = ThreatLevel.CRITICAL).channelKind)
        assertNull(plan().levelChannelId)
        assertNull(plan().channelVibration)
    }

    @Test
    fun `a silent alert stays silent whatever the watch options say`() {
        val plan = plan(
            threatLevel = ThreatLevel.CRITICAL,
            silent = true,
            surface = SurfaceSettings(levelVibrationChannels = true)
        )
        assertEquals(AlertChannelKind.SILENT, plan.channelKind)
        assertTrue(plan.silent)
        assertNull(plan.levelChannelId)
        assertNull(plan.channelVibration)
    }

    @Test
    fun `sound off silences a standard alert`() {
        assertTrue(plan(notification = NotificationSettings(sound = false)).silent)
        assertFalse(plan().silent)
    }

    @Test
    fun `level vibration channel carries the pattern of the alert level`() {
        val notification = NotificationSettings()
        val surface = SurfaceSettings(levelVibrationChannels = true)
        val high = plan(threatLevel = ThreatLevel.HIGH, surface = surface)
        val critical = plan(threatLevel = ThreatLevel.CRITICAL, surface = surface)

        assertEquals(AlertChannelKind.LEVEL_VIBRATION, high.channelKind)
        assertEquals("flockyou_alert_vib_high_default", high.levelChannelId)
        assertArrayEquals(AlertPolicy.vibrationPattern(notification, ThreatLevel.HIGH), high.channelVibration)
        assertEquals("flockyou_alert_vib_critical_default", critical.levelChannelId)
        assertArrayEquals(AlertPolicy.vibrationPattern(notification, ThreatLevel.CRITICAL), critical.channelVibration)
        assertFalse(high.channelVibration.contentEquals(critical.channelVibration))
    }

    @Test
    fun `level vibration channel with sound off keeps vibrating`() {
        val plan = plan(
            notification = NotificationSettings(sound = false),
            surface = SurfaceSettings(levelVibrationChannels = true)
        )
        // setSilent would drop the vibration too; the quiet channel has no sound instead
        assertFalse(plan.silent)
        assertEquals("flockyou_alert_vib_high_default_quiet", plan.levelChannelId)
    }

    @Test
    fun `vibrate off means no vibration channel`() {
        val plan = plan(
            notification = NotificationSettings(vibrate = false),
            surface = SurfaceSettings(levelVibrationChannels = true)
        )
        assertEquals(AlertChannelKind.DETECTION, plan.channelKind)
        assertNull(plan.channelVibration)
    }

    @Test
    fun `app vibrates itself unless the channel does`() {
        val on = SurfaceSettings(levelVibrationChannels = true)
        val notification = NotificationSettings()
        assertFalse(AlertNotificationPlanner.usesLevelVibrationChannel(SurfaceSettings(), notification, silent = false))
        assertTrue(AlertNotificationPlanner.usesLevelVibrationChannel(on, notification, silent = false))
        assertFalse(AlertNotificationPlanner.usesLevelVibrationChannel(on, notification, silent = true))
        assertFalse(
            AlertNotificationPlanner.usesLevelVibrationChannel(on, NotificationSettings(vibrate = false), silent = false)
        )
    }

    // ---- channel ids ----

    @Test
    fun `channel id changes with pattern and sound`() {
        val a = AlertChannels.levelChannelId(ThreatLevel.HIGH, VibratePattern.DEFAULT, sound = true)
        val b = AlertChannels.levelChannelId(ThreatLevel.HIGH, VibratePattern.SOS, sound = true)
        val c = AlertChannels.levelChannelId(ThreatLevel.HIGH, VibratePattern.DEFAULT, sound = false)
        assertNotEquals(a, b)
        assertNotEquals(a, c)
        assertEquals(5, ThreatLevel.entries.map {
            AlertChannels.levelChannelId(it, VibratePattern.DEFAULT, true)
        }.toSet().size)
    }

    @Test
    fun `stale level channels are those of another pattern or sound choice`() {
        val current = AlertChannels.levelChannelId(ThreatLevel.LOW, VibratePattern.URGENT, sound = true)
        assertFalse(AlertChannels.isStaleLevelChannel(current, VibratePattern.URGENT, sound = true))
        assertTrue(AlertChannels.isStaleLevelChannel(current, VibratePattern.URGENT, sound = false))
        assertTrue(AlertChannels.isStaleLevelChannel(current, VibratePattern.DEFAULT, sound = true))
        // "default" must not be mistaken for "default_quiet" or the other way round
        val quiet = AlertChannels.levelChannelId(ThreatLevel.LOW, VibratePattern.DEFAULT, sound = false)
        assertTrue(AlertChannels.isStaleLevelChannel(quiet, VibratePattern.DEFAULT, sound = true))
        // Channels that are not ours are never touched
        assertFalse(AlertChannels.isStaleLevelChannel("flockyou_scanning", VibratePattern.DEFAULT, sound = true))
        assertFalse(AlertChannels.isStaleLevelChannel("detection_alerts", VibratePattern.URGENT, sound = false))
    }

    @Test
    fun `summary text never names a device`() {
        assertEquals("1 recent alert", AlertNotificationPlanner.summaryText(1))
        assertEquals("4 recent alerts", AlertNotificationPlanner.summaryText(4))
    }
}
