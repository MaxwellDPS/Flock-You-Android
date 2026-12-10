package com.flockyou.detection.remoteid

import com.flockyou.detection.config.DetectionConstants.RemoteIdFlight
import com.flockyou.detection.remoteid.DroneFlightAssessment.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DroneFlightEpisodesTest {

    private val t0 = 1_700_000_000_000L
    private val grace = RemoteIdFlight.EPISODE_END_GRACE_MS
    private val cooldown = RemoteIdFlight.ALERT_COOLDOWN_MS

    private fun found(vararg patterns: DroneFlightPattern) =
        DroneFlightAssessment(Status.PATTERN, patterns.map { DroneFlightFinding(it, "detail") })

    private val nothing = DroneFlightAssessment(Status.NO_PATTERN)
    private val notJudged = DroneFlightAssessment(Status.PHONE_POSITION_UNKNOWN)

    @Test
    fun `pattern start alerts once and its continuation does not`() {
        val episodes = DroneFlightEpisodes()
        assertTrue(episodes.onAssessment(nothing, t0).isEmpty())
        assertNull(episodes.activeSince(DroneFlightPattern.INTERCEPT))

        val alerts = episodes.onAssessment(found(DroneFlightPattern.INTERCEPT), t0 + 6_000)
        assertEquals(listOf(DroneFlightPattern.INTERCEPT), alerts.map { it.pattern })
        assertEquals(t0 + 6_000, episodes.activeSince(DroneFlightPattern.INTERCEPT))

        for (i in 2..20) {
            assertTrue(episodes.onAssessment(found(DroneFlightPattern.INTERCEPT), t0 + i * 6_000L).isEmpty())
        }
    }

    @Test
    fun `flickering pattern is one episode`() {
        val episodes = DroneFlightEpisodes()
        assertEquals(1, episodes.onAssessment(found(DroneFlightPattern.CIRCLING), t0).size)
        var now = t0
        // On, off, on, off... with gaps shorter than the grace period, for longer than the cooldown
        while (now < t0 + cooldown * 2) {
            now += grace / 3
            assertTrue(episodes.onAssessment(nothing, now).isEmpty())
            now += grace / 3
            assertTrue(episodes.onAssessment(found(DroneFlightPattern.CIRCLING), now).isEmpty())
        }
        assertEquals(t0, episodes.activeSince(DroneFlightPattern.CIRCLING))
    }

    @Test
    fun `new episode inside the cooldown does not alert`() {
        val episodes = DroneFlightEpisodes()
        assertEquals(1, episodes.onAssessment(found(DroneFlightPattern.INTERCEPT), t0).size)
        // Gone for longer than the grace period: the episode is over
        assertTrue(episodes.onAssessment(nothing, t0 + grace + 1_000).isEmpty())
        assertNull(episodes.activeSince(DroneFlightPattern.INTERCEPT))
        // Back one minute later: a new episode, but the user was alerted a minute ago
        assertTrue(episodes.onAssessment(found(DroneFlightPattern.INTERCEPT), t0 + 60_000).isEmpty())
        assertNotNull(episodes.activeSince(DroneFlightPattern.INTERCEPT))
    }

    @Test
    fun `new episode after the cooldown alerts again`() {
        val episodes = DroneFlightEpisodes()
        assertEquals(1, episodes.onAssessment(found(DroneFlightPattern.INTERCEPT), t0).size)
        assertTrue(episodes.onAssessment(nothing, t0 + grace + 1_000).isEmpty())
        assertEquals(1, episodes.onAssessment(found(DroneFlightPattern.INTERCEPT), t0 + cooldown + 1_000).size)
    }

    @Test
    fun `episode that outlasts the cooldown does not alert a second time`() {
        val episodes = DroneFlightEpisodes()
        assertEquals(1, episodes.onAssessment(found(DroneFlightPattern.CIRCLING), t0).size)
        var now = t0
        while (now < t0 + cooldown * 3) {
            now += 6_000
            assertTrue(episodes.onAssessment(found(DroneFlightPattern.CIRCLING), now).isEmpty())
        }
    }

    @Test
    fun `episode ends without an assessment in between when findings are far apart`() {
        val episodes = DroneFlightEpisodes()
        assertEquals(1, episodes.onAssessment(found(DroneFlightPattern.INTERCEPT), t0).size)
        // No assessment at all for longer than the cooldown (drone out of range), then back
        assertEquals(1, episodes.onAssessment(found(DroneFlightPattern.INTERCEPT), t0 + cooldown + 5_000).size)
    }

    @Test
    fun `patterns are tracked independently`() {
        val episodes = DroneFlightEpisodes()
        assertEquals(1, episodes.onAssessment(found(DroneFlightPattern.INTERCEPT), t0).size)
        // The approach turns into an orbit: a different pattern, its own alert
        val alerts = episodes.onAssessment(found(DroneFlightPattern.CIRCLING), t0 + 20_000)
        assertEquals(listOf(DroneFlightPattern.CIRCLING), alerts.map { it.pattern })
        // Both at once later: neither is new
        assertTrue(episodes.onAssessment(found(DroneFlightPattern.INTERCEPT, DroneFlightPattern.CIRCLING), t0 + 26_000).isEmpty())
    }

    @Test
    fun `not judged counts as absence only after the grace period`() {
        val episodes = DroneFlightEpisodes()
        assertEquals(1, episodes.onAssessment(found(DroneFlightPattern.FOLLOWING), t0).size)
        assertTrue(episodes.onAssessment(notJudged, t0 + 10_000).isEmpty())
        assertNotNull(episodes.activeSince(DroneFlightPattern.FOLLOWING))
        assertTrue(episodes.onAssessment(notJudged, t0 + grace + 10_000).isEmpty())
        assertNull(episodes.activeSince(DroneFlightPattern.FOLLOWING))
    }

    @Test
    fun `merge keeps the alert history so the merged drone does not alert again`() {
        val a = DroneFlightEpisodes()
        val b = DroneFlightEpisodes()
        assertEquals(1, b.onAssessment(found(DroneFlightPattern.INTERCEPT), t0).size)
        a.mergeFrom(b)
        assertEquals(t0, a.activeSince(DroneFlightPattern.INTERCEPT))
        assertTrue(a.onAssessment(found(DroneFlightPattern.INTERCEPT), t0 + 6_000).isEmpty())
        // Still inside the cooldown after the episode ended
        assertTrue(a.onAssessment(nothing, t0 + grace + 7_000).isEmpty())
        assertTrue(a.onAssessment(found(DroneFlightPattern.INTERCEPT), t0 + 120_000).isEmpty())
    }
}
