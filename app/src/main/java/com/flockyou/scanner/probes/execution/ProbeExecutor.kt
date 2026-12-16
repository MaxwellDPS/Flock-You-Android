package com.flockyou.scanner.probes.execution

/** Immutable launch passed after the pending run has been accepted by the selected repository store. */
data class ProbeRunLaunch(
    val run: ProbeRun,
    val inputs: ProbeInputs,
    val deadlineMs: Long = DEFAULT_DEADLINE_MS
) {
    init {
        require(!run.isTerminal && run.lifecycle == ProbeRunLifecycle.PENDING) { "Execution must start PENDING" }
        require(inputs.probeId == run.probeId) { "Typed inputs do not match probe ID" }
        require(deadlineMs > 0) { "Deadline must be positive" }
        if (run.executionMode == ProbeExecutionMode.CORRELATED) {
            // Validation, not silent support widening: schema 2 exists only where explicitly allocated.
            inputs.correlatedParameters(run.schemaVersion ?: 1)
            require(ProbeInputJson.encode(inputs) == run.parametersJson) { "Typed parameters changed after audit" }
        } else {
            require(ProbeInputJson.encode(inputs) == run.parametersJson) { "Typed parameters changed after audit" }
        }
    }

    companion object {
        const val DEFAULT_DEADLINE_MS = 16_000L
    }
}

data class ProbeTerminal(
    val lifecycle: ProbeRunLifecycle,
    val errorCode: Int? = null,
    val detail: String? = null
) {
    init {
        require(lifecycle.isTerminal) { "ProbeTerminal requires a terminal lifecycle" }
        require(lifecycle != ProbeRunLifecycle.PENDING && lifecycle != ProbeRunLifecycle.SENT &&
            lifecycle != ProbeRunLifecycle.LISTENING
        )
        requireUtf8BytesAtMost(detail, 512, "terminalDetail")
    }

    companion object {
        fun complete(detail: String? = null) = ProbeTerminal(ProbeRunLifecycle.COMPLETE, detail = detail)
    }
}

/** Only an executor/hardware event may call transmitted. Socket write and ProbeDone stay distinct. */
interface ProbeEventSink {
    suspend fun writeAccepted(atMs: Long)
    suspend fun workerAccepted(atMs: Long)
    suspend fun transmitted(atMs: Long, evidence: ProbeObservation?)
    suspend fun listening(atMs: Long)
    suspend fun observation(observation: ProbeObservation)
    suspend fun completionAck(atMs: Long)
}

interface ProbeExecutor {
    val kind: ProbeExecutorKind
    suspend fun execute(launch: ProbeRunLaunch, sink: ProbeEventSink): ProbeTerminal
    fun cancel(runId: String): Boolean

    /** Discard live transport state after process/owner recovery without retransmitting. */
    fun recover(ownerKey: String)
}

/** PR2 direct-ESP seam. Registration does not claim a competing USB session or Zigbee UI already exists. */
abstract class DirectEspProbeExecutor : ProbeExecutor {
    override val kind: ProbeExecutorKind = ProbeExecutorKind.DIRECT_ESP32
}

/** PR2 phone seam. transmitted must come from the actual monitor/on-air path, not DataStore writes. */
abstract class PhoneProbeExecutor : ProbeExecutor {
    override val kind: ProbeExecutorKind = ProbeExecutorKind.PHONE
}

/** Safe typed seam when a route is registered before its real PR2 adapter. */
class UnsupportedProbeExecutor(
    override val kind: ProbeExecutorKind
) : ProbeExecutor {
    override suspend fun execute(launch: ProbeRunLaunch, sink: ProbeEventSink): ProbeTerminal =
        ProbeTerminal(
            ProbeRunLifecycle.REFUSED,
            ProbeExecutorLocalError.NOT_APPLICABLE,
            "Executor ${kind.name} not applicable for ${launch.run.probeId}"
        )

    override fun cancel(runId: String): Boolean = false
    override fun recover(ownerKey: String) = Unit
}

/** Documented negative local errors. Firmware keeps its positive FLOCK_ERR_* namespace. */
object ProbeExecutorLocalError {
    const val NOT_APPLICABLE = -1000
    const val UNSUPPORTED_INPUT = -1001
    const val PERSISTENCE = -1002
    const val CANCELLED_BEFORE_WRITE = -1003
    const val SERIALIZER_BUSY = -1004
    const val LOCAL_DEADLINE = -1005
    const val EXECUTION_FAILURE = -1006
}
