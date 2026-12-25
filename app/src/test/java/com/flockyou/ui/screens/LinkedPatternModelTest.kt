package com.flockyou.ui.screens

import com.flockyou.ai.correlation.CorrelatedThreat
import com.flockyou.ai.correlation.CorrelationMetadata
import com.flockyou.ai.correlation.CorrelationType
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.SightingPoint
import com.flockyou.service.SightingSeriesReply
import com.flockyou.ui.components.FP_CATEGORY_USER_MARKED_FP
import com.flockyou.ui.components.rolledUpLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/** Wording, order, evidence strength, timeline, places and state of the linked-pattern screens. */
class LinkedPatternModelTest {

    private val now = 1_765_000_000_000L
    private val minute = 60_000L

    private fun d(
        id: String,
        type: DeviceType = DeviceType.TILE_TRACKER,
        level: ThreatLevel = ThreatLevel.MEDIUM,
        firstAgo: Long = 10,
        lastAgo: Long = 1,
        lat: Double? = null,
        lon: Double? = null,
        name: String? = "SECRET-NAME"
    ) = Detection(
        id = id, timestamp = now - firstAgo * minute, lastSeenTimestamp = now - lastAgo * minute,
        protocol = DetectionProtocol.BLUETOOTH_LE, detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = type, deviceName = name, macAddress = "AA:BB:CC:DD:EE:FF", rssi = -60,
        signalStrength = SignalStrength.GOOD, threatLevel = level, latitude = lat, longitude = lon
    )

    private fun t(
        type: CorrelationType,
        vararg members: Detection,
        id: String = type.name.lowercase(),
        level: ThreatLevel = ThreatLevel.MEDIUM,
        score: Float = 0.6f,
        window: Long = 0L,
        proximity: Float? = null,
        metadata: CorrelationMetadata? = null
    ) = CorrelatedThreat(
        id = id, detections = members.toList(), correlationType = type, correlationScore = score,
        timeWindow = window, spatialProximity = proximity, analysis = "", combinedThreatLevel = level,
        recommendations = emptyList(), timestamp = now, metadata = metadata
    )

    private val weakTypes = listOf(
        CorrelationType.TRACKER_NETWORK, CorrelationType.SPATIAL_CLUSTERING,
        CorrelationType.TIMING_CORRELATION, CorrelationType.COORDINATED_SURVEILLANCE
    )

    @Test
    fun `closeness, timing and maker stay weak evidence at any level and score`() {
        for (type in weakTypes) for (level in ThreatLevel.entries) {
            assertEquals(LinkStrength.WEAK, linkStrength(t(type, d("a"), d("b"), level = level, score = 1f)))
        }
    }

    @Test
    fun `every type has plain wording, a fact and a limit`() {
        for (type in CorrelationType.entries) {
            val threat = t(type, d("a"), d("b"))
            assertTrue(linkFacts(threat).isNotEmpty())
            assertTrue(linkLimits(threat).isNotEmpty())
            val text = linkedPatternTitle(type) + linkedPatternReason(threat)
            assertFalse(text, text.contains("surveillance", ignoreCase = true))
        }
    }

    @Test
    fun `missing metadata is left out and not made up`() {
        val following = t(CorrelationType.FOLLOWING_PATTERN, d("a"))
        assertEquals("Seen at several places where you were", linkedPatternReason(following))
        val known = following.copy(metadata = CorrelationMetadata(locationCount = 4, followingDurationMs = 40 * minute))
        assertTrue(linkedPatternReason(known).startsWith("Seen at 4 places where you were, over "))
        val network = t(CorrelationType.TRACKER_NETWORK, d("a"), d("b"))
        assertTrue(linkFacts(network).any { it.text == "They all report the same maker." })
    }

    @Test
    fun `a card never carries a radio name or address`() {
        val model = linkedPatternModel(t(CorrelationType.TRACKER_NETWORK, d("a"), d("b")), now)
        assertFalse(model.toString().contains("SECRET-NAME"))
        assertFalse(model.toString().contains("AA:BB"))
        assertTrue(model.spokenSummary.contains("Weak evidence"))
        assertTrue(model.spokenSummary.contains(model.title))
    }

    @Test
    fun `a quieted member is counted but not named`() {
        val threat = t(CorrelationType.SPATIAL_CLUSTERING, d("a", DeviceType.AIRTAG), d("b"))
        val model = linkedPatternModel(threat, now, hiddenIds = setOf("a"))
        assertEquals("2 detections", model.countLabel)
        assertEquals(DeviceType.TILE_TRACKER.displayName, model.kindsLine)
    }

    @Test
    fun `summary rolls up only patterns that are not high, critical or following`() {
        val threats = listOf(
            t(CorrelationType.SPATIAL_CLUSTERING, d("a"), id = "m1"),
            t(CorrelationType.TIMING_CORRELATION, d("a"), id = "m2"),
            t(CorrelationType.FOLLOWING_PATTERN, d("a"), id = "follow"),
            t(CorrelationType.TRACKER_NETWORK, d("a"), id = "high", level = ThreatLevel.HIGH),
            t(CorrelationType.IMSI_CATCHER_COMBO, d("a"), id = "crit", level = ThreatLevel.CRITICAL)
        )
        val models = threats.sortedWith(linkedPatternOrder).map { linkedPatternModel(it, now) }
        val summary = linkedPatternsSummary(models)
        assertEquals(listOf("crit", "high", "follow"), summary.rows.map { it.id })
        assertEquals(2, summary.rolledUp)
        // A single other pattern is shown itself
        assertEquals(0, linkedPatternsSummary(models.dropLast(1)).rolledUp)
        assertEquals(4, linkedPatternsSummary(models.dropLast(1)).rows.size)
        assertEquals("2 more, rated medium or lower", rolledUpLabel(2, true))
    }

    @Test
    fun `omitted members are said`() {
        val threat = t(CorrelationType.SPATIAL_CLUSTERING, d("a"), metadata = CorrelationMetadata(devicesInCluster = 35))
        assertEquals(35, linkedMemberTotal(threat))
        assertNotNull(omittedMembersLabel(threat))
        assertNull(omittedMembersLabel(t(CorrelationType.SPATIAL_CLUSTERING, d("a"))))
    }

    @Test
    fun `mark safe leaves confirmed, already safe and unsaved detections alone`() {
        val rows = listOf(
            d("ok"), d("gone"), d("confirmed").copy(confirmedThreat = true),
            d("safe").copy(fpCategory = FP_CATEGORY_USER_MARKED_FP)
        )
        assertEquals(listOf("ok"), markSafeTargets(rows, setOf("ok", "confirmed", "safe")).map { it.id })
        val message = markSafeMessage(listOf(d("x", level = ThreatLevel.HIGH)), 1, 0)
        assertTrue(message.contains("rated ${ThreatLevel.HIGH.displayName}"))
        assertTrue(message.contains("confirmed as a threat will not change"))
    }

    @Test
    fun `timeline puts members on one axis in order`() {
        val line = patternTimeline(listOf(d("late", firstAgo = 5, lastAgo = 0), d("early", firstAgo = 10, lastAgo = 5)), ZoneOffset.UTC)!!
        assertEquals(listOf("early", "late"), line.spans.map { it.id })
        assertEquals(0f, line.spans[0].start, 0.001f)
        assertEquals(0.5f, line.spans[0].end, 0.001f)
        assertEquals(1f, line.spans[1].end, 0.001f)
        assertNull(patternTimeline(emptyList()))
        // Seen once: no division by zero
        assertEquals(0f, patternTimeline(listOf(d("x", firstAgo = 1, lastAgo = 1)))!!.spans[0].end, 0f)
    }

    @Test
    fun `member places join close positions and count the missing ones`() {
        val places = memberPlaces(
            listOf(d("a", lat = 10.0, lon = 10.0), d("b", lat = 10.0001, lon = 10.0), d("c", lat = 10.01, lon = 10.0), d("d"))
        )
        assertEquals(2, places.places.size)
        assertEquals("1 detection has no stored position.", places.note)
        assertEquals(NO_POSITIONS_NOTE, memberPlaces(listOf(d("a"))).note)
    }

    @Test
    fun `following places come from sightings and admit a different count`() {
        val member = d("a", lat = 10.0, lon = 10.0)
        val points = listOf(
            SightingPoint(now - 30 * minute, 10.0, 10.0, -60),
            SightingPoint(now - 20 * minute, 10.01, 10.0, -60),
            SightingPoint(now - 10 * minute, 10.02, 10.0, -60)
        )
        val reply = SightingSeriesReply(points = points, recorded = 3, locationsWithheld = false)
        assertEquals(3, followingPlaces(member, 3, reply, true, ZoneOffset.UTC).places.size)
        assertNull(followingPlaces(member, 3, reply, true, ZoneOffset.UTC).note)
        assertTrue(followingPlaces(member, 5, reply, true, ZoneOffset.UTC).note!!.contains("counted 5 places"))
        assertTrue(followingPlaces(member, 3, null, true).note!!.contains("did not answer"))
        val withheld = SightingSeriesReply(points = emptyList(), recorded = 3, locationsWithheld = true)
        assertTrue(followingPlaces(member, 3, withheld, true).note!!.contains("is off"))
        assertTrue(followingPlaces(member, 3, null, false).places.isEmpty())
    }

    // ---- State ----

    @Test
    fun `overview separates first, other, dismissed and quieted`() {
        val tag = d("tag", DeviceType.AIRTAG)
        val threats = listOf(
            t(CorrelationType.FOLLOWING_PATTERN, d("f"), id = "follow"),
            t(CorrelationType.SPATIAL_CLUSTERING, d("a"), d("b"), id = "cluster"),
            t(CorrelationType.TIMING_CORRELATION, d("a"), d("b"), id = "gone"),
            t(CorrelationType.SPATIAL_CLUSTERING, tag, id = "quiet")
        )
        val state = MainUiState(
            detections = threats.flatMap { it.detections }.distinctBy { it.id },
            correlatedThreats = threats, dismissedCorrelationIds = setOf("gone"),
            quietedTrackerTypes = setOf(DeviceType.AIRTAG)
        )
        val ui = state.toLinkedPatternsUiState(now)
        assertEquals(listOf("follow"), ui.first.map { it.id })
        assertEquals(listOf("cluster"), ui.other.map { it.id })
        assertEquals(listOf("gone"), ui.dismissed.map { it.id })
        assertEquals(1, ui.quietedCount)
        val shown = state.copy(showQuietedTrackers = true).toLinkedPatternsUiState(now)
        assertTrue(shown.other.any { it.id == "quiet" })
        assertEquals(1, shown.quietedCount)
    }

    @Test
    fun `empty text tells scanning off from nothing found`() {
        assertTrue(linkedPatternsEmptyText(LinkedPatternsUiState(false, isScanning = false)).second.contains("Scanning is off"))
        assertTrue(linkedPatternsEmptyText(LinkedPatternsUiState(false, isScanning = true)).second.contains("appear here"))
        assertTrue(linkedPatternsEmptyText(LinkedPatternsUiState(false, isScanning = true, quietedCount = 1)).second.contains("quieted"))
    }

    @Test
    fun `an open pattern follows its members to a new id and keeps the last version`() {
        val type = CorrelationType.TRACKER_NETWORK
        val resolver = LinkedPatternResolver("one")
        assertEquals(LinkedPatternStatus.NOT_FOUND, resolver.resolve(emptyList()).first)
        val one = t(type, d("a"), d("b"), id = "one")
        assertEquals(LinkedPatternStatus.CURRENT, resolver.resolve(listOf(one)).first)
        val two = t(type, d("a"), d("b"), d("c"), id = "two")
        assertEquals(LinkedPatternStatus.UPDATED to two, resolver.resolve(listOf(two)))
        // Unrelated patterns are never taken for it
        val other = listOf(t(type, d("x"), d("y"), id = "x"), t(CorrelationType.TIMING_CORRELATION, d("a"), d("b"), d("c")))
        assertEquals(LinkedPatternStatus.ENDED to two, resolver.resolve(other))
    }

    @Test
    fun `detail lists stored rows, and never quieted ones`() {
        val snapshot = d("a")
        val stored = snapshot.copy(threatLevel = ThreatLevel.HIGH)
        val tag = d("tag", DeviceType.AIRTAG)
        val threat = t(CorrelationType.SPATIAL_CLUSTERING, snapshot, tag)
        val state = MainUiState(
            detections = listOf(stored, tag), correlatedThreats = listOf(threat),
            quietedTrackerTypes = setOf(DeviceType.AIRTAG)
        )
        val detail = state.toLinkedPatternDetail(threat, now)
        assertEquals(listOf(stored), detail.members.map { it.detection })
        assertEquals(1, detail.quietedCount)
        assertEquals(listOf("a"), detail.safeTargets.map { it.id })
        assertEquals(listOf("a"), detail.timeline!!.spans.map { it.id })
    }
}
