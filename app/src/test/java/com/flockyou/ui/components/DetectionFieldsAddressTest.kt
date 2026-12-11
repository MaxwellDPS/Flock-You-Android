package com.flockyou.ui.components

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The macAddress column is labelled by what it holds (DetectionAddress), never a key presented as a MAC. */
class DetectionFieldsAddressTest {

    private fun detection(protocol: DetectionProtocol, mac: String?, ssid: String? = null) = Detection(
        protocol = protocol,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = DeviceType.STINGRAY_IMSI,
        macAddress = mac,
        ssid = ssid,
        rssi = -70,
        signalStrength = SignalStrength.WEAK,
        threatLevel = ThreatLevel.HIGH
    )

    private fun field(d: Detection, label: String, includeInternal: Boolean = false) =
        detectionIdentityFields(d, includeInternal).singleOrNull { it.label == label }

    @Test
    fun `BLE hardware address is a MAC address`() {
        val d = detection(DetectionProtocol.BLUETOOTH_LE, "C0:11:22:33:44:55")
        val mac = field(d, "MAC address")!!
        assertEquals("C0:11:22:33:44:55", mac.value)
        assertTrue(mac.monospace && mac.primary)
        assertNull(field(d, "Source key"))
        assertEquals("C0:11:22:33:44:55", detectionIdentifierLine(d))
    }

    @Test
    fun `Wi-Fi flood row key is a source key, not a MAC`() {
        val d = detection(DetectionProtocol.WIFI, "rts-cts-flood:5180")
        val key = field(d, "Source key")!!
        assertEquals("rts-cts-flood:5180", key.value)
        assertTrue(key.monospace && key.primary)
        assertTrue(detectionIdentityFields(d).none { it.label == "MAC address" })
        assertEquals("Source key rts-cts-flood:5180", detectionAddressText(d.macAddress))
    }

    @Test
    fun `RF sniffer board row key is a source key`() {
        val d = detection(DetectionProtocol.RF, "esp-rf-433920000")
        assertEquals("esp-rf-433920000", field(d, "Source key")?.value)
        assertTrue(detectionIdentityFields(d).none { it.label == "MAC address" })
    }

    @Test
    fun `probe row key is a source key`() {
        val d = detection(DetectionProtocol.WIFI, "probe-for:FLOCK")
        assertEquals("probe-for:FLOCK", field(d, "Source key")?.value)
        assertTrue(detectionIdentityFields(d).none { it.label == "MAC address" })
    }

    @Test
    fun `cellular UUID is hidden by default and an internal id on request`() {
        val uuid = "0a1b2c3d-1111-4222-8333-444455556666"
        val d = detection(DetectionProtocol.CELLULAR, uuid)
        assertTrue(detectionIdentityFields(d).none { it.value == uuid })
        val internal = field(d, "Internal id", includeInternal = true)!!
        assertEquals(uuid, internal.value)
        assertFalse(internal.primary)
        assertTrue(internal.monospace)
        assertNull(detectionAddressText(uuid))
        assertEquals("Internal id $uuid", detectionAddressText(uuid, includeInternal = true))
    }

    @Test
    fun `identifier line never presents a synthetic key as a MAC`() {
        val keys = listOf("rts-cts-flood:5180", "probe-for:FLOCK", "esp-rf-433920000", "RTS-CTS-FLOOD:2412")
        DetectionProtocol.values().forEach { protocol ->
            keys.forEach { key ->
                val d = detection(protocol, key, ssid = "Net")
                val line = detectionIdentifierLine(d)
                assertFalse("$protocol $key: $line", line.contains("MAC", ignoreCase = true))
                if (line.contains(key)) assertTrue("$protocol: $line", line.startsWith("Source key "))
                assertTrue(detectionIdentityFields(d).none { it.label == "MAC address" })
            }
        }
    }

    @Test
    fun `address labels follow the rule`() {
        assertEquals("MAC address", detectionAddressLabel("aa-bb-cc-dd-ee-ff"))
        assertEquals("Source key", detectionAddressLabel("probe-for:X"))
        assertEquals("Internal id", detectionAddressLabel("0a1b2c3d-1111-4222-8333-444455556666"))
        assertEquals("Identifier", detectionAddressLabel("peer-token-7"))
        assertNull(detectionAddressLabel(" "))
    }
}
