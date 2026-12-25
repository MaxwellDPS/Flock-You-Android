package com.flockyou.scanner.monitor

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.util.Log
import com.flockyou.config.OemFeatureFlags
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.concurrent.thread

/** State of the monitor-mode capture, as shown to the user. */
sealed class WifiMonitorState {
    object Idle : WifiMonitorState()
    object Connecting : WifiMonitorState()
    data class Capturing(val info: MonitorDaemonInfo, val framesRead: Long) : WifiMonitorState()
    /** Not capturing; [reason] is plain language. [permanent] = only another image changes it. */
    data class Unavailable(val health: MonitorHealth, val reason: String, val permanent: Boolean) :
        WifiMonitorState()
}

/**
 * Whether this build and image can do monitor-mode capture at all. Cheap: a compile-time
 * flag and one file check. The daemon and its socket are described in
 * `docs/WIFI_MONITOR_DAEMON.md`; sideload and stock system installs never have them.
 */
object WifiMonitorCapability {
    /** Name under `/dev/socket/`, the reserved namespace of init-created sockets. */
    const val SOCKET_NAME = "chaos_wifi_monitor"
    private const val SOCKET_PATH = "/dev/socket/$SOCKET_NAME"

    enum class Status(val displayName: String) {
        FEATURE_DISABLED("Not in this build"),
        NO_DAEMON("Not available on this system image"),
        AVAILABLE("Available")
    }

    fun detect(): Status = when {
        !OemFeatureFlags.WIFI_MONITOR_ENABLED -> Status.FEATURE_DISABLED
        !File(SOCKET_PATH).exists() -> Status.NO_DAEMON
        else -> Status.AVAILABLE
    }
}

/**
 * Receives raw 802.11 frames from the OS-side sniffer daemon and turns them into batches of
 * observations ([MonitorBatch]). Receive-only: this class never asks for a transmission.
 *
 * The frame source is a local unix socket and nothing else; no frame, address or name
 * leaves the device. While capture runs the WiFi chip is in monitor mode, so the phone has
 * no WiFi connectivity and platform WiFi scans return nothing: the service pauses them.
 *
 * Long-running detectors never give up: a lost connection is retried with bounded backoff,
 * and a state only a different image can change is reported once ([MonitorReconnectTracker]).
 */
class WifiMonitorModeScanner(
    val request: MonitorCaptureRequest = MonitorCaptureRequest(),
    private val batchIntervalMs: Long = BATCH_INTERVAL_MS,
    /**
     * Whether platform WiFi scans can run right now (WiFi on, or "WiFi scanning" on). Asked
     * during the wait after silent sessions, which only makes sense when they can.
     */
    private val platformScansPossible: () -> Boolean = { true }
) {
    companion object {
        private const val TAG = "WifiMonitorScanner"
        /** One batch about as often as a privileged platform scan delivers results. */
        const val BATCH_INTERVAL_MS = 10_000L
        /** Longest time a daemon needs to finish `START` and read the `STOP wifi=on` behind it. */
        private const val LEAVE_WAIT_MS = 40_000L

        /**
         * Reads and discards until the other side closes, or [maxMs] have passed. Read
         * timeouts are waited through.
         * @return true when the other side closed
         */
        internal fun drainUntilClosed(
            input: InputStream, maxMs: Long, nowMs: () -> Long = { System.nanoTime() / 1_000_000L }
        ): Boolean {
            val until = nowMs() + maxMs
            val scratch = ByteArray(16 * 1024)
            while (nowMs() < until) {
                val asked = nowMs()
                try {
                    if (input.read(scratch) < 0) return true
                } catch (e: IOException) {
                    // LocalSocket reports a read timeout as a plain IOException. One that
                    // comes at once is a broken connection.
                    if (nowMs() - asked < 500) return true
                }
            }
            return false
        }

        /** The handshake (`HELLO`, `START`) is answered at once; longer means the daemon is stuck. */
        private const val READ_TIMEOUT_MS = 30_000
        /**
         * While streaming, a read that waits this long ends the session as silent. Platform
         * scans are off while capture holds the chip, so a capture that delivers nothing must
         * not keep it: what happens next is [MonitorReconnectTracker]'s silence rule.
         */
        private const val STREAM_READ_TIMEOUT_MS = MonitorReconnectTracker.STREAM_SILENCE_TIMEOUT_MS.toInt()
    }

    private val _state = MutableStateFlow<WifiMonitorState>(WifiMonitorState.Idle)
    val state: StateFlow<WifiMonitorState> = _state

    private val _batches = MutableSharedFlow<MonitorBatch>(
        extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val batches: SharedFlow<MonitorBatch> = _batches

    private var scope: CoroutineScope? = null
    private var job: Job? = null
    @Volatile private var socket: LocalSocket? = null
    /**
     * The protocol of the session that has asked for the chip: set just before `START`, because
     * the daemon switches WiFi off at once and may need many seconds before frames arrive.
     * A `STOP wifi=on` written in that time is read when `START` is done.
     */
    @Volatile private var started: MonitorDaemonProtocol? = null

    val isRunning: Boolean get() = job?.isActive == true

    /** Counters of what was read from the daemon; kept after capture stops. */
    val stats = MonitorCaptureStats()

    @Synchronized
    fun start() {
        if (isRunning) return
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = newScope
        job = newScope.launch { runLoop() }
    }

    /**
     * Stops capture. Closing the socket makes the daemon hand the chip back to WiFi in the
     * state it had before `START`.
     *
     * [turnWifiOn]: the user wants WiFi back. `STOP wifi=on` is sent first (from `START` on,
     * which is when the daemon holds the chip), so the daemon switches WiFi on even if it was
     * off before. The app never toggles WiFi itself.
     */
    @Synchronized
    fun stop(turnWifiOn: Boolean = false) {
        if (turnWifiOn && askForWifi()) {
            // Closed later: the session's own cleanup finds nothing to close
            val leaving = socket
            socket = null
            if (leaving != null) closeWhenDaemonIsDone(leaving)
        }
        job?.cancel()
        job = null
        closeSocket()
        scope?.cancel()
        scope = null
        _state.value = WifiMonitorState.Idle
    }

    private fun askForWifi(): Boolean = try {
        started?.let { it.stop(wifiOn = true); true } ?: false
    } catch (e: IOException) {
        // The connection is gone; closing it is a plain STOP
        Log.w(TAG, "Could not send STOP wifi=on: ${e.message}")
        false
    }

    /**
     * The daemon reads commands between channel changes and only after a pending `START`.
     * Older daemons look for a closed connection before they read, and so miss
     * the line written just before it, so the connection stays open until the daemon ends it.
     */
    private fun closeWhenDaemonIsDone(leaving: LocalSocket) {
        thread(name = "wifimon-leave", isDaemon = true) {
            try {
                leaving.soTimeout = 1_000
                drainUntilClosed(leaving.inputStream, LEAVE_WAIT_MS)
            } catch (e: IOException) {
                Log.w(TAG, "Leaving monitor mode: ${e.message}")
            } finally {
                close(leaving)
            }
        }
    }

    private suspend fun runLoop() {
        val tracker = MonitorReconnectTracker()
        while (scope?.isActive == true) {
            _state.value = WifiMonitorState.Connecting
            val end = runSession(tracker)
            stats.onSessionEnd(end.javaClass.simpleName + when (end) {
                is MonitorSessionEnd.Ended -> " frames=${end.framesRead}" + (end.error?.let { " error=$it" } ?: "")
                is MonitorSessionEnd.Silent -> " frames=${end.framesRead}"
                is MonitorSessionEnd.Refused -> " code=${end.code}"
                else -> ""
            })
            if (scope?.isActive != true) break
            val decision = tracker.onSessionEnd(end)
            if (decision.announce) Log.w(TAG, decision.reason)
            _state.value = WifiMonitorState.Unavailable(
                decision.health, decision.reason,
                permanent = decision.health != MonitorHealth.RECONNECTING && decision.health != MonitorHealth.BUSY
            )
            if (!decision.platformScanFallback || decision.delayMs <= MonitorReconnectTracker.FALLBACK_CHECK_AFTER_MS) {
                delay(decision.delayMs)
                continue
            }
            delay(MonitorReconnectTracker.FALLBACK_CHECK_AFTER_MS)
            if (platformScansPossible()) {
                delay(decision.delayMs - MonitorReconnectTracker.FALLBACK_CHECK_AFTER_MS)
            } else {
                // Nothing scans in place of the capture: a silent monitor session costs nothing
                if (decision.announce) Log.w(TAG, MonitorReconnectTracker.REASON_NO_PLATFORM_SCANS)
                _state.value = WifiMonitorState.Unavailable(
                    decision.health, MonitorReconnectTracker.REASON_NO_PLATFORM_SCANS, permanent = false
                )
            }
        }
    }

    /** One connect, handshake and capture; returns how it ended. Blocking I/O on Dispatchers.IO. */
    private fun runSession(tracker: MonitorReconnectTracker): MonitorSessionEnd {
        if (WifiMonitorCapability.detect() != WifiMonitorCapability.Status.AVAILABLE) {
            return MonitorSessionEnd.NoDaemon
        }
        val local = LocalSocket()
        socket = local
        var frames = 0L
        // Monotonic time of the last frame, or of the start of streaming; 0 = not streaming yet
        var lastFrameNanos = 0L
        try {
            try {
                local.connect(
                    LocalSocketAddress(WifiMonitorCapability.SOCKET_NAME, LocalSocketAddress.Namespace.RESERVED)
                )
            } catch (e: IOException) {
                return MonitorSessionEnd.AccessDenied(e.message)
            }
            local.soTimeout = READ_TIMEOUT_MS
            val protocol = MonitorDaemonProtocol(local.inputStream, local.outputStream)
            val info = protocol.hello()
            started = protocol
            val reader = protocol.start(request)
            local.soTimeout = STREAM_READ_TIMEOUT_MS
            val streamStartNanos = System.nanoTime()
            lastFrameNanos = streamStartNanos
            var sustained = false
            Log.i(TAG, "Monitor capture started on ${info.interfaceName ?: "?"} bands=${info.bands}")

            stats.onSessionStart(request.clamped(), info.interfaceName, System.currentTimeMillis())
            val aggregator = MonitorFrameAggregator(System.currentTimeMillis())
            var lastDrain = System.currentTimeMillis()
            _state.value = WifiMonitorState.Capturing(info, 0)
            while (scope?.isActive == true) {
                val record = reader.next() ?: break
                frames++
                lastFrameNanos = System.nanoTime()
                if (frames == 1L) tracker.onFramesReceived()
                if (!sustained &&
                    (lastFrameNanos - streamStartNanos) / 1_000_000L > MonitorReconnectTracker.STREAM_SILENCE_TIMEOUT_MS
                ) {
                    sustained = true
                    tracker.onSustainedFrames()
                }
                aggregator.onRecord(record)
                val now = System.currentTimeMillis()
                stats.onRecord(RadiotapHeader.parse(record.data), now)
                if (now - lastDrain >= batchIntervalMs) {
                    lastDrain = now
                    _batches.tryEmit(aggregator.drain(now))
                    _state.value = WifiMonitorState.Capturing(info, frames)
                }
            }
            return MonitorSessionEnd.Ended(frames, null)
        } catch (e: MonitorDaemonException) {
            return MonitorSessionEnd.Refused(e.code, e.detail)
        } catch (e: IOException) {
            val silentMs = if (lastFrameNanos == 0L) 0L else (System.nanoTime() - lastFrameNanos) / 1_000_000L
            if (MonitorReconnectTracker.isSilenceTimeout(silentMs)) return MonitorSessionEnd.Silent(frames)
            return MonitorSessionEnd.Ended(frames, e.message ?: e.javaClass.simpleName)
        } finally {
            started = null
            closeSocket()
        }
    }

    private fun closeSocket() {
        val s = socket ?: return
        socket = null
        close(s)
    }

    private fun close(s: LocalSocket) {
        // Shut the streams down first: close() alone does not wake a blocked read
        try { s.shutdownInput() } catch (_: IOException) {}
        try { s.shutdownOutput() } catch (_: IOException) {}
        try { s.close() } catch (_: IOException) {}
    }
}
