package com.flockyou.data.repository

import com.flockyou.scanner.probes.execution.ProbeLiveIdentity
import com.flockyou.scanner.probes.execution.ProbeObservation
import com.flockyou.scanner.probes.execution.ProbeObservationAcceptance
import com.flockyou.scanner.probes.execution.ProbeObservationKind
import com.flockyou.scanner.probes.execution.ProbeOperatorEffect
import com.flockyou.scanner.probes.execution.ProbeRun
import com.flockyou.scanner.probes.execution.ProbeRunLifecycle
import com.flockyou.scanner.probes.execution.ProbeRunSnapshot
import com.flockyou.scanner.probes.execution.ProbeRunStorage
import com.flockyou.scanner.probes.execution.ProbeRunStore
import com.flockyou.scanner.probes.execution.ProbeTerminal
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Process-local memory, not a pretend cross-process singleton. It mirrors durable rows in the
 * owning repository process and is the sole store for memory-only runs. All check-and-update
 * operations hold one mutex, matching the repository's SQLite transaction semantics.
 */
class SessionProbeRunStore : ProbeRunStore {
    private val mutex = Mutex()
    private val state = MutableStateFlow(linkedMapOf<String, ProbeRunSnapshot>())
    private val durableIds = mutableSetOf<String>()

    override suspend fun createPending(run: ProbeRun, storage: ProbeRunStorage): ProbeRun {
        require(run.lifecycle == ProbeRunLifecycle.PENDING) { "New run must be PENDING" }
        mutex.withLock {
            require(state.value[run.id] == null) { "Run UUID already exists" }
            putLocked(ProbeRunSnapshot(run, emptyList()))
            if (storage == ProbeRunStorage.DURABLE_REQUIRED) durableIds += run.id
        }
        return run
    }

    override fun observeHistory(limit: Int): Flow<List<ProbeRun>> {
        require(limit >= 0) { "History limit must be nonnegative" }
        return state.map { rows ->
            rows.values.map { it.run }.sortedWith(compareByDescending<ProbeRun> { it.createdAtMs }.thenByDescending { it.id })
                .take(limit)
        }
    }

    override fun observeRun(runId: String): Flow<ProbeRunSnapshot?> = state.map { it[runId] }

    override suspend fun getRunSnapshot(runId: String): ProbeRunSnapshot? = mutex.withLock { state.value[runId] }

    /**
     * Adds a Room row to this process without overwriting a newer local mirror. [force] is for a
     * row just committed by this process: it replaces the mirror whatever the timestamps say.
     */
    internal suspend fun adoptDurable(snapshot: ProbeRunSnapshot, force: Boolean = false) = mutex.withLock {
        val existing = state.value[snapshot.run.id]
        if (existing == null) {
            putLocked(snapshot)
            durableIds += snapshot.run.id
        } else if (force || snapshot.run.updatedAtMs > existing.run.updatedAtMs) {
            putLocked(snapshot)
            durableIds += snapshot.run.id
        }
    }

    override suspend fun markWriteAccepted(runId: String, expected: ProbeLiveIdentity, atMs: Long) {
        mutate(runId, expected, includeTerminal = true) { run ->
            if (run.writeAcceptedAtMs == null) run.copy(
                writeAcceptedAtMs = atMs,
                lifecycle = if (run.lifecycle == ProbeRunLifecycle.PENDING) ProbeRunLifecycle.SENT else run.lifecycle,
                updatedAtMs = atMs
            ) else run
        }
    }

    override suspend fun markWorkerAccepted(runId: String, expected: ProbeLiveIdentity, atMs: Long) {
        mutate(runId, expected, includeTerminal = true) { run ->
            if (run.workerAcceptedAtMs == null) run.copy(workerAcceptedAtMs = atMs, updatedAtMs = atMs) else run
        }
    }

    override suspend fun markTransmitted(runId: String, expected: ProbeLiveIdentity, atMs: Long) {
        mutate(runId, expected, includeTerminal = true) { run ->
            if (run.transmittedAtMs == null) run.copy(transmittedAtMs = atMs, updatedAtMs = atMs) else run
        }
    }

    override suspend fun markCompletionAck(runId: String, expected: ProbeLiveIdentity, atMs: Long) {
        mutate(runId, expected, includeTerminal = true) { run ->
            if (run.completionAckAtMs == null) run.copy(completionAckAtMs = atMs, updatedAtMs = atMs) else run
        }
    }

    override suspend fun markListening(runId: String, expected: ProbeLiveIdentity, atMs: Long) {
        mutate(runId, expected, includeTerminal = true) { run ->
            run.copy(
                lifecycle = if (run.isTerminal) run.lifecycle else ProbeRunLifecycle.LISTENING,
                updatedAtMs = atMs
            )
        }
    }

    override suspend fun requestCancellation(runId: String, expected: ProbeLiveIdentity, atMs: Long): Boolean =
        mutate(runId, expected) { run ->
            if (run.cancelRequestedAtMs == null) run.copy(cancelRequestedAtMs = atMs, updatedAtMs = atMs) else run
        }

    override suspend fun finish(
        runId: String,
        expected: ProbeLiveIdentity,
        terminal: ProbeTerminal,
        atMs: Long
    ): Boolean = mutate(runId, expected) { run ->
        run.copy(
            lifecycle = terminal.lifecycle,
            updatedAtMs = atMs,
            endedAtMs = atMs,
            terminalErrorCode = terminal.errorCode,
            terminalDetail = terminal.detail
        )
    }

    override suspend fun appendObservation(
        runId: String,
        expected: ProbeLiveIdentity,
        observation: ProbeObservation
    ): ProbeObservationAcceptance = mutex.withLock {
        val current = state.value[runId] ?: return@withLock ProbeObservationAcceptance.STALE
        if (observation.runId != runId || !current.run.matches(expected) || current.run.isTerminal) {
            return@withLock ProbeObservationAcceptance.STALE
        }
        val existing = current.observations.firstOrNull { it.dedupeKey == observation.dedupeKey }
        if (existing != null) {
            putLocked(current.copy(run = current.run.copy(
                observationsDropped = true,
                updatedAtMs = observation.receivedAtMs
            )))
            return@withLock ProbeObservationAcceptance.DUPLICATE
        }
        val fits = ProbeRun.automatedObservationFits(
            current.observations.size, current.run.observationPayloadBytes, observation.payloadBytes
        )
        val effectAt = if (fits && observation.substantiveEffect && current.run.effectObservedAtMs == null) {
            observation.receivedAtMs
        } else current.run.effectObservedAtMs
        val updatedRun = current.run.copy(
            updatedAtMs = observation.receivedAtMs,
            effectObservedAtMs = effectAt,
            observationCount = if (fits) current.run.observationCount + 1 else current.run.observationCount,
            observationPayloadBytes = if (fits) current.run.observationPayloadBytes + observation.payloadBytes
            else current.run.observationPayloadBytes,
            observationsDropped = current.run.observationsDropped || !fits
        )
        putLocked(current.copy(
            run = updatedRun,
            observations = if (fits) current.observations + observation else current.observations
        ))
        if (fits) ProbeObservationAcceptance.ACCEPTED else ProbeObservationAcceptance.DROPPED
    }

    override suspend fun confirmOperatorEffect(
        runId: String,
        effect: ProbeOperatorEffect,
        redactedNote: String?,
        observation: ProbeObservation?,
        atMs: Long
    ): Boolean {
        requireUtf8Size(redactedNote, 512, "operator note")
        if (observation != null) require(observation.runId == runId) { "Operator observation belongs to another run" }
        return mutex.withLock {
            val current = state.value[runId] ?: return@withLock false
            val firstConfirmation = current.run.operatorConfirmedAtMs == null && effect != ProbeOperatorEffect.UNSET
            val operatorEffectAt = if (effect == ProbeOperatorEffect.CONFIRMED && current.run.effectObservedAtMs == null) {
                atMs
            } else current.run.effectObservedAtMs
            var nextRun = current.run.copy(
                operatorEffect = effect,
                operatorConfirmedAtMs = if (firstConfirmation) atMs else current.run.operatorConfirmedAtMs,
                effectObservedAtMs = operatorEffectAt,
                updatedAtMs = atMs
            )
            var nextObservations = current.observations
            if (observation != null) {
                if (nextObservations.any { it.dedupeKey == observation.dedupeKey }) {
                    nextRun = nextRun.copy(observationsDropped = true)
                } else {
                    // Never crowded out by automated evidence; at the bound, the oldest earlier
                    // operator note makes way for the current verdict's note.
                    val evicted = ProbeRun.operatorObservationEvictions(
                        nextObservations, observation.payloadBytes,
                        { it.kind == ProbeObservationKind.OPERATOR_EFFECT }, { it.payloadBytes }
                    )
                    if (evicted != null) {
                        nextObservations = nextObservations - evicted.toSet() + observation
                        nextRun = nextRun.copy(
                            observationCount = nextObservations.size,
                            observationPayloadBytes = nextObservations.sumOf { it.payloadBytes },
                            observationsDropped = nextRun.observationsDropped || evicted.isNotEmpty()
                        )
                    } else nextRun = nextRun.copy(observationsDropped = true)
                }
            }
            putLocked(current.copy(run = nextRun, observations = nextObservations))
            return@withLock true
        }
    }

    override suspend fun recoverInterrupted(ownerKey: String, atMs: Long): List<ProbeRun> = mutex.withLock {
        val recovered = mutableListOf<ProbeRun>()
        state.value.values.filter { it.run.ownerKey == ownerKey && !it.run.isTerminal }.forEach { current ->
            val run = current.run.copy(
                lifecycle = ProbeRunLifecycle.INTERRUPTED,
                updatedAtMs = atMs,
                endedAtMs = atMs,
                terminalDetail = RECOVERY_DETAIL
            )
            putLocked(current.copy(run = run))
            recovered += run
        }
        recovered
    }

    override suspend fun deleteOlderThan(cutoffMs: Long) {
        mutex.withLock {
            state.value = LinkedHashMap(state.value.filterValues { it.run.createdAtMs >= cutoffMs })
            durableIds.removeAll { id -> state.value[id] == null }
        }
    }

    override suspend fun purgeDurable() {
        mutex.withLock {
            state.value = LinkedHashMap(state.value.filterKeys { it !in durableIds })
            durableIds.clear()
        }
    }

    /** Clears memory-only entries; durable mirrors continue to reflect their Room rows. */
    override suspend fun clearSession() {
        mutex.withLock {
            state.value = LinkedHashMap(state.value.filterKeys { it in durableIds })
        }
    }

    override suspend fun wipeSessionAndDurable() {
        mutex.withLock {
            state.value = linkedMapOf()
            durableIds.clear()
        }
    }

    private suspend fun mutate(
        runId: String,
        expected: ProbeLiveIdentity,
        includeTerminal: Boolean = false,
        change: (ProbeRun) -> ProbeRun
    ): Boolean = mutex.withLock {
        val current = state.value[runId] ?: return@withLock false
        if (!current.run.matches(expected) || (!includeTerminal && current.run.isTerminal)) return@withLock false
        putLocked(current.copy(run = change(current.run)))
        true
    }

    private fun putLocked(snapshot: ProbeRunSnapshot) {
        val rows = LinkedHashMap(state.value)
        rows[snapshot.run.id] = snapshot
        // Active runs are never capacity-evicted. If there are >256 active runs, all are retained.
        while (rows.size > MAX_SESSION_RUNS) {
            val oldestTerminal = rows.values.filter { it.run.isTerminal }
                .minWithOrNull(compareBy<ProbeRunSnapshot> { it.run.createdAtMs }.thenBy { it.run.id })
                ?: break
            rows.remove(oldestTerminal.run.id)
            durableIds.remove(oldestTerminal.run.id)
        }
        state.value = rows
    }

    private fun ProbeRun.matches(expected: ProbeLiveIdentity): Boolean =
        id == expected.runId &&
            (expected.transportGeneration == null || transportGeneration == expected.transportGeneration) &&
            (expected.wireOperationId == null || wireOperationId == expected.wireOperationId) &&
            (expected.schemaVersion == null || schemaVersion == expected.schemaVersion)

    companion object {
        const val MAX_SESSION_RUNS = 256
        const val RECOVERY_DETAIL = "Recovered with unknown final peer state; no automatic retransmission"

        private fun requireUtf8Size(value: String?, max: Int, field: String) {
            require(value == null || value.toByteArray(Charsets.UTF_8).size <= max) { "$field is too large" }
        }
    }
}
