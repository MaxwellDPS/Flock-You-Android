package com.flockyou.ui.screens

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.remoteid.RemoteIdSnapshot
import com.flockyou.ui.components.detectionIdentityFields
import com.flockyou.ui.components.flattenRawFields
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

class DetectionRawTechnicalFieldsTest {

    /** Manifest 3g rows (plus the 3d OUI vendor row). */
    private val manifestKeys = listOf(
        "Detection ID",
        "Protocol",
        "Method",
        "Device type",
        "Threat level",
        "Threat score",
        "RSSI",
        "Signal category",
        "Signal strength (stored)",
        "First seen (Unix)",
        "First seen",
        "Last seen (Unix)",
        "Last seen",
        "Seen count",
        "Is active",
        "Service UUIDs",
        "Matched patterns",
        "Raw coordinates",
        "Detection source",
        "OUI vendor"
    )

    private fun detection(
        rawData: String? = null,
        mac: String? = null,
        uuids: String? = null,
        patterns: String? = null,
        lat: Double? = null,
        lon: Double? = null,
        rssi: Int = -55
    ) = Detection(
        id = "id-42",
        timestamp = 1_700_000_000_000L,
        lastSeenTimestamp = 1_700_000_500_000L,
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = DeviceType.AIRTAG,
        deviceName = "Tag",
        macAddress = mac,
        rssi = rssi,
        signalStrength = SignalStrength.GOOD,
        latitude = lat,
        longitude = lon,
        threatLevel = ThreatLevel.MEDIUM,
        threatScore = 55,
        manufacturer = "Apple",
        serviceUuids = uuids,
        matchedPatterns = patterns,
        rawData = rawData,
        seenCount = 3,
        detectionSource = DetectionSource.NATIVE_BLE
    )

    @Test
    fun `every manifest 3g key is present even when columns are empty`() {
        for (d in listOf(detection(), detection(mac = "AA:BB:CC:DD:EE:FF", uuids = "fd44", patterns = "[\"a\",\"b\"]", lat = 1.0, lon = 2.0))) {
            val keys = detectionRawTechnicalFields(d, ouiVendor = null).map { it.key }
            val missing = manifestKeys.filterNot { it in keys }
            assertTrue("Missing rows: $missing", missing.isEmpty())
        }
    }

    @Test
    fun `values are the raw column values`() {
        val d = detection(mac = "AA:BB:CC:DD:EE:FF", uuids = "fd44", patterns = "[\"a\",\"b\"]", lat = 47.123456789, lon = -122.5, rssi = 0)
        val rows = detectionRawTechnicalFields(d, ouiVendor = "Apple, Inc.").associate { it.key to it.value }
        assertEquals("id-42", rows["Detection ID"])
        assertEquals("BLUETOOTH_LE", rows["Protocol"])
        assertEquals("BLE_DEVICE_NAME", rows["Method"])
        assertEquals("AIRTAG", rows["Device type"])
        assertEquals("MEDIUM", rows["Threat level"])
        assertEquals("55/100", rows["Threat score"])
        // Filler RSSI values are shown as stored
        assertEquals("0 dBm", rows["RSSI"])
        assertEquals("GOOD", rows["Signal strength (stored)"])
        assertEquals("1700000000000", rows["First seen (Unix)"])
        assertEquals("1700000500000", rows["Last seen (Unix)"])
        assertEquals("3", rows["Seen count"])
        assertEquals("true", rows["Is active"])
        assertEquals("fd44", rows["Service UUIDs"])
        assertEquals("a\nb", rows["Matched patterns"])
        assertEquals("lat=47.123456789, lng=-122.5", rows["Raw coordinates"])
        assertEquals("NATIVE_BLE", rows["Detection source"])
        assertEquals("Apple, Inc.", rows["OUI vendor"])
    }

    @Test
    fun `nothing is filtered`() {
        val d = detection(mac = "AA:BB:CC:DD:EE:FF")
        val rows = detectionRawTechnicalFields(d, ouiVendor = null)
        // Every identity field is appended
        detectionIdentityFields(d).forEach { field ->
            assertTrue("Identity field ${field.label} missing", rows.any { it.key == field.label && it.value == field.value })
        }
        // Empty columns still get a row
        val empty = detectionRawTechnicalFields(detection(), ouiVendor = null).associate { it.key to it.value }
        assertEquals(RAW_NULL, empty["Service UUIDs"])
        assertEquals(RAW_NULL, empty["Matched patterns"])
        assertEquals(RAW_NULL, empty["Raw coordinates"])
        assertFalse(empty["OUI vendor"].isNullOrBlank())

        // The "All detection fields" fallback covers every Detection column
        val flattened = flattenRawFields(detection()).map { it.key }.toSet()
        val columns = Detection::class.java.declaredFields
            .filter { !it.isSynthetic && !Modifier.isStatic(it.modifiers) }
            .map { it.name }
        val missing = columns.filterNot { it in flattened }
        assertTrue("Columns missing from the raw fields fallback: $missing", missing.isEmpty())
    }

    @Test
    fun `hex frame is skipped for Remote ID JSON`() {
        val remoteId = detection(rawData = RemoteIdSnapshot(uasId = "1581F5FKD229400B").toRawData())
        assertFalse(detectionShowsRawHex(remoteId))
        assertTrue(detectionRawHexLines(remoteId).isEmpty())

        val hex = detection(rawData = "02011A0AFF4C00")
        assertTrue(detectionShowsRawHex(hex))
        assertEquals("02 01 1A 0A FF 4C 00", detectionRawHexLines(hex).single().hex)

        assertFalse(detectionShowsRawHex(detection(rawData = null)))
        assertFalse(detectionShowsRawHex(detection(rawData = "  ")))
    }

    @Test
    fun `undecodable Remote ID payload is still shown verbatim`() {
        val broken = detection(rawData = "${RemoteIdSnapshot.RAW_DATA_PREFIX}{not json")
        assertTrue(detectionShowsRawHex(broken))
        assertTrue(detectionRawHexLines(broken).single().isRaw)
    }
}
