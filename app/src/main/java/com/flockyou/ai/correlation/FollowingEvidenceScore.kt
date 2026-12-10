package com.flockyou.ai.correlation

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod

/**
 * Correlation score of a FOLLOWING_PATTERN, from the evidence behind it.
 *
 * The old score was 0.5 + 0.1 per extra location + 0.2 x duration, so 8 distinct places
 * alone showed "100% confidence" however thin the evidence (one sighting per place, a short
 * span, no handler ever seeing the device move with the user). Now:
 *  - meeting the minimum location count gives [BASE] (0.5), above minCorrelationScore (0.4),
 *    so a real follower is still reported exactly when it was before;
 *  - extra locations add at most [MAX_LOCATION_BONUS] (0.15): location count alone tops out
 *    at 0.65;
 *  - time span adds up to 0.10 (4 h);
 *  - sightings behind the places add up to 0.10 (at least two sightings per place for all);
 *  - a handler that confirmed the device moves with the user (TRACKER_FOLLOWING,
 *    WIFI_FOLLOWING, RF_TPMS_FOLLOWING) adds 0.10;
 *  - the result never exceeds [MAX] (0.95): this is a heuristic, never certainty.
 */
internal object FollowingEvidenceScore {
    const val BASE = 0.5f
    const val MAX_LOCATION_BONUS = 0.15f
    const val MAX = 0.95f
    private const val FULL_SPAN_MS = 4 * 60 * 60 * 1000L

    private val MOVING_WITH_USER = setOf(
        DetectionMethod.TRACKER_FOLLOWING,
        DetectionMethod.WIFI_FOLLOWING,
        DetectionMethod.RF_TPMS_FOLLOWING
    )

    fun isConfirmedMovingWithUser(latest: Detection): Boolean = latest.detectionMethod in MOVING_WITH_USER

    fun score(
        distinctLocations: Int,
        minLocations: Int,
        sightings: Int,
        spanMs: Long,
        movingWithUser: Boolean
    ): Float {
        val extra = (distinctLocations - minLocations).coerceAtLeast(0)
        val locationBonus = (extra * 0.05f).coerceAtMost(MAX_LOCATION_BONUS)
        val spanBonus = 0.10f * (spanMs.toFloat() / FULL_SPAN_MS).coerceIn(0f, 1f)
        val perPlace = if (distinctLocations > 0) sightings.toFloat() / distinctLocations else 0f
        val sightingBonus = 0.10f * ((perPlace - 1f).coerceIn(0f, 1f))
        val movingBonus = if (movingWithUser) 0.10f else 0f
        return (BASE + locationBonus + spanBonus + sightingBonus + movingBonus).coerceIn(0f, MAX)
    }
}
