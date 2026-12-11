package com.flockyou.data

import com.flockyou.data.OuiUpdatePolicy.PeriodicAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Automatic OUI downloads are opt-in: these pin every rule that could lead to a network request. */
class OuiUpdatePolicyTest {

    // ---- default / stored value ----

    @Test
    fun `default settings have automatic updates off`() {
        assertFalse(OuiSettings().autoUpdateEnabled)
    }

    @Test
    fun `a user who never set the switch is off`() {
        assertFalse(OuiUpdatePolicy.autoUpdateFromStored(null))
    }

    @Test
    fun `an explicit choice is kept`() {
        assertTrue(OuiUpdatePolicy.autoUpdateFromStored(true))
        assertFalse(OuiUpdatePolicy.autoUpdateFromStored(false))
    }

    // ---- periodic job ----

    @Test
    fun `default settings cancel the periodic job`() {
        assertEquals(PeriodicAction.Cancel, OuiUpdatePolicy.periodicAction(OuiSettings()))
    }

    @Test
    fun `off cancels whatever the interval and wifi setting`() {
        for (interval in OuiUpdateInterval.entries) {
            for (wifiOnly in listOf(true, false)) {
                val settings = OuiSettings(
                    autoUpdateEnabled = false,
                    updateIntervalHours = interval.hours,
                    useWifiOnly = wifiOnly
                )
                assertEquals("$interval wifiOnly=$wifiOnly", PeriodicAction.Cancel, OuiUpdatePolicy.periodicAction(settings))
            }
        }
    }

    @Test
    fun `on schedules with the stored interval and wifi setting`() {
        assertEquals(
            PeriodicAction.Schedule(intervalHours = 168, wifiOnly = true),
            OuiUpdatePolicy.periodicAction(OuiSettings(autoUpdateEnabled = true))
        )
        assertEquals(
            PeriodicAction.Schedule(intervalHours = 24, wifiOnly = false),
            OuiUpdatePolicy.periodicAction(
                OuiSettings(autoUpdateEnabled = true, updateIntervalHours = 24, useWifiOnly = false)
            )
        )
    }

    @Test
    fun `on with the manual-only interval cancels`() {
        val settings = OuiSettings(autoUpdateEnabled = true, updateIntervalHours = OuiUpdateInterval.MANUAL.hours)
        assertEquals(PeriodicAction.Cancel, OuiUpdatePolicy.periodicAction(settings))
        assertEquals(
            PeriodicAction.Cancel,
            OuiUpdatePolicy.periodicAction(settings.copy(updateIntervalHours = -5))
        )
    }

    // ---- worker network gate ----

    @Test
    fun `a periodic or legacy run does not download while the setting is off`() {
        assertFalse(OuiUpdatePolicy.mayDownload(userInitiated = false, bundledOnly = false, autoUpdateEnabled = false))
    }

    @Test
    fun `a periodic run downloads while the setting is on`() {
        assertTrue(OuiUpdatePolicy.mayDownload(userInitiated = false, bundledOnly = false, autoUpdateEnabled = true))
    }

    @Test
    fun `update now downloads with the setting off`() {
        assertTrue(OuiUpdatePolicy.mayDownload(userInitiated = true, bundledOnly = false, autoUpdateEnabled = false))
        assertTrue(OuiUpdatePolicy.mayDownload(userInitiated = true, bundledOnly = false, autoUpdateEnabled = true))
    }

    @Test
    fun `a bundled-only run never downloads`() {
        for (userInitiated in listOf(true, false)) {
            for (auto in listOf(true, false)) {
                assertFalse(
                    "userInitiated=$userInitiated auto=$auto",
                    OuiUpdatePolicy.mayDownload(userInitiated = userInitiated, bundledOnly = true, autoUpdateEnabled = auto)
                )
            }
        }
    }

    // ---- host shown in settings ----

    @Test
    fun `download host is taken from the url`() {
        assertEquals("standards-oui.ieee.org", OuiUpdatePolicy.downloadHost("https://standards-oui.ieee.org/oui/oui.csv"))
        assertEquals("your-mirror.com", OuiUpdatePolicy.downloadHost(" https://your-mirror.com:8443/oui.csv "))
    }

    @Test
    fun `a url without a host is shown whole`() {
        assertEquals("oui.csv", OuiUpdatePolicy.downloadHost("oui.csv"))
        assertEquals("not a url", OuiUpdatePolicy.downloadHost("not a url"))
    }
}
