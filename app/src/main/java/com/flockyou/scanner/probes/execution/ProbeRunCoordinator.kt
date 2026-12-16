package com.flockyou.scanner.probes.execution

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Durable-required creation failures are distinct: callers report audit unavailable; nothing sent. */
class ProbeRunAuditException(cause: Throwable) : Exception("Audit unavailable; nothing sent", cause)

/**
 * Small run coordinator. Each `(executorKind, radioResource)` gets its own FIFO coroutine Mutex;
 * run UUID maps preserve identity across op-ID collisions and there is no global Executing boolean.
 */
class ProbeRunCoordinator(
    private val store: ProbeRunStore,
    executors: Collection<ProbeExecutor>,
    private val maxOutstandingRuns: Int = 64,
    private val wallClock: () -> Long = System::currentTimeMillis
) {
    constructor(store: ProbeRunStore, vararg executors: ProbeExecutor) : this(store, executors.asList())

    init {
        require(maxOutstandingRuns > 0) { "Outstanding bound must be positive" }
        require(executors.map { it.kind }.distinct().size == executors.size) { "Duplicate executor registration" }
    }

    private data class ResourceKey(val executor: ProbeExecutorKind, val radio: ProbeRadioResource)
    private class Execution(val launch: ProbeRunLaunch, val identity: ProbeLiveIdentity) {
        var started = false
        var cancelRequested = false
    }

    private val executors = executors.associateBy { it.kind }
    private val locksMutex = Mutex()
    private val locks = mutableMapOf<ResourceKey, Mutex>()
    private val recoveryMutex = Mutex()
    private val recoveredOwners = mutableSetOf<String>()
    private val executionsMutex = Mutex()
    private val executions = mutableMapOf<String, Execution>()
    private val _activeRuns = MutableStateFlow<Map<String, ProbeRun>>(emptyMap())
    val activeRuns: StateFlow<Map<String, ProbeRun>> = _activeRuns.asStateFlow()

    /**
     * Creates the full pending row before waiting for radio ownership or executor writes. A durable
     * insert error escapes before execute(), so even a request/chunk cannot have been written.
     */
    suspend fun execute(launch: ProbeRunLaunch, storage: ProbeRunStorage, atMs: Long = wallClock()): ProbeRun {
        check(executionsMutex.withLock {
            if (executions.size >= maxOutstandingRuns && launch.run.id !in executions) false else {
                check(launch.run.id !in executions) { "Run UUID already outstanding" }
                val execution = Execution(launch, ProbeLiveIdentity.from(launch.run))
                executions[launch.run.id] = execution
                _activeRuns.update { it + (launch.run.id to launch.run) }
                true
            }
        }) { "Too many outstanding probe runs" }

        val persisted = try {
            store.createPending(launch.run, storage)
        } catch (error: Exception) {
            removeExecution(launch.run.id)
            throw ProbeRunAuditException(error)
        }
        val execution = executionsMutex.withLock { executions[launch.run.id] } ?: Execution(launch, ProbeLiveIdentity.from(persisted))
        val executor = executors[launch.run.executorKind] ?: UnsupportedProbeExecutor(launch.run.executorKind)
        val resourceKey = ResourceKey(launch.run.executorKind, launch.run.radioResource)
        val serializer = locksMutex.withLock { locks.getOrPut(resourceKey) { Mutex() } }

        return try {
            serializer.withLock {
                // process-death recovery is separate; this is only a confirmed queued/pre-write cancel.
                if (execution.cancelRequested) {
                    val terminalAtMs = wallClock()
                    store.finish(
                        launch.run.id, execution.identity,
                        ProbeTerminal(
                            ProbeRunLifecycle.CANCELLED,
                            ProbeExecutorLocalError.CANCELLED_BEFORE_WRITE,
                            "Cancelled before executor write"
                        ), terminalAtMs
                    )
                    return@withLock store.getRunSnapshot(launch.run.id)?.run ?: persisted.copy(
                        lifecycle = ProbeRunLifecycle.CANCELLED,
                        updatedAtMs = terminalAtMs,
                        endedAtMs = terminalAtMs,
                        terminalErrorCode = ProbeExecutorLocalError.CANCELLED_BEFORE_WRITE,
                        terminalDetail = "Cancelled before executor write"
                    )
                }
                execution.started = true
                val sink = CoordinatorSink(launch.run.id, execution.identity)
                val terminal = try {
                    withTimeout(launch.deadlineMs) { executor.execute(launch.copy(run = persisted), sink) }
                } catch (timeout: TimeoutCancellationException) {
                    ProbeTerminal(ProbeRunLifecycle.TIMED_OUT, ProbeExecutorLocalError.LOCAL_DEADLINE, "Local execution deadline expired")
                } catch (cancelled: CancellationException) {
                    // Record unknown hardware state before propagating structured concurrency cancellation.
                    // The caller's Job is already cancelled, so the write must not be cancellable:
                    // otherwise Room throws again and the durable row stays SENT/LISTENING.
                    withContext(NonCancellable) {
                        store.finish(
                            launch.run.id, execution.identity,
                            ProbeTerminal(ProbeRunLifecycle.INTERRUPTED, detail = "Execution scope cancelled; not retransmitted"),
                            wallClock()
                        )
                    }
                    throw cancelled
                } catch (failure: Exception) {
                    ProbeTerminal(
                        ProbeRunLifecycle.REFUSED,
                        ProbeExecutorLocalError.EXECUTION_FAILURE,
                        boundedFailureDetail(failure)
                    )
                }
                val terminalAtMs = wallClock()
                store.finish(launch.run.id, execution.identity, terminal, terminalAtMs)
                store.getRunSnapshot(launch.run.id)?.run ?: persisted.copy(
                    lifecycle = terminal.lifecycle,
                    updatedAtMs = terminalAtMs,
                    endedAtMs = terminalAtMs,
                    terminalErrorCode = terminal.errorCode,
                    terminalDetail = terminal.detail
                )
            }
        } catch (cancelled: CancellationException) {
            // Cancelled while still queued behind another run on this resource: nothing was
            // written, so the PENDING row must not be left for process-death recovery.
            if (!execution.started) {
                withContext(NonCancellable) {
                    store.finish(
                        launch.run.id, execution.identity,
                        ProbeTerminal(
                            ProbeRunLifecycle.CANCELLED,
                            ProbeExecutorLocalError.CANCELLED_BEFORE_WRITE,
                            "Execution scope cancelled before executor write"
                        ), wallClock()
                    )
                }
            }
            throw cancelled
        } finally {
            withContext(NonCancellable) {
                removeExecution(launch.run.id)
                locksMutex.withLock {
                    val stillUsed = executionsMutex.withLock {
                        executions.values.any { ResourceKey(it.launch.run.executorKind, it.launch.run.radioResource) == resourceKey }
                    }
                    if (!stillUsed) locks.remove(resourceKey)
                }
            }
        }
    }

    /** Queued, running and repeated cancel all preserve FIFO; unknown run UUID returns false. */
    suspend fun cancel(runId: String, atMs: Long = System.currentTimeMillis()): Boolean {
        val execution = executionsMutex.withLock { executions[runId] } ?: return false
        val accepted = store.requestCancellation(runId, execution.identity, atMs)
        if (!accepted) return false
        executionsMutex.withLock { execution.cancelRequested = true }
        // Retry every running request: the first can precede executor registration or fill a writer queue.
        return if (execution.started) {
            executors[execution.launch.run.executorKind]?.cancel(runId) ?: false
        } else true
    }

    suspend fun confirmOperatorEffect(
        runId: String,
        effect: ProbeOperatorEffect,
        redactedNote: String? = null,
        observation: ProbeObservation? = null,
        atMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (observation != null) {
            require(observation.runId == runId && observation.phase == ProbeObservationPhase.OPERATOR &&
                observation.kind == ProbeObservationKind.OPERATOR_EFFECT &&
                observation.correlation == ProbeObservationCorrelation.OPERATOR
            ) { "Invalid operator observation identity/correlation" }
        }
        return store.confirmOperatorEffect(runId, effect, redactedNote, observation, atMs)
    }

    /** Invoke once per owner at singleton startup. No tracker resurrection, TX inference, or resend. */
    suspend fun recover(ownerKey: String, atMs: Long = System.currentTimeMillis()): List<ProbeRun> {
        val first = recoveryMutex.withLock { recoveredOwners.add(ownerKey) }
        if (!first) return emptyList()
        executors.values.forEach { it.recover(ownerKey) }
        return store.recoverInterrupted(ownerKey, atMs)
    }

    /** Fence live work, request cooperative cancel, then clear both stores; never wait forever for RF hardware. */
    suspend fun wipe(atMs: Long = System.currentTimeMillis()) {
        val active = executionsMutex.withLock { executions.values.toList() }
        active.forEach { cancel(it.launch.run.id, atMs) }
        store.wipeSessionAndDurable()
    }

    private suspend fun removeExecution(runId: String) {
        executionsMutex.withLock {
            executions.remove(runId)
            _activeRuns.update { it - runId }
        }
    }

    private inner class CoordinatorSink(
        private val runId: String,
        private val identity: ProbeLiveIdentity
    ) : ProbeEventSink {
        override suspend fun writeAccepted(atMs: Long) = store.markWriteAccepted(runId, identity, atMs)
        override suspend fun workerAccepted(atMs: Long) = store.markWorkerAccepted(runId, identity, atMs)
        override suspend fun transmitted(atMs: Long, evidence: ProbeObservation?) {
            store.markTransmitted(runId, identity, atMs)
            evidence?.let { observation(it) }
        }
        override suspend fun listening(atMs: Long) = store.markListening(runId, identity, atMs)
        override suspend fun observation(observation: ProbeObservation) {
            require(observation.runId == runId) { "Executor observation has wrong run UUID" }
            store.appendObservation(runId, identity, observation)
        }
        override suspend fun completionAck(atMs: Long) = store.markCompletionAck(runId, identity, atMs)
    }

    private fun boundedFailureDetail(failure: Exception): String {
        val text = failure.message?.takeIf { it.isNotBlank() } ?: failure::class.simpleName ?: "Executor failure"
        return if (text.toByteArray(Charsets.UTF_8).size <= 512) text else {
            var count = 0
            text.takeWhile { count += it.toString().toByteArray(Charsets.UTF_8).size; count <= 512 }
        }
    }
}
