package com.flockyou.ui.screens

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Spoken text of the map (container description, marker texts) and of the detection detail. */
class MapSemanticsTest {

    private fun point(id: String, lat: Double, lon: Double, level: ThreatLevel = ThreatLevel.LOW) =
        MapPoint(id = id, latitude = lat, longitude = lon, threatLevel = level, title = "T", snippet = "S")

    private fun single(id: String, level: ThreatLevel = ThreatLevel.LOW) =
        MapCluster(id = "p:$id", latitude = 0.0, longitude = 0.0, highestThreatLevel = level, members = listOf(point(id, 0.0, 0.0, level)))

    private fun group(id: String, size: Int, level: ThreatLevel = ThreatLevel.HIGH) =
        MapCluster(
            id = "c:$id",
            latitude = 0.0,
            longitude = 0.0,
            highestThreatLevel = level,
            members = (1..size).map { point("$id-$it", 0.0, 0.0, level) }
        )

    // ---- map container description ----

    @Test
    fun `description counts detections markers and groups`() {
        val text = mapViewContentDescription(
            listOf(single("a"), single("b"), group("g1", 4), group("g2", 3)),
            quietHiddenCount = 0,
            quietShowing = false
        )
        assertEquals("Map of detections. 9 detections in 4 markers, 2 of them groups", text)
    }

    @Test
    fun `description uses singular forms`() {
        assertEquals(
            "Map of detections. 1 detection in 1 marker",
            mapViewContentDescription(listOf(single("a")), 0, false)
        )
        assertEquals(
            "Map of detections. 2 detections in 1 marker, 1 of them a group",
            mapViewContentDescription(listOf(group("g", 2)), 0, false)
        )
    }

    @Test
    fun `description says when only quieted trackers are left`() {
        assertEquals(
            "Map of detections. Only quieted trackers are here, 3 hidden",
            mapViewContentDescription(emptyList(), quietHiddenCount = 3, quietShowing = false)
        )
    }

    @Test
    fun `description of an empty map`() {
        assertEquals("Map of detections. No detections on the map", mapViewContentDescription(emptyList(), 0, false))
        // Shown quieted trackers are on the map, so they are not "hidden"
        assertEquals("Map of detections. No detections on the map", mapViewContentDescription(emptyList(), 2, true))
    }

    @Test
    fun `description adds hidden quieted trackers to the counts`() {
        assertEquals(
            "Map of detections. 1 detection in 1 marker. 1 quieted tracker hidden",
            mapViewContentDescription(listOf(single("a")), quietHiddenCount = 1, quietShowing = false)
        )
        assertEquals(
            "Map of detections. 1 detection in 1 marker",
            mapViewContentDescription(listOf(single("a")), quietHiddenCount = 1, quietShowing = true)
        )
    }

    @Test
    fun `description of clustered output matches the clustering`() {
        val points = listOf(
            point("a", 47.60001, -122.30001),
            point("b", 47.60002, -122.30002),
            point("c", 40.0, -100.0)
        )
        val clusters = clusterMarkers(points, zoom = 10)
        assertEquals(
            "Map of detections. 3 detections in 2 markers, 1 of them a group",
            mapViewContentDescription(clusters, 0, false)
        )
    }

    @Test
    fun `description starts with the map name`() {
        assertTrue(mapViewContentDescription(emptyList(), 0, false).startsWith(MAP_VIEW_NAME))
    }

    // ---- marker texts and controls ----

    @Test
    fun `marker texts carry the threat level as words`() {
        assertEquals("High threat", mapMarkerThreatText(ThreatLevel.HIGH))
        assertEquals("Most severe: Critical. Tap to list them", mapClusterMarkerSnippet(group("g", 3, ThreatLevel.CRITICAL)))
    }

    @Test
    fun `filter button description includes the active count`() {
        assertEquals("Filters", mapFilterButtonDescription(0))
        assertEquals("Filters, 2 active", mapFilterButtonDescription(2))
    }

    // ---- detection detail spoken text ----

    @Test
    fun `hero title speaks the threat level`() {
        assertEquals("Body camera. Threat level: High", detectionHeroSpokenTitle("Body camera", ThreatLevel.HIGH))
        assertEquals("Threat score 74 out of 100", detectionScoreSpokenText(74))
        assertEquals("Threat score 100 out of 100", detectionScoreSpokenText(140))
    }

    @Test
    fun `header chips read the multiplication sign as times`() {
        assertEquals("Seen 4 times", detectionHeaderChipSpoken("Seen 4×"))
        assertEquals("First 13:50", detectionHeaderChipSpoken("First 13:50"))
    }

    @Test
    fun `fine and concerning buttons speak their state`() {
        assertEquals("It's fine", MARK_SAFE_LABEL)
        assertEquals("Concerning", MARK_THREAT_LABEL)
        assertEquals("Marked as fine", markSafeStateDescription(UserVerdict.SAFE))
        assertEquals("Not marked as fine", markSafeStateDescription(UserVerdict.THREAT))
        assertEquals("Marked as concerning", markThreatStateDescription(UserVerdict.THREAT))
        assertEquals("Not marked as concerning", markThreatStateDescription(UserVerdict.NONE))
    }

    @Test
    fun `flag reason rows speak points and bar length`() {
        assertEquals("Known device", flagReasonSpokenText(FlagReason("Known device", share = null, points = null)))
        assertEquals(
            "Confidence 70%: seen 3 times, bar at 70 percent",
            flagReasonSpokenText(FlagReason("Confidence 70%: seen 3 times", share = 0.7f, points = null))
        )
        assertEquals(
            "Matched name, plus 1 point, bar at 100 percent",
            flagReasonSpokenText(FlagReason("Matched name", share = 1.4f, points = 1))
        )
    }

    @Test
    fun `detail texts`() {
        assertEquals("More options", MORE_OPTIONS_LABEL)
        assertEquals("Reliability: Needs root", reliabilityNoteSpoken("Needs root"))
        assertTrue(DETECTION_GONE_TITLE.contains("no longer available"))
        val detection = Detection(
            protocol = DetectionProtocol.BLUETOOTH_LE,
            detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
            deviceType = DeviceType.BODY_CAMERA,
            rssi = -60,
            signalStrength = SignalStrength.GOOD,
            threatLevel = ThreatLevel.HIGH
        )
        val text = detailMapContentDescription(detection)
        assertTrue(text.contains(DeviceType.BODY_CAMERA.displayName))
        assertTrue(text.endsWith("High threat"))
        assertFalse(text.contains("accuracy", ignoreCase = true))
    }
}
