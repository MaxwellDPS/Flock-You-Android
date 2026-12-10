package com.flockyou.service

import com.flockyou.scanner.monitor.MonitorActionClient
import com.flockyou.scanner.monitor.MonitorActionReply
import com.flockyou.scanner.monitor.MonitorActionResult
import com.flockyou.scanner.monitor.PublicActionFrames
import com.flockyou.scanner.monitor.UnicastMac
import com.flockyou.scanner.probes.ActiveConfirmGate
import com.flockyou.scanner.probes.ActiveConfirmOutcome
import com.flockyou.scanner.probes.ActiveConfirmRateLimiter
import com.flockyou.util.CopyText

/** The device a presence check is addressed to, as resolved by the service from its own store. */
internal data class ActiveConfirmTarget(val mac: UnicastMac, val frequencyMhz: Int)

/** Either a target or the plain-language reason there is none. */
internal sealed class ActiveConfirmTargetResolution {
    data class Found(val target: ActiveConfirmTarget) : ActiveConfirmTargetResolution()
    data class None(val reason: String) : ActiveConfirmTargetResolution()
}

internal data class ActiveConfirmResult(
    val outcome: ActiveConfirmOutcome,
    /** Reason, when the frame could not be sent. */
    val detail: String? = null,
    /** True when the `ACTION` line was written: a frame was or may have been transmitted. */
    val frameRequested: Boolean = false
)

/**
 * One presence check from start to finish, without Android: the order of the checks, the
 * single send and the capture hand-over are unit tested in `ActiveConfirmEngineTest`.
 *
 * Rules this class holds:
 * - Nothing is requested unless [gate] returns Open, and it is asked twice: before capture
 *   is touched, and again after the daemon's handshake with what the daemon really offers,
 *   directly in front of the request.
 * - At most one request per [run]. "Not acknowledged", an error reply and a lost
 *   connection all end the run; nothing is repeated.
 * - The daemon cannot send while it streams capture, so capture is stopped first
 *   ([holdCapture]) and [releaseCapture] always runs afterwards, on every path.
 */
internal class ActiveConfirmEngine(
    private val client: MonitorActionClient,
    private val limiter: ActiveConfirmRateLimiter,
    /** Fresh settings, location and scan state each call; the argument is what the daemon reported. */
    private val gate: (daemonCanAction: Boolean?) -> ActiveConfirmGate.Decision,
    /** Stops monitor-mode capture and keeps it stopped; returns whether it had been running. */
    private val holdCapture: () -> Boolean,
    /** Lets capture resume if its switch is still on. */
    private val releaseCapture: () -> Unit,
    /** Waits (bounded) for the WiFi framework to have the chip; false = WiFi is off. */
    private val awaitWifi: suspend (wasCapturing: Boolean) -> Boolean,
    private val now: () -> Long = System::currentTimeMillis
) {

    suspend fun run(resolution: ActiveConfirmTargetResolution): ActiveConfirmResult {
        // 1. The user's switches, authorization and area. The daemon's part is checked at the send.
        val first = gate(true)
        if (first is ActiveConfirmGate.Decision.Refused) return notSent(first.reason.text)

        // 2. The destination: an address from a stored WiFi detection, never from the request
        val target = when (resolution) {
            is ActiveConfirmTargetResolution.None -> return notSent(resolution.reason)
            is ActiveConfirmTargetResolution.Found -> resolution.target
        }
        if (!isSupportedFrequency(target.frequencyMhz)) {
            return notSent("The device's channel (${target.frequencyMhz} MHz) is not one this check can use")
        }

        // 3. Pace
        val waitMs = limiter.waitMs(target.mac.text, now())
        if (waitMs > 0) {
            val seconds = ((waitMs + 999) / 1000).toInt()
            return notSent("Wait ${CopyText.count(seconds, "second")} before checking this device again")
        }

        // 4. Capture off, one request, capture back
        var requested = false
        val result: MonitorActionResult
        val wasCapturing = holdCapture()
        try {
            if (!awaitWifi(wasCapturing)) return notSent("WiFi is off. Switch WiFi on and try again")
            result = client.send(target.frequencyMhz, target.mac, PublicActionFrames.presenceCheckBody()) { info ->
                val open = gate(info.canAction).isOpen
                if (open) {
                    // The slot is used from the moment a frame is requested, whatever comes back
                    limiter.record(target.mac.text, now())
                    requested = true
                }
                open
            }
        } finally {
            releaseCapture()
        }

        return when (result) {
            is MonitorActionResult.Sent -> ActiveConfirmResult(
                if (result.acked) ActiveConfirmOutcome.ACKNOWLEDGED else ActiveConfirmOutcome.NOT_ACKNOWLEDGED,
                frameRequested = true
            )
            is MonitorActionResult.NotAuthorized -> {
                val again = gate(result.info.canAction)
                notSent((again as? ActiveConfirmGate.Decision.Refused)?.reason?.text ?: "Not authorized")
            }
            is MonitorActionResult.Refused -> ActiveConfirmResult(
                ActiveConfirmOutcome.COULD_NOT_SEND, refusalText(result.code, result.detail), requested
            )
            is MonitorActionResult.Failed -> ActiveConfirmResult(
                ActiveConfirmOutcome.COULD_NOT_SEND,
                if (requested) "No answer from the monitor-mode service (${result.reason}). The frame may have been sent"
                else "Could not reach the monitor-mode service (${result.reason})",
                requested
            )
        }
    }

    private fun notSent(reason: String) = ActiveConfirmResult(ActiveConfirmOutcome.COULD_NOT_SEND, reason, false)

    companion object {
        /**
         * 20 MHz channel centres the daemon tunes (docs/WIFI_MONITOR_DAEMON.md: 2.4 GHz
         * channels 1-13 and 5 GHz channels 36-165; 6 GHz is not offered).
         */
        fun isSupportedFrequency(mhz: Int): Boolean = mhz in 2412..2472 || mhz in 5180..5825

        fun refusalText(code: String, detail: String): String = when (code) {
            MonitorActionReply.CODE_UNAVAILABLE -> "The monitor-mode service cannot send right now (WiFi off or capture running)"
            MonitorActionReply.CODE_RATELIMIT -> "The monitor-mode service is pacing frames. Try again in a moment"
            MonitorActionReply.CODE_BUSY -> "The monitor-mode service is in use by another client"
            MonitorActionReply.CODE_BADARG -> "The monitor-mode service rejected the request" +
                (if (detail.isEmpty()) "" else " ($detail)")
            MonitorActionReply.CODE_INTERNAL -> "The WiFi chip did not report whether the frame went out" +
                (if (detail.isEmpty()) "" else " ($detail)") + ". The frame may have been sent"
            else -> "The monitor-mode service refused ($code)"
        }
    }
}

/**
 * Last channel each WiFi address was seen on, in memory only. Detection rows do not store a
 * frequency, and the daemon has to be told where to send. Bounded; cleared with the process.
 */
internal object WifiChannelMemory {
    private const val MAX_ENTRIES = 4000
    private val frequencyByAddress = object : LinkedHashMap<String, Int>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?): Boolean = size > MAX_ENTRIES
    }

    @Synchronized
    fun note(address: String?, frequencyMhz: Int) {
        if (address.isNullOrEmpty() || frequencyMhz <= 0) return
        frequencyByAddress[address.lowercase()] = frequencyMhz
    }

    @Synchronized
    fun frequencyOf(address: String): Int? = frequencyByAddress[address.lowercase()]

    @Synchronized
    fun clear() = frequencyByAddress.clear()
}
