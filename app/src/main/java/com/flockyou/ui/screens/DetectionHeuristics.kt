package com.flockyou.ui.screens

import com.flockyou.data.model.Detection
import com.flockyou.ui.components.measuredDbm

/*
 * Heuristic context of a detection (manifest 3e). Drawn by the "Threat score" group of [detectionTechGroups].
 */

/** Signal confidence label and adjustment for [detection]; no bonus or penalty without a dBm measurement. */
internal fun heuristicSignalConfidence(detection: Detection): Pair<String, String> = when {
    detection.measuredDbm() == null -> "Unknown" to "±0%"
    detection.rssi > -50 -> "Excellent" to "+10%"
    detection.rssi > -60 -> "Good" to "+5%"
    detection.rssi > -80 -> "Medium" to "±0%"
    detection.rssi > -90 -> "Weak" to "-10%"
    else -> "Very Weak" to "-20%"
}

/** Persistence label, adjustment and explanation for a seen count. */
internal fun heuristicPersistence(seenCount: Int): Triple<String, String, String> = when {
    seenCount >= 10 -> Triple("High Persistence", "+20%", "Seen frequently - increased confidence")
    seenCount >= 5 -> Triple("Moderate Persistence", "+10%", "Multiple sightings confirm presence")
    seenCount >= 2 -> Triple("Low Persistence", "+5%", "Seen more than once")
    else -> Triple("Single Detection", "-20%", "Only seen once - lower confidence")
}
