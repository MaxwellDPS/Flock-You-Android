package com.flockyou.shannon

/**
 * What to do after a session on the modem diagnostic node ended, and how to report it.
 * Pure Kotlin (no Android), unit tested in `ShannonReconnectPolicyTest`.
 *
 * Background: the modem streams nothing until a client writes the SDM start commands, so
 * the node has to be opened read-write. Where the image only grants read access (node mode
 * or group, or SELinux), a read-only open can succeed but the session
 * stays silent (a read on an empty queue returns 0 after at most 100 ms; it is not an end of
 * stream). That is a stable state of the device, not a transient fault: it is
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
        val error: String? = null,
        /** Closed by the app because nothing arrived in [ShannonNoDataWatch.RESTART_AFTER_MS]. */
        val noData: Boolean = false
    ) : DiagSessionEnd()
}

/**
 * How a started session ends when its refreshes go unanswered. One that never delivered a byte
 * is the stable "no data" state (short fixed delay, reported once), not a fault with a growing
 * backoff.
 */
internal fun silentSessionEnd(access: DiagAccess, sessionStarted: Boolean, bytesRead: Long, cause: String): DiagSessionEnd.Ended =
    if (bytesRead == 0L) DiagSessionEnd.Ended(access, sessionStarted, 0L, noData = true)
    else DiagSessionEnd.Ended(access, sessionStarted, bytesRead, error = cause)

/** What an open session is called. "Active" needs a byte from the modem: accepted writes prove nothing. */
internal object ShannonSessionStatus {
    /**
     * @param logging this app's start commands were written; otherwise the node is only listened to
     * @param current a silent modem stays "no data" over the restarts, instead of alternating
     */
    fun onOpen(logging: Boolean, current: ShannonDiagStatus): ShannonDiagStatus = when {
        !logging -> ShannonDiagStatus.READ_ONLY
        current == ShannonDiagStatus.NO_DATA -> ShannonDiagStatus.NO_DATA
        else -> ShannonDiagStatus.STARTING
    }

    fun onFirstData(logging: Boolean): ShannonDiagStatus =
        if (logging) ShannonDiagStatus.ACTIVE else ShannonDiagStatus.READ_ONLY
}

/** Health state between sessions. */
internal enum class DiagHealth {
    /** Read access only and nobody else has a session running: nothing can be captured. */
    NO_WRITE_ACCESS,
    /** The node is open and a session was requested, but the modem sends nothing. */
    NO_DATA,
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
                DiagHealth.NO_WRITE_ACCESS, DiagHealth.ACCESS_DENIED, DiagHealth.NO_DATA ->
                    EVENT_RETRY_MIN_INTERVAL_ACCESS_MS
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

    /**
     * A state noticed while a session is still open (no data yet). True when it has not been
     * reported since the last change, so the caller logs and reports it once.
     */
    fun announceOnce(health: DiagHealth): Boolean {
        val first = health != lastHealth
        lastHealth = health
        return first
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
            end is DiagSessionEnd.Ended && end.noData -> {
                // The node was open and readable for the whole watch period and nothing came.
                // Not a fault of the connection: start a fresh session soon, say it once.
                health = DiagHealth.NO_DATA
                delayMs = BASE_DELAY_MS
                reason = ShannonNoDataWatch.reason(end.access, end.sessionStarted, nodePath)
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

/**
 * What an open session that has received nothing should do.
 *
 * Why this exists: a `read()` on `/dev/umts_dm0` does not block until a frame arrives. The
 * driver (kernel/google-modules/radio/samsung/s5300 `ipc_io_device.c`, `ipc_read()`, branch
 * android-gs-caimito-6.1-android16, as read by the image maintainer) waits up to 100 ms for
 * the receive queue and returns 0 when it is still empty. Java's stream classes report a
 * 0-byte read as end of stream, so v0.0.7 to v0.0.10 closed every session about 100 ms after
 * starting it (seen on a Pixel 9 Pro XL once the image granted write access). The reader now
 * waits with poll() and treats an empty read as "no data yet"; this watch decides when
 * silence is worth reporting and when to start a fresh session.
 *
 * The node has ONE receive queue shared by every process that has it open: each frame goes
 * to whichever reader dequeues it first, and nothing is copied per opener. While the vendor
 * DM daemon also reads the node, this app sees only the frames the daemon does not take. A
 * poll() that reports data followed by an empty read is that race ("empty reads" in the log).
 */
internal object ShannonNoDataWatch {
    /** Silence after which the state is reported (once). */
    const val ANNOUNCE_AFTER_MS = 30_000L

    /** Silence after which a session that never delivered anything is closed and started again. */
    const val RESTART_AFTER_MS = 10 * 60_000L

    enum class Action { NONE, ANNOUNCE, RESTART }

    fun action(silentForMs: Long, announced: Boolean): Action = when {
        silentForMs >= RESTART_AFTER_MS -> Action.RESTART
        silentForMs >= ANNOUNCE_AFTER_MS && !announced -> Action.ANNOUNCE
        else -> Action.NONE
    }

    fun reason(access: DiagAccess, sessionStarted: Boolean, nodePath: String): String = when {
        access == DiagAccess.READ_ONLY ->
            "Diagnostic session cannot be started: no write access to $nodePath. " +
                "The node opens read-only and no other client has a session running."
        !sessionStarted ->
            "The modem did not accept the diagnostic session start commands; no data on $nodePath."
        else ->
            "Diagnostic session started but the modem sent no data on $nodePath. Another " +
                "client of the node (for example the vendor DM daemon) may be consuming the stream."
    }
}

/**
 * Keeps a started session delivering. The modem answers an item selection with what it has
 * logged and then goes silent (see [com.flockyou.shannon.sdm.SdmCommands.refreshSequence]), so
 * a session this app started writes the selections again whenever no byte has arrived for
 * [REFRESH_AFTER_MS]. Every selection is acknowledged, so a refresh that brings no byte at all
 * means the session is gone: after [MAX_UNANSWERED] of those in a row the session is closed and
 * started again, and is no longer reported as active.
 */
internal object ShannonStreamRefresh {
    /** Silence after which the selections are written again; also the longest a NAS message waits. */
    const val REFRESH_AFTER_MS = 10_000L

    /** Refreshes in a row without a single byte after which the session is restarted. */
    const val MAX_UNANSWERED = 6

    enum class Action { NONE, REFRESH, RESTART }

    /**
     * @param silentForMs time since the last byte
     * @param sinceRefreshMs time since the last refresh (or since the session was started)
     * @param unanswered refreshes written since the last byte
     */
    fun action(silentForMs: Long, sinceRefreshMs: Long, unanswered: Int): Action = when {
        silentForMs < REFRESH_AFTER_MS || sinceRefreshMs < REFRESH_AFTER_MS -> Action.NONE
        unanswered >= MAX_UNANSWERED -> Action.RESTART
        else -> Action.REFRESH
    }
}

/**
 * Periodic progress line of an open diagnostic session, at warning level so release builds
 * show it. Every minute for the first [FAST_LINES] lines after the monitor starts, then every
 * [SLOW_INTERVAL_MS], so a long-running service does not fill the log.
 */
internal object ShannonHeartbeat {
    const val FAST_INTERVAL_MS = 60_000L
    const val SLOW_INTERVAL_MS = 15 * 60_000L
    const val FAST_LINES = 10
    private const val HEAD_BYTES = 16
    private const val FRAME_START: Byte = 0x7F

    fun intervalMs(linesLogged: Int): Long = if (linesLogged < FAST_LINES) FAST_INTERVAL_MS else SLOW_INTERVAL_MS

    fun line(
        openForMs: Long,
        access: DiagAccess,
        sessionStarted: Boolean,
        bytes: Long,
        framesDecoded: Long,
        framesCorrupt: Long,
        emptyReads: Long,
        refreshes: Long = 0L
    ): String = "SDM session open ${openForMs / 1000}s: access=$access sessionStarted=$sessionStarted " +
        "bytes=$bytes frames=$framesDecoded corrupt=$framesCorrupt emptyReads=$emptyReads refreshes=$refreshes"

    /**
     * The first bytes of a read as hex: a frame's header, never more than [HEAD_BYTES]. Nothing
     * when the read does not begin with a frame: those bytes could be message content.
     */
    fun hexHead(buffer: ByteArray, length: Int): String =
        if (length > 0 && buffer[0] != FRAME_START) "(not at a frame start)"
        else buffer.take(length.coerceIn(0, HEAD_BYTES)).joinToString(" ") { "%02x".format(it.toInt() and 0xFF) }
}

