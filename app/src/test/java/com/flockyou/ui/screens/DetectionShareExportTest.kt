package com.flockyou.ui.screens

import android.content.Context
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

class DetectionShareExportTest {

    private val full = Detection(
        id = "det-1",
        timestamp = 1_700_000_000_000L,
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.BLE_SERVICE_UUID,
        deviceType = DeviceType.AIRTAG,
        deviceName = "Tag \"<x>\"",
        macAddress = "AA:BB:CC:DD:EE:FF",
        ssid = "net",
        rssi = -61,
        signalStrength = SignalStrength.GOOD,
        latitude = 47.6062,
        longitude = -122.3321,
        threatLevel = ThreatLevel.HIGH,
        threatScore = 77,
        manufacturer = "Apple",
        firmwareVersion = "2.0.61",
        serviceUuids = "0000fd44-0000-1000-8000-00805f9b34fb",
        matchedPatterns = "[\"uuid:fd44\"]",
        rawData = "02011A",
        isActive = false,
        seenCount = 4,
        lastSeenTimestamp = 1_700_000_600_000L,
        detectionSource = DetectionSource.UNKNOWN,
        fpScore = 0.25f,
        fpReason = "reason",
        fpCategory = "USER_CONFIRMED",
        analyzedAt = 1_700_000_100_000L,
        llmAnalyzed = true,
        userNote = "Seen at the gym",
        confirmedThreat = true
    )

    private val minimal = Detection(
        protocol = DetectionProtocol.WIFI,
        detectionMethod = DetectionMethod.SSID_PATTERN,
        deviceType = DeviceType.AIRTAG,
        rssi = -80,
        signalStrength = SignalStrength.WEAK,
        threatLevel = ThreatLevel.LOW
    )

    private fun detectionColumns(): List<String> = Detection::class.java.declaredFields
        .filter { !it.isSynthetic && !Modifier.isStatic(it.modifiers) }
        .map { it.name }

    private fun parse(json: String): JsonObject = JsonParser.parseString(json).asJsonObject

    @Test
    fun `export contains every Detection column`() {
        val columns = detectionColumns()
        assertTrue("Detection has no fields?", columns.size >= 30)
        for (detection in listOf(full, minimal)) {
            val json = parse(buildDetectionExportJson(detection))
            val missing = columns.filterNot { json.has(it) }
            assertTrue("Missing export keys: $missing", missing.isEmpty())
        }
    }

    @Test
    fun `export keeps values and writes null columns as null`() {
        val json = parse(buildDetectionExportJson(full))
        assertEquals("0000fd44-0000-1000-8000-00805f9b34fb", json.get("serviceUuids").asString)
        assertEquals("[\"uuid:fd44\"]", json.get("matchedPatterns").asString)
        assertEquals("2.0.61", json.get("firmwareVersion").asString)
        assertEquals("02011A", json.get("rawData").asString)
        assertEquals(true, json.get("llmAnalyzed").asBoolean)
        assertEquals(1_700_000_100_000L, json.get("analyzedAtMillis").asLong)
        assertEquals("Tag \"<x>\"", json.get("deviceName").asString)
        assertEquals("Seen at the gym", json.get("userNote").asString)
        assertEquals(true, json.get("confirmedThreat").asBoolean)

        val empty = parse(buildDetectionExportJson(minimal))
        assertTrue(empty.get("userNote").isJsonNull)
        assertTrue(empty.get("rawData").isJsonNull)
        assertTrue(empty.get("analyzedAt").isJsonNull)
        assertTrue(empty.get("latitude").isJsonNull)
    }

    @Test
    fun `share text includes the user note and confirmed state`() {
        val context = mockk<Context>()
        every { context.getString(any()) } returns "Flock-You"

        val confirmed = buildDetectionShareText(full, context)
        assertTrue(confirmed.contains("Note: Seen at the gym"))
        assertTrue(confirmed.contains("Confirmed threat: Yes"))

        val unconfirmed = buildDetectionShareText(minimal, context)
        assertTrue(unconfirmed.contains("Confirmed threat: No"))
    }
}
