package com.flockyou.ui.screens

import com.flockyou.data.ScanSettings
import com.flockyou.privilege.PrivilegeMode
import org.junit.Assert.assertEquals
import org.junit.Test

/** The battery mode shown on the Bluetooth screen is the one the service scans with. */
class BleScanSettingsUiTest {

    @Test
    fun `the mode the service reports wins over the stored choice`() {
        val settings = ScanSettings(batteryAdaptiveMode = "balanced", autoBatteryAdaptive = true)
        assertEquals("Minimal", bleScanSettingsUi(settings, PrivilegeMode.Sideload, "Minimal").batteryModeName)
    }

    @Test
    fun `without a report automatic mode names no mode and a manual one names the choice`() {
        val auto = ScanSettings(batteryAdaptiveMode = "balanced", autoBatteryAdaptive = true)
        assertEquals("", bleScanSettingsUi(auto, PrivilegeMode.Sideload).batteryModeName)
        val manual = ScanSettings(batteryAdaptiveMode = "minimal", autoBatteryAdaptive = false)
        assertEquals("Minimal", bleScanSettingsUi(manual, PrivilegeMode.Sideload).batteryModeName)
    }
}
