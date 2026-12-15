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
        /** Long enough to catch a beacon (sent about every 102 ms) on each visit. */
        const val DEFAULT_DWELL_MS = 250
        /** Radiotap header plus a management frame with its first elements; no payloads. */
        const val DEFAULT_SNAP_LENGTH = 256
    }

    fun clamped(): MonitorCaptureRequest = copy(
        frequenciesMhz = frequenciesMhz.filter { it in 2400..7200 }.distinct().take(64),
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
}

enum class MonitorHealth { NOT_AVAILABLE, ACCESS_DENIED, UNSUPPORTED, BUSY, RECONNECTING }

data class MonitorRetryDecision(
    val health: MonitorHealth,
    val delayMs: Long,
    /** Plain-language reason, shown as the subsystem's status. */
    val reason: String,
    /** True the first time this state is entered; log it now, not on repeats. */
    val announce: Boolean
)

/**
 * What to do after a connection to the daemon ended. Same rule as
 * `ShannonReconnectTracker`: a state only a different image can change is reported once and
 * re-checked rarely; a fault backs off up to a ceiling and is retried for as long as the
 * scanner runs. Pure Kotlin, unit tested in `MonitorReconnectTrackerTest`.
 */
class MonitorReconnectTracker {

    companion object {
        const val BASE_DELAY_MS = 2_000L
        const val MAX_DELAY_MS = 5 * 60_000L
        /** Another client holds the daemon; it may let go at any time. */
        const val BUSY_RECHECK_MS = 60_000L
        /** Only an image change alters these states. */
        const val ACCESS_RECHECK_MS = 30 * 60_000L

        fun backoffMs(failures: Int): Long {
            val shift = (failures - 1).coerceIn(0, 20)
            return (BASE_DELAY_MS shl shift).coerceAtMost(MAX_DELAY_MS)
        }
    }

    var failures = 0
        private set
    private var lastHealth: MonitorHealth? = null

    /** Frames arrived: the link works, so the next fault starts from the shortest delay. */
    fun onFramesReceived() {
        failures = 0
        lastHealth = null
    }

    fun onSessionEnd(end: MonitorSessionEnd): MonitorRetryDecision {
        val health: MonitorHealth
        val delayMs: Long
        val reason: String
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
        }
        val announce = health != lastHealth
        lastHealth = health
        return MonitorRetryDecision(health, delayMs, reason, announce)
    }
}
