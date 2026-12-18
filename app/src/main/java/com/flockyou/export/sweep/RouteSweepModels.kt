package com.flockyou.export.sweep

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel

/** The time range a sweep report covers. */
data class SweepWindow(val startMs: Long, val endMs: Long, val label: String) {
    init {
        require(endMs >= startMs) { "window ends before it starts" }
    }

    operator fun contains(timeMs: Long): Boolean = timeMs in startMs..endMs
}

/** Whether a device was first recorded inside the window or was already known before it. */
enum class Novelty(val displayName: String) {
    NEW("New"),
    PREVIOUSLY_SEEN("Previously seen")
}

/**
 * One detection row that was seen during the window.
 *
 * @property pointTimeMs when the row's stored location was recorded (its last sighting), or null
 *   when the row has no location or was seen again after the window, in which case the stored
 *   location belongs to that later sighting and says nothing about this window.
 */
data class SweepEntry(
    val detection: Detection,
    val novelty: Novelty,
    val pointTimeMs: Long?
) {
    val hasPoint: Boolean get() = pointTimeMs != null
}

/** A located detection on the trace, in time order. */
data class TracePoint(
    val latitude: Double,
    val longitude: Double,
    val timeMs: Long,
    val detectionId: String,
    val label: String,
    val threatLevel: ThreatLevel
)

/** Where a device was observed. [estimated] points come from the user's position at that time. */
data class SightingPoint(
    val latitude: Double,
    val longitude: Double,
    val timeMs: Long,
    val estimated: Boolean
)

enum class FollowerEvidence(val displayName: String, val explanation: String) {
    SEPARATED_SIGHTINGS(
        "Seen at separated points",
        "A short-range device (WiFi/Bluetooth) was observed at places too far apart to be one fixed installation, five minutes or more apart"
    ),
    DETECTOR_FLAGGED(
        "Flagged as following by the detector",
        "The live detector, which sees every sighting, classified this device as following"
    )
}

/** A device that appears to have travelled with the user. */
data class FollowerFinding(
    val identity: String,
    val label: String,
    val deviceType: DeviceType,
    val protocol: DetectionProtocol,
    val threatLevel: ThreatLevel,
    val evidence: Set<FollowerEvidence>,
    val points: List<SightingPoint>,
    val maxSeparationMeters: Double,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    val detectionIds: List<String>
)

/** Per-window summary built by [RouteSweepGenerator]. Pure data: every renderer works from this. */
data class RouteSweepReport(
    val window: SweepWindow,
    val generatedAtMs: Long,
    val entries: List<SweepEntry>,
    val trace: List<TracePoint>,
    val pathLengthMeters: Double,
    val countsByProtocol: Map<DetectionProtocol, Int>,
    val countsByThreatLevel: Map<ThreatLevel, Int>,
    val newCount: Int,
    val previouslySeenCount: Int,
    val followers: List<FollowerFinding>,
    val topThreats: List<Detection>,
    val caveats: List<String>
) {
    val totalCount: Int get() = entries.size
    val locatedCount: Int get() = trace.size
    val isEmpty: Boolean get() = entries.isEmpty()
}
