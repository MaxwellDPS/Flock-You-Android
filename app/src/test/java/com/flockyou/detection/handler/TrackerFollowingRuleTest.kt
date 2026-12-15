package com.flockyou.detection.handler

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When distinct places make a tracker "following" ([TrackerFollowingRule]). Times are invented. */
class TrackerFollowingRuleTest {

    private val min = 60_000L
    private fun places(vararg minutes: Int) = minutes.map { it * min }

    @Test
    fun `the built-in number of places is following whatever the span`() {
        assertTrue(TrackerFollowingRule.isFollowing(places(0, 5, 10), minPlaces = 3))
        assertTrue(TrackerFollowingRule.isFollowing(places(0, 5, 10), minPlaces = 2))
        assertFalse(TrackerFollowingRule.isFollowing(places(0, 5), minPlaces = 3))
        assertFalse(TrackerFollowingRule.isFollowing(emptyList(), minPlaces = 3))
    }

    @Test
    fun `two places a few minutes apart are traffic, not following`() {
        // The drive of 2026-12-15: every tracker had two places 5 to 7 minutes apart
        assertFalse(TrackerFollowingRule.isFollowing(places(0, 5), minPlaces = 2))
        assertFalse(TrackerFollowingRule.isFollowing(places(0, 7), minPlaces = 2))
        assertFalse(TrackerFollowingRule.isFollowing(places(0, 14), minPlaces = 2))
    }

    @Test
    fun `two places a quarter of an hour apart are following when the number is lowered to two`() {
        assertTrue(TrackerFollowingRule.isFollowing(places(0, 15), minPlaces = 2))
        assertTrue(TrackerFollowingRule.isFollowing(places(45, 0), minPlaces = 2))
        // the built-in number is not met by two places, however far apart
        assertFalse(TrackerFollowingRule.isFollowing(places(0, 45), minPlaces = 3))
    }

    @Test
    fun `a raised number is respected`() {
        assertFalse(TrackerFollowingRule.isFollowing(places(0, 5, 10, 15), minPlaces = 5))
        assertTrue(TrackerFollowingRule.isFollowing(places(0, 5, 10, 15, 20), minPlaces = 5))
    }
}
