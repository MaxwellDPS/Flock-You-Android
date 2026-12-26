package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.scanner.flipper.FlipperIrDetection
import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.flipper.FlipperProtocol
import com.flockyou.scanner.probes.passive.PassiveProbeAnalyzer
import com.flockyou.scanner.probes.passive.PassiveProbeHit
import java.util.Locale
import kotlin.math.abs

/**
 * `opticom_listener`: strobe-rate reports of the Flipper's IR receiver.
 *
 * The firmware reports a strobe as an IR scan entry with protocol name
 * [FlipperProtocol.OPTICOM_PROTOCOL_NAME], the measured rate in `command` (Hz x 10) and the
 * pulse count in `address`. Every other IR entry (remote controls) is ignored.
 *
 * A rate is put in one of two classes, the two rates the app's own Opticom Verifier emits
 * (`FlipperClient.sendTrafficInfraTest`: 14 Hz "High Priority", 10 Hz "Low Priority"), when
 * it is within [RATE_TOLERANCE_HZ] of the nominal value. Rates outside both are not reported.
 * A hit says what was measured and what that is consistent with; a strobe rate alone does
 * not identify the emitter.
 *
 * A strobe that keeps going is one hit, repeated every [UPDATE_INTERVAL_MS] while it lasts;
 * it counts as ended when nothing of its class was reported for [CONTINUATION_GAP_MS].
 */
class OpticomStrobeAnalyzer : PassiveProbeAnalyzer {

    enum class StrobeClass(val nominalHz: Double, val label: String) {
        HIGH_PRIORITY(14.0, "high-priority"),
        LOW_PRIORITY(10.0, "low-priority")
    }

    private class Strobe(val startedMs: Long) {
        var lastSeenMs = startedMs
        var lastHitMs = startedMs
        var pulses = 0L
    }

    private val strobes = HashMap<StrobeClass, Strobe>()

    override fun onMessage(message: FlipperMessage, timestampMs: Long): List<PassiveProbeHit> {
        if (message !is FlipperMessage.IrScanResult) return emptyList()
        return message.result.detections.mapNotNull { onDetection(it, timestampMs) }
    }

    private fun onDetection(detection: FlipperIrDetection, now: Long): PassiveProbeHit? {
        if (!detection.protocolName.equals(FlipperProtocol.OPTICOM_PROTOCOL_NAME, ignoreCase = true)) return null
        if (detection.command <= 0 || detection.command > MAX_RATE_X10) return null
        val rateHz = detection.command / 10.0
        val strobeClass = classify(rateHz) ?: return null

        val running = strobes[strobeClass]?.takeIf { now - it.lastSeenMs <= CONTINUATION_GAP_MS }
        val strobe = running ?: Strobe(now).also { strobes[strobeClass] = it }
        strobe.lastSeenMs = now
        strobe.pulses += detection.address
        if (running != null && now - strobe.lastHitMs < UPDATE_INTERVAL_MS) return null
        strobe.lastHitMs = now

        val rate = String.format(Locale.US, "%.1f", rateHz)
        val lasting = if (running != null) {
            " Still present after ${(now - strobe.startedMs) / 1000} s."
        } else {
            ""
        }
        return PassiveProbeHit(
            probeId = PROBE_ID,
            timestampMs = now,
            title = "IR strobe at $rate Hz",
            detail = "Measured $rate Hz (${strobe.pulses} pulses counted), near ${strobeClass.nominalHz.toInt()} Hz: " +
                "consistent with an emergency-vehicle preemption emitter (${strobeClass.label} rate). " +
                "The rate alone does not identify the source; other flashing IR sources can match." + lasting,
            identifier = "${strobeClass.nominalHz.toInt()} Hz class"
        )
    }

    override fun reset() {
        strobes.clear()
    }

    companion object {
        const val PROBE_ID = "opticom_listener"

        /** A measured rate this close to 14 Hz or 10 Hz counts as that class. */
        const val RATE_TOLERANCE_HZ = 1.0

        /** Reports of one class no further apart than this are the same strobe. */
        const val CONTINUATION_GAP_MS = 5_000L

        /** A strobe that keeps going is reported again this often. */
        const val UPDATE_INTERVAL_MS = 30_000L

        /** Rates above 100 Hz are not a strobe report this analyzer understands. */
        const val MAX_RATE_X10 = 1_000L

        /** The class of [rateHz], or null when it is near neither nominal rate. */
        fun classify(rateHz: Double): StrobeClass? =
            StrobeClass.values().firstOrNull { abs(rateHz - it.nominalHz) <= RATE_TOLERANCE_HZ }
    }
}
