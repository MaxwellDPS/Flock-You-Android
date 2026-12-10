package com.flockyou.detection.remoteid

import com.flockyou.data.BlePattern
import com.flockyou.data.DetectionSettings
import com.flockyou.data.WifiPattern
import com.flockyou.data.model.DetectionMethod
import com.flockyou.detection.config.DetectionConstants.RemoteIdFlight

/**
 * What a Remote ID drone is doing relative to the phone, judged from its flight track by
 * [DroneFlightPatternAnalyzer]. Each pattern has its own detection method, score, alert
 * wording and settings toggle.
 *
 * @param headline notification title and first half of the stored pattern line
 * @param shortLabel map label
 */
enum class DroneFlightPattern(
    val method: DetectionMethod,
    val score: Int,
    val headline: String,
    val shortLabel: String,
    private val blePattern: BlePattern,
    private val wifiPattern: WifiPattern
) {
    INTERCEPT(
        DetectionMethod.DRONE_INTERCEPT, RemoteIdFlight.SCORE_INTERCEPT,
        "Drone approaching your position", "Approaching you",
        BlePattern.DRONE_APPROACH, WifiPattern.DRONE_APPROACH
    ),
    CIRCLING(
        DetectionMethod.DRONE_CIRCLING, RemoteIdFlight.SCORE_CIRCLING,
        "Drone circling your position", "Circling you",
        BlePattern.DRONE_CIRCLING, WifiPattern.DRONE_CIRCLING
    ),

    /** The phone moves and the drone keeps station on it. Not a kind of circling: judged separately. */
    FOLLOWING(
        DetectionMethod.DRONE_FOLLOWING, RemoteIdFlight.SCORE_FOLLOWING,
        "Drone following you", "Following you",
        BlePattern.DRONE_FOLLOWING, WifiPattern.DRONE_FOLLOWING
    );

    /**
     * Whether the user's settings ask for this pattern for a drone heard on [transport]. The
     * toggles sit next to the Remote ID toggle of each radio, like Remote ID reception itself.
     */
    fun isEnabled(settings: DetectionSettings, transport: RemoteIdTransport): Boolean =
        if (transport.isWifi) wifiPattern in settings.enabledWifiPatterns else blePattern in settings.enabledBlePatterns

    companion object {
        private val methods: Set<DetectionMethod> = values().map { it.method }.toSet()

        fun fromName(name: String?): DroneFlightPattern? = name?.let { n -> values().firstOrNull { it.name == n } }

        fun fromMethod(method: DetectionMethod): DroneFlightPattern? = values().firstOrNull { it.method == method }

        /** Patterns enabled for a drone heard on [transport]. */
        fun enabledFor(settings: DetectionSettings, transport: RemoteIdTransport): Set<DroneFlightPattern> =
            values().filter { it.isEnabled(settings, transport) }.toSet()

        /**
         * True for every method a Remote ID drone's row can carry: the plain broadcast and the
         * flight patterns the row is raised to. Use this, not `== DRONE_REMOTE_ID`, to recognise
         * a Remote ID row.
         */
        fun isRemoteIdMethod(method: DetectionMethod): Boolean =
            method == DetectionMethod.DRONE_REMOTE_ID || method in methods
    }
}

/** A pattern found in a track, with the numbers that describe it. */
data class DroneFlightFinding(val pattern: DroneFlightPattern, val detail: String) {
    /** "Drone approaching your position: 240 m, closing at 12 m/s". */
    val text: String get() = "${pattern.headline}: $detail"
}

/** Result of one analysis of a drone's track. */
data class DroneFlightAssessment(val status: Status, val findings: List<DroneFlightFinding> = emptyList()) {

    enum class Status(val displayText: String) {
        /** Too few positions, or too short a time, to judge any pattern. */
        NOT_ENOUGH_DATA("Flight pattern: not enough positions yet"),

        /** The phone's own position is not known, so nothing relative to it can be judged. */
        PHONE_POSITION_UNKNOWN("Flight pattern: cannot be judged without this phone's location"),

        /** The drone reports that it is on the ground. */
        NOT_FLYING("On the ground"),

        /** Judged, and none of the enabled patterns applies. */
        NO_PATTERN("No approach, orbit or following pattern"),
        PATTERN("Flight pattern found");

        companion object {
            fun fromName(name: String?): Status? = name?.let { n -> values().firstOrNull { it.name == n } }
        }
    }

    /** The most serious finding. */
    val primary: DroneFlightFinding? get() = findings.maxByOrNull { it.pattern.score }

    fun finding(pattern: DroneFlightPattern): DroneFlightFinding? = findings.firstOrNull { it.pattern == pattern }
}

/**
 * Alert bookkeeping of one drone: turns the stream of assessments into at most one alert per
 * pattern episode.
 *
 * An episode starts when a pattern is first found and ends only after the pattern has been
 * absent for [RemoteIdFlight.EPISODE_END_GRACE_MS], so a pattern that flickers at a threshold
 * is one episode. Independently of episodes, two alerts for the same pattern are at least
 * [RemoteIdFlight.ALERT_COOLDOWN_MS] apart. An episode that starts inside the cooldown gets no
 * alert at all (the user was told minutes ago).
 *
 * Not thread safe: [RemoteIdTracker] calls it under its own lock.
 */
class DroneFlightEpisodes(
    private val endGraceMs: Long = RemoteIdFlight.EPISODE_END_GRACE_MS,
    private val cooldownMs: Long = RemoteIdFlight.ALERT_COOLDOWN_MS
) {
    private class State {
        var active = false
        var startedAt = 0L
        var lastFoundAt = 0L
        var lastAlertAt: Long? = null
    }

    private val states = HashMap<DroneFlightPattern, State>()

    /** @return the findings to alert the user about now (usually none) */
    fun onAssessment(assessment: DroneFlightAssessment, now: Long): List<DroneFlightFinding> {
        val alerts = ArrayList<DroneFlightFinding>(1)
        for (pattern in DroneFlightPattern.values()) {
            val finding = assessment.finding(pattern)
            val state = states[pattern]
            if (finding == null) {
                // Also when the pattern could not be judged this time: absence is absence
                if (state != null && state.active && now - state.lastFoundAt >= endGraceMs) state.active = false
                continue
            }
            val s = state ?: State().also { states[pattern] = it }
            // A gap longer than the grace period between two findings ended the old episode,
            // even if no assessment happened in between to notice it
            if (s.active && now - s.lastFoundAt >= endGraceMs) s.active = false
            if (!s.active) {
                s.active = true
                s.startedAt = now
                val lastAlert = s.lastAlertAt
                if (lastAlert == null || now - lastAlert >= cooldownMs) {
                    s.lastAlertAt = now
                    alerts += finding
                }
            }
            s.lastFoundAt = now
        }
        return alerts
    }

    /** When the current episode of [pattern] started, or null when there is none. */
    fun activeSince(pattern: DroneFlightPattern): Long? = states[pattern]?.takeIf { it.active }?.startedAt

    /** Take over the state of a second record of the same drone, so a merge cannot re-alert. */
    fun mergeFrom(other: DroneFlightEpisodes) {
        for ((pattern, theirs) in other.states) {
            val mine = states.getOrPut(pattern) { State() }
            if (theirs.active && (!mine.active || theirs.startedAt < mine.startedAt)) mine.startedAt = theirs.startedAt
            mine.active = mine.active || theirs.active
            mine.lastFoundAt = maxOf(mine.lastFoundAt, theirs.lastFoundAt)
            val a = mine.lastAlertAt
            val b = theirs.lastAlertAt
            mine.lastAlertAt = if (a == null) b else if (b == null) a else maxOf(a, b)
        }
    }
}
