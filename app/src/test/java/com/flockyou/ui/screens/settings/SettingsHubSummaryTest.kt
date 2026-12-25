package com.flockyou.ui.screens.settings

import com.flockyou.data.LockMethod
import com.flockyou.data.NotificationSettings
import com.flockyou.data.ProtectionPreset
import com.flockyou.data.RetentionPeriod
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.ui.components.RawField
import com.flockyou.ui.navigation.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsHubSummaryTest {

    private val sensors = listOf(
        SensorSummary("ble", enabled = true, patternsOn = 10, patternsTotal = 12),
        SensorSummary("wifi", enabled = true, patternsOn = 5, patternsTotal = 6),
        SensorSummary("cellular", enabled = true, patternsOn = 4, patternsTotal = 4),
        SensorSummary("satellite", enabled = true, patternsOn = 3, patternsTotal = 3),
        SensorSummary("ultrasonic", enabled = true, patternsOn = 2, patternsTotal = 2),
        SensorSummary("gnss", enabled = true, patternsOn = 1, patternsTotal = 7),
        SensorSummary("rf", enabled = false, patternsOn = 0, patternsTotal = 5)
    )

    private fun state(inputs: SettingsHubInputs, enabled: (Route) -> Boolean = { true }) =
        buildSettingsHubState(inputs, routeEnabled = enabled)

    private fun SettingsHubState.sub(id: String): String = requireNotNull(row(id)) { "row $id" }.subtitle

    @Test
    fun `protection level and detection rules`() {
        val s = state(
            SettingsHubInputs(
                preset = ProtectionPreset.BALANCED,
                sensorSummaries = sensors,
                builtInRuleCount = 312,
                customRuleCount = 2
            )
        )
        assertEquals("Balanced · 6 of 7 sensors on", s.sub(SettingsHubRows.PROTECTION_LEVEL))
        assertEquals("312 built-in · 2 of yours", s.sub(SettingsHubRows.DETECTION_RULES))
    }

    @Test
    fun `armed flag follows nuke enabled`() {
        assertEquals(
            SETTINGS_HUB_ARMED_FLAG,
            state(SettingsHubInputs(nukeEnabled = true)).row(SettingsHubRows.EMERGENCY_WIPE)?.flag
        )
        assertNull(state(SettingsHubInputs(nukeEnabled = false)).row(SettingsHubRows.EMERGENCY_WIPE)?.flag)
    }

    @Test
    fun `emergency wipe row tells armed from not armed and counts ready triggers`() {
        fun sub(armed: Boolean, triggers: Int) =
            state(SettingsHubInputs(nukeEnabled = armed, nukeTriggersOn = triggers)).sub(SettingsHubRows.EMERGENCY_WIPE)
        assertEquals("Not armed · duress PIN, dead-man switch", sub(armed = false, triggers = 0))
        assertEquals("Not armed · 1 trigger set up", sub(armed = false, triggers = 1))
        assertEquals("2 triggers ready", sub(armed = true, triggers = 2))
        assertEquals("Armed, but no trigger can fire", sub(armed = true, triggers = 0))
    }

    @Test
    fun `service health sensor count`() {
        assertEquals("6 of 7 sensors running",
            state(SettingsHubInputs(sensorsRunning = 6, sensorsTotal = 7)).sub(SettingsHubRows.SERVICE_HEALTH))
        assertEquals("7 of 7 sensors running · 1 paused",
            state(SettingsHubInputs(sensorsRunning = 7, sensorsPaused = 1, sensorsTotal = 7))
                .sub(SettingsHubRows.SERVICE_HEALTH))
        assertEquals("Checking sensors", state(SettingsHubInputs()).sub(SettingsHubRows.SERVICE_HEALTH))
    }

    @Test
    fun `notifications and full-screen alerts`() {
        val defaults = NotificationSettings()
        assertEquals("CRITICAL, HIGH and MEDIUM alert", notificationsSummary(defaults))
        assertEquals("Off", notificationsSummary(defaults.copy(enabled = false)))
        assertEquals(
            "CRITICAL alert · silent · quiet hours 22:00–07:00",
            notificationsSummary(
                defaults.copy(
                    highAlertsEnabled = false, mediumAlertsEnabled = false,
                    sound = false, vibrate = false, quietHoursEnabled = true
                )
            )
        )
        assertEquals("CRITICAL only", fullScreenAlertsSummary(defaults))
        assertEquals("Off", fullScreenAlertsSummary(defaults.copy(emergencyPopupEnabled = false)))
        assertEquals("CRITICAL only · 2 sensors excluded",
            fullScreenAlertsSummary(defaults.copy(emergencyPopupDisabledProtocols = setOf("WIFI", "GNSS"))))
    }

    @Test
    fun `automation, app lock, retention and background`() {
        val s = state(
            SettingsHubInputs(
                broadcastsEnabled = false,
                appLockEnabled = true,
                lockMethod = LockMethod.PIN_OR_BIOMETRIC,
                retention = RetentionPeriod.SEVEN_DAYS,
                torAvailable = true,
                torEnabled = false,
                batteryUnrestricted = true,
                startOnBoot = true
            )
        )
        assertEquals("Broadcasts to Tasker off", s.sub(SettingsHubRows.AUTOMATION))
        assertEquals("PIN and fingerprint", s.sub(SettingsHubRows.APP_LOCK))
        assertEquals("Keep 7 days · Tor off", s.sub(SettingsHubRows.DATA_RETENTION))
        assertEquals("Battery unrestricted · starts on boot", s.sub(SettingsHubRows.BACKGROUND_SCANNING))
        assertEquals("Off", appLockSummary(SettingsHubInputs(appLockEnabled = false)))
        assertEquals("Ephemeral mode", dataRetentionSummary(SettingsHubInputs(ephemeralMode = true, torAvailable = false)))
        assertEquals("Battery restricted · does not start on boot", backgroundSummary(SettingsHubInputs()))
    }

    @Test
    fun `flipper, sniffer and ai`() {
        assertEquals("Not connected · adds RF scanning", flipperSummary(SettingsHubInputs()))
        assertEquals("Connected over USB · RF scanning on",
            flipperSummary(SettingsHubInputs(flipperState = FlipperConnectionState.READY, flipperLink = "USB")))
        assertEquals("Connecting…",
            flipperSummary(SettingsHubInputs(flipperState = FlipperConnectionState.CONNECTING)))
        val s = state(SettingsHubInputs(espSnifferEnabled = true, aiExplanationsOn = true))
        assertTrue(s.sub(SettingsHubRows.ESP_SNIFFER).startsWith("On"))
        assertTrue(s.sub(SettingsHubRows.ON_DEVICE_AI).endsWith("explanations on"))
        // Gemini Nano is never named without AICore.
        val noAiCore = aiSummary(SettingsHubInputs(activeAiEngine = "Gemini Nano", hasAiCore = false))
        assertTrue(noAiCore, !noAiCore.contains("Gemini"))
    }

    @Test
    fun `footer and about`() {
        val s = state(SettingsHubInputs(versionName = "0.1.0", flavor = "oem"))
        assertEquals("Flock You 0.1.0 · OEM build · all processing stays on this phone", s.footer)
        assertEquals("Version 0.1.0 · open-source notices", s.sub(SettingsHubRows.ABOUT))
        assertNull(s.row(SettingsHubRows.ABOUT)?.route)
        assertEquals("Flock You 1.0.0 · Sideload build · all processing stays on this phone",
            footerText(SettingsHubInputs(versionName = "1.0.0", flavor = "sideload")))
    }

    @Test
    fun `compiled out destinations have no row and empty groups are dropped`() {
        val s = state(SettingsHubInputs()) { it != Route.NukeSettings && it != Route.KnownCameras }
        assertNull(s.row(SettingsHubRows.EMERGENCY_WIPE))
        assertNull(s.row(SettingsHubRows.KNOWN_CAMERAS))
        assertNotNull(s.row(SettingsHubRows.APP_LOCK))
        assertEquals(listOf("protection", "alerts", "privacy", "devices", "system"), state(SettingsHubInputs()).groups.map { it.id })
    }

    @Test
    fun `raw fields keep every input and mask secrets`() {
        val s = state(SettingsHubInputs(duressPinSet = true, nukeEnabled = true))
        assertTrue(s.rawFields.any { it.key == "duressPinSet" && it.value == "true" })
        assertTrue(s.rawFields.any { it.key == "nukeEnabled" && it.value == "true" })
        assertTrue(s.rawFields.any { it.key.startsWith("notifications.") })

        val masked = maskSecretFields(
            listOf(RawField("duressPinHash", "abc123"), RawField("huggingFaceToken", ""), RawField("rssi", "-60"))
        )
        assertEquals("set", masked[0].value)
        assertEquals("not set", masked[1].value)
        assertEquals("-60", masked[2].value)
    }
}
