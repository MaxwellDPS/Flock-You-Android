package com.flockyou.detection.tpms

import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TpmsFollowingScorerTest {

    private val config = TpmsConfig()
    private val t0 = 1_700_000_000_000L
    private val min = 60_000L

    /** A sighting [meters] north of the start, [minutes] after it. */
    private fun sighting(id: String, minutes: Long, meters: Int?, rssi: Int = -70) = TpmsSighting(
        sensorId = id,
        protocol = "Schrader GG4",
        pressureKpa = 230.0,
        temperatureC = 20.0,
        frequencyHz = 433_920_000L,
        rssi = rssi,
        timestamp = t0 + minutes * min,
        latitude = meters?.let { 52.0 + it / 111_320.0 },
        longitude = meters?.let { 13.0 }
    )

    private fun record(vararg s: TpmsSighting): TpmsSensorRecord =
        s.fold(null as TpmsSensorRecord?) { acc, x -> TpmsFollowingScorer.record(acc, x, config) }!!

    @Test
    fun `single sighting is not following`() {
        val a = TpmsFollowingScorer.assess(record(sighting("A", 0, 0)), config)
        assertFalse(a.isFollowing)
        assertEquals(1, a.distinctLocations)
        assertEquals(ThreatLevel.INFO, a.threatLevel)
        assertEquals(0, a.score)
    }

    @Test
    fun `repeated frames at one place stay one place`() {
        val r = record(sighting("A", 0, 0), sighting("A", 1, 100), sighting("A", 20, 300), sighting("A", 300, 50))
        assertEquals(1, r.places.size)
        assertEquals(4, r.sightingCount)
        assertFalse(TpmsFollowingScorer.assess(r, config).isFollowing)
    }

    @Test
    fun `places closer in time than the gap are not counted separately`() {
        // Driving past: 3 frames within 3 minutes over 4 km
        val r = record(sighting("A", 0, 0), sighting("A", 1, 2_000), sighting("A", 3, 4_000))
        assertEquals(1, r.places.size)
    }

    @Test
    fun `two places in one encounter are not reported`() {
        val a = TpmsFollowingScorer.assess(record(sighting("A", 0, 0), sighting("A", 8, 5_000)), config)
        assertEquals(2, a.distinctLocations)
        assertFalse(a.isFollowing)
    }

    @Test
    fun `three distinct places in one encounter is medium`() {
        val a = TpmsFollowingScorer.assess(
            record(sighting("A", 0, 0), sighting("A", 7, 4_000), sighting("A", 15, 9_000)), config
        )
        assertTrue(a.isFollowing)
        assertEquals(3, a.distinctLocations)
        assertEquals(1, a.episodes)
        assertEquals(50, a.score)
        assertEquals(ThreatLevel.MEDIUM, a.threatLevel)
    }

    @Test
    fun `long shared motorway stays medium`() {
        val r = record(
            sighting("A", 0, 0), sighting("A", 6, 8_000), sighting("A", 12, 16_000),
            sighting("A", 18, 24_000), sighting("A", 24, 32_000), sighting("A", 29, 40_000)
        )
        val a = TpmsFollowingScorer.assess(r, config)
        assertEquals(6, a.distinctLocations)
        assertEquals(ThreatLevel.MEDIUM, a.threatLevel)
    }

    @Test
    fun `re-encounter at a second place after a long gap is reported`() {
        val a = TpmsFollowingScorer.assess(record(sighting("A", 0, 0), sighting("A", 90, 12_000)), config)
        assertTrue(a.isFollowing)
        assertEquals(2, a.episodes)
        assertEquals(ThreatLevel.LOW, a.threatLevel)
    }

    @Test
    fun `three places with a re-encounter is high`() {
        val a = TpmsFollowingScorer.assess(
            record(sighting("A", 0, 0), sighting("A", 7, 4_000), sighting("A", 15, 9_000), sighting("A", 80, 20_000)),
            config
        )
        assertEquals(4, a.distinctLocations)
        assertEquals(2, a.episodes)
        assertEquals(ThreatLevel.HIGH, a.threatLevel)
        assertTrue(a.score in 70..89)
    }

    @Test
    fun `never critical and score stays in the high band`() {
        var r: TpmsSensorRecord? = null
        for (day in 0L..5L) for (i in 0..3) {
            r = TpmsFollowingScorer.record(r, sighting("A", day * 24 * 60 + i * 10L, (day * 4 + i).toInt() * 3_000), config)
        }
        val a = TpmsFollowingScorer.assess(r!!, config)
        assertEquals(ThreatLevel.HIGH, a.threatLevel)
        assertEquals(89, a.score)
    }

    @Test
    fun `same place on two days is not following`() {
        // A neighbour's car heard at home on different days
        val a = TpmsFollowingScorer.assess(record(sighting("A", 0, 0), sighting("A", 24 * 60, 50)), config)
        assertEquals(1, a.distinctLocations)
        assertEquals(2, a.days)
        assertFalse(a.isFollowing)
    }

    @Test
    fun `sightings without position never make a place`() {
        val r = record(sighting("A", 0, null), sighting("A", 40, null), sighting("A", 90, null))
        assertEquals(0, r.places.size)
        assertEquals(3, r.episodeStarts.size)
        assertFalse(TpmsFollowingScorer.assess(r, config).isFollowing)
    }

    @Test
    fun `own vehicle candidate is reported but held at low`() {
        val r = record(sighting("A", 0, 0), sighting("A", 7, 4_000), sighting("A", 15, 9_000), sighting("A", 80, 20_000))
        val a = TpmsFollowingScorer.assess(r, config, ownVehicleCandidate = true)
        assertTrue(a.isFollowing)
        assertTrue(a.ownVehicleCandidate)
        assertEquals(ThreatLevel.LOW, a.threatLevel)
        assertTrue(a.score <= 49)
    }

    @Test
    fun `evidence older than the retention is dropped`() {
        val old = record(sighting("A", 0, 0), sighting("A", 7, 4_000), sighting("A", 15, 9_000))
        val later = TpmsFollowingScorer.record(old, sighting("A", 15L * 24 * 60, 30_000), config)
        assertEquals(1, later.places.size)
        assertEquals(1, later.episodeStarts.size)
        assertEquals(1, later.days.size)
        assertFalse(TpmsFollowingScorer.assess(later, config).isFollowing)
    }

    @Test
    fun `record keeps last known pressure when a frame has none`() {
        val r = TpmsFollowingScorer.record(
            record(sighting("A", 0, 0)), sighting("A", 1, 0).copy(pressureKpa = null, rssi = -55), config
        )
        assertEquals(230.0, r.lastPressureKpa!!, 0.01)
        assertEquals(-55, r.lastRssi)
    }

    @Test
    fun `one afternoon is one day where the UTC day changes in it`() {
        val zone = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/Los_Angeles"))
            // 2023-11-14 15:55 and 16:05 in Los Angeles, either side of midnight UTC
            val midnightUtc = 1_700_006_400_000L
            val r = record(
                sighting("A", 0, 0).copy(timestamp = midnightUtc - 5 * min),
                sighting("A", 0, 0).copy(timestamp = midnightUtc + 5 * min)
            )
            assertEquals(1, r.days.size)
        } finally {
            java.util.TimeZone.setDefault(zone)
        }
    }
}
