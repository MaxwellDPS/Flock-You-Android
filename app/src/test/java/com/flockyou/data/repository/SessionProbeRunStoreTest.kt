package com.flockyou.data.repository

import com.flockyou.scanner.probes.execution.ProbeExecutionMode
import com.flockyou.scanner.probes.execution.ProbeExecutorKind
import com.flockyou.scanner.probes.execution.ProbeLiveIdentity
import com.flockyou.scanner.probes.execution.ProbeObservation
import com.flockyou.scanner.probes.execution.ProbeObservationAcceptance
import com.flockyou.scanner.probes.execution.ProbeObservationCorrelation
import com.flockyou.scanner.probes.execution.ProbeObservationKind
import com.flockyou.scanner.probes.execution.ProbeObservationOutcome
import com.flockyou.scanner.probes.execution.ProbeObservationPayload
import com.flockyou.scanner.probes.execution.ProbeObservationPhase
import com.flockyou.scanner.probes.execution.ProbeOperatorEffect
import com.flockyou.scanner.probes.execution.ProbeRadioResource
import com.flockyou.scanner.probes.execution.ProbeRun
import com.flockyou.scanner.probes.execution.ProbeRunCreation
import com.flockyou.scanner.probes.execution.ProbeRunLifecycle
import com.flockyou.scanner.probes.execution.ProbeRunStorage
import com.flockyou.scanner.probes.execution.ProbeTerminal
import java.security.MessageDigest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionProbeRunStoreTest {
    private val store = SessionProbeRunStore()

    @Test
    fun `memory creation requires pending and milestones stay independent until and after terminal`() = runTest {
        val run = testRun("run", createdAt = 10)
        store.createPending(run, ProbeRunStorage.MEMORY_ONLY)
        val identity = ProbeLiveIdentity.from(run)
        store.markWriteAccepted(run.id, identity, 11)
        store.markListening(run.id, identity, 12)
        store.markWorkerAccepted(run.id, identity, 13)
        store.markTransmitted(run.id, identity, 14)
        store.markCompletionAck(run.id, identity, 15)
        assertTrue(store.finish(run.id, identity, ProbeTerminal.complete("done without effect"), 16))

        // Independent milestones can arrive after a terminal result; lifecycle never moves backwards.
        store.markListening(run.id, identity, 17)
        assertFalse(store.finish(run.id, identity, ProbeTerminal(ProbeRunLifecycle.REFUSED, -1, "late"), 18))
        store.appendObservation(run.id, identity, observation(run.id, "late", 19)).also {
            assertEquals(ProbeObservationAcceptance.STALE, it)
        }
        val current = store.getRunSnapshot(run.id)!!.run
        assertEquals(ProbeRunLifecycle.COMPLETE, current.lifecycle)
        assertEquals(16L, current.endedAtMs)
        assertEquals(11L, current.writeAcceptedAtMs)
        assertEquals(13L, current.workerAcceptedAtMs)
        assertEquals(14L, current.transmittedAtMs)
        assertEquals(15L, current.completionAckAtMs)
        assertNull(current.effectObservedAtMs)
        assertEquals(0, current.observationCount)
    }

    @Test
    fun `stale generation operation and schema cannot mutate a run`() = runTest {
        val run = testRun("identity")
        store.createPending(run, ProbeRunStorage.MEMORY_ONLY)
        val stale = ProbeLiveIdentity(run.id, transportGeneration = 99, wireOperationId = 7, schemaVersion = 2)
        store.markTransmitted(run.id, stale, 30)
        assertNull(store.getRunSnapshot(run.id)!!.run.transmittedAtMs)
        assertFalse(store.finish(run.id, stale, ProbeTerminal.complete(), 31))
        assertEquals(ProbeRunLifecycle.PENDING, store.getRunSnapshot(run.id)!!.run.lifecycle)
    }

    @Test
    fun `observation dedupe count byte bounds and late events are enforced atomically`() = runTest {
        val run = testRun("bounds")
        store.createPending(run, ProbeRunStorage.MEMORY_ONLY)
        val identity = ProbeLiveIdentity.from(run)
        repeat(ProbeRun.MAX_AUTOMATED_OBSERVATIONS) { index ->
            val result = store.appendObservation(run.id, identity, observation(run.id, "obs-$index", 20 + index.toLong(), 115))
            assertEquals(ProbeObservationAcceptance.ACCEPTED, result)
        }
        assertEquals(
            ProbeObservationAcceptance.DROPPED,
            store.appendObservation(run.id, identity, observation(run.id, "overflow", 100, 1))
        )
        assertEquals(
            ProbeObservationAcceptance.DUPLICATE,
            store.appendObservation(run.id, identity, observation(run.id, "obs-0", 101, 115))
        )
        val snapshot = store.getRunSnapshot(run.id)!!
        assertEquals(31, snapshot.run.observationCount)
        assertEquals(31 * 115, snapshot.run.observationPayloadBytes)
        assertEquals(31, snapshot.observations.size)
        assertTrue(snapshot.run.observationsDropped)
        // Bounded evidence is dropped, never silently evicting the baseline at the front.
        assertEquals(digest("obs-0"), snapshot.observations.first().dedupeKey)
    }

    @Test
    fun `substantive observation moves effect but diagnostics do not imply effect`() = runTest {
        val run = testRun("effect")
        store.createPending(run, ProbeRunStorage.MEMORY_ONLY)
        val identity = ProbeLiveIdentity.from(run)
        store.appendObservation(run.id, identity, observation(run.id, "diagnostic", 20))
        assertNull(store.getRunSnapshot(run.id)!!.run.effectObservedAtMs)
        val reading = observation(run.id, "reading", 21).copy(
            kind = ProbeObservationKind.TPMS_READING,
            outcome = ProbeObservationOutcome.OBSERVED
        )
        store.appendObservation(run.id, identity, reading)
        assertEquals(21L, store.getRunSnapshot(run.id)!!.run.effectObservedAtMs)
    }

    @Test
    fun `operator verdict works after terminal without inventing transmission or completion`() = runTest {
        val run = testRun("operator")
        store.createPending(run, ProbeRunStorage.MEMORY_ONLY)
        val identity = ProbeLiveIdentity.from(run)
        store.finish(run.id, identity, ProbeTerminal.complete(), 30)
        assertTrue(store.confirmOperatorEffect(run.id, ProbeOperatorEffect.REFUTED, "not it", null, 31))
        assertTrue(store.confirmOperatorEffect(run.id, ProbeOperatorEffect.CONFIRMED, "actually it", null, 32))
        store.confirmOperatorEffect(run.id, ProbeOperatorEffect.UNSET, null, null, 33)
        val current = store.getRunSnapshot(run.id)!!.run
        assertEquals(ProbeOperatorEffect.UNSET, current.operatorEffect)
        assertEquals(31L, current.operatorConfirmedAtMs) // first non-UNSET verdict is historical
        assertEquals(32L, current.effectObservedAtMs)
        assertNull(current.transmittedAtMs)
        assertNull(current.completionAckAtMs)
    }

    @Test
    fun `retention purge clear and wipe remove correct memory and durable mirrors`() = runTest {
        store.createPending(testRun("old", createdAt = 10), ProbeRunStorage.DURABLE_REQUIRED)
        store.createPending(testRun("recent", createdAt = 100), ProbeRunStorage.MEMORY_ONLY)
        store.deleteOlderThan(50)
        assertNull(store.getRunSnapshot("old"))
        assertEquals(1, store.observeHistory(10).first().size)
        store.createPending(testRun("durable", createdAt = 200), ProbeRunStorage.DURABLE_REQUIRED)
        store.clearSession()
        assertEquals(setOf("durable"), store.observeHistory(10).first().map { it.id }.toSet())
        store.purgeDurable()
        assertEquals(0, store.observeHistory(10).first().size)
        store.createPending(testRun("memory", createdAt = 300), ProbeRunStorage.MEMORY_ONLY)
        store.wipeSessionAndDurable()
        assertEquals(0, store.observeHistory(10).first().size)
    }

    @Test
    fun `capacity evicts oldest terminal first and never evicts active merely for capacity`() = runTest {
        repeat(SessionProbeRunStore.MAX_SESSION_RUNS) { index ->
            store.createPending(testRun("run-$index", createdAt = index.toLong()), ProbeRunStorage.MEMORY_ONLY)
        }
        val identity = ProbeLiveIdentity.from(store.getRunSnapshot("run-0")!!.run)
        store.finish("run-0", identity, ProbeTerminal.complete(), 1000)
        store.createPending(testRun("new", createdAt = 1001), ProbeRunStorage.MEMORY_ONLY)
        assertEquals(SessionProbeRunStore.MAX_SESSION_RUNS, store.observeHistory(1000).first().size)
        assertNull(store.getRunSnapshot("run-0"))
        assertTrue(store.observeHistory(1000).first().none { it.isTerminal })
    }

    @Test
    fun `recovery is scoped to owner and does not infer transmission`() = runTest {
        store.createPending(testRun("mine", owner = "ui.flipper"), ProbeRunStorage.MEMORY_ONLY)
        store.createPending(testRun("other", owner = "scanning.direct-esp"), ProbeRunStorage.MEMORY_ONLY)
        val recovered = store.recoverInterrupted("ui.flipper", 500)
        assertEquals(listOf("mine"), recovered.map { it.id })
        assertEquals(ProbeRunLifecycle.INTERRUPTED, store.getRunSnapshot("mine")!!.run.lifecycle)
        assertEquals(ProbeRunLifecycle.PENDING, store.getRunSnapshot("other")!!.run.lifecycle)
        assertNull(store.getRunSnapshot("mine")!!.run.transmittedAtMs)
        assertTrue(store.recoverInterrupted("ui.flipper", 501).isEmpty())
    }

    @Test
    fun `dropped substantive observation does not set effect observed`() = runTest {
        val run = testRun("full")
        store.createPending(run, ProbeRunStorage.MEMORY_ONLY)
        val identity = ProbeLiveIdentity.from(run)
        repeat(ProbeRun.MAX_AUTOMATED_OBSERVATIONS) { index ->
            assertEquals(
                ProbeObservationAcceptance.ACCEPTED,
                store.appendObservation(run.id, identity, observation(run.id, "log-$index", 20L + index))
            )
        }
        val reading = ProbeObservation.create(
            runId = run.id, phase = ProbeObservationPhase.FOLLOW_UP, kind = ProbeObservationKind.TPMS_READING,
            outcome = ProbeObservationOutcome.OBSERVED, correlation = ProbeObservationCorrelation.TIME_WINDOW,
            receivedAtMs = 99, payload = ProbeObservationPayload.RunLog("reading"), payloadBytes = 1,
            dedupeKey = digest("reading")
        )
        assertTrue(reading.substantiveEffect)
        assertEquals(ProbeObservationAcceptance.DROPPED, store.appendObservation(run.id, identity, reading))
        val current = store.getRunSnapshot(run.id)!!.run
        assertNull(current.effectObservedAtMs)
        assertTrue(current.observationsDropped)
    }

    @Test
    fun `forced adopt replaces a mirror with a newer timestamp`() = runTest {
        val run = testRun("mirror")
        store.createPending(run, ProbeRunStorage.DURABLE_REQUIRED)
        val identity = ProbeLiveIdentity.from(run)
        store.markListening(run.id, identity, 1005)
        val committed = store.getRunSnapshot(run.id)!!.run.copy(observationCount = 1, updatedAtMs = 1000)
        store.adoptDurable(com.flockyou.scanner.probes.execution.ProbeRunSnapshot(committed, emptyList()))
        assertEquals(0, store.getRunSnapshot(run.id)!!.run.observationCount)
        store.adoptDurable(com.flockyou.scanner.probes.execution.ProbeRunSnapshot(committed, emptyList()), force = true)
        assertEquals(1, store.getRunSnapshot(run.id)!!.run.observationCount)
    }

    @Test
    fun `operator note is stored on a run whose automated budget is full`() = runTest {
        val run = testRun("busy")
        store.createPending(run, ProbeRunStorage.MEMORY_ONLY)
        val identity = ProbeLiveIdentity.from(run)
        repeat(ProbeRun.MAX_AUTOMATED_OBSERVATIONS) { index ->
            store.appendObservation(run.id, identity, observation(run.id, "log-$index", 20L + index))
        }
        assertEquals(
            ProbeObservationAcceptance.DROPPED,
            store.appendObservation(run.id, identity, observation(run.id, "one-too-many", 90))
        )
        val first = operatorNote(run.id, "first", 100)
        val second = operatorNote(run.id, "second", 101)
        assertTrue(store.confirmOperatorEffect(run.id, ProbeOperatorEffect.REFUTED, "first", first, 100))
        assertTrue(store.confirmOperatorEffect(run.id, ProbeOperatorEffect.CONFIRMED, "second", second, 101))

        // The newest note replaces the older one in the single reserved slot.
        val snapshot = store.getRunSnapshot(run.id)!!
        assertEquals(ProbeRun.MAX_OBSERVATIONS, snapshot.observations.size)
        assertEquals(ProbeRun.MAX_OBSERVATIONS, snapshot.run.observationCount)
        assertTrue(snapshot.observations.any { it.id == second.id })
        assertFalse(snapshot.observations.any { it.id == first.id })
        assertEquals(snapshot.observations.sumOf { it.payloadBytes }, snapshot.run.observationPayloadBytes)
    }

    @Test
    fun `automated payload cannot use the operator note reserve`() = runTest {
        val run = testRun("bytes")
        store.createPending(run, ProbeRunStorage.MEMORY_ONLY)
        val identity = ProbeLiveIdentity.from(run)
        assertEquals(ProbeObservationAcceptance.ACCEPTED, store.appendObservation(
            run.id, identity, observation(run.id, "big", 20, bytes = ProbeRun.MAX_AUTOMATED_PAYLOAD_BYTES)
        ))
        assertEquals(
            ProbeObservationAcceptance.DROPPED,
            store.appendObservation(run.id, identity, observation(run.id, "one-more-byte", 21))
        )
        val note = operatorNote(run.id, "full", 30, bytes = ProbeRun.OPERATOR_RESERVED_PAYLOAD_BYTES)
        assertTrue(store.confirmOperatorEffect(run.id, ProbeOperatorEffect.CONFIRMED, "full", note, 30))
        assertTrue(store.getRunSnapshot(run.id)!!.observations.any { it.id == note.id })
    }

    private fun operatorNote(runId: String, key: String, at: Long, bytes: Int = 8) = ProbeObservation.create(
        runId = runId, phase = ProbeObservationPhase.OPERATOR, kind = ProbeObservationKind.OPERATOR_EFFECT,
        outcome = ProbeObservationOutcome.OBSERVED, correlation = ProbeObservationCorrelation.OPERATOR,
        receivedAtMs = at, payload = ProbeObservationPayload.OperatorEffect(ProbeOperatorEffect.CONFIRMED, key),
        payloadBytes = bytes, dedupeKey = digest("operator-$key")
    )

    private fun testRun(id: String, createdAt: Long = 1, owner: String = "ui.flipper"): ProbeRun =
        ProbeRun.created(ProbeRunCreation(
            id = id,
            probeId = "tire_kicker",
            executorKind = ProbeExecutorKind.FLIPPER,
            radioResource = ProbeRadioResource.FLIPPER_RFID_LF_AND_CC1101,
            ownerKey = owner,
            executionMode = ProbeExecutionMode.CORRELATED,
            schemaVersion = 1,
            wireOperationId = 7,
            transportGeneration = 2,
            parametersJson = "{}",
            authorizationTimestampMs = 1,
            authorizationExpiresAtMs = 1000
        ), createdAt)

    private fun observation(runId: String, key: String, at: Long, bytes: Int = 1) = ProbeObservation.create(
        runId = runId,
        phase = ProbeObservationPhase.BASELINE,
        kind = ProbeObservationKind.RUN_LOG,
        outcome = ProbeObservationOutcome.UNKNOWN,
        correlation = ProbeObservationCorrelation.TIME_WINDOW,
        receivedAtMs = at,
        payload = ProbeObservationPayload.RunLog(key),
        payloadBytes = bytes,
        dedupeKey = digest(key)
    )

    private fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
