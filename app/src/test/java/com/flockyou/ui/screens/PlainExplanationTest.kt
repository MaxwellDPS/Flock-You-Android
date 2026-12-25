package com.flockyou.ui.screens

import com.flockyou.ai.EnrichedDetectorData
import com.flockyou.ai.PlainWords
import com.flockyou.ai.ThreatAdvice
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

class PlainExplanationTest {

    private val now = 1_765_000_000_000L

    private fun detection(
        type: DeviceType = DeviceType.FLOCK_SAFETY_CAMERA,
        method: DetectionMethod = DetectionMethod.SSID_PATTERN,
        protocol: DetectionProtocol = DetectionProtocol.WIFI,
        level: ThreatLevel = ThreatLevel.HIGH,
        seen: Int = 3,
        fpScore: Float? = null,
        maker: String? = null,
        rssi: Int = -50
    ) = Detection(
        timestamp = now - 34_680_000L,
        lastSeenTimestamp = now,
        protocol = protocol,
        detectionMethod = method,
        deviceType = type,
        rssi = rssi,
        signalStrength = SignalStrength.GOOD,
        threatLevel = level,
        threatScore = 74,
        seenCount = seen,
        fpScore = fpScore,
        manufacturer = maker
    )

    private fun explain(d: Detection, enriched: EnrichedDetectorData? = null, vendor: String? = null) =
        buildPlainExplanation(d, enriched, vendor, now)

    /** Radio words that must not reach the title, meaning or steps. */
    private val jargon = Regex(
        "\\b(IMSI|SSID|BSSID|OUI|UUID|BLE|RSSI|dBm|GNSS|LAC|TAC|MITM|ALPR|TPMS|NTN|cipher|RF|AP)\\b"
    )

    @Test
    fun `a network name like police equipment is not described as a cell event`() {
        val byName = detection(type = DeviceType.STINGRAY_IMSI, level = ThreatLevel.MEDIUM)
        assertEquals("Wi-Fi network named like police equipment", PlainWords.title(byName))
        assertTrue(PlainWords.meaning(byName).contains("name of this Wi-Fi network"))
        val measured = detection(
            type = DeviceType.STINGRAY_IMSI, method = DetectionMethod.CELL_ENCRYPTION_DOWNGRADE,
            protocol = DetectionProtocol.CELLULAR
        )
        assertFalse(PlainWords.meaning(measured).contains("name of this Wi-Fi network"))
    }

    @Test
    fun `every type and level has a title a meaning and steps without jargon`() {
        for (type in DeviceType.entries) for (level in ThreatLevel.entries) {
            val e = explain(detection(type = type, method = DetectionMethod.BEHAVIOR_ANALYSIS, level = level))
            assertTrue("$type", e.title.isNotBlank() && e.meaning.isNotBlank())
            assertTrue("$type $level steps ${e.steps.size}", e.steps.size in 1..3)
            (listOf(e.title, e.meaning) + e.steps).forEach { assertFalse("$type: $it", jargon.containsMatchIn(it)) }
        }
    }

    @Test
    fun `every method has a title and at least one reason`() {
        for (method in DetectionMethod.entries) {
            val e = explain(detection(method = method))
            assertTrue("$method", e.title.isNotBlank() && e.steps.isNotEmpty() && e.pointsTo.isNotEmpty())
        }
    }

    @Test
    fun `a device moving with the user is never called harmless`() {
        for (method in DetectionMethod.entries.filter(PlainWords::isMovingWithYou)) for (level in ThreatLevel.entries) {
            val d = detection(DeviceType.AIRTAG, method, DetectionProtocol.BLUETOOTH_LE, level, seen = 1, fpScore = 0.99f)
            val e = explain(d)
            assertFalse("$method", isLikelyHarmless(d))
            assertTrue("$method $level", e.certainty.steps >= Certainty.UNCLEAR.steps)
            assertFalse("$method $level: ${e.steps}", e.steps.any { it.startsWith("Nothing") })
            assertTrue(e.pointsAway.none { it.title == "Looks ordinary" || it.title == "Seen only once" })
        }
    }

    @Test
    fun `cell and gps observations are worded as odd readings and stay unclear`() {
        val cell = explain(
            detection(DeviceType.CELLULAR_ANOMALY, DetectionMethod.CELL_TOWER_CHANGE, DetectionProtocol.CELLULAR, ThreatLevel.MEDIUM)
        )
        assertEquals("Your cell connection acted oddly", cell.title)
        assertEquals(Certainty.UNCLEAR, cell.certainty)
        val gps = explain(
            detection(DeviceType.GNSS_ANOMALY, DetectionMethod.GNSS_MULTIPATH, DetectionProtocol.GNSS, ThreatLevel.LOW)
        )
        assertEquals("GPS acted oddly", gps.title)
        assertEquals(Certainty.UNCLEAR, gps.certainty)
    }

    @Test
    fun `a 2G drop names a fake tower only from HIGH`() {
        fun title(level: ThreatLevel) = PlainWords.title(
            detection(DeviceType.STINGRAY_IMSI, DetectionMethod.CELL_ENCRYPTION_DOWNGRADE, DetectionProtocol.CELLULAR, level)
        )
        assertEquals("Your cell connection acted oddly", title(ThreatLevel.MEDIUM))
        assertEquals("Possible fake cell tower", title(ThreatLevel.HIGH))
        assertEquals("Possible fake cell tower", title(ThreatLevel.CRITICAL))
    }

    @Test
    fun `a name match is likely and needs the maker to be very likely`() {
        val d = detection(maker = "Flock Safety")
        assertEquals(Certainty.LIKELY, plainCertainty(d, null, null))
        assertEquals(Certainty.LIKELY, plainCertainty(d, null, "Espressif Inc."))
        assertEquals(Certainty.VERY_LIKELY, plainCertainty(d, null, "Flock Safety"))
        assertTrue(explain(d, vendor = "Flock Safety").pointsTo.any { it.title == "Its maker fits" })
    }

    @Test
    fun `hearing a device more often does not raise certainty`() {
        assertEquals(
            plainCertainty(detection(seen = 1), null, null),
            plainCertainty(detection(seen = 500), null, null)
        )
    }

    @Test
    fun `likely harmless lowers certainty and says why`() {
        val e = explain(detection(fpScore = 0.8f))
        assertEquals(Certainty.HINT, e.certainty)
        assertEquals("Looks ordinary", e.pointsAway.first().title)
    }

    @Test
    fun `closeness is only given for short range radios with a measurement`() {
        assertEquals("Very close", closenessWord(detection(rssi = -40)))
        assertNull(closenessWord(detection(rssi = 0)))
        assertNull(closenessWord(detection(protocol = DetectionProtocol.CELLULAR, rssi = -60)))
    }

    @Test
    fun `following detection shows how long it was with the user`() {
        val e = explain(detection(DeviceType.AIRTAG, DetectionMethod.TRACKER_FOLLOWING, DetectionProtocol.BLUETOOTH_LE, seen = 12))
        assertEquals("9 h 38 min", e.stats.single { it.label == "With you" }.value)
        assertEquals("12 times", e.stats.single { it.label == "Seen" }.value)
        assertEquals("Tracker moving with you", e.title)
    }

    @Test
    fun `durations read naturally`() {
        assertEquals("Under 1 min", plainDuration(20_000))
        assertEquals("4 min", plainDuration(4 * 60_000L))
        assertEquals("2 h", plainDuration(120 * 60_000L))
        assertEquals("3 days", plainDuration(3 * 24 * 60 * 60_000L))
    }

    @Test
    fun `a suspicious emergency alert is never dismissed`() {
        val steps = ThreatAdvice.plainSteps(
            DeviceType.STINGRAY_IMSI, DetectionMethod.CELL_FAKE_EMERGENCY_ALERT, ThreatLevel.LOW
        )
        assertTrue(steps.first().startsWith("Don't ignore it"))
    }

    @Test
    fun `unknown device type never claims recording or interception`() {
        for (level in ThreatLevel.entries) {
            val text = ThreatAdvice.recommendations(
                DeviceType.UNKNOWN_SURVEILLANCE, DetectionMethod.BEHAVIOR_ANALYSIS, level
            ).joinToString() + ThreatAdvice.primaryAdvice(
                DeviceType.UNKNOWN_SURVEILLANCE, DetectionMethod.BEHAVIOR_ANALYSIS, level
            )
            assertFalse(text, text.contains("being recorded") || text.contains("may be monitored"))
        }
    }

    @Test
    fun `cell id in the maker column is shown as a cell id`() {
        val fields = explain(
            detection(DeviceType.CELLULAR_ANOMALY, DetectionMethod.CELL_TOWER_CHANGE, DetectionProtocol.CELLULAR, maker = "Cell: 48211")
        ).pickedUp
        assertEquals("48211", fields.single { it.label == "Cell ID" }.value)
        assertTrue(fields.none { it.label == "Maker" })
        assertEquals("74 / 100", fields.single { it.label == "Threat score" }.value)
    }

    @Test
    fun `an unconfirmed cell event names no attacker and does not pass by`() {
        fun e(level: ThreatLevel) = explain(
            detection(
                DeviceType.STINGRAY_IMSI, DetectionMethod.CELL_ENCRYPTION_DOWNGRADE, DetectionProtocol.CELLULAR, level, seen = 1
            )
        )
        val medium = e(ThreatLevel.MEDIUM)
        assertTrue(medium.pickedUp.none { it.label == "Type" })
        assertTrue(medium.pointsAway.none { it.detail.contains("passing by") })
        assertTrue(e(ThreatLevel.HIGH).pickedUp.any { it.label == "Type" })
    }
}
