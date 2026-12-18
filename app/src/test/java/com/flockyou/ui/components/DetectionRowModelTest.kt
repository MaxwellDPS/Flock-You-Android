package com.flockyou.ui.components

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectionRowModelTest {

    private val now = 1_765_000_000_000L

    private fun detection(
        protocol: DetectionProtocol = DetectionProtocol.BLUETOOTH_LE,
        type: DeviceType = DeviceType.AIRTAG,
        level: ThreatLevel = ThreatLevel.LOW,
        mac: String? = null,
        ssid: String? = null,
        name: String? = null,
        manufacturer: String? = null,
        rssi: Int = -61,
        timestamp: Long = now - 30 * 60_000L,
        lastSeen: Long = timestamp,
        seenCount: Int = 1,
        isActive: Boolean = false,
        fpScore: Float? = null,
        fpReason: String? = null,
        fpCategory: String? = null,
        analyzedAt: Long? = null,
        llmAnalyzed: Boolean = false,
        userNote: String? = null,
        confirmed: Boolean = false
    ) = Detection(
        id = "det-1",
        timestamp = timestamp,
        lastSeenTimestamp = lastSeen,
        protocol = protocol,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = type,
        deviceName = name,
        macAddress = mac,
        ssid = ssid,
        rssi = rssi,
        signalStrength = SignalStrength.GOOD,
        threatLevel = level,
        threatScore = 42,
        manufacturer = manufacturer,
        isActive = isActive,
        seenCount = seenCount,
        fpScore = fpScore,
        fpReason = fpReason,
        fpCategory = fpCategory,
        analyzedAt = analyzedAt,
        llmAnalyzed = llmAnalyzed,
        userNote = userNote,
        confirmedThreat = confirmed
    )

    @Test
    fun `every field is carried over`() {
        val d = detection(
            level = ThreatLevel.HIGH,
            mac = "AA:BB:CC:11:22:33",
            name = "Tag",
            lastSeen = now - 2 * 60_000L,
            seenCount = 5,
            isActive = true,
            fpScore = 0.25f,
            fpReason = "home",
            fpCategory = "LIKELY_THREAT",
            analyzedAt = now - 60_000L,
            llmAnalyzed = true,
            userNote = "note",
            confirmed = true
        )
        val m = buildDetectionRowModel(d, now, relatedCount = 3)

        assertEquals("det-1", m.id)
        assertEquals(ThreatLevel.HIGH, m.threatLevel)
        assertEquals(DetectionProtocol.BLUETOOTH_LE, m.protocol)
        assertEquals(DeviceType.AIRTAG.displayName, m.title)
        assertEquals("AIRTAG", m.rawTypeName)
        assertEquals(detectionRowSubtitle(d), m.subtitle)
        assertEquals("Bluetooth LE · seen 5 times", m.metaLine)
        assertEquals(lastSeenRowLabel(d, now), m.timeLabel)
        assertEquals(detectionIdentifierLine(d), m.identifierLine)
        assertEquals(d.signalReading(), m.signal)
        assertEquals("-61 dBm", m.signalShortLabel)
        assertTrue(m.confirmedThreat)
        assertEquals("note", m.userNote)
        assertEquals(5, m.seenCount)
        assertEquals(3, m.relatedCount)
        assertTrue(m.seenAgain)
        assertEquals(0.25f, m.fpScore!!, 0.0001f)
        assertEquals("FP 25%", m.fpScoreLabel)
        assertTrue(m.llmAnalyzed)
        assertEquals("LIKELY_THREAT", m.fpCategory)
        assertEquals("Tag", m.deviceName)
        assertEquals("home", m.fpReason)
        assertTrue(m.isActive)
        assertEquals(42, m.threatScore)
        assertEquals(DetectionMethod.BLE_DEVICE_NAME.displayName, m.detectionMethodName)
        assertEquals("AI analyzed", m.enrichmentLabel)
        assertEquals(d.timestamp, m.firstSeen)
        assertEquals(d.lastSeenTimestamp, m.lastSeen)
    }

    @Test
    fun `nothing is null-dropped when all optional fields are set`() {
        val m = buildDetectionRowModel(
            detection(
                mac = "AA:BB:CC:11:22:33",
                ssid = "net",
                name = "Name",
                manufacturer = "Apple",
                fpScore = 0.1f,
                fpReason = "reason",
                fpCategory = "CAT",
                analyzedAt = now,
                userNote = "n"
            ),
            now
        )
        assertNotNull(m.userNote)
        assertNotNull(m.fpScore)
        assertNotNull(m.fpScoreLabel)
        assertNotNull(m.fpCategory)
        assertNotNull(m.deviceName)
        assertNotNull(m.fpReason)
        assertEquals("Rule-based analysis", m.enrichmentLabel)
        assertTrue(m.identifierLine.isNotBlank())
        val facts = detectionRowFacts(m).associate { it.label to it.value }
        assertEquals("10%", facts["False positive"])
        assertEquals("Rule-based analysis", facts["Analysis"])
        assertTrue(facts.containsKey("Category"))
    }

    @Test
    fun `optional fields absent stay absent`() {
        val m = buildDetectionRowModel(detection(), now)
        assertNull(m.userNote)
        assertNull(m.fpScore)
        assertNull(m.fpScoreLabel)
        assertNull(m.fpCategory)
        assertFalse(m.llmAnalyzed)
        assertEquals(0, m.relatedCount)
        assertEquals("Pending analysis", m.enrichmentLabel)
    }

    @Test
    fun `subtitle prefers the user verdict`() {
        assertEquals(
            "Reviewed - ${DeviceType.AIRTAG.displayName}",
            detectionRowSubtitle(detection(level = ThreatLevel.CRITICAL, fpCategory = "USER_REVIEWED"))
        )
        assertEquals(
            "False positive - safe",
            detectionRowSubtitle(detection(level = ThreatLevel.CRITICAL, fpCategory = "USER_MARKED_FP"))
        )
    }

    @Test
    fun `subtitle shows the false-positive reason`() {
        assertEquals(
            "Likely safe - neighbour's tag",
            detectionRowSubtitle(detection(level = ThreatLevel.HIGH, fpScore = 0.8f, fpReason = "neighbour's tag"))
        )
        assertEquals(
            "Likely safe - common device",
            detectionRowSubtitle(detection(level = ThreatLevel.HIGH, fpScore = 0.7f))
        )
    }

    @Test
    fun `subtitle severity sentences`() {
        assertEquals("Very strong signs of surveillance or tracking", detectionRowSubtitle(detection(level = ThreatLevel.CRITICAL)))
        assertEquals("Strong signs of surveillance or tracking", detectionRowSubtitle(detection(level = ThreatLevel.HIGH)))
        assertEquals("Possible surveillance equipment", detectionRowSubtitle(detection(level = ThreatLevel.MEDIUM)))
    }

    @Test
    fun `a following tracker says so at every level, after the user's verdict`() {
        for (level in listOf(ThreatLevel.MEDIUM, ThreatLevel.HIGH, ThreatLevel.CRITICAL)) {
            assertEquals(
                "Seen with you at several places",
                detectionRowSubtitle(detection(level = level).copy(detectionMethod = com.flockyou.data.model.DetectionMethod.TRACKER_FOLLOWING))
            )
        }
        assertEquals(
            "False positive - safe",
            detectionRowSubtitle(
                detection(level = ThreatLevel.MEDIUM).copy(
                    detectionMethod = com.flockyou.data.model.DetectionMethod.TRACKER_FOLLOWING,
                    fpCategory = FP_CATEGORY_USER_MARKED_FP
                )
            )
        )
    }

    @Test
    fun `subtitle active then seen N then type name`() {
        assertEquals("Currently active nearby", detectionRowSubtitle(detection(isActive = true, seenCount = 9)))
        assertEquals("Seen 9 times in this area", detectionRowSubtitle(detection(seenCount = 9)))
        assertEquals(DeviceType.AIRTAG.displayName, detectionRowSubtitle(detection(seenCount = 2)))
    }

    @Test
    fun `seenAgain needs a later sighting`() {
        val t = now - 3_600_000L
        assertFalse(buildDetectionRowModel(detection(timestamp = t, lastSeen = t), now).seenAgain)
        assertFalse(buildDetectionRowModel(detection(timestamp = t, lastSeen = t + 30_000L), now).seenAgain)
        assertTrue(buildDetectionRowModel(detection(timestamp = t, lastSeen = t + 10 * 60_000L), now).seenAgain)
    }

    @Test
    fun `identifier line for BLE MAC`() {
        val m = buildDetectionRowModel(detection(mac = "AA:BB:CC:11:22:33", name = "Tag"), now)
        assertEquals("AA:BB:CC:11:22:33", m.identifierLine)
    }

    @Test
    fun `identifier line for Wi-Fi BSSID and SSID`() {
        val withBssid = buildDetectionRowModel(
            detection(protocol = DetectionProtocol.WIFI, mac = "11:22:33:44:55:66", ssid = "Flock-1234"),
            now
        )
        assertEquals("11:22:33:44:55:66", withBssid.identifierLine)
        val ssidOnly = buildDetectionRowModel(
            detection(protocol = DetectionProtocol.WIFI, ssid = "Flock-1234"),
            now
        )
        assertEquals("Flock-1234", ssidOnly.identifierLine)
    }

    @Test
    fun `identifier line for cellular cell id`() {
        val m = buildDetectionRowModel(
            detection(
                protocol = DetectionProtocol.CELLULAR,
                type = DeviceType.STINGRAY_IMSI,
                mac = "0a1b2c3d-1111-4222-8333-444455556666",
                manufacturer = "Cell: 1234567890",
                rssi = -95
            ),
            now
        )
        assertEquals("Cell ID 1234567890", m.identifierLine)
        assertEquals("-95 dBm", m.signalShortLabel)
    }

    @Test
    fun `generic type uses a meaningful device name as title`() {
        assertEquals(
            "Mystery beacon",
            buildDetectionRowModel(detection(type = DeviceType.UNKNOWN_SURVEILLANCE, name = "Mystery beacon"), now).title
        )
        assertEquals(
            DeviceType.UNKNOWN_SURVEILLANCE.displayName,
            buildDetectionRowModel(detection(type = DeviceType.UNKNOWN_SURVEILLANCE, name = "Unknown"), now).title
        )
        assertEquals(
            DeviceType.AIRTAG.displayName,
            buildDetectionRowModel(detection(name = "Something"), now).title
        )
    }

    @Test
    fun `advanced description includes identifiers, simple does not`() {
        val m = buildDetectionRowModel(detection(level = ThreatLevel.HIGH, mac = "AA:BB:CC:11:22:33"), now)
        val simple = detectionRowSpokenSummary(m, advanced = false)
        val advanced = detectionRowSpokenSummary(m, advanced = true)
        assertTrue(simple.startsWith("${m.headline}. Threat level: High"))
        assertFalse(simple.contains("AA:BB:CC:11:22:33"))
        assertTrue(advanced.contains("AA:BB:CC:11:22:33"))
        assertFalse("raw enum names stay out of the row", advanced.contains("AIRTAG"))
    }

    @Test
    fun `negative related count is clamped`() {
        assertEquals(0, buildDetectionRowModel(detection(), now, relatedCount = -2).relatedCount)
    }

    // ---- Headline, kind line, fact grid ------------------------------------------------------

    @Test
    fun `wifi row leads with the ssid and says the type underneath`() {
        val m = buildDetectionRowModel(
            detection(protocol = DetectionProtocol.WIFI, type = DeviceType.FLOCK_SAFETY_CAMERA,
                mac = "AA:BB:CC:11:22:33", ssid = "Flock-1234"),
            now
        )
        assertEquals("Flock-1234", m.headline)
        assertEquals("${DeviceType.FLOCK_SAFETY_CAMERA.displayName} · WiFi", m.kindLine)
        val facts = detectionRowFacts(m)
        assertFalse("the ssid is not repeated in the grid", facts.any { it.value == "Flock-1234" })
        assertTrue(facts.any { it.value == "AA:BB:CC:11:22:33" && it.wide })
    }

    @Test
    fun `ble row leads with the advertised name`() {
        val m = buildDetectionRowModel(detection(name = "Axon Body 3", mac = "AA:BB:CC:11:22:33"), now)
        assertEquals("Axon Body 3", m.headline)
        assertTrue(m.kindLine.startsWith(DeviceType.AIRTAG.displayName))
    }

    @Test
    fun `without a name the type leads and the kind line says protocol and method`() {
        val m = buildDetectionRowModel(detection(mac = "AA:BB:CC:11:22:33"), now)
        assertEquals(DeviceType.AIRTAG.displayName, m.headline)
        assertEquals("Bluetooth LE · ${DetectionMethod.BLE_DEVICE_NAME.displayName}", m.kindLine)
    }

    @Test
    fun `placeholder and hidden names never become the headline`() {
        val hidden = buildDetectionRowModel(detection(protocol = DetectionProtocol.WIFI, ssid = "  "), now)
        assertEquals(hidden.title, hidden.headline)
        val unknown = buildDetectionRowModel(detection(name = "Unknown"), now)
        assertEquals(unknown.title, unknown.headline)
    }

    @Test
    fun `hand-built models without a kind line fall back to the meta line`() {
        val m = buildDetectionRowModel(detection(), now).copy(kindLine = "")
        assertEquals(m.metaLine, m.kindLineOrMeta)
    }
}
