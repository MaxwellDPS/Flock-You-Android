package com.flockyou.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanningStatusTextTest {

    @Test
    fun `sniffer boards are named only while one is capturing`() {
        val on = SubsystemStatus.Active
        assertEquals("Detections: 0", ScanningStatusText.build(0, on, on, monitorCapturing = false, snifferBoards = 0))
        assertEquals("Detections: 0 | USB sniffer board on", ScanningStatusText.build(0, on, on, false, snifferBoards = 1))
        assertEquals("Detections: 0 | 2 USB sniffer boards on", ScanningStatusText.build(0, on, on, false, snifferBoards = 2))
    }

    private val idle = SubsystemStatus.Idle
    private val active = SubsystemStatus.Active

    @Test
    fun `plain status is unchanged when monitor mode is not capturing`() {
        assertEquals("Detections: 3", ScanningStatusText.build(3, active, active, monitorCapturing = false))
    }

    @Test
    fun `monitor notice comes first while capture is streaming`() {
        assertEquals(
            "Monitor mode on: WiFi connection paused | Detections: 3",
            ScanningStatusText.build(3, active, active, monitorCapturing = true)
        )
    }

    @Test
    fun `subsystem problems keep their existing wording`() {
        assertEquals(
            "Detections: 0 | BLE: Error 2 | WiFi: Paused (device idle)",
            ScanningStatusText.build(0, SubsystemStatus.Error(2, "x"), SubsystemStatus.Paused("idle"), false)
        )
        assertEquals(
            "Detections: 0 | BLE: No permission | WiFi: Disabled",
            ScanningStatusText.build(0, SubsystemStatus.PermissionDenied("p"), SubsystemStatus.Disabled, false)
        )
        assertEquals(
            "Detections: 1 | BLE: Disabled | WiFi: Error",
            ScanningStatusText.build(1, SubsystemStatus.Disabled, SubsystemStatus.Error(-3, "x"), false)
        )
    }

    @Test
    fun `capturing only when the status is active and the radio is owned`() {
        assertTrue(ScanningStatusText.monitorCapturing(active, ownsRadio = true))
    }

    @Test
    fun `setting on but capture not running shows nothing`() {
        // Connecting, or switched on while scanning is stopped
        assertFalse(ScanningStatusText.monitorCapturing(idle, ownsRadio = false))
        // No daemon on this image, access denied, unsupported chip
        assertFalse(ScanningStatusText.monitorCapturing(SubsystemStatus.Error(-1, "not available"), ownsRadio = false))
        // Reconnecting after a fault
        assertFalse(ScanningStatusText.monitorCapturing(SubsystemStatus.Error(-4, "reconnecting"), ownsRadio = false))
        // The two signals disagree for a moment during a transition: say nothing
        assertFalse(ScanningStatusText.monitorCapturing(active, ownsRadio = false))
        assertFalse(ScanningStatusText.monitorCapturing(idle, ownsRadio = true))
    }

    @Test
    fun `active confirm notice leads for as long as the gate is open`() {
        assertEquals(
            "Active confirm on: this phone can send a WiFi frame | Detections: 3",
            ScanningStatusText.build(3, active, active, monitorCapturing = false, activeConfirmOn = true)
        )
        assertEquals(
            "Active confirm on: this phone can send a WiFi frame | Monitor mode on: WiFi connection paused | Detections: 3",
            ScanningStatusText.build(3, active, active, monitorCapturing = true, activeConfirmOn = true)
        )
        // Off by default
        assertEquals("Detections: 3", ScanningStatusText.build(3, active, active, monitorCapturing = false))
    }

    @Test
    fun `battery saver notice comes before the counts and is off by default`() {
        assertEquals(
            "Battery saver on: location can pause with the screen off | Detections: 3",
            ScanningStatusText.build(3, active, active, monitorCapturing = false, batterySaverOn = true)
        )
        assertEquals("Detections: 3", ScanningStatusText.build(3, active, active, monitorCapturing = false))
    }

    @Test
    fun `a refused platform scan is not an error while capture holds the chip`() {
        val failed = SubsystemStatus.Error(-3, "scan failed")
        assertEquals(
            ScanningStatusText.MONITOR_MODE_NOTICE + " | Detections: 3",
            ScanningStatusText.build(3, SubsystemStatus.Active, failed, monitorCapturing = true)
        )
        assertEquals(
            "Detections: 3 | WiFi: Error",
            ScanningStatusText.build(3, SubsystemStatus.Active, failed, monitorCapturing = false)
        )
    }
}
