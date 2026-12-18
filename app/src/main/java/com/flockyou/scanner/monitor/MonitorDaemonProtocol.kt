package com.flockyou.scanner.monitor

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** What the daemon said it can do in its `HELLO` reply. */
data class MonitorDaemonInfo(
    val version: Int,
    val interfaceName: String?,
    /** `2g`, `5g`, `6g` as listed by the daemon. */
    val bands: Set<String>,
    /** Always false in protocol version 1: raw frame injection does not exist. */
    val canInject: Boolean,
    /** `action=1`: the daemon has the `ACTION` command (one public action frame, see [MonitorDaemonProtocol.action]). */
    val canAction: Boolean = false
)

/** Reply to one `ACTION` command. Exactly one request was written, whatever the result. */
sealed class MonitorActionReply {
    /** `OK acked=0|1`: the frame went out; [acked] says whether the addressed device acknowledged it. */
    data class Sent(val acked: Boolean) : MonitorActionReply()
    /** `ERR <code> <text>`. With [CODE_INTERNAL] the frame may still have been transmitted. */
    data class Refused(val code: String, val detail: String) : MonitorActionReply()

    companion object {
        const val CODE_UNAVAILABLE = "unavailable"
        const val CODE_RATELIMIT = "ratelimit"
        const val CODE_BADARG = "badarg"
        const val CODE_BUSY = "busy"
        const val CODE_INTERNAL = "internal"
    }
}

/** The daemon answered `ERR <code> <text>`. */
class MonitorDaemonException(val code: String, val detail: String) :
    IOException("Monitor daemon refused: $code${if (detail.isEmpty()) "" else " ($detail)"}") {
    companion object {
        const val CODE_BUSY = "busy"
        const val CODE_UNSUPPORTED = "unsupported"
        const val CODE_VERSION = "version"
    }
}

/** What the app asks the daemon to capture. */
data class MonitorCaptureRequest(
    /** Centre frequencies in MHz; empty = the daemon's own hop list. */
    val frequenciesMhz: List<Int> = emptyList(),
    val dwellMs: Int = DEFAULT_DWELL_MS,
    val snapLength: Int = DEFAULT_SNAP_LENGTH
) {
    companion object {
        /**
         * Measured on a Pixel 9 Pro XL, 2026-12-18, records read per second over two minutes
         * each: 250 ms 10.6, 500 ms 15.6, 1 s 19.8, 2 s 19.9. Every channel change costs about
         * 120 ms on that chip (the capture interface is closed and reopened), so 250 ms spent
         * half its time not listening. 1 s hears a little more but takes twice as long to come
         * back to a channel, which loses access points passed in a car.
         */
        const val DEFAULT_DWELL_MS = 500
        /**
         * Radiotap header plus a whole beacon or probe response. The daemon delivers no
         * data-frame bodies whatever this is, so it only bounds management and control
         * frames. 256 cut long beacons before their RSN element (the security then read as
         * WEP and raised false evil-twin alerts) and before vendor elements at the end, such
         * as drone Remote ID.
         */
        const val DEFAULT_SNAP_LENGTH = 2048
    }

    fun clamped(): MonitorCaptureRequest = copy(
        // Not made distinct: a channel may be listed more than once to be visited more often
        // (MonitorHopPlan). 64 is the daemon's limit.
        frequenciesMhz = frequenciesMhz.filter { it in 2400..7200 }.take(MonitorHopPlan.MAX_ENTRIES),
        dwellMs = dwellMs.coerceIn(50, 5000),
        snapLength = snapLength.coerceIn(128, 4096)
    )
}

/**
 * Client side of the line protocol in `docs/WIFI_MONITOR_DAEMON.md`. Works on plain streams
 * so it is unit tested without a socket (`MonitorDaemonProtocolTest`).
 *
 * Lines are read one byte at a time on purpose: after `START` the same stream carries the
 * binary capture, and a buffered reader would swallow its first bytes.
 */
class MonitorDaemonProtocol(private val input: InputStream, private val output: OutputStream) {

    companion object {
        const val PROTOCOL_VERSION = 1
        const val MAX_LINE_BYTES = 512
        /** Daemon limit on an `ACTION` body. The app's own bodies are a few bytes. */
        const val MAX_ACTION_BODY_BYTES = 1024
        const val MIN_FREQUENCY_MHZ = 2400
        const val MAX_FREQUENCY_MHZ = 7200
    }

    fun hello(): MonitorDaemonInfo {
        writeLine("HELLO $PROTOCOL_VERSION")
        val fields = expectOk(readLine())
        val version = fields.firstOrNull()?.toIntOrNull()
            ?: throw IOException("Monitor daemon sent no protocol version")
        if (version != PROTOCOL_VERSION) {
            throw MonitorDaemonException(MonitorDaemonException.CODE_VERSION, "daemon speaks $version")
        }
        val pairs = fields.drop(1).mapNotNull { field ->
            val eq = field.indexOf('=')
            if (eq <= 0) null else field.substring(0, eq) to field.substring(eq + 1)
        }.toMap()
        return MonitorDaemonInfo(
            version = version,
            interfaceName = pairs["iface"]?.takeIf { it.isNotEmpty() },
            bands = pairs["bands"].orEmpty().split(',').filter { it.isNotEmpty() }.toSet(),
            canInject = pairs["inject"] == "1",
            canAction = pairs["action"] == "1"
        )
    }

    /**
     * Sends `ACTION` once and reads its one-line reply. The only transmit command there is:
     * one unicast public action frame, acknowledged or not. Callers go through
     * `ActiveConfirmController`, which holds the authorization gate; nothing else may call this.
     *
     * Arguments the daemon would reject are refused here without writing anything
     * ([IllegalArgumentException]): a group or all-zero destination, a body that does not
     * start with the public action category, an empty or oversized body. There is no retry
     * here or in any caller.
     */
    fun action(frequencyMhz: Int, destination: UnicastMac, body: ByteArray): MonitorActionReply {
        require(frequencyMhz in MIN_FREQUENCY_MHZ..MAX_FREQUENCY_MHZ) { "frequency out of range" }
        require(body.size in 2..MAX_ACTION_BODY_BYTES) { "action body size" }
        require(body[0] == PublicActionFrames.CATEGORY_PUBLIC) { "not a public action frame" }
        val hex = body.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        writeLine("ACTION freq=$frequencyMhz dst=${destination.text} body=$hex")
        val fields = readLine().split(' ').filter { it.isNotEmpty() }
        return when (fields.firstOrNull()) {
            "OK" -> when (fields.drop(1).firstOrNull { it.startsWith("acked=") }) {
                "acked=1" -> MonitorActionReply.Sent(acked = true)
                "acked=0" -> MonitorActionReply.Sent(acked = false)
                else -> throw IOException("Monitor daemon sent no acknowledgement status")
            }
            "ERR" -> MonitorActionReply.Refused(
                fields.getOrNull(1) ?: MonitorActionReply.CODE_INTERNAL, fields.drop(2).joinToString(" ")
            )
            else -> throw IOException("Unexpected reply from monitor daemon")
        }
    }

    /** Sends `START`; on return the stream carries the pcap capture. */
    fun start(request: MonitorCaptureRequest): PcapStreamReader {
        val r = request.clamped()
        writeLine("START channels=${r.frequenciesMhz.joinToString(",")} dwell_ms=${r.dwellMs} snaplen=${r.snapLength}")
        expectOk(readLine())
        return PcapStreamReader(input)
    }

    /**
     * Asks for an orderly stop. Closing the socket has the same effect as a plain `STOP`.
     *
     * With [wifiOn] the daemon leaves monitor mode and switches station WiFi on itself,
     * whatever its state was before `START`: the user asked for WiFi back. A daemon that
     * does not know the argument matches on the `STOP` prefix and stops as usual.
     */
    fun stop(wifiOn: Boolean = false) = writeLine(if (wifiOn) "STOP wifi=on" else "STOP")

    private fun expectOk(line: String): List<String> {
        val fields = line.split(' ').filter { it.isNotEmpty() }
        return when (fields.firstOrNull()) {
            "OK" -> fields.drop(1)
            "ERR" -> throw MonitorDaemonException(
                fields.getOrNull(1) ?: "internal", fields.drop(2).joinToString(" ")
            )
            else -> throw IOException("Unexpected reply from monitor daemon")
        }
    }

    private fun writeLine(line: String) {
        output.write((line + "\n").toByteArray(Charsets.US_ASCII))
        output.flush()
    }

    private fun readLine(): String {
        val buffer = ByteArray(MAX_LINE_BYTES)
        var length = 0
        while (true) {
            val b = input.read()
            if (b < 0) throw IOException("Monitor daemon closed the connection")
            if (b == '\n'.code) break
            if (length >= MAX_LINE_BYTES) throw IOException("Monitor daemon reply too long")
            buffer[length++] = b.toByte()
        }
        return String(buffer, 0, length, Charsets.US_ASCII).trimEnd('\r')
    }
}

/** How one connection to the daemon ended. */
sealed class MonitorSessionEnd {
    /** The socket file is not there: this image has no daemon. */
    object NoDaemon : MonitorSessionEnd()
    /** The socket exists but connecting was refused (SELinux or file mode). */
    data class AccessDenied(val message: String?) : MonitorSessionEnd()
    /** The daemon answered `ERR`. */
    data class Refused(val code: String, val detail: String) : MonitorSessionEnd()
    /** Connected and then failed or ended. */
    data class Ended(val framesRead: Long, val error: String?) : MonitorSessionEnd()
    /**
     * The stream stayed open but no frame arrived for
     * [MonitorReconnectTracker.STREAM_SILENCE_TIMEOUT_MS]. Either the air is empty or the
     * capture is dead with the socket open; the app cannot tell which.
     */
    data class Silent(val framesRead: Long) : MonitorSessionEnd()
}

enum class MonitorHealth { NOT_AVAILABLE, ACCESS_DENIED, UNSUPPORTED, BUSY, RECONNECTING }

data class MonitorRetryDecision(
    val health: MonitorHealth,
    val delayMs: Long,
    /** Plain-language reason, shown as the subsystem's status. */
    val reason: String,
    /** True the first time this state is entered; log it now, not on repeats. */
    val announce: Boolean,
    /**
     * The wait is there so platform WiFi scans can run in place of a silent capture. It is
     * only worth waiting when they can run: see [MonitorReconnectTracker.FALLBACK_CHECK_AFTER_MS].
     */
    val platformScanFallback: Boolean = false
)

/**
 * What to do after a connection to the daemon ended. Same rule as
 * `ShannonReconnectTracker`: a state only a different image can change is reported once and
 * re-checked rarely; a fault backs off up to a ceiling and is retried for as long as the
 * scanner runs.
 *
 * Silence: while capture holds the chip there are no platform WiFi scans, so a capture that
 * delivers nothing leaves the phone blind to WiFi. A stream that is silent for
 * [STREAM_SILENCE_TIMEOUT_MS] is ended and tried once more at once; when
 * [SILENT_SESSIONS_BEFORE_FALLBACK] sessions in a row end that way the connection stays
 * closed for a while (the daemon hands the chip back, platform scans run again) before
 * monitor mode is tried again. That covers both a dead capture and truly empty air, where
 * platform scans find nothing either. Pure Kotlin, unit tested in `MonitorReconnectTrackerTest`.
 */
class MonitorReconnectTracker {

    companion object {
        const val BASE_DELAY_MS = 2_000L
        const val MAX_DELAY_MS = 5 * 60_000L
        /** Another client holds the daemon; it may let go at any time. */
        const val BUSY_RECHECK_MS = 60_000L
        /** Only an image change alters these states. */
        const val ACCESS_RECHECK_MS = 30 * 60_000L

        /**
         * No frame for this long while streaming ends the session. An access point sends about
         * ten beacons a second and a full hop cycle takes about ten seconds, so a minute
         * without a single frame means nothing is in range or the capture is dead.
         */
        const val STREAM_SILENCE_TIMEOUT_MS = 60_000L
        /** This many silent sessions in a row and the chip goes back to platform scans. */
        const val SILENT_SESSIONS_BEFORE_FALLBACK = 2
        /** How long platform scans run before monitor mode is tried again; doubles to the ceiling. */
        const val FALLBACK_BASE_MS = 5 * 60_000L
        const val FALLBACK_MAX_MS = 30 * 60_000L
        /**
         * How far into a fallback wait the scanner asks whether platform scans can run at all
         * (WiFi off and "WiFi scanning" off means they cannot). The daemon needs up to about
         * 35 s to restore WiFi after a session (`WifiMonitorAutoPolicy.SETTLE_MS`), so the
         * answer is not reliable earlier. If they cannot run, waiting gains nothing and
         * monitor mode is tried again at once.
         */
        const val FALLBACK_CHECK_AFTER_MS = WifiMonitorAutoPolicy.SETTLE_MS
        const val REASON_NO_PLATFORM_SCANS =
            "Monitor mode is hearing nothing and normal WiFi scans are off; trying monitor mode again"

        fun fallbackMs(silentSessions: Int): Long {
            val shift = (silentSessions - SILENT_SESSIONS_BEFORE_FALLBACK).coerceIn(0, 10)
            return (FALLBACK_BASE_MS shl shift).coerceAtMost(FALLBACK_MAX_MS)
        }

        /**
         * Whether a read error [sinceLastFrameMs] after the last frame (or after the stream
         * started) is the silence timeout. The socket reports the timeout as a plain
         * IOException, so the elapsed time is what tells it from a broken connection.
         */
        fun isSilenceTimeout(sinceLastFrameMs: Long): Boolean =
            sinceLastFrameMs >= STREAM_SILENCE_TIMEOUT_MS - SILENCE_SLACK_MS

        private const val SILENCE_SLACK_MS = 2_000L

        fun backoffMs(failures: Int): Long {
            val shift = (failures - 1).coerceIn(0, 20)
            return (BASE_DELAY_MS shl shift).coerceAtMost(MAX_DELAY_MS)
        }
    }

    var failures = 0
        private set
    /** Sessions in a row that ended in silence; see [onSustainedFrames]. */
    var silentSessions = 0
        private set
    private var lastHealth: MonitorHealth? = null

    /** Frames arrived: the link works, so the next fault starts from the shortest delay. */
    fun onFramesReceived() {
        failures = 0
        lastHealth = null
    }

    /**
     * Frames are still arriving more than [STREAM_SILENCE_TIMEOUT_MS] into a session: the
     * capture works. First frames alone do not show that: a capture can deliver a few frames
     * at the start and then go dead.
     */
    fun onSustainedFrames() {
        silentSessions = 0
    }

    fun onSessionEnd(end: MonitorSessionEnd): MonitorRetryDecision {
        val health: MonitorHealth
        val delayMs: Long
        val reason: String
        var fallback = false
        when (end) {
            MonitorSessionEnd.NoDaemon -> {
                health = MonitorHealth.NOT_AVAILABLE
                delayMs = ACCESS_RECHECK_MS
                reason = "Monitor mode is not available on this system image"
            }
            is MonitorSessionEnd.AccessDenied -> {
                health = MonitorHealth.ACCESS_DENIED
                delayMs = ACCESS_RECHECK_MS
                reason = "No access to the monitor-mode service (permission denied)"
            }
            is MonitorSessionEnd.Refused -> when (end.code) {
                MonitorDaemonException.CODE_UNSUPPORTED, MonitorDaemonException.CODE_VERSION -> {
                    health = MonitorHealth.UNSUPPORTED
                    delayMs = ACCESS_RECHECK_MS
                    reason = if (end.code == MonitorDaemonException.CODE_VERSION) {
                        "The monitor-mode service on this image speaks a different protocol version"
                    } else "This WiFi chip or firmware has no monitor mode"
                }
                MonitorDaemonException.CODE_BUSY -> {
                    health = MonitorHealth.BUSY
                    delayMs = BUSY_RECHECK_MS
                    reason = "The monitor-mode service is in use by another client"
                }
                else -> {
                    failures++
                    health = MonitorHealth.RECONNECTING
                    delayMs = backoffMs(failures)
                    reason = "Monitor-mode service error (${end.code}); retrying"
                }
            }
            is MonitorSessionEnd.Ended -> {
                // A session that delivered frames and then ended is a fresh fault
                failures = if (end.framesRead > 0L) 1 else failures + 1
                health = MonitorHealth.RECONNECTING
                delayMs = backoffMs(failures)
                reason = if (end.error != null) "Monitor capture failed (${end.error}); reconnecting"
                else "Monitor capture ended; reconnecting"
            }
            is MonitorSessionEnd.Silent -> {
                // The connection itself works: no fault backoff on top of the silence rule
                failures = 0
                silentSessions++
                health = MonitorHealth.RECONNECTING
                fallback = silentSessions >= SILENT_SESSIONS_BEFORE_FALLBACK
                if (!fallback) {
                    delayMs = BASE_DELAY_MS
                    reason = "Monitor mode heard nothing for a minute; reconnecting"
                } else {
                    delayMs = fallbackMs(silentSessions)
                    reason = "Monitor mode is hearing nothing; using normal WiFi scans for " +
                        "${delayMs / 60_000L} minutes, then trying again"
                }
            }
        }
        val announce = health != lastHealth
        lastHealth = health
        return MonitorRetryDecision(health, delayMs, reason, announce, fallback)
    }
}

/** The dwell times offered for raw frame capture ("Time on each channel"). */
object MonitorCaptureDwell {
    val CHOICES_MS = listOf(250, 500, 1000, 2000)

    /** The offered value closest to [dwellMs] (a stored value from another version stays usable). */
    fun nearestChoice(dwellMs: Int): Int = CHOICES_MS.minByOrNull { kotlin.math.abs(it - dwellMs) }!!

    fun label(dwellMs: Int): String = if (dwellMs < 1000) "$dwellMs ms" else "${dwellMs / 1000} s"
}

/**
 * Which channels raw frame capture visits. 0 = all of them (the daemon's hop list). A single
 * centre frequency keeps the radio on that channel: the daemon only hops when the list has
 * more than one entry. One channel hears everything on it and nothing anywhere else, so it
 * is for watching one network or for measuring what the radio delivers without hopping.
 * The two offered are the usual defaults: channel 6 (2437 MHz) and channel 36 (5180 MHz).
 */
object MonitorCaptureChannels {
    const val ALL = 0
    val CHOICES_MHZ = listOf(ALL, 2437, 5180)

    fun valid(mhz: Int): Int = if (mhz in CHOICES_MHZ) mhz else ALL

    fun label(mhz: Int): String = when (mhz) {
        2437 -> "Channel 6"
        5180 -> "Channel 36"
        else -> "All"
    }

    fun frequencies(mhz: Int): List<Int> = if (valid(mhz) == ALL) MonitorHopPlan.schedule() else listOf(mhz)
}

/**
 * The order in which capture visits channels when it covers all of them.
 *
 * The daemon walks the list it is given, in order, and starts again; a channel listed more
 * than once is visited more often. Networks sit on few channels: the three non-overlapping
 * ones of the 2.4 GHz band and the 20 MHz channels of the lower and upper 5 GHz bands. In
 * the measurement of 2026-12-18 (one indoor place) the other channels delivered under 1 % of
 * all frames each while taking the same time. So the plan is [BUSY_ROUNDS] rounds over the
 * busy channels, then one round over every channel, and again.
 *
 * Every channel is still visited: nothing is dropped, the rest is only visited less often
 * (about every 32 s at 500 ms, the busy ones about every 6 s).
 *
 * Not in the plan, because the Pixel 9 chip refuses them in monitor mode and the daemon
 * would spend its first round finding that out: the radar (DFS) channels 5260 to 5720 MHz,
 * 5845, 5865, and 2467 / 2472 MHz (channels 12 and 13).
 */
object MonitorHopPlan {
    /** The daemon's limit on the length of a channel list. */
    const val MAX_ENTRIES = 64
    const val BUSY_ROUNDS = 4

    /** Channels 1, 6, 11; 36 to 48; 149 to 161. */
    val BUSY_MHZ = listOf(2412, 2437, 2462, 5180, 5200, 5220, 5240, 5745, 5765, 5785, 5805)
    /** Channels 2 to 5, 7 to 10, and 165. */
    val REST_MHZ = listOf(2417, 2422, 2427, 2432, 2442, 2447, 2452, 2457, 5825)
    val ALL_MHZ = (BUSY_MHZ + REST_MHZ).sorted()

    fun schedule(): List<Int> = buildList {
        repeat(BUSY_ROUNDS) { addAll(BUSY_MHZ) }
        addAll(ALL_MHZ)
    }
}
