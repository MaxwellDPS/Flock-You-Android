package com.flockyou.ui.screens

import com.flockyou.ai.EnrichedDetectorData
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.components.DetectionField
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectionEvidenceTest {

    private fun detection(
        protocol: DetectionProtocol,
        method: DetectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        type: DeviceType = DeviceType.UNKNOWN_SURVEILLANCE,
        rssi: Int = -61,
        strength: SignalStrength = SignalStrength.GOOD,
        mac: String? = null,
        ssid: String? = null,
        name: String? = null,
        manufacturer: String? = null,
        serviceUuids: String? = null,
        rawData: String? = null
    ) = Detection(
        protocol = protocol,
        detectionMethod = method,
        deviceType = type,
        deviceName = name,
        macAddress = mac,
        ssid = ssid,
        rssi = rssi,
        signalStrength = strength,
        threatLevel = ThreatLevel.HIGH,
        manufacturer = manufacturer,
        serviceUuids = serviceUuids,
        rawData = rawData
    )

    private fun List<DetectionField>.value(label: String): String? = firstOrNull { it.label == label }?.value

    @Test
    fun `cellular facts come from the raw context`() {
        val facts = detectionEvidenceFacts(
            detection(
                protocol = DetectionProtocol.CELLULAR,
                method = DetectionMethod.CELL_ENCRYPTION_DOWNGRADE,
                type = DeviceType.STINGRAY_IMSI,
                manufacturer = "Cell: 48211",
                rawData = "Anomaly: ENCRYPTION_DOWNGRADE\nMCC-MNC: 310-260\nCell ID: 48211\nNetwork: GSM\n" +
                    "Previous Network: NR\nSignal: -61 dBm\nPrevious Signal: -88 dBm (delta: +27)\nLAC: 7731"
            ),
            null
        )
        assertEquals("2G · GSM", facts.value(EvidenceLabels.NETWORK))
        assertEquals("310-260", facts.value(EvidenceLabels.MCC_MNC))
        assertEquals("48211 / 7731", facts.value(EvidenceLabels.CELL_LAC))
        assertEquals("-61 dBm", facts.value(EvidenceLabels.SIGNAL))
        assertEquals("5G · NR · -88 dBm", facts.value(EvidenceLabels.PREVIOUS))
        // The cell id is not listed twice
        assertNull(facts.value("Cell ID"))
    }

    @Test
    fun `cellular row without raw context still has its cell id and signal`() {
        val facts = detectionEvidenceFacts(
            detection(protocol = DetectionProtocol.CELLULAR, manufacturer = "Cell: 1234"),
            null
        )
        assertEquals("1234", facts.value("Cell ID"))
        assertEquals("-61 dBm", facts.value(EvidenceLabels.SIGNAL))
    }

    @Test
    fun `ble facts include name, address kind, manufacturer, signal and uuid count`() {
        val facts = detectionEvidenceFacts(
            detection(
                protocol = DetectionProtocol.BLUETOOTH_LE,
                mac = "DA:11:22:33:44:55",
                name = "Axon Body 3",
                manufacturer = "Axon",
                serviceUuids = "0000180a-0000-1000-8000-00805f9b34fb, 00003100-0000-1000-8000-00805f9b34fb"
            ),
            null
        )
        assertEquals("Axon Body 3", facts.value(EvidenceLabels.NAME))
        assertEquals("DA:11:22:33:44:55 (random)", facts.value(EvidenceLabels.ADDRESS))
        assertEquals("Axon", facts.value(EvidenceLabels.MANUFACTURER))
        assertEquals("-61 dBm", facts.value(EvidenceLabels.SIGNAL))
        assertEquals("2", facts.value(EvidenceLabels.SERVICE_UUIDS))
        assertNull(facts.value("MAC address"))
    }

    @Test
    fun `public ble address is marked public`() {
        val facts = detectionEvidenceFacts(
            detection(protocol = DetectionProtocol.BLUETOOTH_LE, mac = "00:11:22:33:44:55"),
            null
        )
        assertEquals("00:11:22:33:44:55 (public)", facts.value(EvidenceLabels.ADDRESS))
    }

    @Test
    fun `wifi facts use the enriched channel and vendor`() {
        val enriched = EnrichedDetectorData.WifiSsidMatch(
            ssid = "Flock-ABC123",
            bssid = "B4:1E:52:00:00:01",
            channel = 6,
            frequencyMhz = 2437,
            capabilities = "[WPA2-PSK-CCMP][ESS]",
            rssiDbm = -61,
            isHidden = false,
            ouiVendor = "Flock Group",
            nearbyApCount = 12,
            matchedPatternDescription = "Flock Safety SSID",
            detectionMethodName = "SSID_PATTERN",
            patternManufacturer = "Flock Safety",
            frequencyBand = "2.4 GHz"
        )
        val facts = detectionEvidenceFacts(
            detection(
                protocol = DetectionProtocol.WIFI,
                method = DetectionMethod.SSID_PATTERN,
                type = DeviceType.FLOCK_SAFETY_CAMERA,
                mac = "B4:1E:52:00:00:01",
                ssid = "Flock-ABC123",
                manufacturer = "Flock Safety"
            ),
            enriched
        )
        assertEquals("Flock-ABC123", facts.value(EvidenceLabels.SSID))
        assertEquals("B4:1E:52:00:00:01", facts.value(EvidenceLabels.BSSID))
        assertEquals("6 · 2.4 GHz", facts.value(EvidenceLabels.CHANNEL))
        assertEquals("-61 dBm", facts.value(EvidenceLabels.SIGNAL))
        assertEquals("Flock Group", facts.value(EvidenceLabels.VENDOR))
        assertNull(facts.value("MAC address"))
        assertNull(facts.value(EvidenceLabels.MANUFACTURER))
    }

    @Test
    fun `gnss signal is shown in dB-Hz`() {
        val facts = detectionEvidenceFacts(
            detection(protocol = DetectionProtocol.GNSS, rssi = 38, strength = SignalStrength.MEDIUM),
            null
        )
        assertEquals("38 dB-Hz", facts.value(EvidenceLabels.SIGNAL))
    }

    @Test
    fun `unknown values are omitted, never shown as Unknown or blank`() {
        val facts = detectionEvidenceFacts(
            detection(
                protocol = DetectionProtocol.BLUETOOTH_LE,
                rssi = 0,
                strength = SignalStrength.UNKNOWN,
                name = "Unknown",
                manufacturer = " "
            ),
            null
        )
        assertNull(facts.value(EvidenceLabels.SIGNAL))
        assertNull(facts.value(EvidenceLabels.NAME))
        assertNull(facts.value(EvidenceLabels.MANUFACTURER))
        facts.forEach {
            assertTrue(it.value.isNotBlank())
            assertFalse(it.value.equals("unknown", ignoreCase = true))
        }
    }

    @Test
    fun `minimal detection of every protocol does not crash and has unique labels`() {
        DetectionProtocol.entries.forEach { protocol ->
            val facts = detectionEvidenceFacts(
                Detection(
                    protocol = protocol,
                    detectionMethod = DetectionMethod.BEHAVIOR_ANALYSIS,
                    deviceType = DeviceType.UNKNOWN_SURVEILLANCE,
                    rssi = 0,
                    signalStrength = SignalStrength.UNKNOWN,
                    threatLevel = ThreatLevel.INFO
                ),
                null
            )
            assertEquals(facts.size, facts.map { it.label }.toSet().size)
        }
    }

    @Test
    fun `raw data parser reads key value lines and skips prose`() {
        val map = rawDataKeyValues("MCC-MNC: 310-260\nno colon here\nA very long sentence that is not a key at all: x")
        assertEquals(mapOf("MCC-MNC" to "310-260"), map)
    }

    @Test
    fun `network generation is recognised`() {
        assertEquals("5G", networkGeneration("NR"))
        assertEquals("4G", networkGeneration("LTE"))
        assertEquals("3G", networkGeneration("HSPA"))
        assertEquals("2G", networkGeneration("GSM"))
        assertNull(networkGeneration("IWLAN"))
    }
}
