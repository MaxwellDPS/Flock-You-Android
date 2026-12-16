package com.flockyou.scanner.probes

/**
 * The authorization gate of the WiFi presence check ("active confirm"): the one feature of
 * the app that makes the phone's own WiFi radio send a frame to somebody else's device.
 *
 * [evaluate] is the single decision. The scanning service calls it for the banner state
 * and again directly before the frame is requested (`ActiveConfirmController`); nothing is
 * sent unless it returns [Decision.Open]. Pure: unit tested in `ActiveConfirmGateTest`.
 */
object ActiveConfirmGate {

    /** Why the gate is shut. [text] is shown to the user. */
    enum class Refusal(val text: String) {
        FEATURE_NOT_IN_BUILD("Monitor mode is not part of this build"),
        SCANNING_STOPPED("Scanning is stopped"),
        PROBES_OFF("Active probes are switched off"),
        CATEGORY_OFF("Digital probes are switched off"),
        NO_AUTHORIZATION("No authorization recorded for active probes"),
        AUTHORIZATION_EXPIRED("The active-probe authorization has expired"),
        AUTHORIZATION_INTEGRITY("The authorization note/timestamp integrity check failed"),
        INVALID_GEOFENCE("The authorized area is incomplete or invalid"),
        NO_PROBE_CONSENT("No consent recorded for the WiFi presence check"),
        LOCATION_UNKNOWN("Current location is unknown, so the authorized area cannot be checked"),
        OUTSIDE_GEOFENCE("Current location is outside the authorized area"),
        DAEMON_UNKNOWN("The monitor-mode service has not been reached"),
        DAEMON_NO_ACTION("The monitor-mode service on this image cannot send frames")
    }

    sealed class Decision {
        object Open : Decision()
        data class Refused(val reason: Refusal) : Decision()

        val isOpen: Boolean get() = this is Open
    }

    /**
     * @param featureEnabled `OemFeatureFlags.WIFI_MONITOR_ENABLED`
     * @param scanning the scanning service is scanning, so its foreground notification (which
     *   carries the "active confirm on" line) is showing
     * @param latitude / [longitude] the phone's current position, null when there is no
     *   recent fix. Only looked at when the authorization has a geofence; unknown then
     *   means refused.
     * @param daemonCanAction what the daemon's `HELLO` said (`action=1`); null = not asked yet
     */
    fun evaluate(
        featureEnabled: Boolean,
        scanning: Boolean,
        settings: ActiveProbeSettings,
        latitude: Double?,
        longitude: Double?,
        daemonCanAction: Boolean?,
        nowMs: Long = System.currentTimeMillis(),
        locationTimestampMs: Long? = null
    ): Decision {
        val probe = ProbeCatalog.WIFI_PRESENCE_CHECK
        val authorization = ActiveProbeAuthorization.evaluate(
            settings, probe, latitude, longitude, nowMs, locationTimestampMs
        )
        val refusal = when {
            !featureEnabled -> Refusal.FEATURE_NOT_IN_BUILD
            !scanning -> Refusal.SCANNING_STOPPED
            else -> when (authorization.denial) {
                ActiveProbeAuthorization.Denial.PROBES_OFF -> Refusal.PROBES_OFF
                ActiveProbeAuthorization.Denial.CATEGORY_OFF -> Refusal.CATEGORY_OFF
                ActiveProbeAuthorization.Denial.NO_AUTHORIZATION -> Refusal.NO_AUTHORIZATION
                ActiveProbeAuthorization.Denial.EXPIRED -> Refusal.AUTHORIZATION_EXPIRED
                ActiveProbeAuthorization.Denial.INTEGRITY -> Refusal.AUTHORIZATION_INTEGRITY
                ActiveProbeAuthorization.Denial.NO_PROBE_CONSENT -> Refusal.NO_PROBE_CONSENT
                ActiveProbeAuthorization.Denial.INVALID_FENCE -> Refusal.INVALID_GEOFENCE
                ActiveProbeAuthorization.Denial.LOCATION_UNKNOWN -> Refusal.LOCATION_UNKNOWN
                ActiveProbeAuthorization.Denial.OUTSIDE_GEOFENCE -> Refusal.OUTSIDE_GEOFENCE
                null -> when {
                    daemonCanAction == null -> Refusal.DAEMON_UNKNOWN
                    !daemonCanAction -> Refusal.DAEMON_NO_ACTION
                    else -> null
                }
            }
        }
        return if (refusal == null) Decision.Open else Decision.Refused(refusal)
    }

    private fun categoryEnabled(settings: ActiveProbeSettings, category: ProbeCategory): Boolean = when (category) {
        ProbeCategory.PUBLIC_SAFETY -> settings.publicSafetyProbesEnabled
        ProbeCategory.INFRASTRUCTURE -> settings.infrastructureProbesEnabled
        ProbeCategory.INDUSTRIAL -> settings.industrialProbesEnabled
        ProbeCategory.PHYSICAL_ACCESS -> settings.physicalAccessProbesEnabled
        ProbeCategory.DIGITAL -> settings.digitalProbesEnabled
    }

    private const val CLOCK_SLACK_MS = AUTHORIZATION_CLOCK_SLACK_MS
}

/**
 * What the limiter remembers, in the form it is stored: wall-clock ms of the last frame
 * and of the last frame per target. Targets are named by [ActiveConfirmRateLimiter.targetKey]
 * (a digest), never by their address.
 */
data class ActiveConfirmPacing(
    val lastSentAtMs: Long? = null,
    val targets: List<Pair<String, Long>> = emptyList()
)

/**
 * App-side limits on the presence check, stricter than the daemon's one frame per second:
 * at most one frame every [minIntervalMs] overall, and one device is not asked again for
 * [perTargetCooldownMs]. A slot is taken when a frame is requested, whatever the outcome,
 * so an error is never a reason for a quick second frame.
 *
 * The state is stored ([snapshot] / [restore], `ActiveConfirmControlRepository`), so ending
 * the scanning process does not reset the limits. Times are wall clock because they have to
 * survive a restart; a clock set backwards fails closed: the limiter stays shut until the
 * clock has passed the recorded time again (the request ids behave the same way).
 *
 * Not thread safe: the controller handles one request at a time.
 */
class ActiveConfirmRateLimiter(
    private val minIntervalMs: Long = MIN_INTERVAL_MS,
    private val perTargetCooldownMs: Long = PER_TARGET_COOLDOWN_MS,
    private val maxTargets: Int = MAX_TARGETS
) {
    companion object {
        const val MIN_INTERVAL_MS = 5_000L
        const val PER_TARGET_COOLDOWN_MS = 60_000L
        /** More than can be inside their cooldown at once (60 s / 5 s = 12). */
        const val MAX_TARGETS = 16

        /** Stable name of a target for the stored state: a digest of the address, not the address. */
        fun targetKey(address: String): String {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(address.trim().lowercase().toByteArray(Charsets.US_ASCII))
            return digest.take(8).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }
    }

    private var lastSentAt: Long? = null
    private val lastByTarget = LinkedHashMap<String, Long>()

    /** Milliseconds the caller must still wait before [target] may be asked; 0 = allowed now. */
    fun waitMs(target: String, nowMs: Long): Long {
        val global = lastSentAt?.let { minIntervalMs - (nowMs - it) } ?: 0L
        val perTarget = lastByTarget[target]?.let { perTargetCooldownMs - (nowMs - it) } ?: 0L
        // A clock that jumped backwards must not open the limiter early
        val backwards = lastSentAt?.let { nowMs < it } ?: false
        return if (backwards) maxOf(minIntervalMs, perTarget, 0L) else maxOf(global, perTarget, 0L)
    }

    fun record(target: String, nowMs: Long) {
        lastSentAt = nowMs
        lastByTarget.remove(target)
        lastByTarget[target] = nowMs
        prune(nowMs)
    }

    fun snapshot(): ActiveConfirmPacing = ActiveConfirmPacing(lastSentAt, lastByTarget.map { it.key to it.value })

    /** Takes over stored state. Never loosens: a later time already held in memory is kept. */
    fun restore(pacing: ActiveConfirmPacing) {
        pacing.lastSentAtMs?.let { stored -> lastSentAt = maxOf(stored, lastSentAt ?: Long.MIN_VALUE) }
        for ((target, at) in pacing.targets.sortedBy { it.second }) {
            val held = lastByTarget.remove(target)
            lastByTarget[target] = maxOf(at, held ?: Long.MIN_VALUE)
        }
        while (lastByTarget.size > maxTargets) lastByTarget.remove(lastByTarget.keys.first())
    }

    /** Entries whose cooldown is over are forgotten; ones dated in the future are kept (fail closed). */
    private fun prune(nowMs: Long) {
        lastByTarget.entries.removeAll { nowMs - it.value >= perTargetCooldownMs }
        while (lastByTarget.size > maxTargets) lastByTarget.remove(lastByTarget.keys.first())
    }
}
