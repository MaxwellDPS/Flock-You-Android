package com.flockyou.scanner.flipper

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.rssiToSignalStrength

/**
 * Thresholds of [SubGhzFloorJammingDetector]. The time windows follow the firmware's hop
 * cadence ([SubGhzHopTiming]): a visit lasts 1 s (up to 4 s with deferrals), a rotation of the
 * ten hop frequencies 10 s (40 s worst case), and a frequency / preset pair comes back every
 * four rotations (40 s, 160 s worst case). The levels (10 dB rise, -70 dBm) have not been
 * checked against a real jammer and need on-device verification.
 */
internal data class SubGhzFloorConfig(
    /** A floor this far above the channel's own recent level counts as raised. */
    val riseDb: Int = 10,
    /** Readings from fewer RSSI samples than this are ignored (a visit cut short). */
    val minSamples: Int = 5,
    /**
     * Only for channels with no baseline yet (the first minutes of a link): a floor at or above
     * this counts towards the start-up report ([SubGhzFloorVerdict.Step.UNLEARNT]), never
     * towards the rise-based steps.
     */
    val unlearntFloorDbm: Int = -70,
    /** Hop frequencies that must be above [unlearntFloorDbm] for the start-up report: most of them. */
    val minUnlearntFrequencies: Int = 6,
    /** Readings kept per channel for the baseline (their median). */
    val baselineSize: Int = 12,
    val minBaselineReadings: Int = 3,
    /**
     * A frequency's last reading counts for this long: two worst-case rotations plus a margin
     * (2 x 40 s + 10 s = 90 s), so every frequency is re-read at least once within it however
     * long the visits are; with 1 s visits that is nine rotations.
     */
    val freshMs: Long = 2 * SubGhzHopTiming.WORST_ROTATION_MS + 10_000L,
    /**
     * Frequencies that must be raised together. The hop list's entries are megahertz apart
     * (300 ... 925 MHz), so one transmitter, however strong, raises one of them.
     */
    val minRaisedFrequencies: Int = 3,
    /** Two rotations at nominal cadence: each raised frequency has been read twice. */
    val suspectAfterMs: Long = 20_000L,
    /** Six nominal rotations, at least 1.5 worst-case ones. */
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
    val absorbAfterMs: Long = 30 * 60_000L,
    /** Runs less than this apart are one episode: one stored row ([SubGhzHopTiming.EPISODE_GAP_MS]). */
    val episodeGapMs: Long = SubGhzHopTiming.EPISODE_GAP_MS,
    /** Without readings for this long, the baselines are another place's and are learnt again. */
    val baselineGapMs: Long = 30 * 60_000L
)

/** One frequency whose floor is raised. */
internal data class RaisedFloor(
    val frequency: Long,
    val floorDbm: Int,
    /** The channel's baseline, or null while it had none (start-up report: absolute level). */
    val baselineDbm: Int?
)

internal data class SubGhzFloorVerdict(
    val step: Step,
    val raised: List<RaisedFloor>,
    /** Frequencies with a current reading (raised or not). */
    val observedFrequencies: Int,
    val sustainedMs: Long,
    /** Start of the episode this run belongs to: the row address ([SubGhzFloorJamming.rowKey]). */
    val episodeStartMs: Long = 0L
) {
    /** In rising order: a run reports a step only when it is above the one it already reported. */
    enum class Step {
        /**
         * The link started with the floor already high on most hop frequencies, before any
         * quiet reading existed to compare with. LOW: a jammed area and a noisy spot look alike.
         */
        UNLEARNT,
        SUSPECTED,
        CONFIRMED
    }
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
 * No report from an absolute level while baselines are being learnt: a Flipper lying next to
 * the phone, a charger or a laptop can read -70 dBm on its own, and the old rule made that
 * MEDIUM then HIGH at every link start. A link that starts inside a jammed area must still be
 * reported, though: its baselines are learnt at the jammed level, so no rise would ever be seen.
 * That case is the start-up step ([SubGhzFloorVerdict.Step.UNLEARNT], LOW): the floor at or
 * above [SubGhzFloorConfig.unlearntFloorDbm] on [SubGhzFloorConfig.minUnlearntFrequencies] or
 * more hop frequencies with no baseline, for [SubGhzFloorConfig.confirmAfterMs]. Baselines need
 * three readings of each frequency / preset pair, so they take about 12 rotations (2 minutes at
 * nominal cadence) and the start-up step is reachable in that time. When the jammer later stops
 * and starts again, the baselines have followed the quiet readings down and the rise is reported
 * as usual. Detection-lowering, listed in the report: the start-up case went from MEDIUM/HIGH
 * to LOW.
 *
 * What it cannot tell: a jammer from another broadband noise source next to the Flipper. A
 * single strong transmitter on one frequency never satisfies it. A narrow jammer on one
 * frequency does not either; that is what the firmware's held-carrier report is for.
 *
 * The baselines follow the surroundings (they span a few minutes of readings) and are dropped
 * after a gap longer than [SubGhzFloorConfig.baselineGapMs], so they are not tied to a place and
 * nothing is stored. Not thread-safe: call from one coroutine.
 */
internal class SubGhzFloorJammingDetector(private val config: SubGhzFloorConfig = SubGhzFloorConfig()) {

    private class Latest(
        val at: Long,
        val floorDbm: Int,
        val baselineDbm: Int?,
        val raised: Boolean,
        /** No baseline yet and above the start-up level, nothing decoded. */
        val unlearntHigh: Boolean
    )

    private val baselines = HashMap<Long, ArrayDeque<Int>>()
    private val latest = HashMap<Long, Latest>()
    private var lastReadingAt = 0L
    private var runStart: Long? = null
    private var lastLikeAt = 0L
    private var reported: SubGhzFloorVerdict.Step? = null
    // Episodes outlive runs and resets: runs close together are one row
    private var episodeStart: Long? = null
    private var episodeLastAt = 0L

    /** @return a verdict when this reading makes the run reach a step it has not reported yet */
    fun onReading(reading: SubGhzFloorReading, nowMs: Long): SubGhzFloorVerdict? {
        // A gap (link lost, scanning paused) or a clock step: what was current no longer is
        if (lastReadingAt != 0L && (nowMs < lastReadingAt || nowMs - lastReadingAt > config.freshMs)) {
            latest.clear()
            endRun()
            // After a long gap the baselines are another place's: a Flipper unplugged in a quiet
            // house and plugged in again in the car found every channel "raised" and reported
            // jamming, HIGH after a minute. They are learnt again; until then the start-up
            // step covers a place that is jammed already. A shorter loss of the link (which
            // jamming can cause) keeps them.
            if (nowMs < lastReadingAt || nowMs - lastReadingAt > config.baselineGapMs) baselines.clear()
        }
        lastReadingAt = nowMs
        if (reading.samples < config.minSamples) return null

        val key = reading.frequency * 16 + (reading.preset and 0x0F)
        val history = baselines.getOrPut(key) { ArrayDeque() }
        val baseline = if (history.size >= config.minBaselineReadings) median(history) else null
        val high = baseline != null && reading.floorDbm >= baseline + config.riseDb
        // Frames decoded during the visit: a working transmitter, not a blocked channel
        val raised = high && reading.decodes == 0
        val unlearntHigh = baseline == null && reading.floorDbm >= config.unlearntFloorDbm && reading.decodes == 0

        // The baseline learns quiet readings, every reading while it has none yet (it has to
        // start somewhere: see the class comment for a link that starts in a jammed area), and
        // a raised floor that has lasted so long that it is the environment
        val absorbing = runStart?.let { nowMs - it >= config.absorbAfterMs } ?: false
        if (!high || absorbing) {
            history.addLast(reading.floorDbm)
            while (history.size > config.baselineSize) history.removeFirst()
        }

        latest[reading.frequency] = Latest(nowMs, reading.floorDbm, baseline, raised, unlearntHigh)
        latest.entries.removeAll { nowMs - it.value.at > config.freshMs }

        val raisedNow = latest.filterValues { it.raised }
        val unlearntNow = latest.filterValues { it.unlearntHigh }
        val rising = raisedNow.size >= config.minRaisedFrequencies
        val unlearnt = unlearntNow.size >= config.minUnlearntFrequencies
        if (rising || unlearnt) {
            if (runStart == null) startRun(nowMs)
            lastLikeAt = nowMs
            episodeLastAt = nowMs
        } else if (runStart != null && nowMs - lastLikeAt > config.graceMs) {
            endRun()
        }

        val start = runStart ?: return null
        if (!rising && !unlearnt) return null
        val sustained = nowMs - start
        val reached = when {
            rising && sustained >= config.confirmAfterMs -> SubGhzFloorVerdict.Step.CONFIRMED
            rising && sustained >= config.suspectAfterMs -> SubGhzFloorVerdict.Step.SUSPECTED
            unlearnt && sustained >= config.confirmAfterMs -> SubGhzFloorVerdict.Step.UNLEARNT
            else -> return null
        }
        if (reported != null && reached.ordinal <= reported!!.ordinal) return null
        reported = reached
        val shown = if (rising) raisedNow else unlearntNow
        return SubGhzFloorVerdict(
            step = reached,
            raised = shown.map { (frequency, l) -> RaisedFloor(frequency, l.floorDbm, l.baselineDbm) }
                .sortedBy { it.frequency },
            observedFrequencies = latest.size,
            sustainedMs = sustained,
            episodeStartMs = episodeStart ?: start
        )
    }

    fun reset() {
        baselines.clear()
        latest.clear()
        lastReadingAt = 0L
        endRun()
    }

    private fun startRun(nowMs: Long) {
        runStart = nowMs
        val continues = episodeStart != null && nowMs >= episodeLastAt && nowMs - episodeLastAt <= config.episodeGapMs
        if (!continues) episodeStart = nowMs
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
    /**
     * Row address of a floor-jamming episode: this prefix and the episode's start. Older rows
     * have the bare prefix ("subghz_floor_jam"); [isFloorRow] matches both.
     */
    const val ROW_KEY_PREFIX = "subghz_floor_jam_"

    fun rowKey(episodeStartMs: Long): String = "$ROW_KEY_PREFIX$episodeStartMs"

    fun isFloorRow(address: String?): Boolean =
        address != null && address.startsWith(ROW_KEY_PREFIX.trimEnd('_'), ignoreCase = true)

    fun toDetection(verdict: SubGhzFloorVerdict, timestamp: Long, config: SubGhzFloorConfig = SubGhzFloorConfig()): Detection {
        val strongest = verdict.raised.maxOf { it.floorDbm }
        val frequencies = verdict.raised.joinToString(", ") { SubGhzFrequencies.formatFrequency(it.frequency) }
        val unlearnt = verdict.step == SubGhzFloorVerdict.Step.UNLEARNT
        val reasons = if (unlearnt) listOf(
            "Noise floor at or above ${config.unlearntFloorDbm} dBm on ${verdict.raised.size} of ${verdict.observedFrequencies} " +
                "sub-GHz frequencies since the link started: $frequencies",
            "Sustained for ${verdict.sustainedMs / 1000} s with no frame decoded on them",
            "No quiet reading to compare with yet: a jammed area and a noisy spot (the Flipper next to a charger or laptop) look the same"
        ) else listOf(
            "Noise floor raised on ${verdict.raised.size} of ${verdict.observedFrequencies} sub-GHz frequencies at once: $frequencies",
            "Sustained for ${verdict.sustainedMs / 1000} s with no frame decoded on them",
            "Each at least ${config.riseDb} dB above its own level of the last minutes",
            "A broadband noise source close to the Flipper gives the same reading"
        )
        return Detection(
            timestamp = timestamp,
            protocol = DetectionProtocol.RF,
            detectionMethod = DetectionMethod.RF_JAMMER,
            deviceType = DeviceType.RF_JAMMER,
            deviceName = if (unlearnt) "Sub-GHz noise floor high on ${verdict.raised.size} frequencies"
            else "Sub-GHz noise floor raised on ${verdict.raised.size} frequencies",
            macAddress = rowKey(verdict.episodeStartMs),
            rssi = strongest,
            signalStrength = rssiToSignalStrength(strongest),
            // Start-up LOW, first report MEDIUM, HIGH once it has lasted a minute
            threatLevel = when (verdict.step) {
                SubGhzFloorVerdict.Step.UNLEARNT -> ThreatLevel.LOW
                SubGhzFloorVerdict.Step.SUSPECTED -> ThreatLevel.MEDIUM
                SubGhzFloorVerdict.Step.CONFIRMED -> ThreatLevel.HIGH
            },
            matchedPatterns = com.flockyou.data.model.MatchedPatterns.toJson(reasons),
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
