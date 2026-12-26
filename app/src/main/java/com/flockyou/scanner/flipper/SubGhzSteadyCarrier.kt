package com.flockyou.scanner.flipper

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.MatchedPatterns
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.detection.ThreatScoring

/**
 * Thresholds of [SubGhzSteadyCarrierDetector]. The times follow the firmware's hop cadence
 * ([SubGhzHopTiming]). None was checked against a real listening device.
 */
internal data class SteadyCarrierConfig(
    /** How far a frequency's floor must stand above the median floor of the other hop frequencies. */
    val riseDb: Int = 20,
    /** Current readings of other frequencies needed for that comparison. */
    val minOtherFrequencies: Int = 5,
    /** More raised frequencies than this at once is broadband noise or jamming ([SubGhzFloorJammingDetector]). */
    val maxRaisedFrequencies: Int = 2,
    /** Readings from fewer RSSI samples than this are ignored (a visit cut short). */
    val minSamples: Int = 5,
    /**
     * How long the carrier must be on the air. Longer than a radio call, a long remote press or a
     * garage door cycle; a listening device that sends all the time passes it in any case.
     */
    val reportAfterMs: Long = 5 * 60_000L,
    /** At least this many readings in that time: one per rotation at the slowest cadence. */
    val minReadings: Int = 7,
    /** Readings without the carrier in a row that end the run (one can be a fade). */
    val missesToEnd: Int = 2,
    /** A floor at or above this is a transmitter in the same room or the next one. */
    val closeFloorDbm: Int = -60,
    /** While it lasts, the stored row is refreshed this often. */
    val refreshMs: Long = 10 * 60_000L,
    /** A frequency's last reading counts for this long: two worst-case rotations and a margin. */
    val freshMs: Long = 2 * SubGhzHopTiming.WORST_ROTATION_MS + 10_000L
)

internal data class SteadyCarrier(
    val frequency: Long,
    /** Start of the run: part of the row address. */
    val startMs: Long,
    val sustainedMs: Long,
    val readings: Int,
    val floorDbm: Int,
    /** Median floor of the other hop frequencies at the same time. */
    val othersDbm: Int,
    /** The floor reached [SteadyCarrierConfig.closeFloorDbm] in most readings of the run. */
    val close: Boolean
)

/**
 * A carrier that stays on the air on one frequency for minutes and never sends a frame any decoder
 * knows: what an analog listening device ("bug") does, which modulates sound onto a carrier it never
 * switches off. Pure, fed with the floor reading (the lowest RSSI of a visit) that the Flipper sends
 * at every hop. Remotes, sensors and pagers send bursts, which leave the lowest value of a visit at
 * the noise level.
 *
 * The comparison is with the other hop frequencies at the same moment, not with the frequency's own
 * past: a listening device is usually on before the Flipper is, so its own past would look normal.
 *
 * What it cannot do:
 * - Only the hop frequencies ([SUBGHZ_FREQUENCIES][SubGhzHopTiming.FREQUENCY_COUNT]) and a few
 *   hundred kHz around each are heard. A device on another frequency is missed, and so is one that
 *   sends in bursts, only when it hears a voice, or over the cellular network, Wi-Fi or Bluetooth.
 * - It cannot tell a bug from a baby monitor, a wireless headphone base, a wireless microphone or a
 *   charger that radiates on one frequency. Hence LOW, and MEDIUM only for a close one; never higher.
 *
 * Not thread-safe: call from one coroutine.
 */
internal class SubGhzSteadyCarrierDetector(private val config: SteadyCarrierConfig = SteadyCarrierConfig()) {

    private class Latest(val at: Long, val floorDbm: Int)

    private class Run(val startMs: Long) {
        var readings = 0
        var closeReadings = 0
        var misses = 0
        var reportedAt = 0L
        var reportedClose = false
    }

    private val latest = HashMap<Long, Latest>()
    private val runs = HashMap<Long, Run>()
    private var lastReadingAt = 0L

    /** @return the carrier when this reading makes it reportable, close, or due for a refresh */
    fun onReading(reading: SubGhzFloorReading, nowMs: Long): SteadyCarrier? {
        // Link lost, scanning paused or a clock step: nothing says the carrier stayed on meanwhile
        if (lastReadingAt != 0L && (nowMs < lastReadingAt || nowMs - lastReadingAt > config.freshMs)) reset()
        lastReadingAt = nowMs
        if (reading.samples < config.minSamples) return null
        latest[reading.frequency] = Latest(nowMs, reading.floorDbm)
        latest.entries.removeAll { nowMs - it.value.at > config.freshMs }

        // A decoded frame is a transmitter that explains itself
        if (reading.decodes > 0) {
            runs.remove(reading.frequency)
            return null
        }
        val others = latest.filterKeys { it != reading.frequency }.values.map { it.floorDbm }.sorted()
        if (others.size < config.minOtherFrequencies) return null
        val median = others[others.size / 2]
        val raisedOthers = others.count { it >= median + config.riseDb }
        if (raisedOthers + 1 > config.maxRaisedFrequencies || reading.floorDbm < median + config.riseDb) {
            val run = runs[reading.frequency] ?: return null
            if (++run.misses >= config.missesToEnd) runs.remove(reading.frequency)
            return null
        }

        val run = runs.getOrPut(reading.frequency) { Run(nowMs) }
        run.misses = 0
        run.readings++
        if (reading.floorDbm >= config.closeFloorDbm) run.closeReadings++
        val sustained = nowMs - run.startMs
        if (sustained < config.reportAfterMs || run.readings < config.minReadings) return null
        // "Close" stays for the run once it was reported: a later, weaker reading never lowers the row
        val close = run.reportedClose || run.closeReadings * 2 > run.readings
        val due = run.reportedAt == 0L || (close && !run.reportedClose) || nowMs - run.reportedAt >= config.refreshMs
        if (!due) return null
        run.reportedAt = nowMs
        run.reportedClose = close
        return SteadyCarrier(reading.frequency, run.startMs, sustained, run.readings, reading.floorDbm, median, close)
    }

    fun reset() {
        latest.clear()
        runs.clear()
        lastReadingAt = 0L
    }
}

/** The detection of a steady carrier. Pure. */
internal object SubGhzSteadyCarrier {
    /** Row address: this prefix, the frequency and the start of the run. */
    const val ROW_KEY_PREFIX = "subghz_steady_"
    private const val SCORE_LOW = 40
    private const val SCORE_CLOSE = 55

    fun rowKey(carrier: SteadyCarrier): String = "$ROW_KEY_PREFIX${carrier.frequency}_${carrier.startMs}"

    fun toDetection(carrier: SteadyCarrier, timestamp: Long): Detection {
        val frequency = SubGhzFrequencies.formatFrequency(carrier.frequency)
        val level = if (carrier.close) ThreatLevel.MEDIUM else ThreatLevel.LOW
        return Detection(
            timestamp = timestamp,
            protocol = DetectionProtocol.RF,
            detectionMethod = DetectionMethod.RF_STEADY_CARRIER,
            deviceType = DeviceType.HIDDEN_TRANSMITTER,
            deviceName = "Possible hidden transmitter @ $frequency",
            macAddress = rowKey(carrier),
            rssi = carrier.floorDbm,
            signalStrength = rssiToSignalStrength(carrier.floorDbm),
            latitude = null,
            longitude = null,
            threatLevel = level,
            threatScore = ThreatScoring.alignScore(if (carrier.close) SCORE_CLOSE else SCORE_LOW, level),
            matchedPatterns = MatchedPatterns.toJson(
                listOfNotNull(
                    "Carrier on $frequency for at least ${carrier.sustainedMs / 60_000} min, in ${carrier.readings} readings, never a frame that can be decoded",
                    "${carrier.floorDbm - carrier.othersDbm} dB above the other sub-GHz frequencies at the same time",
                    "Strong enough to be in the same room or the next one".takeIf { carrier.close },
                    "A baby monitor, wireless headphones or microphone, or a charger next to the Flipper gives the same reading",
                    "To find it: switch such devices off one by one, then carry the Flipper around and follow the stronger signal"
                )
            ),
            rawData = "kind:STEADY_CARRIER,frequency:${carrier.frequency},floor_dbm:${carrier.floorDbm}" +
                ",others_dbm:${carrier.othersDbm},sustained_ms:${carrier.sustainedMs},readings:${carrier.readings}",
            lastSeenTimestamp = timestamp,
            detectionSource = DetectionSource.FLIPPER_SUBGHZ
        )
    }
}
