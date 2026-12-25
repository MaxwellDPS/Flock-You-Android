package com.flockyou.scanner.flipper

import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/** Flipper client audit fixes: UUID byte order, frame resync, WIPS mapping, IR signal, result gating. */
class FlipperAuditFixesTest {

    private fun header(version: Int, type: Int, length: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            .put(version.toByte()).put(type.toByte()).putShort(length.toShort()).array()

    /** The 16 bytes of [uuid] as they appear in an advertisement: least significant byte first. */
    private fun onAir(uuid: String): ByteArray {
        val u = UUID.fromString(uuid)
        return ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(u.leastSignificantBits).putLong(u.mostSignificantBits).array()
    }

    // ---- 128-bit service UUIDs ----

    @Test
    fun `advertised 128-bit uuid is printed in canonical order`() {
        // Flipper serial service; on air it starts 00 00 fe 60 cc 7a ... (serial_service_uuid.inc)
        val wire = onAir("8fe5b3d5-2e7f-4a98-2a48-7acc60fe0000")
        assertEquals(0x00.toByte(), wire[0])
        assertEquals(0x60.toByte(), wire[3])
        assertEquals(0x8f.toByte(), wire[15])
        assertEquals("8fe5b3d5-2e7f-4a98-2a48-7acc60fe0000", FlipperProtocol.formatUuid(wire))
    }

    @Test
    fun `ble scan result carries service uuids in canonical order`() {
        val uuid = "0000fd5a-0000-1000-8000-00805f9b34fb"
        val payload = ByteBuffer.allocate(5 + 141).order(ByteOrder.LITTLE_ENDIAN)
        payload.putInt(1).put(1)                       // timestamp, one device
        payload.put(ByteArray(6) { 0x11 })             // mac
        payload.put(ByteArray(32))                     // name
        payload.put((-60).toByte()).put(1).put(1)      // rssi, address type, connectable
        payload.put(1)                                 // uuid count
        payload.put(onAir(uuid)).put(ByteArray(48))    // 4 uuid slots
        payload.putShort(0x004C).put(0).put(ByteArray(32))
        val frame = header(FlipperProtocol.VERSION, FlipperProtocol.MSG_BLE_SCAN_RESULT, payload.capacity()) +
            payload.array()
        val parsed = FlipperProtocol.parseMessage(frame) as FlipperMessage.BleScanResult
        assertEquals(listOf(uuid), parsed.result.devices.single().serviceUuids)
    }

    // ---- Frame resync ----

    @Test
    fun `header with an unknown type byte is not a frame`() {
        // 0x01 followed by a byte that is no message type: must resync, not wait for 504 bytes
        assertEquals(-1, FlipperProtocol.getExpectedMessageSize(header(1, 0x19, 500)))
        assertEquals(-1, FlipperProtocol.getExpectedMessageSize(header(1, 0x30, 4)))
        assertEquals(-1, FlipperProtocol.getExpectedMessageSize(header(1, 0x4F, 0)))
        assertEquals(4, FlipperProtocol.getExpectedMessageSize(header(1, 0x43, 0)))
        assertEquals(-1, FlipperProtocol.getExpectedMessageSize(header(1, 0xFE, 0)))
        assertFalse(FlipperProtocol.hasCompleteMessage(header(1, 0x19, 0)))
    }

    @Test
    fun `every protocol message type is still accepted`() {
        val types = (0x00..0x18) + (0x20..0x27) + (0x40..0x48) + listOf(0xFF)
        for (type in types) {
            assertEquals("type $type", 4 + 7, FlipperProtocol.getExpectedMessageSize(header(1, type, 7)))
        }
        assertTrue(FlipperProtocol.hasCompleteMessage(header(1, FlipperProtocol.MSG_HEARTBEAT, 0)))
    }

    // ---- WIPS alert mapping ----

    @Test
    fun `only a deauth alert becomes a deauth event`() {
        for (type in WipsAlertType.values()) {
            val event = type.toWipsEventType()
            if (type == WipsAlertType.DEAUTH_ATTACK) {
                assertEquals(FlipperWipsEventType.DEAUTH_DETECTED, event)
            } else {
                assertNotEquals("$type", FlipperWipsEventType.DEAUTH_DETECTED, event)
            }
        }
        assertEquals(FlipperWipsEventType.UNKNOWN_ANOMALY, WipsAlertType.fromByte(0x7F).toWipsEventType())
        assertEquals(FlipperWipsEventType.BEACON_FLOOD, WipsAlertType.BEACON_FLOOD.toWipsEventType())
    }

    @Test
    fun `unknown wips alert is stored as a signal anomaly, not an attack`() {
        val detection = FlipperDetectionAdapter().wipsEventToDetection(
            FlipperWipsEvent(
                type = FlipperWipsEventType.UNKNOWN_ANOMALY,
                ssid = "x", bssid = "AA:BB:CC:DD:EE:FF", description = "", severity = WipsSeverity.LOW
            ),
            null, null
        )
        assertEquals(DetectionMethod.WIFI_SIGNAL_ANOMALY, detection.detectionMethod)
    }

    // ---- IR has no RSSI ----

    @Test
    fun `ir detection reports unknown signal strength`() {
        val detection = FlipperDetectionAdapter().irDetectionToDetection(
            FlipperIrDetection(0L, 1, "NEC", 0x10, 0x20, false, 0),
            timestamp = 1L, latitude = null, longitude = null
        )
        assertEquals(SignalStrength.UNKNOWN, detection.signalStrength)
        assertEquals(0, detection.rssi)
    }

    // ---- Per-type result gating ----

    @Test
    fun `results of a switched-off scan type are not stored`() {
        val allOff = FlipperSettings(
            enableWifiScanning = false, enableSubGhzScanning = false,
            enableBleScanning = false, enableIrScanning = false, enableNfcScanning = false
        )
        for (type in FlipperScanType.values()) {
            assertFalse("$type", flipperScanResultsAccepted(type, allOff, paused = false))
        }
        val onlyNfc = allOff.copy(enableNfcScanning = true)
        for (type in FlipperScanType.values()) {
            assertEquals("$type", type == FlipperScanType.NFC, flipperScanResultsAccepted(type, onlyNfc, paused = false))
        }
    }

    @Test
    fun `every scan type is kept by default, as the infrared and nfc results always were`() {
        for (type in FlipperScanType.values()) {
            assertTrue("$type", flipperScanResultsAccepted(type, FlipperSettings(), paused = false))
        }
    }

    @Test
    fun `pausing drops scan results and wips events`() {
        for (type in FlipperScanType.values()) {
            assertFalse("$type", flipperScanResultsAccepted(type, FlipperSettings(), paused = true))
        }
        for (type in FlipperWipsEventType.values()) {
            assertFalse("$type", flipperWipsEventAccepted(type, FlipperSettings(), paused = true))
        }
    }

    @Test
    fun `wips events follow their switch, and types without one stay on`() {
        val settings = FlipperSettings(wipsDeauthDetection = false)
        assertFalse(flipperWipsEventAccepted(FlipperWipsEventType.DEAUTH_DETECTED, settings, paused = false))
        // No firmware raises it today; it is kept if one ever does
        assertTrue(flipperWipsEventAccepted(FlipperWipsEventType.ROGUE_AP, settings, paused = false))
        assertTrue(flipperWipsEventAccepted(FlipperWipsEventType.UNKNOWN_ANOMALY, settings, paused = false))
        val off = FlipperSettings(wipsEnabled = false)
        for (type in FlipperWipsEventType.values()) {
            assertFalse("$type", flipperWipsEventAccepted(type, off, paused = false))
        }
    }

    // ---- Alerts ----

    @Test
    fun `alert sound and vibration by level`() {
        assertEquals(FlipperAlertSound.SYSTEM_ALARM, flipperSoundFor(ThreatLevel.CRITICAL))
        assertEquals(FlipperAlertSound.SYSTEM_DEFAULT, flipperSoundFor(ThreatLevel.HIGH))
        assertEquals(FlipperAlertSound.SYSTEM_NOTIFICATION, flipperSoundFor(ThreatLevel.MEDIUM))
        assertEquals(FlipperAlertSound.SILENT, flipperSoundFor(ThreatLevel.LOW))
        assertEquals(FlipperAlertSound.SILENT, flipperSoundFor(ThreatLevel.INFO))
        val vibrates = ThreatLevel.values().filter { flipperHapticFor(it) }.toSet()
        assertEquals(setOf(ThreatLevel.CRITICAL, ThreatLevel.HIGH, ThreatLevel.MEDIUM), vibrates)
    }
}
