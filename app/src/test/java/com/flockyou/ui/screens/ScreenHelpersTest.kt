package com.flockyou.ui.screens

import org.junit.Assert.assertEquals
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
