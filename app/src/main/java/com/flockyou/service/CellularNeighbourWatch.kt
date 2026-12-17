package com.flockyou.service

import com.flockyou.detection.config.DetectionConstants

/**
 * Two weak IMSI-catcher heuristics that need nothing but public telephony APIs, so they work
 * on every flavour (heuristics first proposed in a fork by GitHub user JayM3141):
 *
 *  - neighbour list collapse: a phone that normally reports neighbour cells reports none
 *    while its serving cell is strong. Fake base stations commonly announce no neighbours so
 *    that the handset stays camped on them.
 *  - timing advance near zero: the serving LTE cell is within about 150 m and strong, which
 *    fits a portable cell placed close by.
 *
 * Both observations also have ordinary causes, so the rules only speak after a learned
 * expectation and a persistent observation. Pure: no Android types, no clock of its own;
 * unit tested in CellularNeighbourWatchTest.
 */

/** One serving-cell observation, reduced to what the two rules need. */
data class RadioSample(
    /** When the sample was taken (monotonic milliseconds). */
    val timeMs: Long,
    /** Age of the underlying cell info at [timeMs]; null when it cannot be shown to be fresh. */
    val infoAgeMs: Long?,
    /** Serving cell; only compared for equality. */
    val cellKey: Long?,
    /** Operator (MCC+MNC) of the serving cell; only compared for equality. */
    val plmn: String?,
    /** Radio technology; only compared for equality. */
    val rat: Int,
    val isLte: Boolean,
    val signalDbm: Int,
    /** Neighbour cells of the serving technology, null when not known. */
    val neighbourCount: Int?,
    /** Normalised LTE timing advance ([CellularNeighbourWatch.normaliseTimingAdvance]). */
    val timingAdvance: Int?,
    /** The cell trust database already trusts this cell (seen on repeated visits). */
    val cellTrusted: Boolean
)

/** What the rules say after a sample. "Fired" is true once, when a rule starts to hold. */
data class RadioWatchVerdict(
    val neighbourCollapse: Boolean = false,
    val neighbourCollapseFired: Boolean = false,
    val timingAdvanceNear: Boolean = false,
    val timingAdvanceNearFired: Boolean = false,
    /** Diagnostics to log, each raised at most once per session. */
    val notes: List<RadioWatchNote> = emptyList()
)

enum class RadioWatchNote(val logText: String) {
    NO_NEIGHBOURS_REPORTED("this phone has reported no neighbour cells so far; the neighbour-collapse rule stays quiet"),
    NO_TIMING_ADVANCE_REPORTED("this phone has reported no LTE timing advance so far; the timing-advance rule stays quiet"),
    TIMING_ADVANCE_ONLY_NEAR_ZERO("this phone has only reported timing advance near zero; the timing-advance rule waits for a larger value before believing it")
}

class CellularNeighbourWatch {

    private val c = DetectionConstants.Cellular

    // Last fresh sample
    private var hasLast = false
    private var lastRat = 0
    private var lastPlmn: String? = null
    private var lastCell: Long? = null
    private var lastInfoTimeMs = Long.MIN_VALUE
    private var lastFreshTimeMs = 0L

    // Neighbour rule
    /** true = sample had neighbours. Only strong-signal samples outside a settle time. */
    private val learned = ArrayDeque<Boolean>()
    private var settleUntilMs = Long.MIN_VALUE
    private var collapseCount = 0
    private var collapseStartMs = 0L
    private var collapseReported = false

    // Timing advance rule
    private var farTimingAdvanceSamples = 0
    private var nearCount = 0
    private var nearStartMs = 0L
    private var nearReported = false

    // Diagnostics (per session: survive reset())
    private var freshSamples = 0
    private var lteSamples = 0
    private var firstFreshTimeMs = 0L
    private var anyNeighbourSeen = false
    private var anyTimingAdvanceSeen = false
    private var anyFarTimingAdvanceSeen = false
    private val notesRaised = HashSet<RadioWatchNote>()

    private var verdict = RadioWatchVerdict()

    /** The verdict of the last fresh sample, without the one-shot parts. */
    val current: RadioWatchVerdict
        @Synchronized get() = verdict.copy(
            neighbourCollapseFired = false, timingAdvanceNearFired = false, notes = emptyList()
        )

    /**
     * Forget everything learned and every running streak. Called when the radio context
     * changes in a way that makes earlier samples incomparable: airplane mode, SIM change,
     * service state out of service / emergency only, no registered cell.
     */
    @Synchronized
    fun reset() {
        hasLast = false
        lastPlmn = null
        lastCell = null
        lastInfoTimeMs = Long.MIN_VALUE
        learned.clear()
        settleUntilMs = Long.MIN_VALUE
        endCollapse(learnFromIt = false)
        farTimingAdvanceSamples = 0
        endNear()
        verdict = RadioWatchVerdict()
    }

    @Synchronized
    fun onSample(s: RadioSample): RadioWatchVerdict {
        // Stale or repeated cell info is ignored for learning and for judging: it describes
        // an earlier moment, and counting it again would fake persistence.
        val age = s.infoAgeMs
        if (age == null || age < 0 || age > c.RADIO_SAMPLE_MAX_AGE_MS) return current
        val infoTime = s.timeMs - age
        if (hasLast && infoTime <= lastInfoTimeMs) return current

        if (hasLast) {
            val ratChanged = s.rat != lastRat
            val plmnChanged = s.plmn != null && lastPlmn != null && s.plmn != lastPlmn
            if (ratChanged || plmnChanged) {
                // Another technology or operator reports neighbours and timing differently
                reset()
            } else {
                if (s.cellKey != lastCell) {
                    // Handover: the new cell's neighbours are not measured yet. This is a
                    // reason to wait, not a corroboration.
                    settleUntilMs = s.timeMs + c.NEIGHBOUR_HANDOVER_SETTLE_MS
                    endCollapse(learnFromIt = false)
                    endNear()
                }
                if (s.timeMs - lastFreshTimeMs > c.RADIO_SAMPLE_MAX_GAP_MS) {
                    endCollapse(learnFromIt = false)
                    endNear()
                }
            }
        }
        hasLast = true
        lastRat = s.rat
        lastPlmn = s.plmn ?: lastPlmn
        lastCell = s.cellKey
        lastInfoTimeMs = infoTime
        lastFreshTimeMs = s.timeMs

        val collapse = judgeNeighbours(s)
        val near = judgeTimingAdvance(s)

        val collapseFired = collapse && !collapseReported
        if (collapseFired) collapseReported = true
        val nearFired = near && !nearReported
        if (nearFired) nearReported = true

        verdict = RadioWatchVerdict(
            neighbourCollapse = collapse,
            neighbourCollapseFired = collapseFired,
            timingAdvanceNear = near,
            timingAdvanceNearFired = nearFired,
            notes = diagnostics(s)
        )
        return verdict
    }

    private fun judgeNeighbours(s: RadioSample): Boolean {
        val count = s.neighbourCount ?: return collapseHolds(s.timeMs)
        if (count > 0) anyNeighbourSeen = true
        when {
            // Still measuring after a handover: neither learned nor judged
            s.timeMs < settleUntilMs -> Unit
            // Weak serving cell: an empty list is expected and proves nothing either way
            s.signalDbm < c.NEIGHBOUR_STRONG_SIGNAL_DBM -> endCollapse(learnFromIt = false)
            count >= c.NEIGHBOUR_USUAL_MIN_COUNT -> {
                endCollapse(learnFromIt = true)
                learn(true)
            }
            count == 0 && neighboursExpected() -> {
                // Held back from the record until the streak ends, so that a lasting
                // collapse does not unlearn the expectation it is measured against.
                if (collapseCount == 0) collapseStartMs = s.timeMs
                collapseCount++
            }
            else -> {
                endCollapse(learnFromIt = true)
                learn(false)
            }
        }
        return collapseHolds(s.timeMs)
    }

    private fun collapseHolds(nowMs: Long): Boolean =
        collapseCount >= c.NEIGHBOUR_COLLAPSE_MIN_SAMPLES &&
            nowMs - collapseStartMs >= c.NEIGHBOUR_COLLAPSE_MIN_DURATION_MS

    /** This phone has shown, at strong signal, that it normally reports neighbours. */
    private fun neighboursExpected(): Boolean {
        if (learned.size < c.NEIGHBOUR_LEARN_MIN_SAMPLES) return false
        return learned.count { it } * 100 >= learned.size * c.NEIGHBOUR_LEARN_MAJORITY_PERCENT
    }

    private fun learn(hadNeighbours: Boolean) {
        learned.addLast(hadNeighbours)
        while (learned.size > c.NEIGHBOUR_LEARN_WINDOW) learned.removeFirst()
    }

    /**
     * End a run of empty lists. A short run that never became a collapse was flicker and is
     * learned as such; a run that was reported is not (it was the anomaly, not the norm).
     */
    private fun endCollapse(learnFromIt: Boolean) {
        if (learnFromIt && !collapseReported) {
            repeat(minOf(collapseCount, c.NEIGHBOUR_LEARN_WINDOW)) { learn(false) }
        }
        collapseCount = 0
        collapseReported = false
    }

    private fun judgeTimingAdvance(s: RadioSample): Boolean {
        if (!s.isLte) {
            endNear()
            return false
        }
        val ta = s.timingAdvance
        val disqualified = s.cellTrusted || s.signalDbm < c.TIMING_ADVANCE_STRONG_SIGNAL_DBM
        when {
            // Unknown (the platform reports a value only with an active RRC connection):
            // does not break a run, but a run cannot continue on a trusted or weak cell
            ta == null -> if (disqualified) endNear()
            ta > c.TIMING_ADVANCE_NEAR_MAX -> {
                anyTimingAdvanceSeen = true
                anyFarTimingAdvanceSeen = true
                farTimingAdvanceSamples++
                endNear()
            }
            else -> {
                anyTimingAdvanceSeen = true
                // Small cells, femtocells and indoor antenna systems give 0 all day; a cell
                // the user keeps coming back to is one of those, not a portable cell.
                if (disqualified) {
                    endNear()
                } else {
                    if (nearCount == 0) nearStartMs = s.timeMs
                    nearCount++
                }
            }
        }
        // A modem that reports 0 for "not measured" never shows a larger value: until the
        // session has seen some, a near-zero value is not believed.
        return farTimingAdvanceSamples >= c.TIMING_ADVANCE_MIN_FAR_SAMPLES &&
            nearCount >= c.TIMING_ADVANCE_MIN_SAMPLES &&
            s.timeMs - nearStartMs >= c.TIMING_ADVANCE_MIN_DURATION_MS
    }

    private fun endNear() {
        nearCount = 0
        nearReported = false
    }

    private fun diagnostics(s: RadioSample): List<RadioWatchNote> {
        if (freshSamples == 0) firstFreshTimeMs = s.timeMs
        freshSamples++
        if (s.isLte) lteSamples++
        if (s.timeMs - firstFreshTimeMs < c.RADIO_NO_DATA_MIN_SPAN_MS) return emptyList()
        val notes = ArrayList<RadioWatchNote>(1)
        fun raise(note: RadioWatchNote) {
            if (notesRaised.add(note)) notes.add(note)
        }
        if (freshSamples >= c.RADIO_NO_DATA_MIN_SAMPLES && !anyNeighbourSeen) {
            raise(RadioWatchNote.NO_NEIGHBOURS_REPORTED)
        }
        if (lteSamples >= c.RADIO_NO_DATA_MIN_SAMPLES) {
            if (!anyTimingAdvanceSeen) raise(RadioWatchNote.NO_TIMING_ADVANCE_REPORTED)
            else if (!anyFarTimingAdvanceSeen) raise(RadioWatchNote.TIMING_ADVANCE_ONLY_NEAR_ZERO)
        }
        return notes
    }

    companion object {
        /**
         * A raw LTE timing advance as a usable value, or null for "unknown": the platform's
         * unavailable marker (Int.MAX_VALUE), negatives and anything above the LTE range.
         */
        fun normaliseTimingAdvance(raw: Int?): Int? {
            if (raw == null || raw == Int.MAX_VALUE) return null
            return raw.takeIf { it in 0..DetectionConstants.Cellular.TIMING_ADVANCE_LTE_MAX }
        }
    }
}

/**
 * How the two rules change the IMSI catcher score. Each alone, and both together, is a weak
 * signal: it adds a few points and can never lift a report above MEDIUM. Only next to another
 * contributing factor (signal spike, unknown cell in a familiar area, change of cell while
 * stationary, rapid switching, LAC/TAC anomaly, operator change) is the score left uncapped.
 * Encryption downgrades and suspicious network IDs have their own, uncapped reports.
 */
object RadioWatchScoring {
    private val c = DetectionConstants.Cellular

    fun points(neighbourCollapse: Boolean, timingAdvanceNear: Boolean): Int =
        (if (neighbourCollapse) c.NEIGHBOUR_COLLAPSE_SCORE else 0) +
            (if (timingAdvanceNear) c.TIMING_ADVANCE_NEAR_SCORE else 0)

    /**
     * @param baseScore the score without the two rules
     * @param otherFactors contributing factors that do not come from the two rules
     */
    fun score(baseScore: Int, neighbourCollapse: Boolean, timingAdvanceNear: Boolean, otherFactors: Int): Int {
        if (!neighbourCollapse && !timingAdvanceNear) return baseScore
        val raised = (baseScore + points(neighbourCollapse, timingAdvanceNear)).coerceIn(0, 100)
        // The cap limits what these weak rules can ADD; a base score already above it (earned
        // by other terms) is kept, it used to be cut down to 69 (HIGH lowered to MEDIUM).
        return if (otherFactors > 0) raised else minOf(raised, maxOf(c.RADIO_RULES_ALONE_MAX_SCORE, baseScore))
    }
}
