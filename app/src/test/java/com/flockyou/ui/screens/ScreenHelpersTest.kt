package com.flockyou.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tests for the small pure helpers used by the settings / detail screens. */
class ScreenHelpersTest {

    // ---- formatKhz (UltrasonicDetectionScreen) ----

    @Test
    fun `formatKhz keeps the half kHz`() {
        assertEquals("18.5kHz", formatKhz(18_500))
    }

    @Test
    fun `formatKhz shows one decimal for whole kHz`() {
        assertEquals("18.0kHz", formatKhz(18_000))
        assertEquals("21.0kHz", formatKhz(21_000))
    }

    @Test
    fun `formatKhz rounds to one decimal`() {
        assertEquals("19.3kHz", formatKhz(19_260))
    }

    // The onboarding permission logic is covered by OnboardingStepsTest.

    // ---- Cooldown input (AllDetectionsScreen rule editor) ----

    @Test
    fun `cooldown field may be cleared while editing but is then not valid`() {
        assertTrue(isAcceptableCooldownInput(""))
        assertNull(parseCooldownSeconds(""))
    }

    @Test
    fun `cooldown rejects negatives decimals and letters`() {
        assertFalse(isAcceptableCooldownInput("-5"))
        assertFalse(isAcceptableCooldownInput("1.5"))
        assertFalse(isAcceptableCooldownInput("abc"))
        assertNull(parseCooldownSeconds("-5"))
        assertNull(parseCooldownSeconds("1.5"))
    }

    @Test
    fun `cooldown accepts zero and positive integers`() {
        assertEquals(0L, parseCooldownSeconds("0"))
        assertEquals(60L, parseCooldownSeconds("60"))
        assertEquals(3600L, parseCooldownSeconds(" 3600 "))
    }

    @Test
    fun `cooldown rejects values longer than the digit limit`() {
        val tooLong = "9".repeat(COOLDOWN_MAX_DIGITS + 1)
        assertFalse(isAcceptableCooldownInput(tooLong))
        assertNull(parseCooldownSeconds(tooLong))
    }

    // ---- WiFi throttle labels (ServiceHealthStatusScreen) ----

    @Test
    fun `wifi throttle label covers all states`() {
        assertEquals("On (4 scans / 2 min)", wifiThrottleLabel(enabled = true, bypassActive = false))
        assertEquals("Off", wifiThrottleLabel(enabled = false, bypassActive = false))
        assertEquals("Off (bypassed by app)", wifiThrottleLabel(enabled = false, bypassActive = true))
        assertEquals("Unknown", wifiThrottleLabel(enabled = null, bypassActive = false))
    }

    @Test
    fun `wifi scan interval label`() {
        assertEquals("–", wifiScanIntervalLabel(0L))
        assertEquals("30s", wifiScanIntervalLabel(30_000L))
        assertEquals("2.5s", wifiScanIntervalLabel(2_500L))
    }
}
