package com.flockyou.service

import com.flockyou.data.DetectionSettings
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.data.ProtectionPreset
import com.flockyou.shannon.ShannonCapabilityDetector.ShannonStatus
import com.flockyou.shannon.ShannonStatusReport
import com.flockyou.shannon.ShannonSwitchPolicy
import com.flockyou.shannon.ShannonSwitchPolicy.Decision
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.screens.shannonReportRow
import com.flockyou.ui.screens.shannonStatusPresentation
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The user's modem diagnostics switch: stored default, service status, IPC, and what the UI shows. */
class ShannonServiceSwitchTest {

    private val key = booleanPreferencesKey("detection_shannon_diagnostics_enabled")

    // ---- Setting ----

    @Test
    fun `setting is on by default, in the data class and in an empty store`() {
        assertTrue(DetectionSettings().enableShannonDiagnostics)
        assertTrue(DetectionSettingsRepository.parse(mutablePreferencesOf()).enableShannonDiagnostics)
    }

    @Test
    fun `stored off is read back as off`() {
        val prefs = mutablePreferencesOf().also { it[key] = false }
        assertFalse(DetectionSettingsRepository.parse(prefs).enableShannonDiagnostics)
    }

    @Test
    fun `presets leave the switch alone`() {
        for (preset in ProtectionPreset.values()) {
            val off = mutablePreferencesOf().also { it[key] = false }
            DetectionSettingsRepository.applyPresetTo(off, preset)
            assertFalse("$preset turned it on", DetectionSettingsRepository.parse(off).enableShannonDiagnostics)

            val on = mutablePreferencesOf()
            DetectionSettingsRepository.applyPresetTo(on, preset)
            assertTrue("$preset turned it off", DetectionSettingsRepository.parse(on).enableShannonDiagnostics)

            assertFalse(DetectionSettings(enableShannonDiagnostics = false).withPreset(preset).enableShannonDiagnostics)
        }
    }

    @Test
    fun `the switch does not turn a preset into custom`() {
        val settings = DetectionSettings().withPreset(ProtectionPreset.BALANCED)
        assertEquals(
            ProtectionPreset.detectPreset(settings),
            ProtectionPreset.detectPreset(settings.copy(enableShannonDiagnostics = false))
        )
    }

    @Test
    fun `cellular reset to defaults turns it back on, other resets do not`() {
        for (protocol in DetectionSettingsRepository.ProtocolReset.values()) {
            val prefs = mutablePreferencesOf().also { it[key] = false }
            DetectionSettingsRepository.applyProtocolReset(prefs, protocol)
            assertEquals(
                "$protocol",
                protocol == DetectionSettingsRepository.ProtocolReset.CELLULAR,
                DetectionSettingsRepository.parse(prefs).enableShannonDiagnostics
            )
        }
    }

    // ---- Status in the service ----

    @Test
    fun `switched off is Disabled, never an error`() {
        for (capability in ShannonStatus.values()) {
            assertEquals(SubsystemStatus.Disabled, shannonSubsystemStatusFor(Decision.USER_OFF, capability))
        }
    }

    @Test
    fun `other decisions keep their subsystem status`() {
        assertEquals(SubsystemStatus.Active, shannonSubsystemStatusFor(Decision.RUN, ShannonStatus.AVAILABLE))
        assertEquals(SubsystemStatus.Idle, shannonSubsystemStatusFor(Decision.CELLULAR_OFF, ShannonStatus.AVAILABLE))
        assertEquals(SubsystemStatus.Idle, shannonSubsystemStatusFor(Decision.SETTINGS_PENDING, ShannonStatus.AVAILABLE))
        assertEquals(SubsystemStatus.Idle, shannonSubsystemStatusFor(Decision.FEATURE_DISABLED, ShannonStatus.FEATURE_DISABLED))
        assertEquals(
            SubsystemStatus.Error(-1, "Shannon: ${ShannonStatus.NO_SHANNON_MODEM.displayName}"),
            shannonSubsystemStatusFor(Decision.NO_SHANNON_MODEM, ShannonStatus.NO_SHANNON_MODEM)
        )
        assertEquals(
            SubsystemStatus.Error(-1, "Shannon: ${ShannonStatus.ACCESS_DENIED.displayName}"),
            shannonSubsystemStatusFor(Decision.NODE_UNAVAILABLE, ShannonStatus.ACCESS_DENIED)
        )
    }

    // ---- IPC round trip ----

    @Test
    fun `switched off report survives the IPC string`() {
        val report = ShannonSwitchPolicy.report(Decision.USER_OFF, ShannonStatus.AVAILABLE)
        assertEquals("USER_OFF", report.toIpcString())
        val received = ShannonStatusReport.fromIpcString(report.toIpcString())
        assertEquals(report, received)
        assertEquals("Off (turned off in settings)", received!!.state.label)
        assertEquals(ShannonStatusReport.Tone.NEUTRAL, received.state.tone)
    }

    @Test
    fun `switched off subsystem status survives the service flags codec`() {
        val flags = ServiceFlags(shannonDiagStatus = shannonSubsystemStatusFor(Decision.USER_OFF, ShannonStatus.AVAILABLE))
        val received = ServiceFlagsCodec.decode(ServiceFlagsCodec.encode(flags))
        assertEquals(SubsystemStatus.Disabled, received.shannonDiagStatus)
    }

    @Test
    fun `stopped names the user switch before cellular off`() {
        fun state(cellular: Boolean, user: Boolean) =
            ShannonStatusReport.stopped(featureEnabled = true, cellularEnabled = cellular, userEnabled = user).state
        assertEquals(ShannonStatusReport.State.USER_OFF, state(cellular = true, user = false))
        assertEquals(ShannonStatusReport.State.USER_OFF, state(cellular = false, user = false))
        assertEquals(ShannonStatusReport.State.CELLULAR_OFF, state(cellular = false, user = true))
        assertEquals(ShannonStatusReport.State.IDLE, state(cellular = true, user = true))
        assertEquals(
            ShannonStatusReport.State.FEATURE_DISABLED,
            ShannonStatusReport.stopped(featureEnabled = false, cellularEnabled = true, userEnabled = false).state
        )
    }

    // ---- What the UI shows ----

    @Test
    fun `health row says off in settings and is not a problem`() {
        val row = shannonReportRow(ShannonStatusReport(ShannonStatusReport.State.USER_OFF), SubsystemStatus.Disabled)
        assertEquals("Off (turned off in settings)", row.statusWord)
        assertEquals(StatusTone.INACTIVE, row.tone)
        assertFalse(row.running)
        assertFalse(row.needsAttention)
        assertFalse(row.hasError)
    }

    @Test
    fun `cell info status says off, turned off in settings`() {
        val p = shannonStatusPresentation(SubsystemStatus.Disabled, isOemBuild = true)
        assertEquals("Off", p.label)
        assertEquals("Turned off in settings", p.detail)
        assertEquals(StatusTone.DISABLED, p.tone)
    }
}
