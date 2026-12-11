package com.flockyou.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MicrophonePermissionTest {

    @Test
    fun `granted is never permanently denied`() {
        assertFalse(micLooksPermanentlyDenied(elapsedMs = 10, granted = true, rationale = false))
        assertFalse(micLooksPermanentlyDenied(elapsedMs = 10, granted = true, rationale = true))
    }

    @Test
    fun `instant denial without rationale is permanent`() {
        assertTrue(micLooksPermanentlyDenied(elapsedMs = 0, granted = false, rationale = false))
        assertTrue(micLooksPermanentlyDenied(elapsedMs = 120, granted = false, rationale = false))
        assertTrue(micLooksPermanentlyDenied(elapsedMs = MIC_INSTANT_DENIAL_MS - 1, granted = false, rationale = false))
    }

    @Test
    fun `slow denial means the dialog was shown`() {
        assertFalse(micLooksPermanentlyDenied(elapsedMs = MIC_INSTANT_DENIAL_MS, granted = false, rationale = false))
        assertFalse(micLooksPermanentlyDenied(elapsedMs = 2_500, granted = false, rationale = false))
    }

    @Test
    fun `denial with rationale can still be asked again`() {
        assertFalse(micLooksPermanentlyDenied(elapsedMs = 50, granted = false, rationale = true))
        assertFalse(micLooksPermanentlyDenied(elapsedMs = 2_500, granted = false, rationale = true))
    }

    @Test
    fun `unknown start time is not permanent`() {
        assertFalse(micLooksPermanentlyDenied(elapsedMs = -1, granted = false, rationale = false))
    }

    @Test
    fun `state labels match the advanced row values`() {
        assertEquals(MicPermissionState.GRANTED, MicPermissionState.of(granted = true, permanentlyDenied = false))
        assertEquals(MicPermissionState.DENIED, MicPermissionState.of(granted = false, permanentlyDenied = false))
        assertEquals(
            MicPermissionState.PERMANENTLY_DENIED,
            MicPermissionState.of(granted = false, permanentlyDenied = true)
        )
        assertEquals("granted", MicPermissionState.GRANTED.label)
        assertEquals("denied", MicPermissionState.DENIED.label)
        assertEquals("permanently denied", MicPermissionState.PERMANENTLY_DENIED.label)
    }
}
