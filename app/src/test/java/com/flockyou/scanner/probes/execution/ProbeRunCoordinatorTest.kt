package com.flockyou.scanner.probes.execution

import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ProbeRunCoordinatorTest {

    @Test
    fun durablePendingExistsBeforeFirstWriteAndInsertFailureMeansZeroWrites() = runTest {
        val store = InMemoryProbeRunStore()
        val executor = RecordingExecutor { launch, sink ->
            assertEquals(ProbeRunLifecycle.PENDING, store.getRunSnapshot(launch.run.id)?.run?.lifecycle)
            sink.writeAccepted(2)
            ProbeTerminal.complete()
        }
        val result = coordinator(store, executor).execute(launch(executor = ProbeExecutorKind.FLIPPER), ProbeRunStorage.DURABLE_REQUIRED, 3)
        assertEquals(listOf("execute", "write"), executor.calls)
        assertEquals(ProbeRunLifecycle.COMPLETE, result.lifecycle)
        assertEquals(2L, result.writeAcceptedAtMs)

        val failing = object : ProbeRunStore by InMemoryProbeRunStore() {
            override suspend fun createPending(run: ProbeRun, storage: ProbeRunStorage): ProbeRun =
                throw IllegalStateException("Room locked")
        }
        val second = RecordingExecutor { _, sink -> sink.writeAccepted(2); ProbeTerminal.complete() }
        try {
            coordinator(failing, second).execute(launch(), ProbeRunStorage.DURABLE_REQUIRED, 3)
            fail("Expected audit failure")
        } catch (_: ProbeRunAuditException) {
            // expected
        }
        assertTrue(second.calls.isEmpty())
    }

    @Test
    fun memorySelectionAndAuthorizationDefaultDoNotInventDurableRowsOrNote() = runTest {
        val store = InMemoryProbeRunStore()
        store.createPending(run(id = "old"), ProbeRunStorage.DURABLE_REQUIRED)
        store.purgeDurable()
        val result = coordinator(store, RecordingExecutor()).execute(
            launch(note = null, persistNote = false), ProbeRunStorage.MEMORY_ONLY, 10
        )
        assertNull(result.authorizationNote)
        assertNotNull(store.getRunSnapshot(result.id))
        assertNull(store.getRunSnapshot("old"))
        store.purgeDurable()
        assertNotNull(store.getRunSnapshot(result.id))
    }

    @Test
    fun milestonesAreIndependentNoResponseCanCompleteAndSocketIsNotTxOrAck() = runTest {
        val reading = observation("reading", kind = ProbeObservationKind.TPMS_READING, outcome = ProbeObservationOutcome.OBSERVED)
        val executor = RecordingExecutor { launch, sink ->
            sink.writeAccepted(20)
            assertNull(storeSnapshotRun(storeHolder.store, launch.run.id).transmittedAtMs)
            sink.workerAccepted(21)
            sink.completionAck(22)
            sink.observation(reading.copy(runId = launch.run.id))
            ProbeTerminal.complete()
        }
        val result = coordinator(storeHolder.store, executor).execute(launch(), ProbeRunStorage.MEMORY_ONLY, 30)
        assertEquals(20L, result.writeAcceptedAtMs)
        assertEquals(21L, result.workerAcceptedAtMs)
        assertNull(result.transmittedAtMs)
        assertEquals(22L, result.completionAckAtMs)
        assertEquals(3L, result.effectObservedAtMs)
        assertEquals(ProbeRunLifecycle.COMPLETE, result.lifecycle)

        val emptyStore = InMemoryProbeRunStore()
        val noResponseExecutor = RecordingExecutor { current, sink ->
            sink.observation(observation("no-response", runId = current.run.id))
            ProbeTerminal.complete()
        }
        val empty = coordinator(emptyStore, noResponseExecutor).execute(
            launch(), ProbeRunStorage.MEMORY_ONLY, 40
        )
        assertEquals(ProbeRunLifecycle.COMPLETE, empty.lifecycle)
        assertEquals(1, empty.observationCount)
        assertEquals(
            ProbeObservationOutcome.NO_RESPONSE,
            summarizeProbeObservations(emptyStore.getRunSnapshot(empty.id)!!.observations)
        )
    }

    @Test
    fun firstTerminalAndFirstMilestoneWinLateEventsAndDuplicateResultsDoNotRewind() = runTest {
        val store = InMemoryProbeRunStore()
        val launchData = launch()
        val proceed = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val executor = RecordingExecutor { _, sink ->
            sink.writeAccepted(2)
            proceed.complete(Unit)
            release.await()
            sink.completionAck(8)
            sink.transmitted(8, null)
            store.finish(launchData.run.id, ProbeLiveIdentity.from(launchData.run), ProbeTerminal(ProbeRunLifecycle.REFUSED, 2, "first"), 9)
            store.finish(launchData.run.id, ProbeLiveIdentity.from(launchData.run), ProbeTerminal.complete(), 10)
            sink.observation(observation("late", runId = launchData.run.id))
            ProbeTerminal(ProbeRunLifecycle.TIMED_OUT, 5, "last loses")
        }
        val job = async { coordinator(store, executor).execute(launchData, ProbeRunStorage.MEMORY_ONLY, 11) }
        proceed.await()
        release.complete(Unit)
        val result = job.await()
        assertEquals(ProbeRunLifecycle.REFUSED, result.lifecycle)
        assertEquals(9L, result.endedAtMs)
        assertEquals("first", result.terminalDetail)
        assertEquals(8L, result.completionAckAtMs)
        assertEquals(8L, result.transmittedAtMs)
        assertEquals(0, result.observationCount) // post-terminal observations are stale
    }

    @Test
    fun queuedAndRunningCancellationAndLateCorrelatedCallbackRaces() = runTest {
        val store = InMemoryProbeRunStore()
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val firstExecutor = RecordingExecutor { launch, sink ->
            sink.writeAccepted(2)
            firstStarted.complete(Unit)
            releaseFirst.await()
            ProbeTerminal(ProbeRunLifecycle.CANCELLED, detail = "peer cancel")
        }
        val coordinator = coordinator(store, firstExecutor)
        val firstLaunch = launch()
        val secondLaunch = launch()
        val first = async { coordinator.execute(firstLaunch, ProbeRunStorage.MEMORY_ONLY, 20) }
        firstStarted.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.execute(secondLaunch, ProbeRunStorage.MEMORY_ONLY, 20)
        }
        assertTrue(coordinator.cancel(secondLaunch.run.id, 3))
        assertFalse(coordinator.cancel(UUID.randomUUID().toString(), 3))
        assertFalse(coordinator.cancel(firstLaunch.run.id, 4)) // fake has no route cancellation
        releaseFirst.complete(Unit)
        assertEquals(ProbeRunLifecycle.CANCELLED, second.await().lifecycle)
        assertEquals(1, firstExecutor.calls.count { it == "execute" })
        assertEquals(ProbeRunLifecycle.CANCELLED, first.await().lifecycle)

        // Same operation ID under a different generation is live; an old generation event is stale.
        val colliding = launch(wireOperationId = 99, generation = 2)
        val oldIdentity = ProbeLiveIdentity(colliding.run.id, 1, 99, 1)
        val collisionExecutor = RecordingExecutor { current, sink ->
            store.markTransmitted(current.run.id, oldIdentity, 31)
            sink.transmitted(32, null)
            ProbeTerminal.complete()
        }
        val live = coordinator(store, collisionExecutor).execute(colliding, ProbeRunStorage.MEMORY_ONLY, 30)
        assertEquals(2L, live.transportGeneration)
        assertEquals(32L, live.transmittedAtMs)
        assertNull(live.terminalErrorCode)
    }

    @Test
    fun repeatedRunningCancellationRetriesExecutorDelivery() = runTest {
        val store = InMemoryProbeRunStore()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var cancelCalls = 0
        val executor = object : ProbeExecutor {
            override val kind = ProbeExecutorKind.FLIPPER
            override suspend fun execute(launch: ProbeRunLaunch, sink: ProbeEventSink): ProbeTerminal {
                sink.writeAccepted(2)
                started.complete(Unit)
                release.await()
                return ProbeTerminal(ProbeRunLifecycle.CANCELLED)
            }
            override fun cancel(runId: String): Boolean {
                cancelCalls += 1
                return cancelCalls > 1 // registration/queue delivery was not ready on the first call
            }
            override fun recover(ownerKey: String) = Unit
        }
        val coordinator = ProbeRunCoordinator(store, listOf(executor), wallClock = { 100 })
        val data = launch()
        val running = async { coordinator.execute(data, ProbeRunStorage.MEMORY_ONLY, 3) }
        started.await()

        assertFalse(coordinator.cancel(data.run.id, 4))
        assertTrue(coordinator.cancel(data.run.id, 5))
        assertEquals(2, cancelCalls)
        assertEquals(4L, store.getRunSnapshot(data.run.id)?.run?.cancelRequestedAtMs)

        release.complete(Unit)
        assertEquals(ProbeRunLifecycle.CANCELLED, running.await().lifecycle)
    }

    @Test
    fun terminalTransitionsUseCurrentClockAfterMilestonesTimeoutAndFailure() = runTest {
        var now = 40L
        val completeStore = InMemoryProbeRunStore()
        val completeExecutor = RecordingExecutor { current, sink ->
            sink.writeAccepted(now)
            sink.observation(observation("timed", runId = current.run.id, receivedAtMs = 45))
            now = 50
            ProbeTerminal.complete()
        }
        val completed = coordinator(completeStore, completeExecutor, wallClock = { now }).execute(
            launch(), ProbeRunStorage.MEMORY_ONLY, 10
        )
        assertEquals(50L, completed.endedAtMs)
        assertEquals(50L, completed.updatedAtMs)

        now = 60
        val failedStore = InMemoryProbeRunStore()
        val failedExecutor = RecordingExecutor { _, _ -> error("executor failed") }
        val failed = coordinator(failedStore, failedExecutor, wallClock = { now }).execute(
            launch(), ProbeRunStorage.MEMORY_ONLY, 10
        )
        assertEquals(ProbeRunLifecycle.REFUSED, failed.lifecycle)
        assertEquals(60L, failed.endedAtMs)
        assertEquals(60L, failed.updatedAtMs)

        now = 70
        val timeoutStore = InMemoryProbeRunStore()
        val timeoutExecutor = RecordingExecutor { _, _ -> delay(20_000); ProbeTerminal.complete() }
        val timedOut = coordinator(timeoutStore, timeoutExecutor, wallClock = { now }).execute(
            launch().copy(deadlineMs = 10), ProbeRunStorage.MEMORY_ONLY, 10
        )
        assertEquals(ProbeRunLifecycle.TIMED_OUT, timedOut.lifecycle)
        assertEquals(70L, timedOut.endedAtMs)
        assertEquals(70L, timedOut.updatedAtMs)
    }

    @Test
    fun preWriteAndScopeCancellationUseActualTerminalClock() = runTest {
        var now = 20L
        val store = InMemoryProbeRunStore()
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val executor = RecordingExecutor { _, sink ->
            sink.writeAccepted(21)
            firstStarted.complete(Unit)
            releaseFirst.await()
            ProbeTerminal.complete()
        }
        val coordinator = coordinator(store, executor, wallClock = { now })
        val first = async { coordinator.execute(launch(), ProbeRunStorage.MEMORY_ONLY, 10) }
        firstStarted.await()
        val queuedLaunch = launch()
        val queued = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.execute(queuedLaunch, ProbeRunStorage.MEMORY_ONLY, 11)
        }
        assertTrue(coordinator.cancel(queuedLaunch.run.id, 12))
        now = 30
        releaseFirst.complete(Unit)
        first.await()
        val cancelledBeforeWrite = queued.await()
        assertEquals(ProbeRunLifecycle.CANCELLED, cancelledBeforeWrite.lifecycle)
        assertEquals(30L, cancelledBeforeWrite.endedAtMs)
        assertEquals(30L, cancelledBeforeWrite.updatedAtMs)

        val interruptedStore = InMemoryProbeRunStore()
        val interruptedData = launch()
        val interruptedStarted = CompletableDeferred<Unit>()
        val neverFinish = CompletableDeferred<Unit>()
        val interruptedExecutor = RecordingExecutor { _, sink ->
            sink.writeAccepted(31)
            interruptedStarted.complete(Unit)
            neverFinish.await()
            ProbeTerminal.complete()
        }
        val interruptedCoordinator = coordinator(interruptedStore, interruptedExecutor, wallClock = { now })
        val running = async {
            interruptedCoordinator.execute(interruptedData, ProbeRunStorage.MEMORY_ONLY, 10)
        }
        interruptedStarted.await()
        now = 40
        running.cancelAndJoin()
        val interrupted = interruptedStore.getRunSnapshot(interruptedData.run.id)?.run
        assertEquals(ProbeRunLifecycle.INTERRUPTED, interrupted?.lifecycle)
        assertEquals(40L, interrupted?.endedAtMs)
        assertEquals(40L, interrupted?.updatedAtMs)
    }

    @Test
    fun operatorAfterTerminalHasIndependentHistoricalMilestonesAndCanBeCorrected() = runTest {
        val store = InMemoryProbeRunStore()
        val run = coordinator(store, RecordingExecutor()).execute(launch(), ProbeRunStorage.MEMORY_ONLY, 10)
        val coordinator = coordinator(store, RecordingExecutor())
        assertTrue(coordinator.confirmOperatorEffect(run.id, ProbeOperatorEffect.REFUTED, atMs = 50))
        assertEquals(50L, store.getRunSnapshot(run.id)?.run?.operatorConfirmedAtMs)
        assertNull(store.getRunSnapshot(run.id)?.run?.effectObservedAtMs)
        assertTrue(coordinator.confirmOperatorEffect(run.id, ProbeOperatorEffect.CONFIRMED, atMs = 60))
        assertEquals(50L, store.getRunSnapshot(run.id)?.run?.operatorConfirmedAtMs)
        assertEquals(60L, store.getRunSnapshot(run.id)?.run?.effectObservedAtMs)
        assertTrue(coordinator.confirmOperatorEffect(run.id, ProbeOperatorEffect.REFUTED, atMs = 70))
        assertEquals(50L, store.getRunSnapshot(run.id)?.run?.operatorConfirmedAtMs)
        assertEquals(60L, store.getRunSnapshot(run.id)?.run?.effectObservedAtMs)
        assertNull(store.getRunSnapshot(run.id)?.run?.transmittedAtMs)
        assertNull(store.getRunSnapshot(run.id)?.run?.completionAckAtMs)
    }

    @Test
    fun localDeadlineIsTerminalAndDoesNotInventTransmission() = runTest {
        val store = InMemoryProbeRunStore()
        val executor = RecordingExecutor { _, _ -> delay(20_000); ProbeTerminal.complete() }
        val data = launch()
        val result = coordinator(store, executor).execute(
            data.copy(deadlineMs = 10), ProbeRunStorage.MEMORY_ONLY, 20
        )
        assertEquals(ProbeRunLifecycle.TIMED_OUT, result.lifecycle)
        assertNull(result.transmittedAtMs)
        assertNull(result.completionAckAtMs)
    }

    @Test
    fun perRadioSerializersNotOneGlobalExecutingFlag() = runTest {
        val store = InMemoryProbeRunStore()
        val entered = mutableListOf<String>()
        val bothEntered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val flipper = RecordingExecutor { launch, _ ->
            entered += launch.run.id
            if (entered.size == 2) bothEntered.complete(Unit)
            release.await(); ProbeTerminal.complete()
        }
        val phone = object : RecordingExecutor(body = { launch, _ ->
            entered += launch.run.id
            if (entered.size == 2) bothEntered.complete(Unit)
            release.await(); ProbeTerminal.complete()
        }) { override val kind = ProbeExecutorKind.PHONE }
        val coordinator = ProbeRunCoordinator(store, listOf(flipper, phone))
        val a = launch(radio = ProbeRadioResource.FLIPPER_RFID_LF_AND_CC1101)
        val b = launch(executor = ProbeExecutorKind.PHONE, radio = ProbeRadioResource.PHONE_WIFI_MONITOR)
        val one = async { coordinator.execute(a, ProbeRunStorage.MEMORY_ONLY, 1) }
        val two = async { coordinator.execute(b, ProbeRunStorage.MEMORY_ONLY, 1) }
        bothEntered.await()
        assertEquals(2, coordinator.activeRuns.value.size)
        release.complete(Unit)
        one.await(); two.await()
        assertTrue(coordinator.activeRuns.value.isEmpty())
    }

    @Test
    fun recoveryInterruptsOnlyOwnerOnceNeverResendsOrInfersTx() = runTest {
        val store = InMemoryProbeRunStore()
        val own = launch(owner = "ui.flipper")
        val other = launch(owner = "scanning.direct-esp", executor = ProbeExecutorKind.DIRECT_ESP32)
        store.createPending(own.run, ProbeRunStorage.DURABLE_REQUIRED)
        store.createPending(other.run, ProbeRunStorage.DURABLE_REQUIRED)
        val recoveringExecutor = RecordingExecutor()
        val coordinator = coordinator(store, recoveringExecutor)
        val recovered = coordinator.recover("ui.flipper", 70)
        assertEquals(listOf(own.run.id), recovered.map { it.id })
        assertTrue(coordinator.recover("ui.flipper", 71).isEmpty())
        assertEquals(ProbeRunLifecycle.INTERRUPTED, store.getRunSnapshot(own.run.id)?.run?.lifecycle)
        assertNull(store.getRunSnapshot(own.run.id)?.run?.transmittedAtMs)
        assertEquals(ProbeRunLifecycle.PENDING, store.getRunSnapshot(other.run.id)?.run?.lifecycle)
        assertTrue(recoveringExecutor.calls.isEmpty()) // recovery is not execute/retransmit
    }

    @Test
    fun wipeFencesLateExecutorEventsWithoutResurrectingRun() = runTest {
        val store = InMemoryProbeRunStore()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val data = launch()
        val executor = RecordingExecutor { launch, sink ->
            sink.writeAccepted(2); started.complete(Unit); release.await()
            sink.observation(observation("late", runId = launch.run.id))
            ProbeTerminal.complete()
        }
        val coordinator = coordinator(store, executor)
        val running = async { coordinator.execute(data, ProbeRunStorage.MEMORY_ONLY, 3) }
        started.await()
        coordinator.wipe(4)
        release.complete(Unit)
        val result = running.await()
        assertEquals(ProbeRunLifecycle.COMPLETE, result.lifecycle)
        assertNull(store.getRunSnapshot(data.run.id))
    }

    /** Like Room: a suspending write from an already-cancelled coroutine throws instead of writing. */
    private class CancellableStore(private val inner: ProbeRunStore = InMemoryProbeRunStore()) : ProbeRunStore by inner {
        override suspend fun finish(
            runId: String, expected: ProbeLiveIdentity, terminal: ProbeTerminal, atMs: Long
        ): Boolean {
            kotlin.coroutines.coroutineContext.ensureActive()
            return inner.finish(runId, expected, terminal, atMs)
        }
    }

    @Test
    fun scopeCancelledMidRunStillWritesInterruptedTerminal() = runTest {
        val store = CancellableStore()
        val entered = CompletableDeferred<Unit>()
        val executor = RecordingExecutor { _, sink ->
            sink.writeAccepted(2)
            entered.complete(Unit)
            delay(Long.MAX_VALUE)
            ProbeTerminal.complete()
        }
        val launch = launch()
        val coordinator = coordinator(store, executor)
        val job = launch { coordinator.execute(launch, ProbeRunStorage.MEMORY_ONLY, 3) }
        entered.await()
        job.cancelAndJoin()
        val run = store.getRunSnapshot(launch.run.id)!!.run
        assertEquals(ProbeRunLifecycle.INTERRUPTED, run.lifecycle)
        assertTrue(coordinator.activeRuns.value.isEmpty())
    }

    @Test
    fun scopeCancelledWhileQueuedFinishesPendingRowAsCancelledBeforeWrite() = runTest {
        val store = CancellableStore()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val executor = RecordingExecutor { _, _ ->
            entered.complete(Unit)
            release.await()
            ProbeTerminal.complete()
        }
        val coordinator = coordinator(store, executor)
        val first = launch(wireOperationId = 1)
        val queued = launch(wireOperationId = 2)
        val firstJob = launch { coordinator.execute(first, ProbeRunStorage.MEMORY_ONLY, 3) }
        entered.await()
        val queuedJob = launch(start = CoroutineStart.UNDISPATCHED) {
            coordinator.execute(queued, ProbeRunStorage.MEMORY_ONLY, 4)
        }
        queuedJob.cancelAndJoin()
        val run = store.getRunSnapshot(queued.run.id)!!.run
        assertEquals(ProbeRunLifecycle.CANCELLED, run.lifecycle)
        assertEquals(ProbeExecutorLocalError.CANCELLED_BEFORE_WRITE, run.terminalErrorCode)
        assertEquals(1, executor.calls.count { it == "execute" })
        release.complete(Unit)
        firstJob.join()
        assertEquals(ProbeRunLifecycle.COMPLETE, store.getRunSnapshot(first.run.id)!!.run.lifecycle)
    }

    private val storeHolder = Holder(InMemoryProbeRunStore())
    private data class Holder(val store: InMemoryProbeRunStore)

    private fun coordinator(
        store: ProbeRunStore,
        vararg executors: RecordingExecutor,
        wallClock: () -> Long = System::currentTimeMillis
    ): ProbeRunCoordinator {
        val all = if (executors.any { it.kind == ProbeExecutorKind.PHONE }) executors.toList() else
            executors.toList() + RecordingExecutor(kind = ProbeExecutorKind.PHONE)
        return ProbeRunCoordinator(store, all.distinctBy { it.kind }, wallClock = wallClock)
    }

    private open class RecordingExecutor(
        override val kind: ProbeExecutorKind = ProbeExecutorKind.FLIPPER,
        private val body: suspend (ProbeRunLaunch, ProbeEventSink) -> ProbeTerminal =
            { _, sink -> sink.writeAccepted(2); ProbeTerminal.complete() }
    ) : ProbeExecutor {
        val calls = mutableListOf<String>()
        val recovered = mutableListOf<String>()
        override suspend fun execute(launch: ProbeRunLaunch, sink: ProbeEventSink): ProbeTerminal {
            calls += "execute"
            val terminal = body(launch, sink)
            if ("write" !in calls) calls += "write"
            return terminal
        }
        override fun cancel(runId: String): Boolean { calls += "cancel"; return false }
        override fun recover(ownerKey: String) { recovered += ownerKey }
    }

    private fun launch(
        owner: String = "ui.flipper",
        executor: ProbeExecutorKind = ProbeExecutorKind.FLIPPER,
        radio: ProbeRadioResource = ProbeRadioResource.FLIPPER_WORKER,
        wireOperationId: Long = 1234,
        generation: Long = 1,
        note: String? = "private plaintext",
        persistNote: Boolean = true
    ): ProbeRunLaunch {
        val inputs = TireKickerInputs()
        val creation = ProbeRunCreation(
            probeId = inputs.probeId, executorKind = executor, radioResource = radio, ownerKey = owner,
            executionMode = if (executor == ProbeExecutorKind.DIRECT_ESP32 || executor == ProbeExecutorKind.PHONE)
                ProbeExecutionMode.CORRELATED else ProbeExecutionMode.CORRELATED,
            schemaVersion = 1, wireOperationId = wireOperationId, transportGeneration = generation,
            parametersJson = ProbeInputJson.encode(inputs), authorizationTimestampMs = 1,
            authorizationExpiresAtMs = 101, authorizationNote = if (persistNote) note else null
        )
        return ProbeRunLaunch(ProbeRun.created(creation, 1), inputs)
    }

    private fun run(id: String): ProbeRun = launch().run.copy(id = id)

    private fun observation(
        key: String,
        runId: String = "unused",
        kind: ProbeObservationKind = ProbeObservationKind.TPMS_WINDOW,
        outcome: ProbeObservationOutcome = ProbeObservationOutcome.NO_RESPONSE,
        receivedAtMs: Long = 3
    ) = ProbeObservation.create(
        runId = runId, phase = ProbeObservationPhase.FOLLOW_UP, kind = kind,
        outcome = outcome, correlation = ProbeObservationCorrelation.OPERATION_TAGGED, receivedAtMs = receivedAtMs,
        payload = ProbeObservationPayload.TpmsWindow(
            ProbeTpmsListenPhase.POST, ProbeTpmsWindowStatus.COMPLETE, 433_920_000, 1000, 0, 3
        ),
        payloadBytes = 11, dedupeKey = key.sha()
    )

    private fun storeSnapshotRun(store: ProbeRunStore, id: String): ProbeRun =
        kotlinx.coroutines.runBlocking { store.getRunSnapshot(id)!!.run }
}

private fun String.sha(): String = java.security.MessageDigest.getInstance("SHA-256")
    .digest(toByteArray()).joinToString("") { "%02x".format(it) }
