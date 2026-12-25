package com.flockyou.detection.handler

/**
 * What the phone's own motion says about a tracker that is in range. Pure.
 *
 * The input is the significant-motion sensor (framework/DeviceMotionMonitor): the time it last
 * fired, noted with every tracker sighting. It fires for walking, cycling and riding, not for a
 * phone that lies on a table or is picked up.
 *
 * What it can and cannot show:
 *  - It cannot show that the phone went somewhere: walking around a flat fires it too. "The
 *    tracker came along to another place" stays a matter of positions (DistinctPlaces, which
 *    already ignores position drift of a phone that did not move).
 *  - It can show that the phone did NOT move: then "present for 40 minutes" says only that
 *    the tracker is near where the phone lies, which is equally true of a neighbour's tracker
 *    behind the wall ([phoneMotion], used for the presence term of the analysis).
 *  - It can show that the phone moved and the tracker's signal stayed strong all the same
 *    ([staysCloseAcrossMotion]). A tag that is not carried along does not stay within a metre
 *    or two of a walking person for minutes. This replaces the RSSI-variance condition of the
 *    "in your possession" rule where motion data exists: variance is a weak sign (see
 *    [BleTrackerSignal]), the level holding up across movement is a direct one.
 *
 * Without the sensor, or for the time before monitoring began, everything here answers
 * "unknown" and the analysis is what it was.
 */
object TrackerMotionEvidence {

    enum class PhoneMotion {
        /** No sensor, or the presence began before motion was being watched. */
        UNKNOWN,
        /** Watched for the whole presence, and the sensor did not fire in it. */
        STATIONARY,
        /**
         * The sensor did not fire whenever it was watched, but for at most [MAX_UNWATCHED_MS]
         * of the presence it was not watched (the app was restarted).
         */
        STATIONARY_BUT_FOR_GAP,
        /** The sensor fired while the tracker was present. */
        MOVED
    }

    /** One tracker sighting: time, level and the last motion time known then (null: no sensor). */
    data class Reading(val timestamp: Long, val rssi: Int, val lastMotionAt: Long?)

    /**
     * Motion events at least this far apart must both be followed by strong readings. Three
     * minutes of walking is about 200 m: well beyond the range in which a tag left behind
     * still reads as strong.
     */
    const val MIN_MOTION_SPAN_MS = 3 * 60_000L

    /**
     * Longest part of a presence without a watched sensor that still gives
     * [PhoneMotion.STATIONARY_BUT_FOR_GAP]; the same three minutes of walking. A journey that
     * goes on for longer fires the sensor again once it is watched.
     */
    const val MAX_UNWATCHED_MS = MIN_MOTION_SPAN_MS

    /** As [BleTrackerSignal.MIN_READINGS_FOR_POSSESSION]: "stays strong" needs several readings. */
    const val MIN_READINGS = 3

    /**
     * @param presenceStart start of the tracker's current continuous presence
     * @param lastMotionAt DeviceMotionMonitor.lastMotionAtOrNull() now
     * @param monitoredSince DeviceMotionMonitor.monitoringSinceOrNull() now
     */
    fun phoneMotion(presenceStart: Long, lastMotionAt: Long?, monitoredSince: Long?): PhoneMotion {
        if (lastMotionAt == null) return PhoneMotion.UNKNOWN
        if (lastMotionAt >= presenceStart) return PhoneMotion.MOVED
        // No event since the presence began. That is only "did not move" when the sensor was
        // being watched from the start of it (a restarted process knows nothing of before).
        return if (monitoredSince != null && monitoredSince <= presenceStart) PhoneMotion.STATIONARY
        else PhoneMotion.UNKNOWN
    }

    /**
     * [phoneMotion], and where this process cannot tell because it started after the tracker
     * appeared, what the stored sightings of the presence prove.
     *
     * After a restart of the scanning process the answer used to be "unknown" for the whole
     * presence, so a tracker near a phone that had lain still for hours got the full presence
     * term. Every sighting carries the time since which the sensor was watched without firing
     * ([com.flockyou.detection.framework.MotionStamp]), so each one proves stillness for the
     * time from then to itself.
     *
     * The restart itself: from the last sighting before it to the start of watching in the new
     * process nothing is known. That time is never called still. When all such gaps together
     * are at most [MAX_UNWATCHED_MS] the answer is [PhoneMotion.STATIONARY_BUT_FOR_GAP]: the
     * presence term is capped, and the row says motion was not watched all the time. Longer
     * gaps, and sightings that do not carry the start of watching, stay unknown.
     *
     * Remaining gap: a walk of under three minutes that falls entirely into a restart is not
     * seen. A new place reached in it still counts by its position.
     *
     * @param history the tracker's sightings, any order
     */
    fun phoneMotion(
        presenceStart: Long,
        lastMotionAt: Long?,
        monitoredSince: Long?,
        now: Long,
        history: List<Reading>
    ): PhoneMotion {
        val live = phoneMotion(presenceStart, lastMotionAt, monitoredSince)
        if (live != PhoneMotion.UNKNOWN) return live
        val present = history.filter { it.timestamp in presenceStart..now }
        if (present.any { it.lastMotionAt != null && it.lastMotionAt > 0L && it.lastMotionAt >= presenceStart }) {
            return PhoneMotion.MOVED
        }
        if (lastMotionAt == null || monitoredSince == null) return PhoneMotion.UNKNOWN
        val quiet = present.mapNotNull { r ->
            com.flockyou.detection.framework.MotionStamp.quietSince(r.lastMotionAt)?.let { it to r.timestamp }
        } + (maxOf(lastMotionAt, monitoredSince) to now)
        var knownUntil = presenceStart
        var unwatchedMs = 0L
        for ((from, to) in quiet.sortedBy { it.first }) {
            if (from > knownUntil) unwatchedMs += from - knownUntil
            knownUntil = maxOf(knownUntil, to)
        }
        return when {
            unwatchedMs == 0L -> PhoneMotion.STATIONARY
            unwatchedMs <= MAX_UNWATCHED_MS -> PhoneMotion.STATIONARY_BUT_FOR_GAP
            else -> PhoneMotion.UNKNOWN
        }
    }

    /**
     * True when [readings] (the recent ones of one tracker, any order) were taken after motion
     * events at least [MIN_MOTION_SPAN_MS] apart and average stronger than [possessionRssi],
     * with the readings after the first and after the last of those events each averaging
     * stronger than it too.
     */
    fun staysCloseAcrossMotion(readings: List<Reading>, possessionRssi: Int): Boolean {
        val afterMotion = readings.filter { it.lastMotionAt != null && it.lastMotionAt > 0L && it.timestamp >= it.lastMotionAt }
        if (afterMotion.size < MIN_READINGS) return false
        val firstMotion = afterMotion.minOf { it.lastMotionAt!! }
        val lastMotion = afterMotion.maxOf { it.lastMotionAt!! }
        if (lastMotion - firstMotion < MIN_MOTION_SPAN_MS) return false
        fun strong(list: List<Reading>) = list.isNotEmpty() && list.map { it.rssi }.average() > possessionRssi
        return strong(afterMotion) &&
            strong(afterMotion.filter { it.lastMotionAt == firstMotion }) &&
            strong(afterMotion.filter { it.lastMotionAt == lastMotion })
    }
}
