package com.flockyou.ui.screens

import com.flockyou.ai.correlation.CorrelatedThreat
import com.flockyou.ai.correlation.CorrelationType
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.ScanningServiceIpc
import com.flockyou.service.ServiceFlags
import com.flockyou.ui.components.incidentHiddenMembersLabel
import com.flockyou.ui.components.incidentListedMembers
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Quiet trackers outside the history list: "Needs attention" (tab, Home count, nav badge), the
 * Home counts of today, and the member list of a pattern card. All ids here are invented.
 */
class QuietTrackersAttentionTest {

    private val zone: ZoneId = ZoneId.of("UTC")
    private val now: Long = LocalDateTime.of(2026, 3, 10, 14, 0).atZone(zone).toInstant().toEpochMilli()
    private val airTags = setOf(DeviceType.AIRTAG)

    private fun d(
        id: String,
        type: DeviceType = DeviceType.AIRTAG,
        level: ThreatLevel = ThreatLevel.MEDIUM,
        method: DetectionMethod = DetectionMethod.AIRTAG_DETECTED,
        confirmed: Boolean = false,
        protocol: DetectionProtocol = DetectionProtocol.BLUETOOTH_LE
    ) = Detection(
        id = id,
        timestamp = now - 60_000,
        lastSeenTimestamp = now - 60_000,
        protocol = protocol,
        detectionMethod = method,
        deviceType = type,
        rssi = -70,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = level,
        threatScore = 60,
        confirmedThreat = confirmed
    )

    private fun correlation(type: CorrelationType, vararg members: Detection) = CorrelatedThreat(
        id = "corr-${type.name}",
        detections = members.toList(),
        correlationType = type,
        correlationScore = 0.6f,
        timeWindow = 60_000L,
        spatialProximity = null,
        analysis = "test",
        combinedThreatLevel = ThreatLevel.HIGH,
        recommendations = emptyList()
    )

    private fun attentionIds(state: MainUiState) = needsAttentionDetections(state, now).map { it.id }.toSet()

    @Test
    fun `an ordinary tracker of a quieted brand does not need attention`() {
        val rows = listOf(d("airtag"), d("tile", type = DeviceType.TILE_TRACKER), d("camera", type = DeviceType.FLOCK_SAFETY_CAMERA))
        assertEquals(setOf("airtag", "tile", "camera"), attentionIds(MainUiState(detections = rows)))
        assertEquals(setOf("tile", "camera"), attentionIds(MainUiState(detections = rows, quietedTrackerTypes = airTags)))
    }

    @Test
    fun `a tracker the policy keeps loud still needs attention`() {
        val following = d("following", method = DetectionMethod.TRACKER_FOLLOWING)
        val high = d("high", level = ThreatLevel.HIGH)
        val confirmed = d("confirmed", confirmed = true)
        val pattern = d("pattern")
        val nearOthers = d("nearOthers")
        val state = MainUiState(
            detections = listOf(following, high, confirmed, pattern, nearOthers),
            quietedTrackerTypes = airTags,
            correlatedThreats = listOf(
                correlation(CorrelationType.FOLLOWING_PATTERN, pattern),
                correlation(CorrelationType.SPATIAL_CLUSTERING, nearOthers, high)
            )
        )
        assertEquals(setOf("following", "high", "confirmed", "pattern"), attentionIds(state))
    }

    @Test
    fun `showing quieted trackers in the list does not bring them back into needs attention`() {
        val state = MainUiState(detections = listOf(d("airtag")), quietedTrackerTypes = airTags, showQuietedTrackers = true)
        assertTrue(attentionIds(state).isEmpty())
        // the list itself does show it
        assertEquals(listOf("airtag"), state.detectionsWithoutQuietedTrackers().map { it.id })
    }

    @Test
    fun `home total, badge source and today's counts leave quieted trackers out`() {
        val rows = (1..40).map { d("airtag$it") } + d("camera", type = DeviceType.FLOCK_SAFETY_CAMERA)
        fun home(state: MainUiState) = buildHomeUiState(
            state, ServiceFlags(), null as ScanningServiceIpc.BatteryState?, now, zone,
            HomeSensorFeatures(ultrasonicEnabled = false, flipperEnabled = false)
        )
        val loud = home(MainUiState(detections = rows))
        assertEquals(41, loud.needsAttentionTotal)
        assertEquals(41, loud.countsToday.medium)
        val quiet = home(MainUiState(detections = rows, quietedTrackerTypes = airTags))
        assertEquals(1, quiet.needsAttentionTotal)
        assertEquals(listOf("camera"), quiet.needsAttention.map { it.detection.id })
        assertEquals(1, quiet.countsToday.medium)
    }

    @Test
    fun `a card that stays lists its members without the quieted trackers`() {
        val airtag = d("airtag")
        val escalated = d("escalated")
        val camera = d("camera", type = DeviceType.FLOCK_SAFETY_CAMERA)
        val card = correlation(CorrelationType.SPATIAL_CLUSTERING, airtag, escalated, camera)
        val state = MainUiState(
            // "escalated" is HIGH in the stored row now, MEDIUM in the card's snapshot
            detections = listOf(airtag, escalated.copy(threatLevel = ThreatLevel.HIGH), camera),
            quietedTrackerTypes = airTags,
            correlatedThreats = listOf(card)
        )
        val hidden = state.quietedMemberIds(listOf(card))
        assertEquals(setOf("airtag"), hidden)
        assertEquals(listOf("escalated", "camera"), incidentListedMembers(card.detections, hidden).map { it.id })

        assertTrue(state.copy(showQuietedTrackers = true).quietedMemberIds(listOf(card)).isEmpty())
        assertTrue(state.copy(quietedTrackerTypes = emptySet()).quietedMemberIds(listOf(card)).isEmpty())
    }

    @Test
    fun `the card says how many members it leaves out`() {
        assertNull(incidentHiddenMembersLabel(0))
        assertEquals("1 quieted tracker not listed. Use Show in the filter bar to see it.", incidentHiddenMembersLabel(1))
        assertEquals("3 quieted trackers not listed. Use Show in the filter bar to see them.", incidentHiddenMembersLabel(3))
        val members = listOf(d("a"), d("b"))
        assertEquals(members, incidentListedMembers(members, emptySet()))
    }
}
