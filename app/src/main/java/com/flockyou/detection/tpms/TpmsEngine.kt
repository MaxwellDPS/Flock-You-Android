package com.flockyou.detection.tpms

/** Persisted state of [TpmsEngine] (written by [TpmsStateStore]). */
data class TpmsEngineState(
    val version: Int = 1,
    val records: List<TpmsSensorRecord> = emptyList(),
    val baseline: TpmsBaselineState = TpmsBaselineState()
)

/**
 * TPMS tail detection, free of Android types: the sensor log, the own-vehicle baseline and
 * the following decision in one place.
 *
 * Per sighting ([onSighting]) it answers with at most one [TpmsEvent]:
 *  - own sensors (marked or learned) are recorded and never reported;
 *  - a sensor that newly meets the own-vehicle criteria is handed back as
 *    [TpmsEvent.Learned] for the caller to store;
 *  - a foreign sensor that meets the following criteria is reported as
 *    [TpmsEvent.Following], and again only when its evidence grows;
 *  - any other foreign sensor is reported once, on its first sighting, as
 *    [TpmsEvent.Passing], which the caller folds into one aggregate row.
 *
 * Not thread safe: the caller serialises access.
 */
class TpmsEngine(private val config: TpmsConfig = TpmsConfig()) {

    private val records = LinkedHashMap<String, TpmsSensorRecord>()
    private val learner = TpmsBaselineLearner(config)

    private var manualOwn: Set<String> = emptySet()
    private var learnedOwn: Set<String> = emptySet()
    private var rejected: Set<String> = emptySet()

    /** Evidence at the last report per sensor: (places, episodes, days, level severity). */
    private val reported = HashMap<String, List<Int>>()

    val tripCount: Int get() = learner.trips
    val sensorCount: Int get() = records.size

    fun setOwnership(manual: Set<String>, learned: Set<String>, rejected: Set<String>) {
        this.manualOwn = manual
        this.learnedOwn = learned
        this.rejected = rejected
    }

    private fun isOwn(sensorId: String) = sensorId in manualOwn || sensorId in learnedOwn

    private fun baselineComplete() = (manualOwn + learnedOwn).size >= config.baselineCompleteCount

    fun ownership(sensorId: String): TpmsOwnership = when {
        sensorId in manualOwn -> TpmsOwnership.OWN_MANUAL
        sensorId in learnedOwn -> TpmsOwnership.OWN_LEARNED
        isCandidate(sensorId) -> TpmsOwnership.CANDIDATE
        else -> TpmsOwnership.FOREIGN
    }

    /**
     * Benefit of the doubt: heard at a trip start during the first trips, with the user's own
     * sensors still unknown, and not rejected by the user.
     */
    private fun isCandidate(sensorId: String) =
        sensorId !in rejected && !baselineComplete() &&
            learner.trips <= config.candidateGraceTrips && learner.isCandidate(sensorId)

    /** Feed position fixes between sightings so trip starts are noticed. */
    fun onLocation(timestamp: Long, latitude: Double, longitude: Double) {
        learner.onLocation(timestamp, latitude, longitude)
    }

    fun onSighting(s: TpmsSighting): TpmsEvent? {
        if (s.latitude != null && s.longitude != null) learner.onLocation(s.timestamp, s.latitude, s.longitude)
        learner.onSighting(s.sensorId, s.timestamp)

        val isNew = s.sensorId !in records
        val record = TpmsFollowingScorer.record(records[s.sensorId], s, config)
        records[s.sensorId] = record
        if (isNew) prune(s.timestamp)

        if (isOwn(s.sensorId)) return null

        val learnable = learner.proposals(
            known = manualOwn + learnedOwn,
            rejected = rejected,
            slots = if (learner.trips <= config.autoLearnTrips) config.maxAutoLearned - learnedOwn.size else 0
        )
        if (learnable.isNotEmpty()) {
            // Treated as own from now on; the caller persists it and calls setOwnership()
            learnedOwn = learnedOwn + learnable
            learnable.forEach { reported.remove(it) }
            return TpmsEvent.Learned(learnable)
        }

        val assessment = TpmsFollowingScorer.assess(record, config, isCandidate(s.sensorId))
        if (assessment.isFollowing) {
            val evidence = listOf(
                assessment.distinctLocations, assessment.episodes, assessment.days,
                assessment.threatLevel.severity
            )
            if (reported[s.sensorId] == evidence) return null
            reported[s.sensorId] = evidence
            return TpmsEvent.Following(record, assessment)
        }
        return if (isNew) TpmsEvent.Passing(record) else null
    }

    /** Current assessment of a sensor, e.g. after the user changed its ownership. */
    fun assess(sensorId: String): TpmsFollowingAssessment? =
        records[sensorId]?.let { TpmsFollowingScorer.assess(it, config, isCandidate(sensorId)) }

    /** Sensors for the UI: own first, then by evidence, then most recent. */
    fun snapshot(): List<TpmsSensorView> = records.values
        .map { TpmsSensorView(it, ownership(it.sensorId), TpmsFollowingScorer.assess(it, config, isCandidate(it.sensorId))) }
        .sortedWith(
            compareByDescending<TpmsSensorView> { it.ownership == TpmsOwnership.OWN_MANUAL || it.ownership == TpmsOwnership.OWN_LEARNED }
                .thenByDescending { it.assessment.score }
                .thenByDescending { it.record.lastSeen }
        )

    /** Forget one sensor's history (not its ownership, which the caller holds). */
    fun forget(sensorId: String) {
        records.remove(sensorId)
        reported.remove(sensorId)
        learner.forget(sensorId)
    }

    fun clear() {
        records.clear()
        reported.clear()
        learner.clear()
    }

    /** Drop expired sensors, and the least recently seen foreign ones beyond the cap. */
    fun prune(now: Long) {
        val cutoff = now - config.retentionMs
        records.values.filter { it.lastSeen < cutoff && !isOwn(it.sensorId) }
            .forEach { forgetRecord(it.sensorId) }
        if (records.size > config.maxSensors) {
            records.values.filter { !isOwn(it.sensorId) }
                .sortedBy { it.lastSeen }
                .take(records.size - config.maxSensors)
                .forEach { forgetRecord(it.sensorId) }
        }
    }

    private fun forgetRecord(sensorId: String) {
        records.remove(sensorId)
        reported.remove(sensorId)
    }

    fun exportState(): TpmsEngineState = TpmsEngineState(
        records = records.values.toList(),
        baseline = learner.exportState()
    )

    fun importState(state: TpmsEngineState) {
        records.clear()
        reported.clear()
        state.records.forEach { records[it.sensorId] = it }
        learner.importState(state.baseline)
    }
}
