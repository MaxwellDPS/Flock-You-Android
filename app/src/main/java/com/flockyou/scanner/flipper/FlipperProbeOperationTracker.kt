package com.flockyou.scanner.flipper

typealias FlipperProbeOperation = FlipperProbeOperationTracker.Operation

/** Bounded correlation state for one transport generation: at most one legacy and one v2 run. */
class FlipperProbeOperationTracker {
    enum class Kind { LEGACY, V2 }
    enum class State { SENT, CANCELLING, TERMINAL }

    data class Operation(
        val generation: Long,
        val opId: Long,
        val innerType: Int,
        val kind: Kind,
        /** Request schema echoed by results/observations; legacy entries use the schema-1 sentinel. */
        val requestedSchema: Int = FlipperProbeProtocol.SCHEMA,
        val state: State = State.SENT,
        val observations: List<FlipperProbeObservation> = emptyList(),
        val aggregateObservationBytes: Int = 0,
        val observationsDropped: Boolean = false
    ) {
        val isV2: Boolean get() = kind == Kind.V2
    }

    sealed interface Event {
        val operation: Operation
        data class Accepted(override val operation: Operation) : Event
        data class Terminal(override val operation: Operation, val result: FlipperProbeResult) : Event
        data class Observed(override val operation: Operation) : Event
        data class LegacyDone(override val operation: Operation) : Event
        data class LegacyRefused(override val operation: Operation, val error: FlipperMessage.Error) : Event
        data class Interrupted(override val operation: Operation) : Event
    }

    var generation: Long = 0L
        private set
    private val operations = mutableListOf<Operation>()

    val outstanding: List<Operation> get() = operations.toList()

    /** Discards all old-generation correlation immediately; IDs are never persisted. */
    fun advanceGeneration(newGeneration: Long): List<Event.Interrupted> {
        if (newGeneration == generation) return emptyList()
        val interrupted = operations.map { Event.Interrupted(it.copy(state = State.TERMINAL)) }
        generation = newGeneration
        operations.clear()
        return interrupted
    }

    fun registerLegacy(innerType: Int): Operation? {
        if (innerType !in 0x0e..0x18 || operations.any { it.kind == Kind.LEGACY }) return null
        val operation = Operation(generation, 0, innerType, Kind.LEGACY)
        operations += operation
        return operation
    }

    fun registerV2(
        opId: Long,
        innerType: Int,
        requestedSchema: Int = FlipperProbeProtocol.SCHEMA
    ): Operation? {
        if (opId == 0L || opId > 0xffff_ffffL || innerType !in 0x0e..0x18 ||
            (requestedSchema != FlipperProbeProtocol.SCHEMA && requestedSchema != FlipperProbeProtocol.SCHEMA_2) ||
            operations.any { it.kind == Kind.V2 }
        ) return null
        val operation = Operation(generation, opId, innerType, Kind.V2, requestedSchema)
        operations += operation
        return operation
    }

    fun abandon(operation: Operation) {
        // Copies may have advanced state or accumulated observations since registration.
        operations.removeAll {
            it.generation == operation.generation && it.opId == operation.opId &&
                it.innerType == operation.innerType && it.kind == operation.kind &&
                it.requestedSchema == operation.requestedSchema
        }
    }

    fun markCancelling(opId: Long): Boolean {
        val current = operations.singleOrNull { it.opId == opId && it.kind == Kind.V2 } ?: return false
        if (current.state != State.SENT) return false
        replace(current, current.copy(state = State.CANCELLING))
        return true
    }

    /** Unknown/mismatched frames return null; only positive remote error codes settle legacy work. */
    fun accept(message: FlipperMessage): Event? {
        return when (message) {
        is FlipperMessage.ProbeDone -> {
            val op = operations.singleOrNull { it.kind == Kind.LEGACY && it.innerType == message.probeType }
            op?.let { finish(it, Event.LegacyDone(it.copy(state = State.TERMINAL))) }
        }
        is FlipperMessage.Error -> {
            if (message.code < 0 || operations.size != 1) return null
            val op = operations.single().takeIf { it.kind == Kind.LEGACY } ?: return null
            finish(op, Event.LegacyRefused(op.copy(state = State.TERMINAL), message))
        }
        is FlipperMessage.ProbeResult -> acceptResult(message.result)
        is FlipperMessage.ProbeObservation -> acceptObservation(message.observation)
        else -> null
        }
    }

    private fun acceptResult(result: FlipperProbeResult): Event? {
        val op = operations.singleOrNull {
            it.kind == Kind.V2 && it.state != State.TERMINAL && it.opId == result.opId &&
                it.innerType == result.innerType && result.schema == it.requestedSchema
        } ?: return null
        if (!result.result.terminal) {
            val accepted = op.copy(state = State.SENT)
            replace(op, accepted)
            return Event.Accepted(accepted)
        }
        val terminal = op.copy(state = State.TERMINAL)
        operations.remove(op)
        return Event.Terminal(terminal, result)
    }

    private fun acceptObservation(observation: FlipperProbeObservation): Event? {
        val op = operations.singleOrNull {
            it.kind == Kind.V2 && it.state != State.TERMINAL && it.opId == observation.opId &&
                it.innerType == observation.innerType && observation.schema == it.requestedSchema
        } ?: return null
        val dataBytes = observation.dataLength
        if (op.observations.size >= FlipperProbeProtocol.MAX_OBSERVATIONS ||
            op.aggregateObservationBytes + dataBytes > FlipperProbeProtocol.MAX_OBSERVATION_AGGREGATE_BYTES
        ) {
            val dropped = op.copy(observationsDropped = true)
            replace(op, dropped)
            return Event.Observed(dropped)
        }
        val updated = op.copy(
            observations = op.observations + observation,
            aggregateObservationBytes = op.aggregateObservationBytes + dataBytes
        )
        replace(op, updated)
        return Event.Observed(updated)
    }

    private fun replace(old: Operation, new: Operation) {
        operations[operations.indexOf(old)] = new
    }

    private fun <T : Event> finish(old: Operation, event: T): T {
        operations.remove(old)
        return event
    }
}
