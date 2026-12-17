package com.flockyou.scanner.flipper

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.rssiToSignalStrength

/**
 * Thresholds of [SubGhzFloorJammingDetector]. Chosen from how the receiver behaves on paper
 * (a quiet CC1101 channel reads far below -70 dBm; the firmware visits each of its ten hop
 * frequencies for about a second and each frequency / preset pair about every 40 s). They have
 * not been checked against a real jammer and need on-device verification.
 */
internal data class SubGhzFloorConfig(
    /** A floor this far above the channel's own recent level counts as raised. */
    val riseDb: Int = 10,
    /** Readings from fewer RSSI samples than this are ignored (a visit cut short). */
    val minSamples: Int = 5,
    /** While a channel has no baseline yet, a floor at or above this counts as raised. */
    val coldStartFloorDbm: Int = -70,
    /** Readings kept per channel for the baseline (their median). */
    val baselineSize: Int = 12,
    val minBaselineReadings: Int = 3,
    /** A frequency's last reading counts for this long (several rotations of the hop list). */
    val freshMs: Long = 90_000L,
    /**
     * Frequencies that must be raised together. The hop list's entries are megahertz apart
     * (300 ... 925 MHz), so one transmitter, however strong, raises one of them.
     */
    val minRaisedFrequencies: Int = 3,
    val suspectAfterMs: Long = 20_000L,
    val confirmAfterMs: Long = 60_000L,
    /** A run survives this long without the condition (one frequency dipping under the line). */
    val graceMs: Long = 15_000L,
    /**
     * After this long a raised floor is taken into the baselines: it is the environment now.
     * Detection-lowering, on purpose: by then the condition has been reported twice (the
     * CONFIRMED row is HIGH and stays stored), and a floor that has been up for half an hour
     * at one spot is far more often a noisy installation than a jammer; without this the
     * comparison would stay blind to any further rise. A new rise above the absorbed level,
     * or the floor dropping and rising again, starts a new run and is reported again.
     */
    val absorbAfterMs: Long = 30 * 60_000L
)

/** One frequency whose floor is raised. */
internal data class RaisedFloor(
    val frequency: Long,
    val floorDbm: Int,
    /** The channel's baseline, or null while it had none (cold start: absolute threshold). */
    val baselineDbm: Int?
)

internal data class SubGhzFloorVerdict(
    val step: Step,
    val raised: List<RaisedFloor>,
    /** Frequencies with a current reading (raised or not). */
    val observedFrequencies: Int,
    val sustainedMs: Long
) {
    enum class Step { SUSPECTED, CONFIRMED }
}

/**
 * Jamming from the sub-GHz noise floor. Pure (no clock, no Android): fed with the floor
 * reading the Flipper sends at every hop (the lowest RSSI of the visit that just ended).
 *
 * A burst transmitter (remote, sensor, pager) leaves the minimum of a visit at the noise
 * level, so only something on the air for the whole visit raises it. Jamming-like means: the
 * floor is raised on at least [SubGhzFloorConfig.minRaisedFrequencies] hop frequencies at once,
 * with no frame decoded on them, compared with each channel's own recent floor (median of its
 * last readings; a channel is a frequency with a receiver preset, whose bandwidths differ).
 * The condition has to last: it is reported once after [SubGhzFloorConfig.suspectAfterMs] and
 * once more after [SubGhzFloorConfig.confirmAfterMs].
 *
 * What it cannot tell: a jammer from another broadband noise source next to the Flipper. A
 * single strong transmitter on one frequency never satisfies it. A narrow jammer on one
 * frequency does not either; that is what the firmware's held-carrier report is for.
 *
 * The baselines follow the surroundings (they span a few minutes of readings), so they are
 * not tied to a place and nothing is stored. Not thread-safe: call from one coroutine.
 */
internal class SubGhzFloorJammingDetector(private val config: SubGhzFloorConfig = SubGhzFloorConfig()) {

    private class Latest(val at: Long, val floorDbm: Int, val baselineDbm: Int?, val raised: Boolean)

    private val baselines = HashMap<Long, ArrayDeque<Int>>()
    private val latest = HashMap<Long, Latest>()
    private var lastReadingAt = 0L
    private var runStart: Long? = null
    private var lastLikeAt = 0L
    private var reported: SubGhzFloorVerdict.Step? = null

    /** @return a verdict when this reading makes the run reach a step it has not reported yet */
    fun onReading(reading: SubGhzFloorReading, nowMs: Long): SubGhzFloorVerdict? {
        // A gap (link lost, scanning paused) or a clock step: what was current no longer is
        if (lastReadingAt != 0L && (nowMs < lastReadingAt || nowMs - lastReadingAt > config.freshMs)) {
            latest.clear()
            endRun()
        }
        lastReadingAt = nowMs
        if (reading.samples < config.minSamples) return null

        val key = reading.frequency * 16 + (reading.preset and 0x0F)
        val history = baselines.getOrPut(key) { ArrayDeque() }
        val baseline = if (history.size >= config.minBaselineReadings) median(history) else null
        val high = if (baseline != null) reading.floorDbm >= baseline + config.riseDb
        else reading.floorDbm >= config.coldStartFloorDbm
        // Frames decoded during the visit: a working transmitter, not a blocked channel
        val raised = high && reading.decodes == 0

        // The baseline only learns quiet readings, until a raised floor has lasted so long
        // that it is the environment
        val absorbing = runStart?.let { nowMs - it >= config.absorbAfterMs } ?: false
        if (!high || absorbing) {
            history.addLast(reading.floorDbm)
            while (history.size > config.baselineSize) history.removeFirst()
        }

        latest[reading.frequency] = Latest(nowMs, reading.floorDbm, baseline, raised)
        latest.entries.removeAll { nowMs - it.value.at > config.freshMs }

        val raisedNow = latest.filterValues { it.raised }
        if (raisedNow.size >= config.minRaisedFrequencies) {
            if (runStart == null) runStart = nowMs
            lastLikeAt = nowMs
        } else if (runStart != null && nowMs - lastLikeAt > config.graceMs) {
            endRun()
        }

        val start = runStart ?: return null
        if (raisedNow.size < config.minRaisedFrequencies) return null
        val sustained = nowMs - start
        val step = when {
            sustained >= config.confirmAfterMs && reported != SubGhzFloorVerdict.Step.CONFIRMED ->
                SubGhzFloorVerdict.Step.CONFIRMED
            sustained >= config.suspectAfterMs && reported == null -> SubGhzFloorVerdict.Step.SUSPECTED
            else -> return null
        }
        reported = step
        return SubGhzFloorVerdict(
            step = step,
            raised = raisedNow.map { (frequency, l) -> RaisedFloor(frequency, l.floorDbm, l.baselineDbm) }
                .sortedBy { it.frequency },
            observedFrequencies = latest.size,
            sustainedMs = sustained
        )
    }

    fun reset() {
        baselines.clear()
        latest.clear()
        lastReadingAt = 0L
        endRun()
    }

    private fun endRun() {
        runStart = null
        lastLikeAt = 0L
        reported = null
    }

    private fun median(values: Collection<Int>): Int {
        val sorted = values.sorted()
        return sorted[sorted.size / 2]
    }
}

/** The detection of a floor verdict. Pure. */
internal object SubGhzFloorJamming {
    /** One row for the condition, apart from the held-carrier rows (`subghz_jam_<frequency>`). */
    const val ROW_KEY = "subghz_floor_jam"

    fun toDetection(verdict: SubGhzFloorVerdict, timestamp: Long, config: SubGhzFloorConfig = SubGhzFloorConfig()): Detection {
        val confirmed = verdict.step == SubGhzFloorVerdict.Step.CONFIRMED
        val strongest = verdict.raised.maxOf { it.floorDbm }
        val frequencies = verdict.raised.joinToString(", ") { SubGhzFrequencies.formatFrequency(it.frequency) }
        val coldStart = verdict.raised.any { it.baselineDbm == null }
        val reasons = listOfNotNull(
            "Noise floor raised on ${verdict.raised.size} of ${verdict.observedFrequencies} sub-GHz frequencies at once: $frequencies",
            "Sustained for ${verdict.sustainedMs / 1000} s with no frame decoded on them",
            if (coldStart) "Some compared with a fixed level (${config.coldStartFloorDbm} dBm): no quiet reading of them yet"
            else "Each at least ${config.riseDb} dB above its own level of the last minutes",
            "A broadband noise source close to the Flipper gives the same reading"
        )
        return Detection(
            timestamp = timestamp,
            protocol = DetectionProtocol.RF,
            detectionMethod = DetectionMethod.RF_JAMMER,
            deviceType = DeviceType.RF_JAMMER,
            deviceName = "Sub-GHz noise floor raised on ${verdict.raised.size} frequencies",
            macAddress = ROW_KEY,
            rssi = strongest,
            signalStrength = rssiToSignalStrength(strongest),
            // First report MEDIUM; HIGH (as the held-carrier report) once it has lasted
            threatLevel = if (confirmed) ThreatLevel.HIGH else ThreatLevel.MEDIUM,
            matchedPatterns = reasons.joinToString("; "),
            rawData = "kind:FLOOR_JAMMING,step:${verdict.step.name}" +
                ",frequencies:${verdict.raised.joinToString("|") { it.frequency.toString() }}" +
                ",floors_dbm:${verdict.raised.joinToString("|") { it.floorDbm.toString() }}" +
                ",baselines_dbm:${verdict.raised.joinToString("|") { it.baselineDbm?.toString() ?: "none" }}" +
                ",observed_frequencies:${verdict.observedFrequencies},sustained_ms:${verdict.sustainedMs}",
            lastSeenTimestamp = timestamp,
            detectionSource = DetectionSource.FLIPPER_SUBGHZ
        )
    }
}
