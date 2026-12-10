package com.flockyou.shannon

/**
 * What to do after a session on the modem diagnostic node ended, and how to report it.
 * Pure Kotlin (no Android), unit tested in `ShannonReconnectPolicyTest`.
 *
 * Background: the modem streams nothing until a client writes the SDM start commands, so
 * the node has to be opened read-write. Where the image only grants read access (node mode
 * or group, or SELinux), the read-only open succeeds and the first read returns end of
 * stream at once. That is a stable state of the device, not a transient fault: it is
 * reported once, re-checked rarely, and never counted towards a failure budget. Real faults
 * (the node disappears while the modem restarts, a read error) back off exponentially up to
 * a ceiling and are retried for as long as the monitor runs.
 */
internal enum class DiagAccess { READ_WRITE, READ_ONLY }

/** How one open-and-read session ended. */
internal sealed class DiagSessionEnd {
    /** The node could not be opened at all, not even for reading. */
    data class OpenFailed(val permissionDenied: Boolean, val message: String?) : DiagSessionEnd()

    /**
     * The node was open and reading stopped: end of stream ([error] null) or a read error.
     *
     * @param sessionStarted the start commands were written successfully
     * @param bytesRead bytes delivered during this session
     */
    data class Ended(
        val access: DiagAccess,
        val sessionStarted: Boolean,
        val bytesRead: Long,
        val error: String? = null
    ) : DiagSessionEnd()
}

/** Health state between sessions. */
internal enum class DiagHealth {
    /** Read access only and nobody else has a session running: nothing can be captured. */
    NO_WRITE_ACCESS,
    /** No access to the node at all. */
    ACCESS_DENIED,
    /** A fault that is expected to pass; waiting to reconnect. */
    RECONNECTING
}

internal data class DiagRetryDecision(
    val health: DiagHealth,
    /** Wait before the next attempt unless a radio event asks for an earlier one. */
    val delayMs: Long,
    /** Plain-language reason, shown as the detector's health state. */
    val reason: String,
    /** True the first time this health state is entered: log / report it now, not on repeats. */
    val announce: Boolean
)

internal class ShannonReconnectTracker(private val nodePath: String = "/dev/umts_dm0") {

    companion object {
        const val BASE_DELAY_MS = 5_000L
        /** Ceiling of the exponential backoff for faults. */
        const val MAX_DELAY_MS = 15 * 60_000L
        /** Re-check interval for a state only an image change or another client can alter. */
        const val ACCESS_RECHECK_MS = 30 * 60_000L

        /** Shortest gap between attempts that radio events may trigger. */
        const val EVENT_RETRY_MIN_INTERVAL_MS = 60_000L
        const val EVENT_RETRY_MIN_INTERVAL_ACCESS_MS = 5 * 60_000L

        /** 5 s, 10 s, 20 s ... capped at [MAX_DELAY_MS]. [failures] starts at 1. */
        fun backoffMs(failures: Int): Long {
            val shift = (failures - 1).coerceIn(0, 20)
            return (BASE_DELAY_MS shl shift).coerceAtMost(MAX_DELAY_MS)
        }

        /**
         * Whether an event (airplane mode off, radio power or SIM state change) may start an
         * attempt now. Events never shorten the wait below these gaps, so a flapping radio
         * cannot make the monitor spin.
         */
        fun eventRetryAllowed(health: DiagHealth, sinceLastAttemptMs: Long): Boolean {
            val gap = when (health) {
                DiagHealth.RECONNECTING -> EVENT_RETRY_MIN_INTERVAL_MS
                DiagHealth.NO_WRITE_ACCESS, DiagHealth.ACCESS_DENIED -> EVENT_RETRY_MIN_INTERVAL_ACCESS_MS
            }
            return sinceLastAttemptMs >= gap
        }
    }

    /** Consecutive faults; access states do not count. */
    var failures = 0
        private set

    private var lastHealth: DiagHealth? = null

    /** Data arrived: the link works, so the next fault starts from the shortest delay. */
    fun onDataReceived() {
        failures = 0
        lastHealth = null
    }

    fun onSessionEnd(end: DiagSessionEnd): DiagRetryDecision {
        val health: DiagHealth
        val delayMs: Long
        val reason: String
        when {
            end is DiagSessionEnd.OpenFailed && end.permissionDenied -> {
                health = DiagHealth.ACCESS_DENIED
                delayMs = ACCESS_RECHECK_MS
                reason = "No access to $nodePath (permission denied). Modem diagnostics need an " +
                    "image that grants this app the node."
            }
            end is DiagSessionEnd.OpenFailed -> {
                failures++
                health = DiagHealth.RECONNECTING
                delayMs = backoffMs(failures)
                reason = "Cannot open $nodePath (${end.message ?: "unknown error"}); retrying"
            }
            end is DiagSessionEnd.Ended && end.access == DiagAccess.READ_ONLY && end.bytesRead == 0L -> {
                // Not a failure and not counted: nothing was ever going to arrive
                health = DiagHealth.NO_WRITE_ACCESS
                delayMs = ACCESS_RECHECK_MS
                reason = "Diagnostic session cannot be started: no write access to $nodePath. " +
                    "The node opens read-only and no other client has a session running."
            }
            else -> {
                end as DiagSessionEnd.Ended
                // A session that delivered data and then ended is a fresh fault, not one more
                // in a row
                failures = if (end.bytesRead > 0L) 1 else failures + 1
                health = DiagHealth.RECONNECTING
                delayMs = backoffMs(failures)
                reason = when {
                    end.error != null -> "Modem diagnostic stream failed (${end.error}); reconnecting"
                    end.access == DiagAccess.READ_ONLY ->
                        "The other client's diagnostic session ended (no write access to start one); waiting"
                    !end.sessionStarted -> "Modem did not accept the session start commands; retrying"
                    else -> "Modem diagnostic stream ended; reconnecting"
                }
            }
        }
        val announce = health != lastHealth
        lastHealth = health
        return DiagRetryDecision(health, delayMs, reason, announce)
    }
}
