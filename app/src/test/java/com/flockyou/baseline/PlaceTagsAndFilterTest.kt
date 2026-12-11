package com.flockyou.baseline

import com.flockyou.baseline.BaselineTestData.AWAY_LAT
import com.flockyou.baseline.BaselineTestData.AWAY_LON
import com.flockyou.baseline.BaselineTestData.DAY
import com.flockyou.baseline.BaselineTestData.NOW
import com.flockyou.baseline.BaselineTestData.baselineEntry
import com.flockyou.baseline.BaselineTestData.home
import com.flockyou.baseline.BaselineTestData.keysOf
import com.flockyou.baseline.BaselineTestData.matureBaseline
import com.flockyou.baseline.BaselineTestData.wifi
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.components.placeBaselineExplanation
import com.flockyou.ui.components.placeBaselineLabel
import com.flockyou.ui.screens.MainUiState
import com.flockyou.ui.screens.computePlaceTags
import com.flockyou.ui.screens.countBaseline
import com.flockyou.ui.screens.detectionFilterSignature
import com.flockyou.ui.screens.entryStatusLabel
import com.flockyou.ui.screens.filterAndSortDetections
import com.flockyou.ui.screens.placeLearningSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** UI-side derivation of the place tags and the "hide baseline" history filter. */
class PlaceTagsAndFilterTest {

    private val baselineCam = wifi(bssid = "00:00:00:00:00:01", id = "baseline")
    private val criticalCam = wifi(bssid = "00:00:00:00:00:02", id = "critical", level = ThreatLevel.CRITICAL)
    private val confirmedCam = wifi(bssid = "00:00:00:00:00:03", id = "confirmed", confirmed = true)
    private val newCam = wifi(bssid = "00:00:00:00:00:04", id = "new")
    private val learningCam = wifi(bssid = "00:00:00:00:00:05", id = "learning")
    private val unknownCam = wifi(bssid = "00:00:00:00:00:06", id = "unknown")
    private val elsewhereCam = wifi(bssid = "00:00:00:00:00:01", id = "elsewhere", lat = AWAY_LAT, lon = AWAY_LON)

    private val detections = listOf(baselineCam, criticalCam, confirmedCam, newCam, learningCam, unknownCam, elsewhereCam)
        .map { it.copy(fpScore = 0f, timestamp = NOW, lastSeenTimestamp = NOW) }

    private val snapshot = BaselineSnapshot(
        places = listOf(home),
        baselines = mapOf(
            "home" to matureBaseline(
                entries = listOf(
                    baselineEntry(keysOf(baselineCam)),
                    baselineEntry(keysOf(criticalCam)),
                    baselineEntry(keysOf(confirmedCam)),
                    baselineEntry(keysOf(newCam), firstSeen = NOW - DAY, sightings = 1, daysSeen = 1),
                    baselineEntry(keysOf(learningCam), firstSeen = NOW - 40 * DAY, sightings = 2, daysSeen = 2)
                )
            )
        )
    )

    private val tags = computePlaceTags(detections, snapshot, NOW)

    @Test
    fun `tags are derived for baseline and new devices only`() {
        assertEquals(setOf("baseline", "critical", "confirmed", "new"), tags.keys)
        assertEquals("baseline at Home", tags.getValue("baseline").tag)
        assertEquals("new at Home", tags.getValue("new").tag)
        assertTrue(tags.getValue("baseline").suppressible)
        assertFalse(tags.getValue("critical").suppressible)
        assertFalse(tags.getValue("confirmed").suppressible)
        assertFalse(tags.getValue("new").suppressible)
    }

    @Test
    fun `no places or no detections gives no tags`() {
        assertTrue(computePlaceTags(detections, BaselineSnapshot(), NOW).isEmpty())
        assertTrue(computePlaceTags(emptyList(), snapshot, NOW).isEmpty())
    }

    @Test
    fun `hide baseline hides only what may be lowered`() {
        val state = MainUiState(detections = detections, hideFalsePositives = false, placeTags = tags)
        assertEquals(detections.size, filterAndSortDetections(state, NOW).size)

        val hidden = filterAndSortDetections(state.copy(hideBaseline = true), NOW).map { it.id }.toSet()
        // The critical, confirmed, new, learning and unknown devices and the sighting elsewhere stay
        assertEquals(setOf("critical", "confirmed", "new", "learning", "unknown", "elsewhere"), hidden)
        // The count the filter row shows is what the filter hides
        assertEquals(detections.size - hidden.size, countBaseline(detections, tags))
        assertEquals(0, countBaseline(detections, emptyMap()))
    }

    @Test
    fun `rows first seen at the same time keep a fixed order by id`() {
        // Every fixture shares one first-seen time: the history order must still be total
        val state = MainUiState(detections = detections.shuffled(java.util.Random(7)), hideFalsePositives = false)
        val ids = filterAndSortDetections(state, NOW).map { it.id }
        assertEquals(detections.map { it.id }.sorted(), ids)
    }

    @Test
    fun `the filter signature changes with the baseline filter and tags`() {
        val state = MainUiState(detections = detections, placeTags = tags)
        assertNotEquals(state.detectionFilterSignature(), state.copy(hideBaseline = true).detectionFilterSignature())
        assertNotEquals(state.detectionFilterSignature(), state.copy(placeTags = emptyMap()).detectionFilterSignature())
    }

    @Test
    fun `labels and explanations`() {
        assertEquals("Baseline at Home", placeBaselineLabel(tags.getValue("baseline")))
        assertEquals("New at Home", placeBaselineLabel(tags.getValue("new")))
        assertNull(placeBaselineLabel(BaselineAssessment.NONE))
        assertNull(placeBaselineLabel(BaselineAssessment(BaselineStatus.LEARNING, "home", "Home")))
        assertTrue(placeBaselineExplanation(tags.getValue("baseline"))!!.contains("notification is lowered"))
        assertTrue(placeBaselineExplanation(tags.getValue("critical"))!!.contains("still alerts normally: critical severity"))
        assertTrue(placeBaselineExplanation(tags.getValue("confirmed"))!!.contains("you confirmed it as a threat"))
        assertNull(placeBaselineExplanation(BaselineAssessment.NONE))
    }

    @Test
    fun `place learning summary`() {
        val fresh = PlaceBaseline(placeId = "home")
        assertEquals("Learning starts when you are here with scanning on", placeLearningSummary(home, fresh, NOW))
        assertEquals(
            "Learning (day 2 of 3) · 0 baseline devices",
            placeLearningSummary(home, fresh.copy(daysPresent = 2), NOW)
        )
        assertEquals("Learned · 3 baseline devices", placeLearningSummary(home, snapshot.baselineOf("home"), NOW))
        assertEquals(
            "Learning paused · 1 baseline device",
            placeLearningSummary(
                home.copy(learningPaused = true),
                matureBaseline(entries = listOf(baselineEntry(listOf("W:x")))),
                NOW
            )
        )
        assertEquals("Not normal", entryStatusLabel(BaselineStatus.EXCLUDED))
        assertEquals("New", entryStatusLabel(BaselineStatus.NEW_AT_PLACE))
    }
}
