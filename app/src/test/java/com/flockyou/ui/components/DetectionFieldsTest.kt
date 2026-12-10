package com.flockyou.ui.components

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectionFieldsTest {

    private fun detection(
        protocol: DetectionProtocol,
        type: DeviceType = DeviceType.STINGRAY_IMSI,
        method: DetectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        mac: String? = null,
        ssid: String? = null,
        name: String? = null,
        manufacturer: String? = null,
        firmware: String? = null,
        source: DetectionSource = DetectionSource.UNKNOWN
    ) = Detection(
        protocol = protocol,
        detectionMethod = method,
        deviceType = type,
        deviceName = name,
        macAddress = mac,
        ssid = ssid,
        rssi = -70,
        signalStrength = SignalStrength.WEAK,
        threatLevel = ThreatLevel.HIGH,
        manufacturer = manufacturer,
        firmwareVersion = firmware,
        detectionSource = source
    )

    /** Shape of the test-drive row: anomaly UUID in macAddress, "Cell: <id>" in manufacturer. */
    private val cellular = detection(
        protocol = DetectionProtocol.CELLULAR,
        mac = "0a1b2c3d-1111-4222-8333-444455556666",
        manufacturer = "Cell: 1234567890",
        name = "IMSI disclosure"
    )

    @Test
    fun `cellular row has a cell id and no MAC address`() {
        val fields = detectionIdentityFields(cellular)
        assertTrue(fields.none { it.label.contains("MAC", ignoreCase = true) })
        assertTrue(fields.none { it.value.contains("0a1b2c3d") })
        assertEquals("1234567890", fields.single { it.label == "Cell ID" }.value)
        assertEquals("1234567890", cellular.cellId())
    }

    @Test
    fun `cellular title shows the cell id and never a question mark`() {
        assertEquals("Cell ID 1234567890", detectionIdentifierLine(cellular))
        // Cell identity not known: say how it was detected instead of "Cell ?" / "Unknown"
        val unknownCell = cellular.copy(manufacturer = "Cell: Unknown", detectionMethod = DetectionMethod.CELL_ENCRYPTION_DOWNGRADE)
        val line = detectionIdentifierLine(unknownCell)
        assertEquals(DetectionMethod.CELL_ENCRYPTION_DOWNGRADE.displayName, line)
        assertNull(unknownCell.cellId())
        assertTrue(detectionIdentityFields(unknownCell).none { it.label == "Cell ID" })
        // Legacy rows kept the id in firmwareVersion
        assertEquals("Cell ID 77", detectionIdentifierLine(cellular.copy(manufacturer = "LTE", firmwareVersion = "Cell ID: 77")))
        // Modem findings name the reporter
        assertEquals("Shannon Modem SDM", detectionIdentifierLine(cellular.copy(manufacturer = "Shannon Modem SDM")))
    }

    @Test
    fun `no identifier line or field value is ever a placeholder`() {
        val bare = DetectionProtocol.values().map { detection(it, mac = "?", ssid = " ", name = "Unknown", manufacturer = "unknown") }
        bare.forEach { d ->
            val line = detectionIdentifierLine(d)
            assertFalse("${d.protocol}: $line", line.contains("?") || line.equals("Unknown", ignoreCase = true) || line.isBlank())
            assertTrue("${d.protocol}", detectionIdentityFields(d).isEmpty())
        }
    }

    @Test
    fun `empty SSID is not a field`() {
        // Fleet vehicle row in the test drive: OUI match only, SSID line shown empty
        val fleet = detection(DetectionProtocol.WIFI, type = DeviceType.FLEET_VEHICLE, mac = "02:11:22:33:44:55", ssid = "")
        assertEquals(listOf("MAC address"), detectionIdentityFields(fleet).map { it.label })
        assertEquals("02:11:22:33:44:55", detectionIdentifierLine(fleet))
    }

    @Test
    fun `wifi and ble fields are labelled for what they are`() {
        val wifi = detection(DetectionProtocol.WIFI, mac = "02:11:22:33:44:55", ssid = "Car-0000", manufacturer = "Example Corp")
        assertEquals(listOf("MAC address", "SSID", "Manufacturer"), detectionIdentityFields(wifi).map { it.label })
        assertEquals(listOf("MAC address", "SSID"), detectionIdentityFields(wifi).filter { it.primary }.map { it.label })

        val ble = detection(DetectionProtocol.BLUETOOTH_LE, mac = "C0:11:22:33:44:55", name = "Example Tag")
        assertEquals(listOf("MAC address", "Name"), detectionIdentityFields(ble).map { it.label })
    }

    @Test
    fun `satellite fields are network and provider, constants read as words`() {
        val sat = detection(
            DetectionProtocol.SATELLITE, type = DeviceType.SATELLITE_NTN,
            ssid = "GENERIC_NTN", manufacturer = "Unknown", method = DetectionMethod.SAT_UNEXPECTED_CONNECTION
        )
        assertEquals(listOf(DetectionField("Network", "generic NTN")), detectionIdentityFields(sat))
        assertEquals("generic NTN", detectionIdentifierLine(sat))
    }

    @Test
    fun `an internal UUID is never an address on any protocol`() {
        val uuid = "0a1b2c3d-1111-4222-8333-444455556666"
        DetectionProtocol.values().forEach { protocol ->
            val d = detection(protocol, mac = uuid)
            assertTrue("$protocol", detectionIdentityFields(d).none { it.value == uuid })
            assertFalse("$protocol", detectionIdentifierLine(d).contains(uuid))
        }
    }

    @Test
    fun `source is shown only when the detection carries one`() {
        assertNull(detectionSourceLabel(cellular))
        assertEquals(
            DetectionSource.FLIPPER_SUBGHZ.displayName,
            detectionSourceLabel(cellular.copy(detectionSource = DetectionSource.FLIPPER_SUBGHZ))
        )
    }
}
