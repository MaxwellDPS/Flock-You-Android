package com.flockyou.ui.components

import com.flockyou.ai.correlation.CorrelatedThreat
import com.flockyou.util.CopyText

/**
 * The score of a pattern alert together with what it rests on, e.g.
 * "Pattern score 100%, based on 1 detection at 21 locations over 41 minutes".
 *
 * The number is the correlation score (how well the sightings fit the pattern), which is not
 * the probability that someone is being followed. A bare "100% confidence" read that way on an
 * alert built from a single detection, so the percentage is never shown without its basis.
 */
fun correlationScoreLabel(
    score: Float,
    detectionCount: Int,
    locationCount: Int? = null,
    durationMs: Long? = null
): String {
    val percent = (score.coerceIn(0f, 1f) * 100).toInt()
    val basis = buildString {
        append(CopyText.count(detectionCount, "detection"))
        if (locationCount != null && locationCount > 0) append(" at ${CopyText.count(locationCount, "location")}")
        if (durationMs != null && durationMs > 0) append(" over ${CopyText.duration(durationMs)}")
    }
    return "Pattern score $percent%, based on $basis"
}

/** [correlationScoreLabel] for a correlated threat. */
fun CorrelatedThreat.scoreLabel(): String = correlationScoreLabel(
    score = correlationScore,
    detectionCount = detections.size,
    locationCount = metadata?.locationCount,
    durationMs = metadata?.followingDurationMs
)
