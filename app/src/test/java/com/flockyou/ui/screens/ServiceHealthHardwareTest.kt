package com.flockyou.ui.screens

import com.flockyou.scanner.esp.EspBoardStatus
import com.flockyou.scanner.esp.EspSnifferStatus
import com.flockyou.service.DetectorHealthStatus
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.StatusTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceHealthHardwareTest {

    private fun board(port: String, capturing: Boolean, doing: String = "Capturing Wi-Fi") =
        EspBoardStatus(port = port, chip = "ESP32-C6", firmware = "1.4.0", doing = doing, capturing = capturing,
            recordsReceived = 10, recordsDropped = 1)

    // monitorStatusWord

    @Test
    fun `monitor status words`() {
        assertEquals("Off", monitorStatusWord(SubsystemStatus.Idle))
        assertEquals("Off", monitorStatusWord(SubsystemStatus.Disabled))
        assertEquals("Capturing", monitorStatusWord(SubsystemStatus.Active))
        assertEquals("Error", monitorStatusWord(SubsystemStatus.Error(3, "Sniffer daemon not running")))
        assertEquals("Paused", monitorStatusWord(SubsystemStatus.Paused("device idle")))
        assertEquals("Permission needed", monitorStatusWord(SubsystemStatus.PermissionDenied("NET_ADMIN")))
    }

    // hardwareHealthRows: flags

    @Test
    fun `no rows when both features are compiled out`() {
        val rows = hardwareHealthRows(HardwareState(), wifiMonitorEnabled = false, espSnifferEnabled = false)
        assertTrue(rows.isEmpty())
    }

    @Test
    fun `only the enabled feature gets a row`() {
        val wifiOnly = hardwareHealthRows(HardwareState(), wifiMonitorEnabled = true, espSnifferEnabled = false)
        assertEquals(listOf(WIFI_MONITOR_ROW_KEY), wifiOnly.map { it.key })
        val espOnly = hardwareHealthRows(HardwareState(), wifiMonitorEnabled = false, espSnifferEnabled = true)
        assertEquals(listOf(ESP_SNIFFER_ROW_KEY), espOnly.map { it.key })
    }

    // Wi-Fi monitor row

    @Test
    fun `idle monitor is Off and not running`() {
        val row = monitorRow(SubsystemStatus.Idle)
        assertEquals(WIFI_MONITOR_NAME, row.name)
        assertEquals("Off", row.statusWord)
        assertFalse(row.running)
        assertNull(row.detail)
    }

    @Test
    fun `active monitor is Capturing`() {
        val row = monitorRow(SubsystemStatus.Active)
        assertEquals("Capturing", row.statusWord)
        assertTrue(row.running)
        assertEquals(StatusTone.ACTIVE, row.tone)
    }

    @Test
    fun `error monitor shows the message as detail without the code and keeps the status payload`() {
        val status = SubsystemStatus.Error(7, "Sniffer daemon not running")
        val row = monitorRow(status)
        assertEquals("Error", row.statusWord)
        assertEquals("Sniffer daemon not running", row.detail)
        assertTrue(row.needsAttention)
        assertTrue(row.hasError)
        assertEquals(StatusTone.ERROR, row.tone)
        // The code stays reachable for advanced mode via the subsystem status.
        assertEquals(status, row.subsystemStatus)
    }

    @Test
    fun `paused monitor keeps the pause reason`() {
        val row = monitorRow(SubsystemStatus.Paused("device idle"))
        assertEquals("Paused", row.statusWord)
        assertEquals("device idle", row.detail)
        assertEquals(StatusTone.PAUSED, row.tone)
    }

    private fun monitorRow(status: SubsystemStatus): HealthSensorRow =
        hardwareHealthRows(HardwareState(wifiMonitorStatus = status), wifiMonitorEnabled = true, espSnifferEnabled = false)
            .single()

    // USB sniffer row

    @Test
    fun `no board`() {
        val row = espRow(EspSnifferStatus())
        assertEquals("No board", row.statusWord)
        assertFalse(row.running)
        assertFalse(row.needsAttention)
    }

    @Test
    fun `waiting for USB permission`() {
        val row = espRow(EspSnifferStatus(waitingForPermission = true))
        assertEquals("Waiting for USB permission", row.statusWord)
        assertTrue(row.needsAttention)
        assertEquals(StatusTone.WARNING, row.tone)
    }

    @Test
    fun `N capturing counts capturing boards only`() {
        val status = EspSnifferStatus(
            running = true,
            boards = listOf(board("a", true), board("b", true), board("c", false))
        )
        val row = espRow(status)
        assertEquals("2 capturing", row.statusWord)
        assertTrue(row.running)
        assertEquals(StatusTone.ACTIVE, row.tone)
    }

    @Test
    fun `boards that do not capture show what the first one is doing`() {
        val row = espRow(EspSnifferStatus(boards = listOf(board("a", false, doing = "Not a sniffer board"))))
        assertEquals("0 capturing", row.statusWord)
        assertEquals("Not a sniffer board", row.detail)
    }

    private fun espRow(status: EspSnifferStatus): HealthSensorRow =
        hardwareHealthRows(HardwareState(espSnifferStatus = status), wifiMonitorEnabled = false, espSnifferEnabled = true)
            .single()

    // espBoardRows

    @Test
    fun `board rows keep every field and use the port as key`() {
        val rows = espBoardRows(EspSnifferStatus(boards = listOf(board("/dev/usb/1", true))))
        val row = rows.single()
        assertEquals("esp_board:/dev/usb/1", row.key)
        assertEquals("/dev/usb/1", row.port)
        assertEquals("ESP32-C6", row.chip)
        assertEquals("1.4.0", row.firmware)
        assertEquals(10L, row.recordsReceived)
        assertEquals(1L, row.recordsDropped)
        assertTrue(row.capturing)
    }

    @Test
    fun `duplicate ports still give unique keys`() {
        val rows = espBoardRows(EspSnifferStatus(boards = listOf(board("p", true), board("p", false))))
        assertEquals(2, rows.map { it.key }.toSet().size)
    }

    // Integration with the sensors list

    @Test
    fun `sensor list includes hardware rows only when flags are on and keeps the modem row`() {
        val inputs = HealthSensorInputs(
            detectorHealth = emptyMap<String, DetectorHealthStatus>(),
            bleStatus = SubsystemStatus.Idle,
            wifiStatus = SubsystemStatus.Paused("device idle"),
            locationStatus = SubsystemStatus.Idle,
            cellularStatus = SubsystemStatus.Idle,
            satelliteStatus = SubsystemStatus.Idle,
            gnssMonitorStatus = SubsystemStatus.Idle,
            shannonDiagStatus = SubsystemStatus.Active,
            hardware = HardwareState(wifiMonitorStatus = SubsystemStatus.Active)
        )
        val on = healthSensorRows(
            inputs,
            HealthSensorFeatures(ultrasonic = true, rf = true, shannon = true, oemBuild = true, wifiMonitor = true, espSniffer = true)
        )
        assertTrue(on.any { it.key == WIFI_MONITOR_ROW_KEY })
        assertTrue(on.any { it.key == ESP_SNIFFER_ROW_KEY })
        assertTrue(on.any { it.key == "shannon" })
        assertEquals("Paused", on.first { it.key == "wifi" }.statusWord)

        val off = healthSensorRows(
            inputs,
            HealthSensorFeatures(ultrasonic = true, rf = true, shannon = true, oemBuild = true, wifiMonitor = false, espSniffer = false)
        )
        assertFalse(off.any { it.key == WIFI_MONITOR_ROW_KEY || it.key == ESP_SNIFFER_ROW_KEY })
        assertTrue(off.any { it.key == "shannon" })
    }
}
