package com.flockyou.ui.screens

import com.flockyou.scanner.flipper.FlipperConnectionPreference
import com.flockyou.scanner.flipper.FlipperSettings
import com.flockyou.scanner.flipper.allowsBluetoothAutoConnect
import com.flockyou.scanner.flipper.allowsUsbAutoConnect
import com.flockyou.scanner.probes.ActiveProbeSettings
import com.flockyou.ui.components.mergeFirstSeenOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FlipperUiLogicTest {

    // ---- Startup auto-connect plan ----

    @Test
    fun `integration switched on with default switches tries USB only`() {
        assertEquals(
            listOf(FlipperAutoConnectTransport.USB),
            planFlipperAutoConnect(FlipperSettings(flipperEnabled = true), hasBluetoothPermission = true)
        )
    }

    @Test
    fun `nothing auto-connects while the integration switch is off`() {
        // The default: the switch is off
        assertTrue(planFlipperAutoConnect(FlipperSettings(), hasBluetoothPermission = true).isEmpty())
        val everythingElseOn = FlipperSettings(
            flipperEnabled = false,
            autoConnectUsb = true,
            autoConnectBluetooth = true,
            savedBluetoothAddress = "AA:BB:CC:DD:EE:FF"
        )
        assertTrue(planFlipperAutoConnect(everythingElseOn, hasBluetoothPermission = true).isEmpty())
        assertFalse(everythingElseOn.allowsUsbAutoConnect())
        assertFalse(everythingElseOn.allowsBluetoothAutoConnect())
    }

    @Test
    fun `usb attach follows the switch and the connection preference`() {
        val on = FlipperSettings(flipperEnabled = true, autoConnectUsb = true)
        assertTrue(on.allowsUsbAutoConnect())
        assertFalse(on.copy(autoConnectUsb = false).allowsUsbAutoConnect())
        assertFalse(on.copy(preferredConnection = FlipperConnectionPreference.BLUETOOTH_ONLY).allowsUsbAutoConnect())
        assertTrue(on.copy(preferredConnection = FlipperConnectionPreference.BLUETOOTH_PREFERRED).allowsUsbAutoConnect())
    }

    @Test
    fun `both switches off tries nothing`() {
        val s = FlipperSettings(flipperEnabled = true, autoConnectUsb = false, autoConnectBluetooth = false, savedBluetoothAddress = "AA")
        assertTrue(planFlipperAutoConnect(s, hasBluetoothPermission = true).isEmpty())
    }

    @Test
    fun `bluetooth needs saved address and permission`() {
        val base = FlipperSettings(flipperEnabled = true, autoConnectUsb = false, autoConnectBluetooth = true)
        assertTrue(planFlipperAutoConnect(base, hasBluetoothPermission = true).isEmpty())
        val withAddress = base.copy(savedBluetoothAddress = "AA:BB:CC:DD:EE:FF")
        assertTrue(planFlipperAutoConnect(withAddress, hasBluetoothPermission = false).isEmpty())
        assertEquals(
            listOf(FlipperAutoConnectTransport.BLUETOOTH),
            planFlipperAutoConnect(withAddress, hasBluetoothPermission = true)
        )
    }

    @Test
    fun `preference orders and excludes transports`() {
        val both = FlipperSettings(
            flipperEnabled = true,
            autoConnectUsb = true,
            autoConnectBluetooth = true,
            savedBluetoothAddress = "AA:BB:CC:DD:EE:FF"
        )
        assertEquals(
            listOf(FlipperAutoConnectTransport.USB, FlipperAutoConnectTransport.BLUETOOTH),
            planFlipperAutoConnect(both.copy(preferredConnection = FlipperConnectionPreference.USB_PREFERRED), true)
        )
        assertEquals(
            listOf(FlipperAutoConnectTransport.BLUETOOTH, FlipperAutoConnectTransport.USB),
            planFlipperAutoConnect(both.copy(preferredConnection = FlipperConnectionPreference.BLUETOOTH_PREFERRED), true)
        )
        assertEquals(
            listOf(FlipperAutoConnectTransport.USB),
            planFlipperAutoConnect(both.copy(preferredConnection = FlipperConnectionPreference.USB_ONLY), true)
        )
        assertEquals(
            listOf(FlipperAutoConnectTransport.BLUETOOTH),
            planFlipperAutoConnect(both.copy(preferredConnection = FlipperConnectionPreference.BLUETOOTH_ONLY), true)
        )
    }

    // ---- Device picker ordering ----

    @Test
    fun `first-seen order is kept when the scanner re-sorts by rssi`() {
        val first = mergeFirstSeenOrder(emptyList(), listOf("A", "B"))
        assertEquals(listOf("A", "B"), first)
        // Scanner now reports B before A (stronger RSSI) and a new device C
        val second = mergeFirstSeenOrder(first, listOf("C", "B", "A"))
        assertEquals(listOf("A", "B", "C"), second)
    }

    @Test
    fun `vanished devices are dropped and duplicates removed`() {
        assertEquals(listOf("B", "C"), mergeFirstSeenOrder(listOf("A", "B"), listOf("C", "B", "C")))
    }

    // ---- Active probe authorisation ----

    @Test
    fun `missing note needs authorisation`() {
        assertTrue(needsProbeReauthorization(ActiveProbeSettings()))
    }

    @Test
    fun `valid authorisation does not need re-authorisation`() {
        val s = ActiveProbeSettings(
            authorizationNote = "Authorised audit",
            authorizationTimestamp = System.currentTimeMillis() - 60_000
        )
        assertFalse(needsProbeReauthorization(s))
    }

    @Test
    fun `expired authorisation with a note still needs re-authorisation`() {
        val s = ActiveProbeSettings(
            authorizationNote = "Authorised audit",
            authorizationTimestamp = System.currentTimeMillis() - 25 * 60 * 60 * 1000L,
            authorizationExpirationMs = 24 * 60 * 60 * 1000L
        )
        assertTrue(needsProbeReauthorization(s))
    }

    // ---- Probe error replies ----

    @Test
    fun `arm gate error gets the arm message`() {
        val text = probeReplyErrorMessage("Tire Kicker", 7, "Active probes not armed")
        assertTrue(text.contains("not armed on the Flipper"))
        assertTrue(text.contains("Arm active probes"))
    }

    @Test
    fun `other probe errors still tell the user how to arm`() {
        val text = probeReplyErrorMessage("Tire Kicker", 6, "Duration must be 10-10000ms")
        assertTrue(text.contains("Duration must be 10-10000ms"))
        assertTrue(text.contains("arm them in Flock Bridge"))
        // "alarm" / "harmonic" must not be mistaken for the arm gate
        assertFalse(probeReplyErrorMessage("X", 3, "alarm harmonic").contains("not armed on the Flipper"))
    }
}
