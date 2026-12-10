package com.flockyou.ui.screens

import android.Manifest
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

    // ---- Permission wizard ----

    private fun grants(vararg granted: String): (String) -> Boolean = { it in granted }

    private val locationPermissions = listOf(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION
    )

    @Test
    fun `location is granted with fine only`() {
        assertTrue(
            isPermissionCategoryGranted(
                PermissionCategoryIds.LOCATION, locationPermissions,
                grants(Manifest.permission.ACCESS_FINE_LOCATION)
            )
        )
    }

    @Test
    fun `location is granted with coarse only`() {
        assertTrue(
            isPermissionCategoryGranted(
                PermissionCategoryIds.LOCATION, locationPermissions,
                grants(Manifest.permission.ACCESS_COARSE_LOCATION)
            )
        )
    }

    @Test
    fun `location is granted without background location`() {
        // Background location is a separate optional step and never gates the location page.
        assertTrue(
            isPermissionCategoryGranted(
                PermissionCategoryIds.LOCATION,
                locationPermissions + Manifest.permission.ACCESS_BACKGROUND_LOCATION,
                grants(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
        )
    }

    @Test
    fun `location is not granted with nothing`() {
        assertFalse(isPermissionCategoryGranted(PermissionCategoryIds.LOCATION, locationPermissions, grants()))
    }

    @Test
    fun `other categories need every permission`() {
        val bt = listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        assertFalse(isPermissionCategoryGranted("bluetooth", bt, grants(Manifest.permission.BLUETOOTH_SCAN)))
        assertTrue(
            isPermissionCategoryGranted(
                "bluetooth", bt,
                grants(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            )
        )
    }

    @Test
    fun `background location page is hidden below API 29`() {
        assertFalse(
            shouldShowPermissionCategory(
                PermissionCategoryIds.BACKGROUND_LOCATION, BACKGROUND_LOCATION_MIN_SDK,
                sdkInt = 28, ultrasonicEnabled = true, granted = false
            )
        )
        assertTrue(
            shouldShowPermissionCategory(
                PermissionCategoryIds.BACKGROUND_LOCATION, BACKGROUND_LOCATION_MIN_SDK,
                sdkInt = 30, ultrasonicEnabled = true, granted = false
            )
        )
    }

    @Test
    fun `microphone page is hidden when ultrasonic is compiled out`() {
        assertFalse(
            shouldShowPermissionCategory(
                PermissionCategoryIds.MICROPHONE, 1, sdkInt = 34, ultrasonicEnabled = false, granted = false
            )
        )
        assertTrue(
            shouldShowPermissionCategory(
                PermissionCategoryIds.MICROPHONE, 1, sdkInt = 34, ultrasonicEnabled = true, granted = false
            )
        )
    }

    @Test
    fun `granted categories are not shown`() {
        assertFalse(
            shouldShowPermissionCategory(
                PermissionCategoryIds.LOCATION, 1, sdkInt = 34, ultrasonicEnabled = true, granted = true
            )
        )
    }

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
