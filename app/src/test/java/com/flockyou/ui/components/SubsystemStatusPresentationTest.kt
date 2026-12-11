package com.flockyou.ui.components

import com.flockyou.service.SubsystemStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubsystemStatusPresentationTest {

    @Test
    fun `active maps to Active with active tone`() {
        assertEquals(
            SubsystemStatusPresentation("Active", null, StatusTone.ACTIVE),
            SubsystemStatus.Active.presentation()
        )
    }

    @Test
    fun `idle maps to Idle with inactive tone`() {
        assertEquals(
            SubsystemStatusPresentation("Idle", null, StatusTone.INACTIVE),
            SubsystemStatus.Idle.presentation()
        )
    }

    @Test
    fun `disabled maps to Off with disabled tone`() {
        assertEquals(
            SubsystemStatusPresentation("Off", null, StatusTone.DISABLED),
            SubsystemStatus.Disabled.presentation()
        )
    }

    @Test
    fun `error keeps message and code`() {
        val p = SubsystemStatus.Error(code = 7, message = "Scanner failed").presentation()
        assertEquals("Error", p.label)
        assertEquals("Scanner failed (code 7)", p.detail)
        assertEquals(StatusTone.ERROR, p.tone)
    }

    @Test
    fun `permission denied keeps the permission`() {
        val p = SubsystemStatus.PermissionDenied("android.permission.RECORD_AUDIO").presentation()
        assertEquals("Permission needed", p.label)
        assertEquals("android.permission.RECORD_AUDIO", p.detail)
        assertEquals(StatusTone.WARNING, p.tone)
    }

    @Test
    fun `paused keeps the reason and uses the paused tone`() {
        val p = SubsystemStatus.Paused("device idle").presentation()
        assertEquals("Paused", p.label)
        assertEquals("device idle", p.detail)
        assertEquals(StatusTone.PAUSED, p.tone)
    }

    @Test
    fun `paused survives the IPC round trip with its reason`() {
        val status = SubsystemStatus.fromIpcString(SubsystemStatus.Paused("device idle").toIpcString())
        assertEquals("Paused · device idle", status.presentation().oneLine())
    }

    @Test
    fun `one line omits a missing detail`() {
        val p = SubsystemStatus.Active.presentation()
        assertNull(p.detail)
        assertEquals("Active", p.oneLine())
    }
}
