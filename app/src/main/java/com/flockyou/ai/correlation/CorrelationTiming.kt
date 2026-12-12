package com.flockyou.ai.correlation

import com.flockyou.data.model.Detection

/**
 * Time rules of the correlation analysis.
 *
 * A stored detection row covers a span: `timestamp` is when the device was first seen,
 * `lastSeenTimestamp` when it was last seen. "Were these there together?" is a question about
 * those spans, not about the first-seen instants: comparing first-seen times dropped every
 * device that stays (the ones that matter most) out of the analysis after one window.
 */
internal object CorrelationTiming {

    /** When the row was last seen (never before it was first seen). */
    fun lastSeenAt(detection: Detection): Long = maxOf(detection.timestamp, detection.lastSeenTimestamp)

    /**
     * The shortest stretch of time that holds a sighting of every one of [detections]:
     * 0 when all were present at the same moment, otherwise the gap from the first one to
     * leave to the last one to arrive. For rows seen only once (first seen = last seen) this
     * is latest minus earliest timestamp, the value the analysis used before.
     */
    fun presenceSpanMs(detections: List<Detection>): Long {
        if (detections.isEmpty()) return 0L
        val lastArrival = detections.maxOf { it.timestamp }
        val firstDeparture = detections.minOf { lastSeenAt(it) }
        return (lastArrival - firstDeparture).coerceAtLeast(0L)
    }
}
