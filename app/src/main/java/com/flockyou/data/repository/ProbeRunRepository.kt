package com.flockyou.data.repository

import androidx.room.withTransaction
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
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Injectable transaction seam; the production runner uses the same Room multi-process instance. */
interface ProbeRunTransactionRunner {
    suspend fun <T> run(block: suspend () -> T): T
}

class RoomProbeRunTransactionRunner(private val database: FlockYouDatabase) : ProbeRunTransactionRunner {
    override suspend fun <T> run(block: suspend () -> T): T = database.withTransaction { block() }
}

/**
 * Room plus process-local session implementation of the run contract. A required durable insert is
 * completed before this method returns, allowing the coordinator to enforce pending-before-write.
 */
class ProbeRunRepository @Inject constructor(
    private val runDao: ProbeRunDao,
    private val observationDao: ProbeObservationDao,
    private val session: SessionProbeRunStore,
    database: FlockYouDatabase,
    private val transactions: ProbeRunTransactionRunner = RoomProbeRunTransactionRunner(database)
) : ProbeRunStore {
    private val mutationMutex = Mutex()
    private val _persistenceWarnings = MutableStateFlow<Map<String, String>>(emptyMap())

    /** Later write failures leave the live mirror available and expose a non-sensitive warning. */
    val persistenceWarnings: StateFlow<Map<String, String>> = _persistenceWarnings.asStateFlow()

    override suspend fun createPending(run: ProbeRun, storage: ProbeRunStorage): ProbeRun =
        mutationMutex.withLock {
            require(run.lifecycle == ProbeRunLifecycle.PENDING) { "New run must be PENDING" }
            // Detect a local UUID collision before writing Room as well. The durable insert itself is
            // deliberately allowed to throw: audit-required execution must not silently downgrade.
            if (storage == ProbeRunStorage.DURABLE_REQUIRED) {
                require(session.getRunSnapshot(run.id) == null) { "Run UUID already exists" }
                runDao.insertPending(run.toEntity())
            }
            session.createPending(run, storage)
        }

    override fun observeHistory(limit: Int): Flow<List<ProbeRun>> {
        require(limit >= 0) { "History limit must be nonnegative" }
        return combine(
            runDao.observeHistory().catch { emit(emptyList()) },
            session.observeHistory(Int.MAX_VALUE)
        ) { durable, memory ->
            val merged = durable.map { it.toDomain() }.associateBy { it.id }.toMutableMap()
            memory.forEach { candidate ->
                val stored = merged[candidate.id]
                if (stored == null || candidate.updatedAtMs > stored.updatedAtMs) merged[candidate.id] = candidate
            }
            merged.values.sortedWith(compareByDescending<ProbeRun> { it.createdAtMs }.thenByDescending { it.id })
                .take(limit)
        }
    }

    override fun observeRun(runId: String): Flow<ProbeRunSnapshot?> = combine(
        runDao.observeRun(runId).catch { emit(null) },
        observationDao.observeForRun(runId).catch { emit(emptyList()) },
        session.observeRun(runId)
    ) { entity, observations, memory ->
        mergeSnapshots(entity?.toDomain(), observations.map { it.toDomain() }, memory)
    }

    override suspend fun getRunSnapshot(runId: String): ProbeRunSnapshot? {
        val durable = try {
            transactions.run {
                runDao.getRun(runId)?.let { entity ->
                    ProbeRunSnapshot(entity.toDomain(), observationDao.getForRun(runId).map { it.toDomain() })
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            warn(runId, error)
            null
        }
        return mergeSnapshots(durable?.run, durable?.observations.orEmpty(), session.getRunSnapshot(runId))
    }

    override suspend fun markWriteAccepted(runId: String, expected: ProbeLiveIdentity, atMs: Long) =
        milestone(runId, expected, atMs, { id, identity, at -> runDao.markWriteAccepted(
            id, identity.transportGeneration, identity.wireOperationId, identity.schemaVersion, at
        ) }) { id, identity, at -> session.markWriteAccepted(id, identity, at) }

    override suspend fun markWorkerAccepted(runId: String, expected: ProbeLiveIdentity, atMs: Long) =
        milestone(runId, expected, atMs, { id, identity, at -> runDao.markWorkerAccepted(
            id, identity.transportGeneration, identity.wireOperationId, identity.schemaVersion, at
        ) }) { id, identity, at -> session.markWorkerAccepted(id, identity, at) }

    override suspend fun markTransmitted(runId: String, expected: ProbeLiveIdentity, atMs: Long) =
        milestone(runId, expected, atMs, { id, identity, at -> runDao.markTransmitted(
            id, identity.transportGeneration, identity.wireOperationId, identity.schemaVersion, at
        ) }) { id, identity, at -> session.markTransmitted(id, identity, at) }

    override suspend fun markCompletionAck(runId: String, expected: ProbeLiveIdentity, atMs: Long) =
        milestone(runId, expected, atMs, { id, identity, at -> runDao.markCompletionAck(
            id, identity.transportGeneration, identity.wireOperationId, identity.schemaVersion, at
        ) }) { id, identity, at -> session.markCompletionAck(id, identity, at) }

    override suspend fun markListening(runId: String, expected: ProbeLiveIdentity, atMs: Long) =
        milestone(runId, expected, atMs, { id, identity, at -> runDao.markListening(
            id, identity.transportGeneration, identity.wireOperationId, identity.schemaVersion, at
        ) }) { id, identity, at -> session.markListening(id, identity, at) }

    override suspend fun requestCancellation(runId: String, expected: ProbeLiveIdentity, atMs: Long): Boolean =
        mutationMutex.withLock {
            mutate(runId, expected,
                durable = {
                    runDao.markCancelRequested(
                        runId, expected.transportGeneration, expected.wireOperationId, expected.schemaVersion, atMs
                    ) > 0
                },
                memory = { session.requestCancellation(runId, expected, atMs) }
            )
        }

    override suspend fun finish(
        runId: String,
        expected: ProbeLiveIdentity,
        terminal: ProbeTerminal,
        atMs: Long
    ): Boolean = mutationMutex.withLock {
        mutate(runId, expected,
            durable = {
                runDao.finish(
                    runId, expected.transportGeneration, expected.wireOperationId, expected.schemaVersion,
                    terminal.lifecycle.name, terminal.errorCode, terminal.detail, atMs
                ) > 0
            },
            memory = { session.finish(runId, expected, terminal, atMs) }
        )
    }

    override suspend fun appendObservation(
        runId: String,
        expected: ProbeLiveIdentity,
        observation: ProbeObservation
    ): ProbeObservationAcceptance = mutationMutex.withLock {
        mutate(runId, expected,
            durable = { appendObservationInTransaction(runId, expected, observation) },
            memory = { session.appendObservation(runId, expected, observation) }
        )
    }

    override suspend fun confirmOperatorEffect(
        runId: String,
        effect: ProbeOperatorEffect,
        redactedNote: String?,
        observation: ProbeObservation?,
        atMs: Long
    ): Boolean {
        require(redactedNote == null || redactedNote.toByteArray(Charsets.UTF_8).size <= 512) {
            "Operator note exceeds 512 UTF-8 bytes"
        }
        return mutationMutex.withLock {
            // Operator actions intentionally address only the local UUID and remain valid after terminal.
            mutate(runId, null,
                durable = { confirmOperatorInTransaction(runId, effect, observation, atMs) },
                memory = { session.confirmOperatorEffect(runId, effect, redactedNote, observation, atMs) }
            )
        }
    }

    override suspend fun recoverInterrupted(ownerKey: String, atMs: Long): List<ProbeRun> = mutationMutex.withLock {
        val durable = try {
            transactions.run {
                val active = runDao.getNonterminalRunsForOwner(ownerKey)
                active.forEach { entity ->
                    session.adoptDurable(ProbeRunSnapshot(
                        entity.toDomain(), observationDao.getForRun(entity.id).map { it.toDomain() }
                    ))
                }
                runDao.recoverInterrupted(ownerKey, atMs, SessionProbeRunStore.RECOVERY_DETAIL)
                active.map { entity ->
                    entity.toDomain().copy(
                        lifecycle = ProbeRunLifecycle.INTERRUPTED,
                        endedAtMs = atMs,
                        updatedAtMs = atMs,
                        terminalDetail = SessionProbeRunStore.RECOVERY_DETAIL
                    )
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            activeWarningRuns(ownerKey).forEach { warn(it, error) }
            emptyList()
        }
        val memory = session.recoverInterrupted(ownerKey, atMs)
        (durable + memory).distinctBy { it.id }
    }

    override suspend fun deleteOlderThan(cutoffMs: Long) = mutationMutex.withLock {
        runDao.deleteOlderThan(cutoffMs)
        session.deleteOlderThan(cutoffMs)
    }

    override suspend fun purgeDurable() = mutationMutex.withLock {
        runDao.deleteAll()
        session.purgeDurable()
        _persistenceWarnings.value = emptyMap()
    }

    override suspend fun clearSession() = mutationMutex.withLock { session.clearSession() }

    override suspend fun wipeSessionAndDurable() = mutationMutex.withLock {
        try {
            runDao.deleteAll()
        } finally {
            // Nuke/quick wipe must still fence this live process when Room itself has failed.
            session.wipeSessionAndDurable()
            _persistenceWarnings.value = emptyMap()
        }
        Unit
    }

    private suspend fun milestone(
        runId: String,
        expected: ProbeLiveIdentity,
        atMs: Long,
        durable: suspend (String, ProbeLiveIdentity, Long) -> Int,
        memory: suspend (String, ProbeLiveIdentity, Long) -> Unit
    ) = mutationMutex.withLock {
        mutate(runId, expected,
            durable = { durable(runId, expected, atMs); true },
            memory = { memory(runId, expected, atMs); true }
        )
        Unit
    }

    /** Applies exactly one durable/memory route; a deleted durable row is never reinserted. */
    private suspend fun <T> mutate(
        runId: String,
        expected: ProbeLiveIdentity?,
        durable: suspend () -> T,
        memory: suspend () -> T
    ): T {
        val existing = try {
            transactions.run {
                val entity = runDao.getRun(runId) ?: return@run null
                ProbeRunSnapshot(entity.toDomain(), observationDao.getForRun(runId).map { it.toDomain() })
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            warn(runId, error)
            null
        }
        if (existing == null) return memory()
        // A warning means an earlier durable write failed and the mirror holds progress Room lacks.
        val mirrorAhead = runId in _persistenceWarnings.value
        session.adoptDurable(existing)
        return try {
            val result = transactions.run { durable() }
            // Reconcile from the committed row even when a conditional update matched zero rows.
            // Another process may already have won the terminal/milestone race.
            val committed = transactions.run {
                runDao.getRun(runId)?.let { entity ->
                    ProbeRunSnapshot(entity.toDomain(), observationDao.getForRun(runId).map { it.toDomain() })
                }
            }
            // Timestamps are wall-clock and not monotonic (an observation can carry an older
            // receivedAtMs than the last milestone), so the committed row replaces the mirror
            // outright unless the mirror is known to be ahead of Room.
            if (committed != null) session.adoptDurable(committed, force = !mirrorAhead) else memory()
            clearWarning(runId)
            result
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            warn(runId, error)
            // A failed later write must preserve live progress, without rewriting past milestones.
            memory()
        }
    }

    private suspend fun appendObservationInTransaction(
        runId: String,
        expected: ProbeLiveIdentity,
        observation: ProbeObservation
    ): ProbeObservationAcceptance {
        val entity = runDao.getRun(runId) ?: return ProbeObservationAcceptance.STALE
        val run = entity.toDomain()
        if (observation.runId != runId || !run.matches(expected) || run.isTerminal) {
            return ProbeObservationAcceptance.STALE
        }
        val current = observationDao.getForRun(runId)
        val duplicate = current.any { it.dedupeKey == observation.dedupeKey || it.id == observation.id }
        val fits = !duplicate && ProbeRun.automatedObservationFits(
            current.size, current.sumOf { it.payloadBytes }, observation.payloadBytes
        )
        var inserted = false
        if (fits) inserted = observationDao.insertIfAbsent(observation.toEntity()) >= 0
        val accepted = fits && inserted
        val isDuplicate = duplicate || fits && !inserted
        val effectAt = if (accepted && observation.substantiveEffect && run.effectObservedAtMs == null) {
            observation.receivedAtMs
        } else run.effectObservedAtMs
        runDao.updateObservationAccounting(
            runId = runId,
            count = if (accepted) current.size + 1 else current.size,
            payloadBytes = if (accepted) current.sumOf { it.payloadBytes } + observation.payloadBytes
            else current.sumOf { it.payloadBytes },
            dropped = run.observationsDropped || !accepted,
            effectObservedAtMs = effectAt,
            updatedAtMs = observation.receivedAtMs
        )
        return when {
            accepted -> ProbeObservationAcceptance.ACCEPTED
            isDuplicate -> ProbeObservationAcceptance.DUPLICATE
            else -> ProbeObservationAcceptance.DROPPED
        }
    }

    private suspend fun confirmOperatorInTransaction(
        runId: String,
        effect: ProbeOperatorEffect,
        observation: ProbeObservation?,
        atMs: Long
    ): Boolean {
        if (observation != null) require(observation.runId == runId) { "Operator observation belongs to another run" }
        runDao.getRun(runId) ?: return false
        if (runDao.updateOperatorEffect(runId, effect.name, atMs) == 0) return false
        if (observation == null) return true
        val current = observationDao.getForRun(runId)
        val duplicate = current.any { it.dedupeKey == observation.dedupeKey || it.id == observation.id }
        // Never crowded out by automated evidence; at the bound, the oldest earlier operator
        // note makes way for the current verdict's note.
        val evicted = if (duplicate) null else ProbeRun.operatorObservationEvictions(
            current, observation.payloadBytes,
            { it.kind == ProbeObservationKind.OPERATOR_EFFECT.name }, { it.payloadBytes }
        )
        evicted?.forEach { observationDao.deleteById(it.id) }
        val inserted = if (evicted != null) observationDao.insertIfAbsent(observation.toEntity()) >= 0 else false
        val kept = if (evicted != null) current - evicted.toSet() else current
        val updated = runDao.getRun(runId) ?: return true
        runDao.updateObservationAccounting(
            runId = runId,
            count = if (inserted) kept.size + 1 else kept.size,
            payloadBytes = kept.sumOf { it.payloadBytes } + if (inserted) observation.payloadBytes else 0,
            dropped = updated.observationsDropped || !inserted || !evicted.isNullOrEmpty(),
            effectObservedAtMs = updated.effectObservedAtMs,
            updatedAtMs = atMs
        )
        return true
    }

    private suspend fun activeWarningRuns(ownerKey: String): List<String> =
        session.observeHistory(Int.MAX_VALUE).first().filter { it.ownerKey == ownerKey }.map { it.id }

    private fun warn(runId: String, error: Exception) {
        _persistenceWarnings.value = _persistenceWarnings.value + (runId to
            "Probe audit write unavailable (${error.javaClass.simpleName}); live session state retained")
    }

    private fun clearWarning(runId: String) {
        if (runId in _persistenceWarnings.value) _persistenceWarnings.value = _persistenceWarnings.value - runId
    }

    private fun ProbeRun.matches(expected: ProbeLiveIdentity): Boolean =
        id == expected.runId &&
            (expected.transportGeneration == null || transportGeneration == expected.transportGeneration) &&
            (expected.wireOperationId == null || wireOperationId == expected.wireOperationId) &&
            (expected.schemaVersion == null || schemaVersion == expected.schemaVersion)

    private fun mergeSnapshots(
        durable: ProbeRun?,
        durableObservations: List<ProbeObservation>,
        memory: ProbeRunSnapshot?
    ): ProbeRunSnapshot? {
        if (durable == null) return memory
        if (memory == null) return ProbeRunSnapshot(durable, durableObservations)
        val run = if (memory.run.updatedAtMs > durable.updatedAtMs) memory.run else durable
        val observations = (durableObservations + memory.observations)
            .distinctBy { it.id }
            .sortedWith(compareBy<ProbeObservation> { it.receivedAtMs }.thenBy { it.id })
        return ProbeRunSnapshot(run, observations)
    }
}
