package com.flockyou.ai.correlation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowingEvidenceScoreTest {

    private val minScore = com.flockyou.ai.correlation.CorrelationConfig().minCorrelationScore

    @Test
    fun `location count alone never reaches 100 percent`() {
        // Old formula: 0.5 + 5 * 0.1 = 1.0 at 8 places
        val s = FollowingEvidenceScore.score(distinctLocations = 8, minLocations = 3, sightings = 8, spanMs = 0, movingWithUser = false)
        assertEquals(0.65f, s, 0.001f)
        val many = FollowingEvidenceScore.score(distinctLocations = 40, minLocations = 3, sightings = 40, spanMs = 0, movingWithUser = false)
        assertEquals(0.65f, many, 0.001f)
    }

    @Test
    fun `a minimal real follower still clears the reporting threshold`() {
        val s = FollowingEvidenceScore.score(distinctLocations = 3, minLocations = 3, sightings = 3, spanMs = 0, movingWithUser = false)
        assertTrue(s >= minScore)
    }

    @Test
    fun `strong evidence scores high but is capped below certainty`() {
        val s = FollowingEvidenceScore.score(distinctLocations = 10, minLocations = 3, sightings = 30,
            spanMs = 5 * 60 * 60 * 1000L, movingWithUser = true)
        assertEquals(FollowingEvidenceScore.MAX, s, 0.001f)
        assertTrue(s < 1f)
        val weaker = FollowingEvidenceScore.score(distinctLocations = 10, minLocations = 3, sightings = 10,
            spanMs = 5 * 60 * 60 * 1000L, movingWithUser = false)
        assertTrue(weaker < s)
    }
}
