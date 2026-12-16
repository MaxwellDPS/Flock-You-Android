package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.flipper.FlipperSubGhzActivity
import com.flockyou.scanner.flipper.FlipperSubGhzDecodedFrame
import com.flockyou.scanner.flipper.SubGhzProbeType
import com.flockyou.scanner.probes.passive.PassiveProbeAnalyzer
import com.flockyou.scanner.probes.passive.PassiveProbeHit

/**
 * `power_grid_map`: lists utility meters from the ERT frames the Flipper's decoder printed.
 *
 * Text formats (passive-probes contract, "Decoder text formats"):
 * ```
 * ERT-SCM                      ERT-IDM
 * ID:<decimal>                 ID:<decimal>
 * Type:<decimal>               Type:<decimal>
 * Tamper:<phy>/<enc>           Consumption:<decimal>
 * Consumption:<decimal>
 * ```
 * Only `ID` is required. One entry per meter ID: a meter gets a hit when it is first heard
 * and again only when its consumption counter or its tamper flags changed, so a meter that
 * repeats the same reading does not fill the list. The consumption figure is the meter's raw
 * counter; its unit depends on the meter and is not in the frame.
 *
 * If the firmware runs this profile as an activity profile because it cannot resolve the
 * frames (contract: "report carrier activity only and say so"), the activity windows are
 * reported as plain transmissions, at most one hit per channel every
 * [activityIntervalMs].
 */
class PowerGridMapAnalyzer(
    private val activityIntervalMs: Long = ACTIVITY_INTERVAL_MS
) : PassiveProbeAnalyzer {

    private class Meter {
        var frames = 0
        var consumption: Long? = null
        var tamper: String? = null
    }

    private val meters = BoundedMap<String, Meter>(MAX_METERS)
    private val lastActivityHitMs = BoundedMap<Long, Long>(MAX_CHANNELS)

    override fun onMessage(message: FlipperMessage, timestampMs: Long): List<PassiveProbeHit> = when (message) {
        is FlipperMessage.SubGhzDecoded -> onFrame(message.frame, timestampMs)
        is FlipperMessage.SubGhzActivity -> onActivity(message.activity, timestampMs)
        else -> emptyList()
    }

    override fun reset() {
        meters.clear()
        lastActivityHitMs.clear()
    }

    private fun onFrame(frame: FlipperSubGhzDecodedFrame, timestampMs: Long): List<PassiveProbeHit> {
        val kind = when {
            DecoderText.isProtocol(frame, "ERTSCM") -> "SCM"
            DecoderText.isProtocol(frame, "ERTIDM") -> "IDM"
            else -> return emptyList()
        }
        val fields = DecoderText.fields(frame.text)
        val id = fields["id"]?.takeIf { METER_ID.matches(it) }?.toLongOrNull() ?: return emptyList()
        val type = DecoderText.leadingDecimal(fields["type"])
        val consumption = fields["consumption"]?.takeIf { COUNTER.matches(it) }?.toLongOrNull()
        val tamper = fields["tamper"]?.filterNot { it.isWhitespace() }?.takeIf { TAMPER.matches(it) }

        val key = id.toString()
        val known = meters[key]
        val meter = known ?: Meter().also { meters[key] = it }
        meter.frames++

        val notes = ArrayList<String>()
        val previousConsumption = meter.consumption
        if (consumption != null) {
            if (previousConsumption != null && consumption != previousConsumption) {
                val delta = consumption - previousConsumption
                notes += if (delta > 0) {
                    "consumption counter +$delta (was $previousConsumption)"
                } else {
                    "consumption counter went down by ${-delta} (was $previousConsumption)"
                }
            }
            meter.consumption = consumption
        }
        val previousTamper = meter.tamper
        if (tamper != null) {
            if (previousTamper != null && tamper != previousTamper) {
                notes += "tamper flags changed from $previousTamper to $tamper"
            }
            meter.tamper = tamper
        }
        if (known != null && notes.isEmpty()) return emptyList()

        val parts = ArrayList<String>()
        parts += "ERT $kind"
        type?.let { parts += "type $it" }
        parts += consumption?.let { "consumption counter $it (meter's own unit)" } ?: "no consumption in this frame"
        tamper?.let { parts += "tamper flags $it (physical/encoder)" }
        parts += notes
        return listOf(
            PassiveProbeHit(
                probeId = PROBE_ID,
                timestampMs = timestampMs,
                title = if (known == null) "Meter $id" else "Meter $id changed",
                detail = parts.joinToString(" · "),
                identifier = key,
                frequencyHz = frame.frequency.takeIf { it > 0 },
                rssi = frame.rssi
            )
        )
    }

    private fun onActivity(activity: FlipperSubGhzActivity, timestampMs: Long): List<PassiveProbeHit> {
        if (activity.probeType != SubGhzProbeType.POWER_GRID || !activity.isUsable()) return emptyList()
        if (activity.burstCount <= 0) return emptyList()
        val last = lastActivityHitMs[activity.frequencyHz]
        if (last != null && timestampMs - last < activityIntervalMs) return emptyList()
        lastActivityHitMs[activity.frequencyHz] = timestampMs
        val bursts = if (activity.burstCount == 1) "1 burst" else "${activity.burstCount} bursts"
        return listOf(
            PassiveProbeHit(
                probeId = PROBE_ID,
                timestampMs = timestampMs,
                title = "Transmission at ${formatMhz(activity.frequencyHz)}",
                detail = "$bursts in ${activity.windowMs} ms, mean length ${activity.burstMeanMs} ms, " +
                    "${activity.rssiText()}. Not decoded: this may be a meter or any other " +
                    "device on the channel.",
                frequencyHz = activity.frequencyHz,
                rssi = activity.rssiPeak
            )
        )
    }

    companion object {
        const val PROBE_ID = "power_grid_map"

        /**
         * Undecoded activity is reported at most this often per channel. The band is shared
         * with many other devices, so without a limit a busy channel would push every decoded
         * meter out of the 200-hit list within minutes.
         */
        const val ACTIVITY_INTERVAL_MS = 60_000L

        private const val MAX_METERS = 1000
        private const val MAX_CHANNELS = 64
        private val METER_ID = Regex("\\d{1,10}")
        private val COUNTER = Regex("\\d{1,18}")
        private val TAMPER = Regex("[0-9A-Za-z]{1,4}/[0-9A-Za-z]{1,4}")
    }
}
