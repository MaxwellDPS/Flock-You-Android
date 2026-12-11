package com.flockyou.ui

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionAddress
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.EmergencyAlertActivity.Companion.EXTRA_DETECTION_ID
import com.flockyou.ui.EmergencyAlertActivity.Companion.EXTRA_FIELD_LABELS
import com.flockyou.ui.EmergencyAlertActivity.Companion.EXTRA_MESSAGE
import com.flockyou.ui.EmergencyAlertActivity.Companion.EXTRA_RSSI
import com.flockyou.ui.EmergencyAlertActivity.Companion.EXTRA_THREAT_LEVEL
import com.flockyou.ui.EmergencyAlertActivity.Companion.EXTRA_THREAT_SCORE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmergencyAlertContentTest {

    private val now = 1_765_375_320_000L

    private fun wifiDetection(
        id: String = "3f2b9c1e-7a4d-4e2b-9c11-0d5e6f7a8b9c",
        macAddress: String? = "AA:BB:CC:DD:EE:FF",
        ssid: String? = "UFED-4PC-0192"
    ) = Detection(
        id = id,
        protocol = DetectionProtocol.WIFI,
        detectionMethod = DetectionMethod.SSID_PATTERN,
        deviceType = DeviceType.CELLEBRITE_FORENSICS,
        macAddress = macAddress,
        ssid = ssid,
        rssi = -42,
        signalStrength = SignalStrength.EXCELLENT,
        threatLevel = ThreatLevel.CRITICAL,
        threatScore = 96
    )

    private fun floodDetection() = Detection(
        protocol = DetectionProtocol.WIFI,
        detectionMethod = DetectionMethod.WIFI_CHANNEL_RESERVATION_FLOOD,
        deviceType = DeviceType.RF_JAMMER,
        deviceName = "WiFi channel jamming (channel 1)",
        macAddress = DetectionAddress.FLOOD_ROW_PREFIX + "2412",
        rssi = -55,
        signalStrength = SignalStrength.GOOD,
        threatLevel = ThreatLevel.HIGH,
        threatScore = 80
    )

    /** Reads [extras] the way the activity reads an Intent: a missing or wrongly typed extra is null. */
    private fun read(extras: Map<String, Any?>): EmergencyAlertContent = readEmergencyAlertContent(
        getString = { extras[it] as? String },
        getLong = { extras[it] as? Long },
        getInt = { extras[it] as? Int },
        getBoolean = { extras[it] as? Boolean },
        getStringArray = { key -> (extras[key] as? Array<*>)?.map { it.toString() }?.toTypedArray() },
        now = now
    )

    @Test
    fun `extras round trip`() {
        val detection = wifiDetection()
        val content = read(buildEmergencyAlertExtras(detection, playSound = false, vibrate = true, now = now))

        assertEquals(EMERGENCY_ALERT_TITLE, content.title)
        assertEquals(detection.id, content.detectionId)
        assertEquals(ThreatLevel.CRITICAL, content.threatLevel)
        assertEquals(now, content.timestamp)
        assertEquals(DeviceType.CELLEBRITE_FORENSICS.displayName, content.deviceType)
        assertEquals(DeviceType.CELLEBRITE_FORENSICS.displayName, content.headline)
        assertTrue(content.fields.isNotEmpty())
        assertTrue(content.fields.size <= 2)
        assertTrue(content.fields.any { it.second == "UFED-4PC-0192" })
        assertEquals(-42, content.rssi)
        assertEquals(96, content.threatScore)
        assertTrue(content.signalLabel!!.contains("-42 dBm"))
        assertEquals("WIFI", content.protocol)
        assertEquals("SSID_PATTERN", content.detectionMethod)
        assertEquals("CELLEBRITE_FORENSICS", content.rawDeviceType)
        assertFalse(content.playSound)
        assertTrue(content.vibrate)
    }

    @Test
    fun `invalid blank or missing id gives null`() {
        val base = buildEmergencyAlertExtras(wifiDetection(), playSound = true, vibrate = true, now = now)
        for (bad in listOf("", "   ", "../../etc/passwd", "id with spaces", "a".repeat(129))) {
            assertNull("id '$bad'", read(base + (EXTRA_DETECTION_ID to bad)).detectionId)
        }
        assertNull(read(base - EXTRA_DETECTION_ID).detectionId)
    }

    @Test
    fun `unknown threat level gives CRITICAL`() {
        val base = buildEmergencyAlertExtras(wifiDetection(), playSound = true, vibrate = true, now = now)
        assertEquals(ThreatLevel.CRITICAL, read(base + (EXTRA_THREAT_LEVEL to "NOT_A_LEVEL")).threatLevel)
        assertEquals(ThreatLevel.CRITICAL, read(base - EXTRA_THREAT_LEVEL).threatLevel)
        assertEquals(ThreatLevel.LOW, read(base + (EXTRA_THREAT_LEVEL to "LOW")).threatLevel)
    }

    @Test
    fun `missing rssi and score give null`() {
        val base = buildEmergencyAlertExtras(wifiDetection(), playSound = true, vibrate = true, now = now)
        val content = read(base - EXTRA_RSSI - EXTRA_THREAT_SCORE)
        assertNull(content.rssi)
        assertNull(content.threatScore)
    }

    @Test
    fun `empty extras parse to defaults without throwing`() {
        val content = read(emptyMap())
        assertEquals(EMERGENCY_ALERT_TITLE, content.title)
        assertEquals(EMERGENCY_ALERT_DEFAULT_MESSAGE, content.message)
        assertEquals(EMERGENCY_ALERT_DEFAULT_DEVICE_TYPE, content.deviceType)
        assertEquals(EMERGENCY_ALERT_DEFAULT_DEVICE_TYPE, content.headline)
        assertEquals(ThreatLevel.CRITICAL, content.threatLevel)
        assertEquals(now, content.timestamp)
        assertNull(content.detectionId)
        assertTrue(content.fields.isEmpty())
        assertTrue(content.playSound)
        assertTrue(content.vibrate)
    }

    @Test
    fun `throwing getters count as missing extras`() {
        val content = readEmergencyAlertContent(
            getString = { error("bad parcel") },
            getLong = { error("bad parcel") },
            getInt = { error("bad parcel") },
            getBoolean = { error("bad parcel") },
            getStringArray = { error("bad parcel") },
            now = now
        )
        assertEquals(ThreatLevel.CRITICAL, content.threatLevel)
        assertNull(content.detectionId)
        assertNull(content.rssi)
    }

    @Test
    fun `message contains no enum names for any device type`() {
        for (type in DeviceType.entries) {
            val detection = wifiDetection().copy(deviceType = type)
            val message = buildEmergencyAlertExtras(detection, playSound = true, vibrate = true, now = now)[EXTRA_MESSAGE] as String
            assertFalse("$type: $message", message.contains('_'))
            assertFalse("$type: $message", message.contains(type.name) && type.name.contains('_'))
            assertTrue("$type: $message", message.isNotBlank())
        }
    }

    @Test
    fun `message does not repeat the network name`() {
        val message = buildEmergencyAlertExtras(wifiDetection(), playSound = true, vibrate = true, now = now)[EXTRA_MESSAGE] as String
        assertFalse(message.contains("UFED-4PC-0192"))
        assertTrue(message.contains("very close"))
    }

    @Test
    fun `synthetic row key is never labelled MAC address`() {
        val extras = buildEmergencyAlertExtras(floodDetection(), playSound = true, vibrate = true, now = now)
        val labels = (extras[EXTRA_FIELD_LABELS] as Array<*>).map { it.toString() }
        assertFalse(labels.contains("MAC address"))
        val content = read(extras)
        for ((label, value) in content.fields) {
            if (value.startsWith(DetectionAddress.FLOOD_ROW_PREFIX)) assertNotEquals("MAC address", label)
        }
        assertTrue(content.fields.none { it.first == "MAC address" })
    }

    @Test
    fun `first sentence helper`() {
        assertEquals("One.", firstSentence("One. Two."))
        assertEquals("No end.", firstSentence("No end"))
        assertNull(firstSentence("  "))
        assertNull(firstSentence(null))
    }
}
