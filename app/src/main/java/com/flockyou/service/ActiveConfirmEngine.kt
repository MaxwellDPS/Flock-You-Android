package com.flockyou.service

import com.flockyou.scanner.monitor.MonitorActionClient
import com.flockyou.scanner.monitor.MonitorActionReply
import com.flockyou.scanner.monitor.MonitorActionResult
import com.flockyou.scanner.monitor.PublicActionFrames
import com.flockyou.scanner.monitor.UnicastMac
import com.flockyou.scanner.probes.ACTIVE_CONFIRM_NOT_ACKNOWLEDGED_MEANING
import com.flockyou.scanner.probes.ActiveConfirmGate
import com.flockyou.scanner.probes.ActiveConfirmOutcome
import com.flockyou.scanner.probes.ActiveConfirmPacing
import com.flockyou.scanner.probes.ActiveConfirmRateLimiter
import com.flockyou.util.CopyText

/** The device a presence check is addressed to, as resolved by the service from its own store. */
internal data class ActiveConfirmTarget(
    val mac: UnicastMac,
    val frequencyMhz: Int,
    /** How long ago the device was last heard on [frequencyMhz] (monotonic clock). */
    val lastHeardAgeMs: Long
)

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
    /**
     * Stores the limiter's state. Called after the slot is taken and before the frame is
     * requested; if it throws, nothing is requested.
     */
    private val persistPacing: (ActiveConfirmPacing) -> Unit = {},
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
            return notSent(NO_TRANSMIT_CHANNEL)
        }

        // The phone only transmits where it has just heard this device
        if (target.lastHeardAgeMs !in 0..MAX_SIGHTING_AGE_MS) return notSent(NOT_RECENTLY_SEEN)

        // 3. Pace
        val paceKey = ActiveConfirmRateLimiter.targetKey(target.mac.text)
        val waitMs = limiter.waitMs(paceKey, now())
        if (waitMs > 0) {
            val seconds = ((waitMs + 999) / 1000).toInt()
            return notSent("Wait ${CopyText.count(seconds, "second")} before checking this device again")
        }

        // 4. Capture off, one request, capture back
        var requested = false
        var pacingNotStored = false
        val result: MonitorActionResult
        val wasCapturing = holdCapture()
        try {
            if (!awaitWifi(wasCapturing)) return notSent("WiFi is off. Switch WiFi on and try again")
            result = client.send(target.frequencyMhz, target.mac, PublicActionFrames.presenceCheckBody()) { info ->
                if (!gate(info.canAction).isOpen) return@send false
                // The slot is used from the moment a frame is requested, whatever comes back,
                // and it is on disk before the request: ending the process does not free it
                limiter.record(paceKey, now())
                try {
                    persistPacing(limiter.snapshot())
                } catch (e: Exception) {
                    pacingNotStored = true
                    return@send false
                }
                requested = true
                true
            }
        } finally {
            releaseCapture()
        }

        return when (result) {
            is MonitorActionResult.Sent ->
                if (result.acked) ActiveConfirmResult(ActiveConfirmOutcome.ACKNOWLEDGED, frameRequested = true)
                else ActiveConfirmResult(
                    ActiveConfirmOutcome.NOT_ACKNOWLEDGED, ACTIVE_CONFIRM_NOT_ACKNOWLEDGED_MEANING, frameRequested = true
                )
            is MonitorActionResult.NotAuthorized -> if (pacingNotStored) {
                notSent("The send time could not be stored, so nothing was sent")
            } else {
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
        /** A sighting older than this says nothing about where the device is listening now. */
        const val MAX_SIGHTING_AGE_MS = 2 * 60_000L

        const val NOT_RECENTLY_SEEN =
            "The device has not been seen in the last 2 minutes; its channel is not known"

        const val NO_TRANSMIT_CHANNEL = "This device is on a channel where the phone does not transmit"

        const val ADDRESS_NOT_RANDOMIZED = "The phone's WiFi address is not randomized, so nothing was sent"

        /**
         * Channels the phone may transmit on, the same rule the daemon enforces
         * (docs/WIFI_MONITOR_DAEMON.md, "ACTION rules"): never 2467-2484 MHz and never
         * 5250-5730 MHz (the DFS channels), whether or not the device was heard there; 6 GHz
         * is not offered. Leaves 2412-2462, 5180-5240 and 5745-5825 MHz.
         */
        fun isSupportedFrequency(mhz: Int): Boolean =
            mhz in 2412..2462 || mhz in 5180..5240 || mhz in 5745..5825

        fun refusalText(code: String, detail: String): String = when {
            // "ERR unavailable station address is not randomized": the daemon will not send
            // from the factory address, and sent nothing
            code == MonitorActionReply.CODE_UNAVAILABLE && "not randomized" in detail.lowercase() ->
                ADDRESS_NOT_RANDOMIZED
            else -> refusalTextByCode(code, detail)
        }

        private fun refusalTextByCode(code: String, detail: String): String = when (code) {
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

/** Where and when an address was last heard. [atMonotonicMs] is on [WifiChannelMemory.monotonicMs]. */
internal data class WifiSighting(val frequencyMhz: Int, val atMonotonicMs: Long)

/**
 * Last channel each WiFi address was heard on and when, in memory only. Detection rows do
 * not store a frequency, and the daemon has to be told where to send.
 *
 * The time matters: the phone must not transmit on a channel where it has not recently
 * heard that device (it may have moved, and some channels may only be used where a network
 * is known to be operating). Ages use a monotonic clock, so setting the wall clock cannot
 * make an old sighting look fresh. Bounded; gone with the process.
 */
internal object WifiChannelMemory {
    private const val MAX_ENTRIES = 4000
    private val sightingByAddress = object : LinkedHashMap<String, WifiSighting>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, WifiSighting>?): Boolean =
            size > MAX_ENTRIES
    }

    /** Milliseconds on a clock that only moves forward (not wall time). */
    fun monotonicMs(): Long = System.nanoTime() / 1_000_000L

    @Synchronized
    fun note(address: String?, frequencyMhz: Int, nowMonotonicMs: Long = monotonicMs()) {
        if (address.isNullOrEmpty() || frequencyMhz <= 0) return
        sightingByAddress[address.lowercase()] = WifiSighting(frequencyMhz, nowMonotonicMs)
    }

    @Synchronized
    fun lastSighting(address: String): WifiSighting? = sightingByAddress[address.lowercase()]

    @Synchronized
    fun clear() = sightingByAddress.clear()
}
