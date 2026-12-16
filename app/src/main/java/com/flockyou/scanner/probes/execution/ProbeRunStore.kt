package com.flockyou.scanner.probes.execution

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Repository contract shared by Room/session implementations in UI and :scanning processes. */
interface ProbeRunStore {
    suspend fun createPending(run: ProbeRun, storage: ProbeRunStorage): ProbeRun
    fun observeHistory(limit: Int): Flow<List<ProbeRun>>
    fun observeRun(runId: String): Flow<ProbeRunSnapshot?>
    suspend fun getRunSnapshot(runId: String): ProbeRunSnapshot?

    suspend fun markWriteAccepted(runId: String, expected: ProbeLiveIdentity, atMs: Long)
    suspend fun markWorkerAccepted(runId: String, expected: ProbeLiveIdentity, atMs: Long)
    suspend fun markTransmitted(runId: String, expected: ProbeLiveIdentity, atMs: Long)
    suspend fun markCompletionAck(runId: String, expected: ProbeLiveIdentity, atMs: Long)
    suspend fun markListening(runId: String, expected: ProbeLiveIdentity, atMs: Long)
    suspend fun requestCancellation(runId: String, expected: ProbeLiveIdentity, atMs: Long): Boolean
    suspend fun finish(
        runId: String,
        expected: ProbeLiveIdentity,
        terminal: ProbeTerminal,
        atMs: Long
    ): Boolean

    suspend fun appendObservation(
        runId: String,
        expected: ProbeLiveIdentity,
        observation: ProbeObservation
    ): ProbeObservationAcceptance

    suspend fun confirmOperatorEffect(
        runId: String,
        effect: ProbeOperatorEffect,
        redactedNote: String?,
        observation: ProbeObservation?,
        atMs: Long
    ): Boolean

    /** Nonterminal rows for this owner only. Recovery never resends or reconstructs wire state. */
    suspend fun recoverInterrupted(ownerKey: String, atMs: Long): List<ProbeRun>
    suspend fun deleteOlderThan(cutoffMs: Long)
    suspend fun purgeDurable()
    suspend fun clearSession()
    suspend fun wipeSessionAndDurable()
}

enum class ProbeObservationAcceptance {
    ACCEPTED,
    DUPLICATE,
    DROPPED,
    STALE
}

/**
 * Process-local store/reference fake. A durable repository composes this with Room and applies the
 * same identity/first-terminal/bounds rules in its SQLite transaction; it is not cross-process IPC.
 */
class InMemoryProbeRunStore : ProbeRunStore {
    private val mutex = Mutex()
    private val state = MutableStateFlow(LinkedHashMap<String, ProbeRunSnapshot>())
    private val durableIds = mutableSetOf<String>()

    /** Test/privacy hook: after purge, a formerly durable run stays memory-only and is not reinserted. */
    suspend fun currentSnapshot(runId: String): ProbeRunSnapshot? = mutex.withLock { state.value[runId] }

    override suspend fun createPending(run: ProbeRun, storage: ProbeRunStorage): ProbeRun {
        require(run.lifecycle == ProbeRunLifecycle.PENDING) { "New run must be PENDING" }
        mutex.withLock {
            require(state.value[run.id] == null) { "Run UUID already exists" }
            state.update { it.copy(linkedMapOf(run.id to ProbeRunSnapshot(run, emptyList()))) }
            if (storage == ProbeRunStorage.DURABLE_REQUIRED) durableIds += run.id
        }
        return run
    }

    override fun observeHistory(limit: Int): Flow<List<ProbeRun>> {
        require(limit >= 0) { "History limit must be nonnegative" }
        return state.map { rows ->
            rows.values.asSequence().map { it.run }.sortedByDescending { it.createdAtMs }
                .take(limit).toList()
        }
    }

    override fun observeRun(runId: String): Flow<ProbeRunSnapshot?> = state.map { it[runId] }

    override suspend fun getRunSnapshot(runId: String): ProbeRunSnapshot? = mutex.withLock { state.value[runId] }

    override suspend fun markWriteAccepted(runId: String, expected: ProbeLiveIdentity, atMs: Long) {
        mutate(runId, expected) { run ->
            val updated = if (run.writeAcceptedAtMs == null) run.copy(
                writeAcceptedAtMs = atMs,
                lifecycle = if (run.lifecycle == ProbeRunLifecycle.PENDING) ProbeRunLifecycle.SENT else run.lifecycle,
                updatedAtMs = atMs
            ) else run
            updated
        }
        Unit
    }

    override suspend fun markWorkerAccepted(runId: String, expected: ProbeLiveIdentity, atMs: Long) {
        mutate(runId, expected) { run ->
            if (run.workerAcceptedAtMs == null) run.copy(workerAcceptedAtMs = atMs, updatedAtMs = atMs) else run
        }
        Unit
    }

    override suspend fun markTransmitted(runId: String, expected: ProbeLiveIdentity, atMs: Long) {
        mutate(runId, expected) { run ->
            if (run.transmittedAtMs == null) run.copy(transmittedAtMs = atMs, updatedAtMs = atMs) else run
        }
        Unit
    }

    override suspend fun markCompletionAck(runId: String, expected: ProbeLiveIdentity, atMs: Long) {
        mutate(runId, expected) { run ->
            if (run.completionAckAtMs == null) run.copy(completionAckAtMs = atMs, updatedAtMs = atMs) else run
        }
        Unit
    }

    override suspend fun markListening(runId: String, expected: ProbeLiveIdentity, atMs: Long) {
        mutate(runId, expected) { run ->
            if (run.lifecycle != ProbeRunLifecycle.LISTENING) run.copy(
                lifecycle = ProbeRunLifecycle.LISTENING, updatedAtMs = atMs
            ) else run
        }
        Unit
    }

    override suspend fun requestCancellation(runId: String, expected: ProbeLiveIdentity, atMs: Long): Boolean =
        mutate(runId, expected, includeTerminal = false) { run ->
            if (run.cancelRequestedAtMs == null) run.copy(cancelRequestedAtMs = atMs, updatedAtMs = atMs) else run
        }

    override suspend fun finish(
        runId: String,
        expected: ProbeLiveIdentity,
        terminal: ProbeTerminal,
        atMs: Long
    ): Boolean = mutate(runId, expected, includeTerminal = false) { run ->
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
        if (!current.run.matches(expected) || current.run.isTerminal) return@withLock ProbeObservationAcceptance.STALE
        if (observation.runId != runId) return@withLock ProbeObservationAcceptance.STALE
        if (current.observations.any { it.dedupeKey == observation.dedupeKey }) {
            replace(current.copy(run = current.run.copy(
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
            observationsDropped = if (!fits) true else current.run.observationsDropped
        )
        replace(current.copy(run = updatedRun, observations = if (fits) current.observations + observation else current.observations))
        return@withLock if (fits) ProbeObservationAcceptance.ACCEPTED else ProbeObservationAcceptance.DROPPED
    }

    override suspend fun confirmOperatorEffect(
        runId: String,
        effect: ProbeOperatorEffect,
        redactedNote: String?,
        observation: ProbeObservation?,
        atMs: Long
    ): Boolean {
        requireUtf8BytesAtMost(redactedNote, 512, "operator note")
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
            if (observation != null && observation.runId == runId) {
                if (nextObservations.none { it.dedupeKey == observation.dedupeKey }) {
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
            replace(current.copy(run = nextRun, observations = nextObservations))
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
                terminalDetail = "Recovered with unknown final peer state; no automatic retransmission"
            )
            replace(current.copy(run = run))
            recovered += run
        }
        recovered
    }

    override suspend fun deleteOlderThan(cutoffMs: Long) {
        mutex.withLock {
            state.update { rows -> LinkedHashMap(rows.filterValues { it.run.createdAtMs >= cutoffMs }) }
            durableIds.removeAll { id -> state.value[id] == null }
        }
    }

    override suspend fun purgeDurable() {
        mutex.withLock {
            val remaining = state.value.filterKeys { it !in durableIds }
            state.value = LinkedHashMap(remaining)
            durableIds.clear()
        }
    }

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
        replace(current.copy(run = change(current.run)))
        true
    }

    private fun replace(snapshot: ProbeRunSnapshot) {
        state.update { it.copy(mutableMapOf(snapshot.run.id to snapshot)) }
    }

    private fun ProbeRun.matches(expected: ProbeLiveIdentity): Boolean =
        id == expected.runId &&
            (expected.transportGeneration == null || transportGeneration == expected.transportGeneration) &&
            (expected.wireOperationId == null || wireOperationId == expected.wireOperationId) &&
            (expected.schemaVersion == null || schemaVersion == expected.schemaVersion)

    private fun LinkedHashMap<String, ProbeRunSnapshot>.copy(
        additions: Map<String, ProbeRunSnapshot>
    ): LinkedHashMap<String, ProbeRunSnapshot> = LinkedHashMap(this).apply { putAll(additions) }
}
