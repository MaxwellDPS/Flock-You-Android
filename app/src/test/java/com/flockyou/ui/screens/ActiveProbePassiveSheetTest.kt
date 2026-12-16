package com.flockyou.ui.screens

import com.flockyou.scanner.probes.ActiveProbeSettings
import com.flockyou.scanner.probes.ProbeCatalog
import com.flockyou.scanner.probes.ProbeCategory
import com.flockyou.scanner.probes.passive.PassiveProbeHit
import com.flockyou.scanner.probes.passive.PassiveProbeRegistry
import com.flockyou.scanner.probes.passive.PassiveProbeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the passive probe sheet says and when it offers Start. */
class ActiveProbePassiveSheetTest {

    private fun ui(
        probeId: String = "tpms_listener",
        state: PassiveProbeState = PassiveProbeState.Idle,
        flipperMissing: Boolean = false,
        categoryEnabled: Boolean = true
    ) = PassiveProbeUiState(
        probe = ProbeCatalog.getById(probeId)!!,
        spec = PassiveProbeRegistry.get(probeId)!!,
        state = state,
        hits = emptyList(),
        flipperMissing = flipperMissing,
        categoryEnabled = categoryEnabled
    )

    @Test
    fun `unavailable is shown as unavailable with its reason and cannot be started`() {
        val chirper = ui("the_chirper", PassiveProbeState.Unavailable("173.075 MHz is out of range"))
        assertEquals("Unavailable: 173.075 MHz is out of range", passiveProbeStatusText(chirper))
        assertFalse(chirper.canStart)
        // The reason wins over a missing Flipper: connecting one would not help
        assertTrue(passiveProbeStatusText(chirper.copy(flipperMissing = true)).startsWith("Unavailable:"))
    }

    @Test
    fun `a missing flipper is said plainly and blocks start`() {
        val state = ui(flipperMissing = true)
        assertTrue(passiveProbeStatusText(state).startsWith("No Flipper connected"))
        assertFalse(state.canStart)
    }

    @Test
    fun `passive probes need their category toggle and nothing else`() {
        assertTrue(ui().canStart)
        val off = ui(categoryEnabled = false)
        assertFalse(off.canStart)
        assertTrue(passiveProbeStatusText(off).contains("switched off"))

        // Master toggle off, no authorization: the category toggle alone decides
        val settings = ActiveProbeSettings(activeProbesEnabled = false, infrastructureProbesEnabled = true)
        assertTrue(settings.isCategoryEnabled(ProbeCategory.INFRASTRUCTURE))
        assertFalse(settings.isCategoryEnabled(ProbeCategory.DIGITAL))
    }

    @Test
    fun `running states offer stop, not start`() {
        for (state in listOf(PassiveProbeState.Starting, PassiveProbeState.Listening)) {
            val running = ui(state = state)
            assertTrue(running.isRunning)
            assertFalse(running.canStart)
        }
        assertTrue(passiveProbeStatusText(ui(state = PassiveProbeState.Listening)).startsWith("Listening"))
        assertEquals("Error: no confirmation", passiveProbeStatusText(ui(state = PassiveProbeState.Error("no confirmation"))))
        assertTrue(ui(state = PassiveProbeState.Error("x")).canStart)
    }

    @Test
    fun `a phone probe whose scanner is off says so, is not unavailable, and offers stop`() {
        val off = ui("blue_canary", PassiveProbeState.ScannerOff("Bluetooth scanning is switched off in the scan settings."))
        val text = passiveProbeStatusText(off)
        assertEquals("Scanner off: Bluetooth scanning is switched off in the scan settings.", text)
        assertFalse(text.contains("Unavailable"))
        assertFalse(text.contains("Error"))
        // Still subscribed: it starts listing by itself when the scanner is switched on
        assertTrue(off.isRunning)
        assertFalse(off.canStart)
    }

    @Test
    fun `hit meta line shows only what the hit has`() {
        val bare = PassiveProbeHit("tpms_listener", 0, "Sensor", "")
        assertEquals("", passiveHitMetaText(bare))
        val full = bare.copy(identifier = "1A2B3C4D", frequencyHz = 433_920_000, rssi = -71, latitude = 1.5, longitude = -2.25)
        assertEquals("433.920 MHz  ·  -71 dBm  ·  1A2B3C4D  ·  1.50000, -2.25000", passiveHitMetaText(full))
        // Half a position is no position
        assertEquals("", passiveHitMetaText(bare.copy(latitude = 1.0)))
    }
}
