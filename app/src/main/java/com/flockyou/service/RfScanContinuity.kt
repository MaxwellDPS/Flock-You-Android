package com.flockyou.service

/**
 * What makes one WiFi scan comparable with the scans before it, for [RfSignalAnalyzer]: the
 * same receiver, no long pause, and a phone that did not go somewhere else. Pure, for tests.
 *
 * Every rule of the analyser that compares scans (jamming indicator, environment change)
 * silently assumed all three. What went wrong, each with the phone lying still:
 *  - the phone's own scan and monitor-mode capture were compared with each other. A scan
 *    covers every channel; a capture batch holds ten seconds of a channel hop that needs half
 *    a minute, and no radar or 6 GHz channels. Starting capture next to forty networks looked
 *    like most of them being knocked out at once: "Possible Jamming", MEDIUM and then HIGH;
 *  - after a pause (deep idle, scanning stopped, receiver restarted) the first scan was
 *    compared with the place the phone was at before the pause;
 *  - one router restarting took all its network names with it, which counted as many networks.
 */
internal object RfScanContinuity {
    /** The receiver a list of access points came from. */
    enum class Source { PLATFORM, MONITOR }

    /**
     * Longest pause between two scans that are still compared. The slowest regular scanning is
     * two minutes, times the battery multiplier; after ten minutes the phone may be anywhere.
     */
    const val MAX_SCAN_GAP_MS = 10 * 60_000L

    /**
     * True when the history must be started afresh before this scan.
     *
     * Detection-lowering change, justification: a comparison across two receivers or a long
     * pause says nothing about the air. Remaining gap: a jammer that is already on when the
     * receiver changes (or when scanning resumes) becomes part of the new baseline and is not
     * reported by this check. The Flipper and sniffer-board jamming checks, the RTS/CTS flood
     * check and the GNSS jamming check do not depend on it.
     */
    fun startsAfresh(lastSource: Source?, source: Source, lastScanAtMs: Long, nowMs: Long): Boolean {
        if (lastSource == null) return false
        if (lastSource != source) return true
        return nowMs - lastScanAtMs !in 0..MAX_SCAN_GAP_MS
    }

}

/**
 * What monitor-mode capture listens to: the user's channel choice (0 = all) and the time on each
 * channel. Batches of different plans are not comparable (one channel hears a fraction of all).
 */
internal data class MonitorPlan(val fixedMhz: Int, val dwellMs: Int) {
    /**
     * How long an access point heard in monitor mode counts as present: one pass over the whole
     * channel plan plus one batch, so that every network that is still on the air has been
     * listened for again before it counts as gone.
     */
    val windowMs: Long
        get() = maxOf(
            MIN_WINDOW_MS,
            com.flockyou.scanner.monitor.MonitorCaptureChannels.frequencies(fixedMhz).size.toLong() * dwellMs
        ) + BATCH_SLACK_MS

    private companion object {
        /** Batches are handed out this often, so an address can be recorded this much late. */
        const val BATCH_SLACK_MS = 10_000L
        const val MIN_WINDOW_MS = 30_000L
    }
}

/**
 * Monitor-mode batches added up to something comparable with a scan: every access point heard
 * within the last pass over the channel plan ([MonitorPlan.windowMs]), newest
 * sighting of each. Not thread-safe (the analyser's lock).
 */
internal class MonitorScanWindow<T : Any> {
    private val heard = LinkedHashMap<String, Pair<T, Long>>()
    private var startedAtMs: Long? = null

    /** The access points on the air now, or null until one whole window has been listened to. */
    fun merge(batch: Map<String, T>, nowMs: Long, windowMs: Long): List<T>? {
        val started = startedAtMs ?: nowMs.also { startedAtMs = it }
        for ((bssid, ap) in batch) heard[bssid] = ap to nowMs
        heard.values.removeAll { (_, at) -> nowMs - at !in 0..windowMs }
        return if (nowMs - started >= windowMs) heard.values.map { it.first } else null
    }

    fun clear() {
        heard.clear()
        startedAtMs = null
    }
}

/**
 * Whether the phone went somewhere while networks disappeared or weakened. Pure, for tests.
 */
internal object RfPhoneMovement {
    /** With significant motion seen, this distance already takes an indoor access point out of range. */
    const val MOVED_WITH_MOTION_METERS = 50.0

    /** Motion this long before the first unusual scan still explains it: about two scan intervals. */
    const val MOTION_LOOKBACK_MS = 60_000L

    /**
     * @param travelledMeters between the positions at the start and now, null when unknown
     * @param fixFresh the position now is a recent one. Underground or in a lift there are no
     *   new fixes, and the old one would read as "did not move"
     * @param lastMotionAtMs last significant motion (walking, riding; not the phone being picked
     *   up), 0 for none, null without the sensor ([com.flockyou.detection.framework.DeviceMotionMonitor])
     * @param sinceMs start of the period in question
     */
    fun moved(travelledMeters: Double?, fixFresh: Boolean, lastMotionAtMs: Long?, sinceMs: Long): Boolean {
        if (JammerTravel.leftBehind(travelledMeters)) return true
        val motion = lastMotionAtMs != null && lastMotionAtMs > 0L && lastMotionAtMs >= sinceMs - MOTION_LOOKBACK_MS
        if (!motion) return false
        // Walking about at home with current positions is staying put; without them, motion decides
        return !fixFresh || travelledMeters == null || travelledMeters >= MOVED_WITH_MOTION_METERS
    }
}

/**
 * Stored row of the WiFi-inferred jamming indicator: readings less than [gapMs] apart at one
 * place belong to one condition and share one row.
 *
 * Every run of readings used to get its own row, and the confirmation of a run ignores the
 * cooldown. Interference that let a few networks through once a minute was therefore a new row
 * and a new HIGH alert every time. Same rule as the Flipper's jamming episodes
 * ([com.flockyou.scanner.flipper.SubGhzHopTiming.EPISODE_GAP_MS]).
 *
 * Detection-lowering change, justification: only repeats are merged. The row keeps counting and
 * its last-seen time advances, a report that is more serious than the row raises it and alerts,
 * and ten quiet minutes or another place start a new row.
 */
internal class JammerEpisodeRow(private val gapMs: Long = EPISODE_GAP_MS) {
    private var key: String? = null
    private var lastAtMs = 0L
    private var latitude: Double? = null
    private var longitude: Double? = null

    /** A jamming-like reading was made: keeps the condition alive. */
    fun touch(nowMs: Long) {
        if (key != null && nowMs - lastAtMs in 0..gapMs) lastAtMs = nowMs
    }

    fun rowKey(nowMs: Long, lat: Double?, lon: Double?): String {
        val current = key
        val same = current != null && nowMs - lastAtMs in 0..gapMs &&
            !JammerTravel.leftBehind(JammerTravel.metres(latitude, longitude, lat, lon))
        lastAtMs = nowMs
        if (same) return current!!
        latitude = lat
        longitude = lon
        // Random: a time could repeat for two conditions in one millisecond
        return (RfSignalAnalyzer.JAMMER_EPISODE_ROW_PREFIX + java.util.UUID.randomUUID()).also { key = it }
    }

    fun clear() {
        key = null
        lastAtMs = 0L
        latitude = null
        longitude = null
    }

    companion object {
        const val EPISODE_GAP_MS = com.flockyou.scanner.flipper.SubGhzHopTiming.EPISODE_GAP_MS
    }
}
