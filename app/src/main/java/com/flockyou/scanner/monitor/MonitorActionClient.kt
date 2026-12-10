package com.flockyou.scanner.monitor

import android.net.LocalSocket
import android.net.LocalSocketAddress
import java.io.IOException

/** How one visit to the daemon for an `ACTION` (or a capability check) ended. */
sealed class MonitorActionResult {
    /** The daemon sent the frame and reported the acknowledgement status. */
    data class Sent(val acked: Boolean) : MonitorActionResult()
    /** [authorize] said no after the handshake: nothing was requested. */
    data class NotAuthorized(val info: MonitorDaemonInfo) : MonitorActionResult()
    /** The daemon answered `ERR`. `requested` = the `ACTION` line had been written. */
    data class Refused(val code: String, val detail: String, val requested: Boolean) : MonitorActionResult()
    /** No daemon, no access, or the connection failed. `requested` as above. */
    data class Failed(val reason: String, val requested: Boolean) : MonitorActionResult()
}

/**
 * One short connection to the monitor daemon's local socket for the `ACTION` command.
 *
 * The daemon serves one client at a time and refuses `ACTION` while it streams capture, so
 * the caller (`ActiveConfirmController`) makes sure capture is not connected. Blocking I/O:
 * call from `Dispatchers.IO`.
 *
 * One call writes at most one `ACTION` line. Nothing here repeats a request.
 */
open class MonitorActionClient {

    companion object {
        /** The daemon gives up on the driver after 1.5 s; allow for that and the handshake. */
        private const val READ_TIMEOUT_MS = 5_000
    }

    /** `HELLO` only: what the daemon offers. Null when it cannot be reached. Transmits nothing. */
    open fun probe(): MonitorDaemonInfo? = try {
        connect { protocol -> protocol.hello() }
    } catch (e: IOException) {
        null
    }

    /**
     * Handshake, then ask [authorize] with what the daemon reported, then (only if it
     * returns true) write one `ACTION`. The last authorization decision therefore sits
     * directly in front of the only line that makes the phone transmit.
     */
    open fun send(
        frequencyMhz: Int,
        destination: UnicastMac,
        body: ByteArray,
        authorize: (MonitorDaemonInfo) -> Boolean
    ): MonitorActionResult {
        var requested = false
        return try {
            connect { protocol ->
                val info = protocol.hello()
                if (!authorize(info)) return@connect MonitorActionResult.NotAuthorized(info)
                requested = true
                when (val reply = protocol.action(frequencyMhz, destination, body)) {
                    is MonitorActionReply.Sent -> MonitorActionResult.Sent(reply.acked)
                    is MonitorActionReply.Refused ->
                        MonitorActionResult.Refused(reply.code, reply.detail, requested = true)
                }
            }
        } catch (e: MonitorDaemonException) {
            MonitorActionResult.Refused(e.code, e.detail, requested)
        } catch (e: IOException) {
            MonitorActionResult.Failed(e.message ?: e.javaClass.simpleName, requested)
        } catch (e: IllegalArgumentException) {
            MonitorActionResult.Failed(e.message ?: "bad argument", requested = false)
        }
    }

    private fun <T> connect(block: (MonitorDaemonProtocol) -> T): T {
        if (WifiMonitorCapability.detect() != WifiMonitorCapability.Status.AVAILABLE) {
            throw IOException("Monitor-mode service is not available on this system image")
        }
        val socket = LocalSocket()
        try {
            socket.connect(
                LocalSocketAddress(WifiMonitorCapability.SOCKET_NAME, LocalSocketAddress.Namespace.RESERVED)
            )
            socket.soTimeout = READ_TIMEOUT_MS
            return block(MonitorDaemonProtocol(socket.inputStream, socket.outputStream))
        } finally {
            try { socket.shutdownInput() } catch (_: IOException) {}
            try { socket.shutdownOutput() } catch (_: IOException) {}
            try { socket.close() } catch (_: IOException) {}
        }
    }
}
