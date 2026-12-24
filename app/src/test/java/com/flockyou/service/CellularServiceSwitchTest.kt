package com.flockyou.service

import com.flockyou.service.CellularSwitchAction.NONE
import com.flockyou.service.CellularSwitchAction.START
import com.flockyou.service.CellularSwitchAction.STOP
import org.junit.Assert.assertEquals
import org.junit.Test

/** When the stored cellular switch starts or stops the monitor (CellularServiceSwitch.kt). */
class CellularServiceSwitchTest {

    private fun action(
        enabled: Boolean,
        wasEnabled: Boolean = true,
        firstRead: Boolean = true,
        running: Boolean = false,
        scanning: Boolean = true
    ) = cellularSwitchAction(scanning, firstRead, running, wasEnabled, enabled)

    @Test
    fun `the first read starts the monitor although the config already said on`() {
        assertEquals(START, action(enabled = true, wasEnabled = true))
        assertEquals(START, action(enabled = true, wasEnabled = false))
    }

    @Test
    fun `switched off is never started, and stops a monitor the fallback started`() {
        for (was in listOf(true, false)) for (running in listOf(true, false)) {
            assertEquals(STOP, action(enabled = false, wasEnabled = was, running = running))
        }
    }

    @Test
    fun `the first read leaves a running monitor alone`() {
        assertEquals(NONE, action(enabled = true, running = true))
    }

    @Test
    fun `later reads act only on a change`() {
        assertEquals(NONE, action(enabled = true, wasEnabled = true, firstRead = false))
        assertEquals(NONE, action(enabled = false, wasEnabled = false, firstRead = false))
        assertEquals(START, action(enabled = true, wasEnabled = false, firstRead = false))
        assertEquals(STOP, action(enabled = false, wasEnabled = true, firstRead = false, running = true))
    }

    @Test
    fun `nothing happens while not scanning`() {
        for (enabled in listOf(true, false)) assertEquals(NONE, action(enabled, scanning = false))
    }
}
