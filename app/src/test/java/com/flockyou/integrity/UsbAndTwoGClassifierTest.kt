package com.flockyou.integrity

import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.telephony.TwoGLockoutPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbThreatClassifierTest {

    private fun ids(s: UsbSnapshot) = UsbThreatClassifier.classify(s).map { it.id }.toSet()
    private fun severity(s: UsbSnapshot, id: String) = UsbThreatClassifier.classify(s).first { it.id == id }.severity

    @Test
    fun `nothing plugged in and nothing enabled gives no findings`() {
        assertTrue(UsbThreatClassifier.classify(UsbSnapshot()).isEmpty())
    }

    @Test
    fun `plain charger is not a finding even when locked`() {
        // A charger never enumerates the phone: not connected as a USB device at all
        assertTrue(UsbThreatClassifier.classify(UsbSnapshot(deviceLocked = true)).isEmpty())
    }

    @Test
    fun `data function while locked is high`() {
        val s = UsbSnapshot(connectedToHost = true, configured = true, functions = setOf("mtp"), deviceLocked = true)
        assertEquals(setOf("usb:data_while_locked"), ids(s))
        assertEquals(ThreatLevel.HIGH, severity(s, "usb:data_while_locked"))
    }

    @Test
    fun `data function while unlocked is low and not alert worthy`() {
        val s = UsbSnapshot(connectedToHost = true, configured = true, functions = setOf("mtp"), dataUnlocked = true)
        assertEquals(setOf("usb:data_connection"), ids(s))
        assertEquals(ThreatLevel.LOW, severity(s, "usb:data_connection"))
        assertTrue(UsbThreatClassifier.alertWorthy(UsbThreatClassifier.classify(s)).isEmpty())
    }

    @Test
    fun `enumerated by a host while locked without data is low and does not alert`() {
        val s = UsbSnapshot(connectedToHost = true, configured = true, deviceLocked = true)
        assertEquals(setOf("usb:host_while_locked"), ids(s))
        assertEquals(ThreatLevel.LOW, severity(s, "usb:host_while_locked"))
        assertTrue(UsbThreatClassifier.alertWorthy(UsbThreatClassifier.classify(s)).isEmpty())
    }

    @Test
    fun `connected but not configured is not a host link`() {
        val s = UsbSnapshot(connectedToHost = true, configured = false, functions = setOf("mtp"), deviceLocked = true)
        assertTrue(ids(s).isEmpty())
    }

    @Test
    fun `adb with a host connected is medium, high when locked, and replaces the standing finding`() {
        val unlocked = UsbSnapshot(
            connectedToHost = true, configured = true, functions = setOf("adb"),
            adbEnabled = true, developerOptionsEnabled = true
        )
        assertTrue("usb:adb_connected" in ids(unlocked))
        assertFalse("usb:adb_enabled" in ids(unlocked))
        assertFalse("usb:developer_options" in ids(unlocked))
        assertEquals(ThreatLevel.MEDIUM, severity(unlocked, "usb:adb_connected"))
        assertEquals(ThreatLevel.HIGH, severity(unlocked.copy(deviceLocked = true), "usb:adb_connected"))
    }

    @Test
    fun `adb enabled with nothing connected is a standing medium finding that does not alert`() {
        val s = UsbSnapshot(adbEnabled = true, developerOptionsEnabled = true)
        assertEquals(setOf("usb:adb_enabled"), ids(s))
        assertEquals(ThreatLevel.MEDIUM, severity(s, "usb:adb_enabled"))
        assertTrue(UsbThreatClassifier.alertWorthy(UsbThreatClassifier.classify(s)).isEmpty())
    }

    @Test
    fun `developer options alone are low`() {
        val s = UsbSnapshot(developerOptionsEnabled = true)
        assertEquals(setOf("usb:developer_options"), ids(s))
        assertEquals(ThreatLevel.LOW, severity(s, "usb:developer_options"))
    }

    @Test
    fun `wireless debugging is reported`() {
        assertTrue("usb:wireless_adb" in ids(UsbSnapshot(wirelessAdbEnabled = true, developerOptionsEnabled = true)))
    }

    @Test
    fun `android auto head unit is informational and never a data or adb finding`() {
        val s = UsbSnapshot(
            connectedToHost = true, configured = true, functions = setOf("accessory"),
            dataUnlocked = true, adbEnabled = true
        )
        val found = ids(s)
        assertTrue("usb:accessory" in found)
        assertFalse("usb:data_connection" in found)
        assertFalse("usb:adb_connected" in found)
        assertEquals(ThreatLevel.INFO, severity(s, "usb:accessory"))
        // ADB is still on, so the standing finding remains
        assertTrue("usb:adb_enabled" in found)
    }

    @Test
    fun `accessory attaching while locked is medium`() {
        val s = UsbSnapshot(accessoryAttached = true, deviceLocked = true)
        assertEquals(ThreatLevel.MEDIUM, severity(s, "usb:accessory_while_locked"))
    }

    @Test
    fun `hid device is medium, high when locked, and alert worthy`() {
        val keyboard = AttachedUsbDevice("Totally A Keyboard", 0x1234, 0xABCD, setOf(UsbThreatClassifier.USB_CLASS_HID))
        val s = UsbSnapshot(attachedDevices = listOf(keyboard))
        assertEquals(setOf("usb:hid:1234:abcd"), ids(s))
        assertEquals(ThreatLevel.MEDIUM, severity(s, "usb:hid:1234:abcd"))
        assertEquals(ThreatLevel.HIGH, severity(s.copy(deviceLocked = true), "usb:hid:1234:abcd"))
        assertEquals(1, UsbThreatClassifier.alertWorthy(UsbThreatClassifier.classify(s)).size)
    }

    @Test
    fun `mass storage is low and a composite device yields both findings`() {
        val stick = AttachedUsbDevice("Stick", 1, 2, setOf(UsbThreatClassifier.USB_CLASS_MASS_STORAGE))
        assertEquals(ThreatLevel.LOW, severity(UsbSnapshot(attachedDevices = listOf(stick)), "usb:storage:0001:0002"))

        val combo = stick.copy(interfaceClasses = setOf(UsbThreatClassifier.USB_CLASS_HID, UsbThreatClassifier.USB_CLASS_MASS_STORAGE))
        assertEquals(setOf("usb:hid:0001:0002", "usb:storage:0001:0002"), ids(UsbSnapshot(attachedDevices = listOf(combo))))
    }

    @Test
    fun `other peripherals such as audio or serial adapters are not findings`() {
        val audio = AttachedUsbDevice("Headset", 1, 2, setOf(1))
        val serial = AttachedUsbDevice("Serial", 3, 4, setOf(2, 10, 255))
        assertTrue(UsbThreatClassifier.classify(UsbSnapshot(attachedDevices = listOf(audio, serial))).isEmpty())
    }
}

class TwoGExposureClassifierTest {

    private val lteAndNr = (1L shl 12) or (1L shl 19)
    private val with2g = lteAndNr or TwoGLockoutPolicy.MASK_2G

    @Test
    fun `no telephony means nothing to report`() {
        val result = TwoGExposureClassifier.assess(TwoGState(hasTelephony = false, sdkInt = 34))
        assertEquals(TwoGStatus.NO_TELEPHONY, result.status)
        assertTrue(result.findings.isEmpty())
    }

    @Test
    fun `privileged read with 2G allowed is a medium finding`() {
        val result = TwoGExposureClassifier.assess(
            TwoGState(hasTelephony = true, sdkInt = 34, enable2gMask = with2g, supportedMask = with2g, campedOn2g = false)
        )
        assertEquals(TwoGStatus.ALLOWED, result.status)
        assertEquals(listOf("2g:allowed"), result.findings.map { it.id })
        assertEquals(ThreatLevel.MEDIUM, result.findings.single().severity)
        assertEquals(SettingsTarget.MOBILE_NETWORK, result.findings.single().settingsTarget)
    }

    @Test
    fun `any single 2G technology in the mask counts as allowed`() {
        val result = TwoGExposureClassifier.assess(
            TwoGState(hasTelephony = true, sdkInt = 34, enable2gMask = lteAndNr or TwoGLockoutPolicy.BIT_GSM)
        )
        assertEquals(TwoGStatus.ALLOWED, result.status)
    }

    @Test
    fun `privileged read with 2G disabled is clean`() {
        val result = TwoGExposureClassifier.assess(
            TwoGState(hasTelephony = true, sdkInt = 34, enable2gMask = lteAndNr, supportedMask = with2g, campedOn2g = false)
        )
        assertEquals(TwoGStatus.DISABLED, result.status)
        assertTrue(result.findings.isEmpty())
    }

    @Test
    fun `modem without 2G is clean whatever the mask says`() {
        val result = TwoGExposureClassifier.assess(
            TwoGState(hasTelephony = true, sdkInt = 34, enable2gMask = with2g, supportedMask = lteAndNr)
        )
        assertEquals(TwoGStatus.NOT_SUPPORTED, result.status)
        assertTrue(result.findings.isEmpty())
    }

    @Test
    fun `unknown supported mask of zero does not hide an allowed setting`() {
        val result = TwoGExposureClassifier.assess(
            TwoGState(hasTelephony = true, sdkInt = 34, enable2gMask = with2g, supportedMask = 0L)
        )
        assertEquals(TwoGStatus.ALLOWED, result.status)
    }

    @Test
    fun `sideload on android 12 or later asks the user to check the toggle`() {
        val result = TwoGExposureClassifier.assess(TwoGState(hasTelephony = true, sdkInt = 31, campedOn2g = false))
        assertEquals(TwoGStatus.UNKNOWN, result.status)
        assertEquals(listOf("2g:unverified"), result.findings.map { it.id })
        assertEquals(ThreatLevel.LOW, result.findings.single().severity)
    }

    @Test
    fun `sideload before android 12 says there is no toggle`() {
        val result = TwoGExposureClassifier.assess(TwoGState(hasTelephony = true, sdkInt = 30))
        assertEquals(listOf("2g:no_toggle"), result.findings.map { it.id })
    }

    @Test
    fun `camped on 2G is high in addition to the setting finding`() {
        val sideload = TwoGExposureClassifier.assess(TwoGState(hasTelephony = true, sdkInt = 34, campedOn2g = true))
        assertEquals(listOf("2g:camped", "2g:unverified"), sideload.findings.map { it.id })
        assertEquals(ThreatLevel.HIGH, sideload.findings.first().severity)

        val privileged = TwoGExposureClassifier.assess(
            TwoGState(hasTelephony = true, sdkInt = 34, enable2gMask = with2g, campedOn2g = true)
        )
        assertEquals(listOf("2g:camped", "2g:allowed"), privileged.findings.map { it.id })
    }

    @Test
    fun `unknown camping state does not raise the camped finding`() {
        val result = TwoGExposureClassifier.assess(TwoGState(hasTelephony = true, sdkInt = 34, campedOn2g = null))
        assertFalse(result.findings.any { it.id == "2g:camped" })
    }
}
