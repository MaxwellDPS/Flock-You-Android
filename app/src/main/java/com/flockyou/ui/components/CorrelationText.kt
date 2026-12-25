package com.flockyou.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.PersonSearch
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Warning
import androidx.compose.ui.graphics.vector.ImageVector
import com.flockyou.ai.correlation.CorrelatedThreat
import com.flockyou.ai.correlation.CorrelationType
import com.flockyou.data.model.Detection
import com.flockyou.util.CopyText
import java.util.Locale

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

/** "0.823 (82%)": the raw 0..1 score and its percentage. */
internal fun correlationScoreValue(score: Float): String =
    String.format(Locale.ROOT, "%.3f (%d%%)", score, (score.coerceIn(0f, 1f) * 100).toInt())

/** "300000 ms (5m 0s)": the raw window and a readable form. */
internal fun correlationTimeWindowValue(windowMs: Long): String {
    val totalSeconds = windowMs / 1000
    val readable = when {
        totalSeconds < 60 -> "${totalSeconds}s"
        totalSeconds < 3600 -> "${totalSeconds / 60}m ${totalSeconds % 60}s"
        else -> "${totalSeconds / 3600}h ${(totalSeconds % 3600) / 60}m"
    }
    return "$windowMs ms ($readable)"
}

/** Members a pattern lists: all of them except the quieted trackers in [hiddenMemberIds]. Order is kept. */
internal fun listedPatternMembers(members: List<Detection>, hiddenMemberIds: Set<String>): List<Detection> =
    if (hiddenMemberIds.isEmpty()) members else members.filterNot { it.id in hiddenMemberIds }

/** Said under the member list when quieted trackers are left out of it; null when none is. */
internal fun quietedMembersNote(hidden: Int): String? = when {
    hidden <= 0 -> null
    hidden == 1 -> "1 member is a tracker you quieted, so it is not listed."
    else -> "$hidden members are trackers you quieted, so they are not listed."
}

/** Icon of each pattern type. */
fun CorrelationType.toIcon(): ImageVector = when (this) {
    CorrelationType.IMSI_CATCHER_COMBO -> Icons.Default.CellTower
    CorrelationType.FOLLOWING_PATTERN -> Icons.Default.PersonSearch
    CorrelationType.COORDINATED_SURVEILLANCE -> Icons.Default.Groups
    CorrelationType.TRACKER_NETWORK -> Icons.Default.Sensors
    CorrelationType.SPATIAL_CLUSTERING -> Icons.Default.LocationOn
    CorrelationType.TIMING_CORRELATION -> Icons.Default.Schedule
    CorrelationType.BROADBAND_JAMMING -> Icons.Default.Warning
}
