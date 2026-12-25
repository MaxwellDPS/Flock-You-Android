package com.flockyou.service

import kotlin.math.floor

/**
 * Neighbour-cell and timing-advance rules that compare the serving cell with what THIS phone
 * has seen at THIS place. Pure: no Android types, no clock of its own; unit tested in
 * CellularNeighbourhoodWatchTest. CellularMonitorNeighbourhood.kt collects the inputs.
 *
 * What a phone can know: for the serving cell its full identity; for every other cell in the
 * list only the physical identity (PCI / PSC / BSIC) and the channel number. A "place" is a
 * grid square of about 200 m, known only while there is a fresh location fix. Everything
 * here is learned in memory and starts again with the scanning process; nothing is stored.
 *
 * Rules (weights in [NeighbourhoodScoring], each with its justification):
 *  - [NeighbourhoodRule.SERVING_NEVER_SEEN]: at a place this phone knows well, it is served
 *    by a physical cell that is not in its record of the place (not served by it, not listed
 *    as a neighbour more than twice), on a channel it has been measuring here all along. A real cell strong enough to serve would have shown up in those measurements.
 *  - [NeighbourhoodRule.IDENTITY_REUSED]: the same physical identity on the same channel
 *    that earlier belonged to one cell ID now carries another. Operators do not reuse a
 *    physical identity on one channel within a few hundred metres; equipment that copies a
 *    neighbour's physical identity does exactly this.
 *  - [NeighbourhoodRule.ONLY_2G]: the phone is on 2G and lists no 4G/5G cell, at a place
 *    where a 4G/5G cell was present in nearly every earlier observation.
 *  - [TimingAdvanceHistory]: the distance the serving cell reports (timing advance) differs
 *    sharply from what the same cell reported at the same spot before.
 */

/** A cell as the rules see it. [pci] is the PCI (LTE / NR), PSC (WCDMA) or BSIC (GSM). */
data class CellSight(
    /** Radio generation 2..5, 0 when not known. */
    val generation: Int,
    val pci: Int?,
    val arfcn: Int?,
    /** Full cell identity; only ever known for a serving cell. */
    val cellId: Long? = null,
    val plmn: String? = null
) {
    val physicalKey: String?
        get() = if (generation in 2..5 && pci != null && arfcn != null) "$generation:$arfcn:$pci" else null
    val channelKey: String?
        get() = if (generation in 2..5 && arfcn != null) "$generation:$arfcn" else null
}

data class NeighbourhoodSample(
    /** When the sample was taken (monotonic milliseconds). */
    val timeMs: Long,
    /** Age of the cell info; null when it cannot be shown to be fresh (the sample is skipped). */
    val infoAgeMs: Long?,
    /** Grid square of the user ([NeighbourhoodRules.placeKey]); null without a fresh fix. */
    val placeKey: String?,
    val serving: CellSight,
    /** Every other cell of the same operator in the list; null when the list is not readable. */
    val neighbours: List<CellSight>?
)

/** The cell IDs a physical identity (PCI / PSC / BSIC on a channel) belonged to at this place before. */
data class EarlierCell(val cellIds: List<Long>, val pci: Int?, val arfcn: Int?)

enum class NeighbourhoodRule { SERVING_NEVER_SEEN, IDENTITY_REUSED, ONLY_2G }

data class NeighbourhoodVerdict(
    val servingNeverSeen: Boolean = false,
    val identityReused: Boolean = false,
    val only2g: Boolean = false,
    /** Rules that started to hold with this sample (reported once). */
    val fired: Set<NeighbourhoodRule> = emptySet(),
    /** Share of earlier observations at this place that listed a 4G/5G cell (for the text). */
    val modernSharePercent: Int = 0,
    /** Identified cells this phone had listed here on the serving cell's channel (for the text). */
    val knownCellsOnChannel: Int = 0,
    /** While [identityReused]: what carried this physical identity here before (for the details). */
    val earlierCell: EarlierCell? = null
) {
    val any: Boolean get() = servingNeverSeen || identityReused || only2g
}

object NeighbourhoodRules {
    /** Grid step in degrees: about 220 m of latitude, the radius the cell trust table uses. */
    const val PLACE_GRID_DEGREES = 0.002

    /** Half a grid square, m: the most the phone may have moved since its fix for it to still name the place. */
    const val PLACE_FIX_DRIFT_MAX_M = 110.0

    /**
     * True when the newest fix still places the phone in its grid square: speed (m/s, between
     * the last two distinct fixes) times the fix's age stays within [PLACE_FIX_DRIFT_MAX_M].
     * Unknown speed or age keeps the fix (as before).
     *
     * Detection-lowering change, justification: a fix up to 30 s old at 100 km/h is 830 m
     * behind the car, so four grid squares of freeway were filed under one "place", and two
     * cells far apart that reuse a physical identity (PCI reuse distance is a few km) read as
     * a copied identity: three NEIGHBOURHOOD_ANOMALY reports at 60-90 km/h on a 2026-12-20
     * drive. Still caught: these rules compare against what the phone learned at a place,
     * which a phone passing at speed never learns anyway; a copied cell where the user lives,
     * works or stands (walking pace or still: under 3.7 m/s with a 30 s fix) is unaffected, and
     * a downgrade, test network or modem cipher report does not use the place at all.
     */
    fun fixStillNamesPlace(speedMps: Double?, fixAgeMs: Long?): Boolean {
        if (speedMps == null || fixAgeMs == null || fixAgeMs < 0) return true
        return speedMps * (fixAgeMs / 1000.0) <= PLACE_FIX_DRIFT_MAX_M
    }

    /** Oldest cell info that counts as an observation (same limit as the neighbour-collapse rule). */
    const val SAMPLE_MAX_AGE_MS = 30_000L

    /**
     * A place is "known" after this many fresh observations spread over this much time. With
     * the default 3 s poll that is at least ten minutes of presence: places where the user
     * dwells, not streets passed through.
     */
    const val PLACE_MIN_SAMPLES = 20
    const val PLACE_MIN_SPAN_MS = 10 * 60_000L

    /** Observations in which the serving cell's channel carried an identified cell here. */
    const val CHANNEL_MIN_SAMPLES = 10

    /** A physical cell listed this often as a neighbour here is known here. */
    const val NEIGHBOUR_KNOWN_MIN_SAMPLES = 3
    /** ... as is one that has served here for this many observations ... */
    const val SERVING_KNOWN_MIN_SAMPLES = 5
    /**
     * ... unless its first visit was itself flagged by the never-seen rule: then it is known
     * only after serving on this many visits, the first of them this long ago. Staying on a
     * flagged cell must not make it familiar.
     */
    const val FLAGGED_KNOWN_MIN_VISITS = 2
    const val FLAGGED_KNOWN_MIN_AGE_MS = 6 * 60 * 60_000L

    /** Observations before a cell ID counts as the owner of a physical identity. */
    const val ID_ESTABLISHED_MIN_SAMPLES = 3
    /** A cell ID that arrived as a conflict becomes an owner only after this long. */
    const val ID_CONFLICT_ACCEPT_AFTER_MS = 24 * 60 * 60_000L

    /** Fresh observations on the new cell before an arrival rule speaks (one odd list is not judged). */
    const val VISIT_MIN_SAMPLES = 2

    /** Share of the place's observations that must have listed a 4G/5G cell (percent). */
    const val MODERN_MAJORITY_PERCENT = 80
    /** Consecutive 2G-only observations, and the time they must span. */
    const val ONLY_2G_MIN_SAMPLES = 3
    const val ONLY_2G_MIN_DURATION_MS = 30_000L

    const val MAX_PLACES = 200
    const val MAX_CELLS_PER_PLACE = 300
    const val MAX_IDS_PER_CELL = 4

    /** A physical identity with one and the same new cell ID is reported once per this time at a place. */
    const val REUSE_REPORT_INTERVAL_MS = 24 * 60 * 60_000L
    /** Reported conflicts remembered; the oldest is dropped first (it is then reported again). */
    const val MAX_REUSE_REPORTS = 200

    fun placeKey(latitude: Double?, longitude: Double?): String? {
        if (latitude == null || longitude == null || latitude.isNaN() || longitude.isNaN()) return null
        if (latitude == 0.0 && longitude == 0.0) return null
        val lat = floor(latitude / PLACE_GRID_DEGREES).toLong()
        val lon = floor(longitude / PLACE_GRID_DEGREES).toLong()
        return "$lat:$lon"
    }
}

class CellNeighbourhoodWatch {

    private val r = NeighbourhoodRules

    private class OwnerId(val firstMs: Long, val arrivedAsConflict: Boolean) {
        var samples = 0
    }

    private class SeenCell(val firstMs: Long) {
        var neighbourSamples = 0
        var servingSamples = 0
        var servingVisits = 0
        var firstServedMs = Long.MIN_VALUE
        /** Its first serving visit was flagged by the never-seen rule. */
        var arrivedFlagged = false
        val ownerIds = HashMap<Long, OwnerId>()
        val ownerPlmn = HashMap<Long, String?>()
    }

    private class Place(val firstMs: Long) {
        var lastMs = firstMs
        var samples = 0
        var modernSamples = 0
        val cells = HashMap<String, SeenCell>()
        val channelSamples = HashMap<String, Int>()
    }

    private val places = HashMap<String, Place>()

    // Freshness
    private var lastInfoTimeMs = Long.MIN_VALUE

    // Current visit (one serving cell at one place)
    private var visitKey: String? = null
    private var visitSamples = 0
    private var visitNeverSeen = false
    private var visitReused = false
    private var visitEarlierCell: EarlierCell? = null
    /** Place, physical identity, operator and new cell ID of a visit with a reused identity. */
    private var visitReuseKey: String? = null
    private var visitKnownOnChannel = 0
    private var reportedNeverSeen = false
    private var reportedReused = false

    // 2G-only streak
    private var only2gCount = 0
    private var only2gStartMs = 0L
    private var only2gReported = false
    private var only2gShare = 0

    private class ReuseReport(val severity: Int, val signs: Set<String>, val atMs: Long)

    private val reuseReports = LinkedHashMap<String, ReuseReport>(16, 0.75f, true)

    private var verdict = NeighbourhoodVerdict()

    /** The verdict of the last fresh sample, without the one-shot part. */
    val current: NeighbourhoodVerdict
        @Synchronized get() = verdict.copy(fired = emptySet())

    /**
     * True when the current visit's reused identity was already reported here with this cell ID,
     * at [severity] (ThreatLevel.severity) or higher and with all of [signs] (names of the facts
     * known about the cell, CellFact), in the last [NeighbourhoodRules.REUSE_REPORT_INTERVAL_MS].
     *
     * Detection-lowering change, justification: a new cell ID on a known physical identity
     * becomes an owner only after 24 h, so until then every return to the cell was a new
     * report. A phone lying still on one ordinary 5G cell stored four rows in 23 minutes on a
     * 2026-12 drive recording. The first report, its score and its level are unchanged, another
     * cell ID, place or operator is reported at once, and so is a visit rated higher or with a
     * sign that was not in an earlier report. The
     * indicator itself still holds on every visit and counts together with any other finding.
     * Remaining gap: a copied cell that comes back to the same place with the same cell ID
     * within 24 h, and shows nothing else, is in the list once and not once per visit.
     */
    @Synchronized
    fun reuseAlreadyReported(severity: Int, signs: Set<String>, nowMs: Long): Boolean {
        val report = liveReuseReport(nowMs) ?: return false
        return severity <= report.severity && report.signs.containsAll(signs)
    }

    private fun liveReuseReport(nowMs: Long): ReuseReport? =
        visitReuseKey?.let { reuseReports[it] }
            ?.takeIf { nowMs - it.atMs in 0 until r.REUSE_REPORT_INTERVAL_MS }

    /** A report of [severity] that names the current visit's reused identity went out. */
    @Synchronized
    fun reuseReported(severity: Int, signs: Set<String>, nowMs: Long) {
        val key = visitReuseKey ?: return
        // A further report adds to what is known but does not move the 24 h window
        val live = liveReuseReport(nowMs)
        reuseReports[key] = if (live == null) ReuseReport(severity, signs, nowMs)
        else ReuseReport(maxOf(severity, live.severity), live.signs + signs, live.atMs)
        while (reuseReports.size > r.MAX_REUSE_REPORTS) {
            val eldest = reuseReports.keys.firstOrNull() ?: break
            reuseReports.remove(eldest)
        }
    }

    /** Forget the running visit and streak (no registered cell, service lost). Places are kept. */
    @Synchronized
    fun resetStreaks() {
        visitKey = null
        visitSamples = 0
        visitNeverSeen = false
        visitReused = false
        visitEarlierCell = null
        visitReuseKey = null
        reportedNeverSeen = false
        reportedReused = false
        endOnly2g()
        verdict = NeighbourhoodVerdict()
    }

    /** Forget places not observed since [cutoffMs] (retention; same clock as the samples). */
    @Synchronized
    fun pruneOlderThan(cutoffMs: Long) {
        places.values.removeAll { it.lastMs < cutoffMs }
        reuseReports.values.removeAll { it.atMs < cutoffMs }
    }

    /** Forget everything, including the learned places (clear data, ephemeral mode, lock). */
    @Synchronized
    fun clear() {
        places.clear()
        reuseReports.clear()
        lastInfoTimeMs = Long.MIN_VALUE
        resetStreaks()
    }

    @Synchronized
    fun onSample(s: NeighbourhoodSample): NeighbourhoodVerdict {
        val age = s.infoAgeMs
        if (age == null || age < 0 || age > r.SAMPLE_MAX_AGE_MS) return current
        val infoTime = s.timeMs - age
        if (infoTime <= lastInfoTimeMs) return current
        lastInfoTimeMs = infoTime

        val place = s.placeKey?.let { places[it] }
        val fired = HashSet<NeighbourhoodRule>()

        // ---- Arrival rules: decided against the place as it was BEFORE this visit, so the
        // visit itself can neither make the place "known" nor the cell "seen".
        val key = "${s.placeKey}|${s.serving.physicalKey}|${s.serving.cellId}"
        if (key != visitKey) {
            visitKey = key
            visitSamples = 0
            reportedNeverSeen = false
            reportedReused = false
            visitNeverSeen = place != null && isNeverSeen(place, s)
            visitEarlierCell = place?.let { earlierCell(it, s) }
            visitReused = visitEarlierCell != null
            visitReuseKey = if (visitReused) {
                "${s.placeKey}|${s.serving.physicalKey}|${s.serving.plmn}|${s.serving.cellId}"
            } else null
            visitKnownOnChannel = if (place == null) 0 else knownCellsOnChannel(place, s.serving)
        }
        visitSamples++
        val settled = visitSamples >= r.VISIT_MIN_SAMPLES
        val neverSeen = visitNeverSeen && settled
        val reused = visitReused && settled
        if (neverSeen && !reportedNeverSeen) {
            reportedNeverSeen = true
            fired.add(NeighbourhoodRule.SERVING_NEVER_SEEN)
        }
        if (reused && !reportedReused) {
            reportedReused = true
            fired.add(NeighbourhoodRule.IDENTITY_REUSED)
        }

        // ---- 2G-only neighbourhood
        val only2gSample = isOnly2g(s)
        val modernExpected = place != null && isKnown(place, s.timeMs) &&
            place.modernSamples * 100 >= place.samples * r.MODERN_MAJORITY_PERCENT
        if (only2gSample && modernExpected) {
            if (only2gCount == 0) only2gStartMs = s.timeMs
            only2gCount++
            only2gShare = place!!.modernSamples * 100 / place.samples
        } else {
            endOnly2g()
        }
        val only2g = only2gCount >= r.ONLY_2G_MIN_SAMPLES &&
            s.timeMs - only2gStartMs >= r.ONLY_2G_MIN_DURATION_MS
        if (only2g && !only2gReported) {
            only2gReported = true
            fired.add(NeighbourhoodRule.ONLY_2G)
        }

        // ---- Learn. A 2G-only observation where 4G/5G is expected is the anomaly, not the
        // norm: it is left out so that a long downgrade does not unlearn the expectation.
        if (s.placeKey != null && !(only2gSample && modernExpected)) {
            learn(s.placeKey, s, firstOfVisit = visitSamples == 1, conflict = visitReused, flagged = visitNeverSeen)
        }

        verdict = NeighbourhoodVerdict(
            servingNeverSeen = neverSeen,
            identityReused = reused,
            only2g = only2g,
            fired = fired,
            modernSharePercent = if (only2g) only2gShare else 0,
            knownCellsOnChannel = if (neverSeen) visitKnownOnChannel else 0,
            earlierCell = if (reused) visitEarlierCell else null
        )
        return verdict
    }

    private fun endOnly2g() {
        only2gCount = 0
        only2gReported = false
    }

    private fun isKnown(place: Place, nowMs: Long): Boolean =
        place.samples >= r.PLACE_MIN_SAMPLES && nowMs - place.firstMs >= r.PLACE_MIN_SPAN_MS

    private fun knownCellsOnChannel(place: Place, serving: CellSight): Int {
        val prefix = (serving.channelKey ?: return 0) + ":"
        return place.cells.keys.count { it.startsWith(prefix) }
    }

    private fun isNeverSeen(place: Place, s: NeighbourhoodSample): Boolean {
        val physical = s.serving.physicalKey ?: return false
        val channel = s.serving.channelKey ?: return false
        if (!isKnown(place, s.timeMs)) return false
        // The phone must have been measuring this channel here; a cell on a channel it never
        // measured (inter-frequency cells are only searched when the serving cell is weak)
        // being new proves nothing.
        if ((place.channelSamples[channel] ?: 0) < r.CHANNEL_MIN_SAMPLES) return false
        val seen = place.cells[physical] ?: return true
        if (seen.neighbourSamples >= r.NEIGHBOUR_KNOWN_MIN_SAMPLES) return false
        // Listed once or twice as a neighbour and never serving: not a record of the cell
        if (seen.firstServedMs == Long.MIN_VALUE) return true
        if (!seen.arrivedFlagged) return seen.servingSamples < r.SERVING_KNOWN_MIN_SAMPLES
        return !(seen.servingVisits >= r.FLAGGED_KNOWN_MIN_VISITS &&
            s.timeMs - seen.firstServedMs >= r.FLAGGED_KNOWN_MIN_AGE_MS)
    }

    /** The owner(s) of the serving cell's physical identity here when it now carries another cell ID; else null. */
    private fun earlierCell(place: Place, s: NeighbourhoodSample): EarlierCell? {
        val physical = s.serving.physicalKey ?: return null
        val cellId = s.serving.cellId ?: return null
        val seen = place.cells[physical] ?: return null
        if (isOwner(seen.ownerIds[cellId], s.timeMs)) return null
        val earlier = seen.ownerIds.filter { (id, owner) ->
            id != cellId && isOwner(owner, s.timeMs) && samePlmn(seen.ownerPlmn[id], s.serving.plmn)
        }.keys.sorted()
        return if (earlier.isEmpty()) null else EarlierCell(earlier, s.serving.pci, s.serving.arfcn)
    }

    /** Networks sharing one radio cell may announce their own cell ID each; only one operator's IDs are compared. */
    private fun samePlmn(a: String?, b: String?): Boolean = a == null || b == null || a == b

    private fun isOwner(owner: OwnerId?, nowMs: Long): Boolean {
        owner ?: return false
        if (owner.samples < r.ID_ESTABLISHED_MIN_SAMPLES) return false
        return !owner.arrivedAsConflict || nowMs - owner.firstMs >= r.ID_CONFLICT_ACCEPT_AFTER_MS
    }

    private fun isOnly2g(s: NeighbourhoodSample): Boolean {
        if (s.serving.generation != 2) return false
        val neighbours = s.neighbours ?: return false
        return neighbours.all { it.generation == 2 }
    }

    private fun isModern(s: NeighbourhoodSample): Boolean =
        s.serving.generation >= 4 || s.neighbours.orEmpty().any { it.generation >= 4 }

    private fun learn(
        placeKey: String,
        s: NeighbourhoodSample,
        firstOfVisit: Boolean,
        conflict: Boolean,
        flagged: Boolean
    ) {
        val place = places.getOrPut(placeKey) {
            if (places.size >= r.MAX_PLACES) {
                places.entries.minByOrNull { it.value.lastMs }?.key?.let { places.remove(it) }
            }
            Place(s.timeMs)
        }
        place.lastMs = s.timeMs
        place.samples++
        if (isModern(s)) place.modernSamples++

        val channels = HashSet<String>()
        fun cellOf(sight: CellSight): SeenCell? {
            val physical = sight.physicalKey ?: return null
            sight.channelKey?.let { channels.add(it) }
            place.cells[physical]?.let { return it }
            if (place.cells.size >= r.MAX_CELLS_PER_PLACE) return null
            return SeenCell(s.timeMs).also { place.cells[physical] = it }
        }

        cellOf(s.serving)?.let { seen ->
            if (firstOfVisit) {
                seen.servingVisits++
                if (seen.firstServedMs == Long.MIN_VALUE) {
                    seen.firstServedMs = s.timeMs
                    seen.arrivedFlagged = flagged
                }
            }
            seen.servingSamples++
            val cellId = s.serving.cellId
            if (cellId != null) {
                val owner = seen.ownerIds[cellId]
                    ?: if (seen.ownerIds.size < r.MAX_IDS_PER_CELL) {
                        OwnerId(s.timeMs, arrivedAsConflict = conflict).also {
                            seen.ownerIds[cellId] = it
                            seen.ownerPlmn[cellId] = s.serving.plmn
                        }
                    } else null
                owner?.let { it.samples++ }
            }
        }
        s.neighbours.orEmpty().mapNotNull { sight -> sight.physicalKey?.let { it to sight } }
            .distinctBy { it.first }
            .forEach { (_, sight) -> cellOf(sight)?.let { it.neighbourSamples++ } }
        channels.forEach { place.channelSamples[it] = (place.channelSamples[it] ?: 0) + 1 }
    }
}

/**
 * Timing advance as an approximate distance, per radio technology. Null for the platform's
 * "unavailable" marker (CellInfo.UNAVAILABLE = Int.MAX_VALUE) and for out-of-range values.
 *
 *  - LTE: CellSignalStrengthLte.getTimingAdvance() (API 26), 0..1282, one step = 16 Ts of
 *    round trip = about 78 m. Reported only with an active connection.
 *  - GSM: CellSignalStrengthGsm.getTimingAdvance() (API 26), 0..219, one step = one bit
 *    period of round trip = about 554 m. Reported only on a dedicated channel.
 *  - NR is not read: CellSignalStrengthNr.getTimingAdvanceMicros() exists from API 34 only,
 *    and whether devices report microseconds or the raw TS 38.213 index (whose step depends
 *    on the subcarrier spacing) could not be confirmed. An NR serving cell has no reading.
 */
data class TimingAdvanceDistance(val meters: Int, val stepMeters: Int) {
    companion object {
        const val LTE_STEP_M = 78
        const val GSM_STEP_M = 554
        private const val UNAVAILABLE = Int.MAX_VALUE

        fun lte(raw: Int?): TimingAdvanceDistance? = of(raw, 1282, LTE_STEP_M)
        fun gsm(raw: Int?): TimingAdvanceDistance? = of(raw, 219, GSM_STEP_M)

        private fun of(raw: Int?, max: Int, step: Int): TimingAdvanceDistance? {
            if (raw == null || raw == UNAVAILABLE || raw !in 0..max) return null
            return TimingAdvanceDistance(raw * step, step)
        }
    }
}

data class TimingAdvanceSample(
    val timeMs: Long,
    val infoAgeMs: Long?,
    /** Full identity of the serving cell (the trust key); null when not known. */
    val cellKey: String?,
    val distance: TimingAdvanceDistance?,
    /** The user's position, only with a fresh fix. */
    val latitude: Double?,
    val longitude: Double?
)

data class TimingAdvanceVerdict(
    val mismatch: Boolean = false,
    val fired: Boolean = false,
    val nowMeters: Int = 0,
    val earlierMinMeters: Int = 0,
    val earlierMaxMeters: Int = 0,
    /**
     * The record the mismatch is measured against is long: at least
     * [TimingAdvanceHistory.SOLID_MIN_READINGS] readings at this spot spanning
     * [TimingAdvanceHistory.SOLID_MIN_SPAN_MS]. Used by the trusted-cell clone rule.
     */
    val solidHistory: Boolean = false
)

/**
 * The serving cell's timing advance against its own earlier readings at the same spot.
 *
 * A cell does not move, so from one spot the same cell reports about the same distance. A
 * reading far outside what this cell showed here before, held over several samples, fits a
 * transmitter elsewhere announcing the same identity. Also true of a network that serves one
 * cell identity from several antenna sites, which is why this is a corroborating indicator.
 */
class TimingAdvanceHistory {

    private class Reading(val timeMs: Long, val lat: Double, val lon: Double, val meters: Int)

    private val byCell = LinkedHashMap<String, ArrayDeque<Reading>>(16, 0.75f, true)
    private var lastInfoTimeMs = Long.MIN_VALUE
    private var streakCell: String? = null
    private var streakCount = 0
    private var streakStartMs = 0L
    private var reported = false
    private var verdict = TimingAdvanceVerdict()

    val current: TimingAdvanceVerdict
        @Synchronized get() = verdict.copy(fired = false)

    @Synchronized
    fun resetStreak() {
        endStreak()
        verdict = TimingAdvanceVerdict()
    }

    @Synchronized
    fun clear() {
        byCell.clear()
        lastInfoTimeMs = Long.MIN_VALUE
        resetStreak()
    }

    /**
     * Forget readings taken before [cutoffMs] (same clock as [TimingAdvanceSample.timeMs]).
     * Readings carry the user's exact position, so they must not outlive the retention period.
     */
    @Synchronized
    fun pruneOlderThan(cutoffMs: Long) {
        val iter = byCell.entries.iterator()
        while (iter.hasNext()) {
            val readings = iter.next().value
            while (readings.isNotEmpty() && readings.first().timeMs < cutoffMs) readings.removeFirst()
            if (readings.isEmpty()) iter.remove()
        }
    }

    @Synchronized
    fun onSample(s: TimingAdvanceSample): TimingAdvanceVerdict {
        val age = s.infoAgeMs
        if (age == null || age < 0 || age > NeighbourhoodRules.SAMPLE_MAX_AGE_MS) return current
        val infoTime = s.timeMs - age
        if (infoTime <= lastInfoTimeMs) return current
        lastInfoTimeMs = infoTime

        val cell = s.cellKey
        val distance = s.distance
        if (cell != streakCell) endStreak()
        if (cell == null || distance == null || s.latitude == null || s.longitude == null) {
            // No reading (idle phone) or no position: nothing to compare. A running streak
            // survives a gap in readings on the same cell, as the phone goes idle in between.
            verdict = if (streakHolds(s.timeMs)) verdict.copy(fired = false) else TimingAdvanceVerdict()
            return verdict
        }

        val readings = byCell.getOrPut(cell) {
            if (byCell.size >= MAX_CELLS) byCell.keys.firstOrNull()?.let { byCell.remove(it) }
            ArrayDeque()
        }
        val here = readings.filter { near(it, s.latitude, s.longitude) }
        val tolerance = maxOf(MISMATCH_MIN_METERS, MISMATCH_MIN_STEPS * distance.stepMeters)
        val enough = here.size >= MIN_READINGS && here.last().timeMs - here.first().timeMs >= MIN_SPAN_MS
        val low = here.minOfOrNull { it.meters } ?: 0
        val high = here.maxOfOrNull { it.meters } ?: 0
        val off = enough && (distance.meters < low - tolerance || distance.meters > high + tolerance)
        val solid = here.size >= SOLID_MIN_READINGS && here.last().timeMs - here.first().timeMs >= SOLID_MIN_SPAN_MS

        if (off) {
            if (streakCount == 0) {
                streakStartMs = s.timeMs
                streakCell = cell
            }
            streakCount++
        } else {
            endStreak()
            // Only readings that agree with the record extend it: the deviation is what is
            // being measured and must not become its own reference.
            readings.addLast(Reading(s.timeMs, s.latitude, s.longitude, distance.meters))
            while (readings.size > MAX_READINGS_PER_CELL) readings.removeFirst()
        }

        val holds = streakHolds(s.timeMs)
        val fired = holds && !reported
        if (fired) reported = true
        verdict = if (holds) {
            TimingAdvanceVerdict(true, fired, distance.meters, low, high, solidHistory = solid)
        } else TimingAdvanceVerdict()
        return verdict
    }

    private fun streakHolds(nowMs: Long): Boolean =
        streakCount >= MISMATCH_MIN_SAMPLES && nowMs - streakStartMs >= MISMATCH_MIN_DURATION_MS

    private fun endStreak() {
        streakCell = null
        streakCount = 0
        reported = false
    }

    private fun near(reading: Reading, lat: Double, lon: Double): Boolean {
        val dLat = (reading.lat - lat) * 111_320.0
        val dLon = (reading.lon - lon) * 111_320.0 * kotlin.math.cos(Math.toRadians(lat))
        return dLat * dLat + dLon * dLon <= SAME_SPOT_METERS * SAME_SPOT_METERS
    }

    companion object {
        /** Readings taken within this distance of the user count as "the same spot". */
        const val SAME_SPOT_METERS = 150.0
        /** Earlier readings needed at the spot, and the time they must span. */
        const val MIN_READINGS = 5
        const val MIN_SPAN_MS = 10 * 60_000L
        /**
         * How far outside the earlier range a reading must lie: 800 m (ten LTE steps, far
         * beyond multipath jitter of two or three steps) or three steps of the technology,
         * whichever is larger (GSM: 1.7 km).
         */
        const val MISMATCH_MIN_METERS = 800
        const val MISMATCH_MIN_STEPS = 3
        /** Consecutive deviating readings, and the time they must span. */
        const val MISMATCH_MIN_SAMPLES = 3
        const val MISMATCH_MIN_DURATION_MS = 30_000L
        /**
         * A record long enough for the trusted-cell clone rule (CellularScoring
         * .trustedCellCloneFloor): ten readings over at least an hour at this spot, i.e. the
         * phone has sat here on this cell with an active connection on several occasions.
         */
        const val SOLID_MIN_READINGS = 10
        const val SOLID_MIN_SPAN_MS = 60 * 60_000L
        const val MAX_CELLS = 300
        const val MAX_READINGS_PER_CELL = 40
    }
}

/**
 * Weights of the place-based rules in the IMSI catcher score, and how many independent
 * indicators they count as for [CellularScoring.corroborationFloor].
 *
 *  - SERVING_NEVER_SEEN, 15: same weight as a neighbour-list collapse. Ordinary causes exist
 *    (a new sector, the usual cell out of service), so alone it only reaches the timeline.
 *  - IDENTITY_REUSED, 30: the one rule here that describes something a normal network does
 *    not do at one place. Alone it is reported on top of the cell's own IMSI score: LOW for
 *    a phone on the move, MEDIUM (stored) for one standing still on the untrusted cell; the
 *    weak-rule cap below keeps it under HIGH without other findings.
 *  - ONLY_2G, 10: it can only hold some 30 s after a downgrade (the list right after a cell
 *    change is legitimately short), so it raises a follow-up report. The IMSI score of a
 *    phone that was just pushed to 2G is already MEDIUM or higher, so that report is too, and
 *    it names the place evidence; the ordinary rural fallback has no 4G/5G expectation and
 *    gets none.
 *  - timing advance mismatch, 15: weak alone (multi-site cells exist).
 *
 * SERVING_NEVER_SEEN and IDENTITY_REUSED both say "this physical cell is not what was here"
 * and count as ONE indicator together; ONLY_2G and the timing advance mismatch are separate
 * facts and count as one each. With nothing else found, the weak-rule cap of
 * DetectionConstants.Cellular.RADIO_RULES_ALONE_MAX_SCORE applies (never above MEDIUM).
 */
object NeighbourhoodScoring {
    const val SERVING_NEVER_SEEN_SCORE = 15
    const val IDENTITY_REUSED_SCORE = 30
    const val ONLY_2G_SCORE = 10
    const val TIMING_ADVANCE_MISMATCH_SCORE = 15

    fun points(neverSeen: Boolean, reused: Boolean, only2g: Boolean, taMismatch: Boolean): Int =
        (if (neverSeen) SERVING_NEVER_SEEN_SCORE else 0) +
            (if (reused) IDENTITY_REUSED_SCORE else 0) +
            (if (only2g) ONLY_2G_SCORE else 0) +
            (if (taMismatch) TIMING_ADVANCE_MISMATCH_SCORE else 0)

    fun indicators(neverSeen: Boolean, reused: Boolean, only2g: Boolean, taMismatch: Boolean): Int =
        (if (neverSeen || reused) 1 else 0) + (if (only2g) 1 else 0) + (if (taMismatch) 1 else 0)

    /**
     * Add weak-rule points to a score. With no other finding the points cannot lift the
     * result above [aloneCap]; a base score that is already higher is never lowered.
     */
    fun withWeakRules(baseScore: Int, points: Int, otherFactors: Int, aloneCap: Int): Int {
        if (points <= 0) return baseScore
        val raised = (baseScore + points).coerceIn(0, 100)
        return if (otherFactors > 0) raised else minOf(raised, maxOf(aloneCap, baseScore))
    }
}
