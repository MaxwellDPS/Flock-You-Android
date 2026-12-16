package com.flockyou.scanner.probes.execution

import com.flockyou.scanner.flipper.*
import io.mockk.every
import io.mockk.mockk
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class FlipperProbeExecutorTest {
    @After fun clearMocks() = io.mockk.unmockkAll()

    private class Fixture(
        scope: CoroutineScope,
        schema: Int? = 2,
        opId: Long = 42,
        generation: Long = 7,
        inputs: ProbeInputs = TireKickerInputs(preListenMsPerFrequency = 0, postListenMsPerFrequency = 0),
        writeResult: (ByteArray) -> Boolean = { true }
    ) {
        val messages = MutableSharedFlow<FlipperMessage>(extraBufferCapacity = 64)
        val decoded = MutableSharedFlow<FlipperProbeDecodedFrame>(extraBufferCapacity = 64)
        val generationFlow = MutableStateFlow(generation)
        val writes = mutableListOf<ByteArray>()
        val decodedByObservation = mutableMapOf<FlipperProbeObservation, FlipperProbeDecodedFrame>()
        val manager = mockk<FlipperScannerManager>()
        val client = mockk<FlipperClient>()
        var now = 1000L
        var onDelay: suspend (Long) -> Unit = {}
        val sink = Sink()
        val run: ProbeRun
        val launch: ProbeRunLaunch
        val executor: FlipperProbeExecutor

        init {
            every { manager.client } returns client
            every { manager.probeMessages } returns messages
            every { manager.probeDecodedFrames } returns decoded
            every { manager.decodedFrameFor(any()) } answers { decodedByObservation[firstArg()] }
            every { client.transportGeneration } returns generationFlow
            every { client.sendRawCommand(any()) } answers {
                val frame = firstArg<ByteArray>()
                writes += frame
                writeResult(frame)
            }
            executor = FlipperProbeExecutor(manager, scope, { now }, { amount ->
                now += amount
                onDelay(amount)
            })
            val mode = if (schema == null) ProbeExecutionMode.LEGACY else ProbeExecutionMode.CORRELATED
            val creation = ProbeRunCreation(
                id = "run-$opId-$generation-${schema ?: 0}", probeId = inputs.probeId,
                executorKind = ProbeExecutorKind.FLIPPER,
                radioResource = if (inputs is TireKickerInputs) ProbeRadioResource.FLIPPER_RFID_LF_AND_CC1101
                else ProbeRadioResource.FLIPPER_WORKER,
                ownerKey = "ui.flipper", executionMode = mode, schemaVersion = schema,
                wireOperationId = opId.takeIf { schema != null }, transportGeneration = generation,
                parametersJson = ProbeInputJson.encode(inputs),
                authorizationTimestampMs = 900, authorizationExpiresAtMs = 2000
            )
            run = ProbeRun.created(creation, now)
            launch = ProbeRunLaunch(run, inputs)
        }
    }

    private class Sink : ProbeEventSink {
        val calls = mutableListOf<String>()
        val observations = mutableListOf<ProbeObservation>()
        override suspend fun writeAccepted(atMs: Long) { calls += "write:$atMs" }
        override suspend fun workerAccepted(atMs: Long) { calls += "accepted:$atMs" }
        override suspend fun transmitted(atMs: Long, evidence: ProbeObservation?) {
            calls += "tx:$atMs"
            evidence?.let(observations::add)
        }
        override suspend fun listening(atMs: Long) { calls += "listen:$atMs" }
        override suspend fun observation(observation: ProbeObservation) { observations += observation }
        override suspend fun completionAck(atMs: Long) { calls += "ack:$atMs" }
    }

    @Test
    fun schema2StartAloneSetsTxAndDecodedTextFansIntoWeakDetectionLinks() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val f = Fixture(CoroutineScope(backgroundScope.coroutineContext + dispatcher), inputs = TireKickerInputs())
            val frame = FlipperSubGhzDecodedFrame(
                4, 433920000, -55, 15, "Schrader TPMS", "Id:0x0DEADBEE\nBar:2.3\nTemp:21 C"
            )
            f.onDelay = { duration ->
                if (duration == 10L) f.decoded.emit(FlipperProbeDecodedFrame(frame, f.now))
            }
            var terminal: ProbeTerminal? = null
            var failure: Throwable? = null
            val job = launch {
                try {
                    terminal = f.executor.execute(f.launch, f.sink)
                } catch (error: Throwable) {
                    failure = error
                    throw error
                }
            }
            runCurrent()
            runCurrent()
            assertTrue("terminal=$terminal failure=$failure calls=${f.sink.calls} observations=${f.sink.observations}", f.writes.isNotEmpty())
            assertEquals(0x23, f.writes.single()[1].toInt() and 0xff)
            assertTrue(f.sink.calls.any { it.startsWith("write:") })
            assertFalse(f.sink.calls.any { it.startsWith("tx:") }) // socket and ACCEPTED are not TX
            f.messages.emit(result(f, FlipperProbeResultCode.ACCEPTED))
            runCurrent()
            assertFalse(f.sink.calls.any { it.startsWith("tx:") })

            f.messages.emit(rfOutput(f, start = true))
            runCurrent()
            assertTrue(f.sink.calls.any { it.startsWith("tx:") })
            val decoder = decoder(f)
            val storedFrame = FlipperSubGhzDecodedFrame(
                88, 315000000, -50, 15, "Schrader TPMS", "Id:0x1A2B3C4D\nBar:2.3\nTemp:21 C"
            )
            f.decoded.emit(FlipperProbeDecodedFrame(
                storedFrame, ++f.now, decoder.observation, listOf("ordinary-detection-id")
            ))
            f.messages.emit(decoder)
            runCurrent()
            f.messages.emit(result(f, FlipperProbeResultCode.COMPLETED))
            advanceUntilIdle()
            job.join()

            assertTrue(f.sink.calls.any { it.startsWith("accepted:") })
            assertTrue(f.sink.calls.any { it.startsWith("ack:") })
            val raw = f.sink.observations.single { it.kind == ProbeObservationKind.SUBGHZ_DECODER }
            val reading = f.sink.observations.single { it.kind == ProbeObservationKind.TPMS_READING }
            assertEquals("ordinary-detection-id", raw.detectionId)
            assertEquals("ordinary-detection-id", reading.detectionId)
            assertEquals(ProbeObservationCorrelation.OPERATION_TAGGED, reading.correlation)
            val payload = ProbeObservationJson.decode(reading.payloadJson) as ProbeObservationPayload.TpmsReading
            assertEquals("1A2B3C4D", payload.sensorId)
            assertEquals(230.0, payload.pressureKpa!!, 0.001)
            assertFalse(f.sink.observations.any { it.kind == ProbeObservationKind.RF_OUTPUT && it.substantiveEffect })
    }

    @Test
    fun coveredNoResponseCanCompleteWithoutTxOrEffectEvidence() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val f = Fixture(CoroutineScope(backgroundScope.coroutineContext + dispatcher), inputs = TireKickerInputs())
            var terminal: ProbeTerminal? = null
            val job = launch { terminal = f.executor.execute(f.launch, f.sink) }
            runCurrent()
            f.messages.emit(listenWindow(f, 1, 1, 315000000))
            f.messages.emit(listenWindow(f, 2, 1, 315000000))
            f.messages.emit(result(f, FlipperProbeResultCode.COMPLETED))
            advanceUntilIdle()
            job.join()
            assertEquals(ProbeRunLifecycle.COMPLETE, terminal?.lifecycle)
            assertEquals(ProbeObservationOutcome.NO_RESPONSE, summarizeProbeObservations(f.sink.observations))
            assertFalse(f.sink.calls.any { it.startsWith("tx:") })
            assertFalse(f.sink.observations.any { it.substantiveEffect })
            assertTrue(f.sink.calls.any { it.startsWith("ack:") })
    }

    @Test
    fun schema2LfOnlyHasExplicitNotApplicableObservation() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val f = Fixture(CoroutineScope(backgroundScope.coroutineContext + dispatcher), inputs = TireKickerInputs(frequencies = emptySet()))
            var terminal: ProbeTerminal? = null
            val job = launch { terminal = f.executor.execute(f.launch, f.sink) }
            runCurrent()
            f.messages.emit(result(f, FlipperProbeResultCode.COMPLETED))
            advanceUntilIdle()
            job.join()
            assertEquals(ProbeRunLifecycle.COMPLETE, terminal?.lifecycle)
            assertEquals(
                ProbeObservationOutcome.NOT_APPLICABLE,
                summarizeProbeObservations(f.sink.observations)
            )
    }

    @Test
    fun cancellationIsBehindAllChunksAndGenerationChangeInterruptsWithoutRetransmit() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val f = Fixture(CoroutineScope(backgroundScope.coroutineContext + dispatcher), inputs = TireKickerInputs())
            var terminal: ProbeTerminal? = null
            val job = launch { terminal = f.executor.execute(f.launch, f.sink) }
            runCurrent()
            runCurrent()
            assertTrue("terminal=$terminal writes=${f.writes.size}", f.executor.cancel(f.run.id))
            runCurrent()
            assertEquals(2, f.writes.size)
            assertEquals(0x23, f.writes[0][1].toInt() and 0xff)
            assertEquals(0x25, f.writes[1][1].toInt() and 0xff)
            assertFalse(f.executor.cancel("unknown-run"))
            f.messages.emit(result(f, FlipperProbeResultCode.CANCELLED))
            advanceUntilIdle()
            job.join()
            assertEquals(ProbeRunLifecycle.CANCELLED, terminal?.lifecycle)
            val writesBeforeDisconnect = f.writes.size
            assertFalse(f.executor.cancel(f.run.id))
            assertEquals(writesBeforeDisconnect, f.writes.size)

            val secondSink = Sink()
            val secondRun = f.run.copy(id = "second-generation-run", transportGeneration = 8)
            f.generationFlow.value = 8
            var secondTerminal: ProbeTerminal? = null
            val secondJob = launch {
                secondTerminal = f.executor.execute(ProbeRunLaunch(secondRun, f.launch.inputs), secondSink)
            }
            runCurrent()
            runCurrent()
            f.generationFlow.value = 9
            runCurrent()
            f.messages.emit(result(f, FlipperProbeResultCode.COMPLETED)) // same op ID, old generation
            advanceUntilIdle()
            secondJob.join()
            assertEquals(ProbeRunLifecycle.INTERRUPTED, secondTerminal?.lifecycle)
            assertEquals(3, f.writes.size) // one first request + cancel + one new request, never a resend
            assertFalse(secondSink.calls.any { it.startsWith("tx:") })
    }

    /** A terminal result from the old generation cannot complete an op-ID collision in the new one. */
    @Test
    fun staleGenerationAndLegacyBestEffortWindowsRemainUnknown() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val f = Fixture(
                CoroutineScope(backgroundScope.coroutineContext + dispatcher), schema = null, opId = 0,
                inputs = TireKickerInputs(
                    preListenMsPerFrequency = 10, postListenMsPerFrequency = 20,
                    frequencies = setOf(TpmsFrequency.MHZ_433_92)
                )
            )
            val frame = FlipperSubGhzDecodedFrame(
                4, 433920000, -55, 15, "Schrader TPMS", "Id:0x0DEADBEE\nBar:2.3\nTemp:21 C"
            )
            f.onDelay = { duration ->
                if (duration == 10L) f.decoded.emit(FlipperProbeDecodedFrame(frame, f.now))
            }
            var terminal: ProbeTerminal? = null
            var failure: Throwable? = null
            val job = launch {
                try {
                    terminal = f.executor.execute(f.launch, f.sink)
                } catch (error: Throwable) {
                    failure = error
                    throw error
                }
            }
            runCurrent()
            runCurrent()
            assertTrue("terminal=$terminal failure=$failure calls=${f.sink.calls} observations=${f.sink.observations}", f.writes.isNotEmpty())
            assertEquals(0x0e, f.writes.single()[1].toInt() and 0xff)
            assertArrayEquals(byteArrayOf(0xc4.toByte(), 0x09), f.writes.single().copyOfRange(4, 6))
            assertFalse(f.executor.cancel(f.run.id))
            // A firmware ProbeDone is legacy completion only, never RF output/effect evidence.
            f.messages.emit(FlipperMessage.ProbeDone(0x0e))
            advanceUntilIdle()
            job.join()
            assertEquals(ProbeRunLifecycle.COMPLETE, terminal?.lifecycle)
            assertTrue(f.sink.calls.any { it.startsWith("ack:") })
            assertFalse(f.sink.calls.any { it.startsWith("tx:") })
            val windows = f.sink.observations.filter { it.kind == ProbeObservationKind.TPMS_WINDOW }
            assertEquals(2, windows.size)
            assertTrue(windows.all { it.outcome == ProbeObservationOutcome.UNKNOWN })
            assertTrue("observations=${f.sink.observations}", f.sink.observations.any { it.kind == ProbeObservationKind.TPMS_READING })
            val reading = f.sink.observations.single { it.kind == ProbeObservationKind.TPMS_READING }
            assertEquals(ProbeObservationCorrelation.TIME_WINDOW, reading.correlation)
            assertNull(reading.detectionId)
            assertEquals(ProbeObservationOutcome.OBSERVED, summarizeProbeObservations(f.sink.observations))
    }

    @Test
    fun newerCorrelatedCollectorCannotConsumeLegacyTerminalFirst() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val f = Fixture(CoroutineScope(backgroundScope.coroutineContext + dispatcher))
        var correlatedTerminal: ProbeTerminal? = null
        var legacyTerminal: ProbeTerminal? = null
        val correlatedJob = launch { correlatedTerminal = f.executor.execute(f.launch, f.sink) }
        runCurrent()
        val legacySink = Sink()
        val legacyJob = launch {
            legacyTerminal = f.executor.execute(legacyLaunch(f), legacySink)
        }
        runCurrent()

        // The newer correlated collector is subscribed first for this legacy-only frame.
        f.messages.emit(FlipperMessage.ProbeDone(f.launch.inputs.innerType))
        runCurrent()
        assertEquals(ProbeRunLifecycle.COMPLETE, legacyTerminal?.lifecycle)
        f.messages.emit(result(f, FlipperProbeResultCode.COMPLETED))
        advanceUntilIdle()
        correlatedJob.join()
        legacyJob.join()

        assertEquals(ProbeRunLifecycle.COMPLETE, correlatedTerminal?.lifecycle)
        assertEquals(1, legacySink.calls.count { it.startsWith("ack:") })
        assertEquals(1, f.sink.calls.count { it.startsWith("ack:") })
    }

    @Test
    fun olderLegacyCollectorCannotConsumeCorrelatedTerminalFirst() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val f = Fixture(CoroutineScope(backgroundScope.coroutineContext + dispatcher))
        val legacySink = Sink()
        var legacyTerminal: ProbeTerminal? = null
        var correlatedTerminal: ProbeTerminal? = null
        val legacyJob = launch {
            legacyTerminal = f.executor.execute(legacyLaunch(f), legacySink)
        }
        runCurrent()
        val correlatedJob = launch { correlatedTerminal = f.executor.execute(f.launch, f.sink) }
        runCurrent()

        // The older legacy collector is subscribed first for this correlated-only frame.
        f.messages.emit(result(f, FlipperProbeResultCode.COMPLETED))
        runCurrent()
        assertEquals(ProbeRunLifecycle.COMPLETE, correlatedTerminal?.lifecycle)
        f.messages.emit(FlipperMessage.ProbeDone(f.launch.inputs.innerType))
        advanceUntilIdle()
        correlatedJob.join()
        legacyJob.join()

        assertEquals(ProbeRunLifecycle.COMPLETE, legacyTerminal?.lifecycle)
        assertEquals(1, legacySink.calls.count { it.startsWith("ack:") })
        assertEquals(1, f.sink.calls.count { it.startsWith("ack:") })
    }

    @Test
    fun overlappingCollectorsChargeEachCorrelatedObservationOnce() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val f = Fixture(CoroutineScope(backgroundScope.coroutineContext + dispatcher))
        val legacySink = Sink()
        var legacyTerminal: ProbeTerminal? = null
        var correlatedTerminal: ProbeTerminal? = null
        val legacyJob = launch {
            legacyTerminal = f.executor.execute(legacyLaunch(f), legacySink)
        }
        runCurrent()
        val correlatedJob = launch { correlatedTerminal = f.executor.execute(f.launch, f.sink) }
        runCurrent()

        repeat(FlipperProbeProtocol.MAX_OBSERVATIONS / 2 + 1) { index ->
            val bytes = "log-$index".toByteArray()
            f.messages.emit(FlipperMessage.ProbeObservation(FlipperProbeObservation(
                opId = f.run.wireOperationId!!, schema = f.run.schemaVersion!!, innerType = 0x0e,
                observationType = 0, flags = 1, observedUptimeMs = index.toLong(),
                dataLength = bytes.size, data = FlipperProbeObservationData.RunLogText(String(bytes)),
                rawData = bytes
            )))
        }
        runCurrent()
        f.messages.emit(result(f, FlipperProbeResultCode.COMPLETED))
        f.messages.emit(FlipperMessage.ProbeDone(f.launch.inputs.innerType))
        advanceUntilIdle()
        correlatedJob.join()
        legacyJob.join()

        assertEquals(ProbeRunLifecycle.COMPLETE, correlatedTerminal?.lifecycle)
        assertFalse(correlatedTerminal?.detail.orEmpty().contains("observations dropped"))
        assertEquals(
            FlipperProbeProtocol.MAX_OBSERVATIONS / 2 + 1,
            f.sink.observations.count { it.kind == ProbeObservationKind.RUN_LOG }
        )
    }

    private fun legacyLaunch(f: Fixture): ProbeRunLaunch {
        val run = f.run.copy(
            id = "${f.run.id}-legacy", executionMode = ProbeExecutionMode.LEGACY,
            schemaVersion = null, wireOperationId = null
        )
        return ProbeRunLaunch(run, f.launch.inputs)
    }

    @Test
    fun decodeOutsideSelectedFrequencyOrWindowIsNotEvidenceAndWriteFailureIsBounded() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val f = Fixture(
                CoroutineScope(backgroundScope.coroutineContext + dispatcher), schema = null, opId = 0, writeResult = { false },
                inputs = TireKickerInputs(preListenMsPerFrequency = 0, postListenMsPerFrequency = 0)
            )
            var terminal: ProbeTerminal? = null
            val job = launch { terminal = f.executor.execute(f.launch, f.sink) }
            advanceUntilIdle()
            job.join()
            assertEquals(ProbeRunLifecycle.REFUSED, terminal?.lifecycle)
            assertTrue(f.sink.observations.all { it.kind == ProbeObservationKind.TPMS_WINDOW })
    }

    private fun payload(bytes: ByteArray, type: Int): ByteArray =
        byteArrayOf(1, type.toByte(), (bytes.size and 0xff).toByte(), (bytes.size ushr 8).toByte()) + bytes

    private fun le(size: Int): ByteBuffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    private fun result(f: Fixture, code: FlipperProbeResultCode): FlipperMessage {
        val body = le(13).putInt(f.run.wireOperationId!!.toInt())
            .put(f.run.schemaVersion!!.toByte()).put(0x0e).put(code.wireValue.toByte()).put(0)
            .putInt(123).put(0).array()
        return FlipperProtocol.parseMessage(payload(body, 0x43))!!
    }

    private fun rfOutput(f: Fixture, start: Boolean): FlipperMessage {
        val data = le(8).put(if (start) 1 else 2).putInt(125000).putShort(2500).put(0).array()
        val body = le(22).putInt(f.run.wireOperationId!!.toInt()).put(f.run.schemaVersion!!.toByte())
            .put(0x0e).put(4).put(1).putInt(100).putShort(8).put(data).array()
        return FlipperProtocol.parseMessage(payload(body, 0x44))!!
    }

    @Test
    fun completeWindowWithEmittedDecoderFramesIsNotNoResponse() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val f = Fixture(
            CoroutineScope(backgroundScope.coroutineContext + dispatcher),
            inputs = TireKickerInputs(frequencies = setOf(TpmsFrequency.MHZ_315))
        )
        var terminal: ProbeTerminal? = null
        val job = launch { terminal = f.executor.execute(f.launch, f.sink) }
        runCurrent()
        f.messages.emit(listenWindow(f, 1, 1, 315000000))
        f.messages.emit(listenWindow(f, 2, 1, 315000000, emittedFrames = 3))
        f.messages.emit(result(f, FlipperProbeResultCode.COMPLETED))
        advanceUntilIdle()
        job.join()
        assertEquals(ProbeRunLifecycle.COMPLETE, terminal?.lifecycle)
        val windows = f.sink.observations.filter { it.kind == ProbeObservationKind.TPMS_WINDOW }
        assertEquals(
            listOf(ProbeObservationOutcome.NO_RESPONSE, ProbeObservationOutcome.UNKNOWN), windows.map { it.outcome }
        )
        assertEquals(ProbeObservationOutcome.UNKNOWN, summarizeProbeObservations(f.sink.observations, f.run))
    }

    @Test
    fun summaryWithRunIsUnknownWhenASelectedFrequencyHasNoWindow() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        // Default inputs select both frequencies; only 315 MHz windows arrive.
        val f = Fixture(CoroutineScope(backgroundScope.coroutineContext + dispatcher), inputs = TireKickerInputs())
        assertTrue((f.launch.inputs as TireKickerInputs).frequencies.size > 1)
        val job = launch { f.executor.execute(f.launch, f.sink) }
        runCurrent()
        f.messages.emit(listenWindow(f, 1, 1, 315000000))
        f.messages.emit(listenWindow(f, 2, 1, 315000000))
        f.messages.emit(result(f, FlipperProbeResultCode.COMPLETED))
        advanceUntilIdle()
        job.join()
        // Without the run the stored windows alone look fully covered.
        assertEquals(ProbeObservationOutcome.NO_RESPONSE, summarizeProbeObservations(f.sink.observations))
        assertEquals(ProbeObservationOutcome.UNKNOWN, summarizeProbeObservations(f.sink.observations, f.run))
    }

    @Test
    fun decoderEvidenceIsMappedInMessageOrderAndOnlyOnce() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val f = Fixture(CoroutineScope(backgroundScope.coroutineContext + dispatcher), inputs = TireKickerInputs())
        val job = launch { f.executor.execute(f.launch, f.sink) }
        runCurrent()
        val decoder = decoder(f)
        val evidence = FlipperProbeDecodedFrame(
            FlipperSubGhzDecodedFrame(88, 315000000, -50, 15, "Schrader TPMS", "Id:0x1A2B3C4D\nBar:2.3\nTemp:21 C"),
            ++f.now, decoder.observation, listOf("ordinary-detection-id")
        )
        // The decoded-frame flow has delivered nothing yet; only the ordered message path has it.
        f.decodedByObservation[decoder.observation] = evidence
        f.messages.emit(decoder)
        assertEquals(1, f.sink.observations.count { it.kind == ProbeObservationKind.TPMS_READING })
        // The late copy on the unordered flow must not be stored (or counted as a dropped duplicate).
        f.decoded.emit(evidence)
        f.messages.emit(result(f, FlipperProbeResultCode.COMPLETED))
        advanceUntilIdle()
        job.join()
        assertEquals(1, f.sink.observations.count { it.kind == ProbeObservationKind.TPMS_READING })
        assertEquals(1, f.sink.observations.count { it.kind == ProbeObservationKind.SUBGHZ_DECODER })
    }

    @Test
    fun refusedLegacyTireKickerRecordsNoPostWindowEvidence() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val f = Fixture(
            CoroutineScope(backgroundScope.coroutineContext + dispatcher), schema = null, opId = 0,
            inputs = TireKickerInputs(
                preListenMsPerFrequency = 10, postListenMsPerFrequency = 20,
                frequencies = setOf(TpmsFrequency.MHZ_433_92)
            )
        )
        val delays = mutableListOf<Long>()
        f.onDelay = { delays += it }
        var terminal: ProbeTerminal? = null
        val job = launch { terminal = f.executor.execute(f.launch, f.sink) }
        runCurrent()
        runCurrent()
        assertTrue(f.writes.isNotEmpty())
        f.messages.emit(FlipperMessage.Error(3, "not armed"))
        advanceUntilIdle()
        job.join()
        assertEquals(ProbeRunLifecycle.REFUSED, terminal?.lifecycle)
        assertEquals(listOf(10L), delays)
        assertTrue(f.sink.observations.none { it.phase == ProbeObservationPhase.FOLLOW_UP })
    }

    private fun listenWindow(
        f: Fixture, phase: Int, status: Int, frequency: Long, emittedFrames: Int = 0
    ): FlipperMessage {
        val data = le(11).put(phase.toByte()).put(status.toByte()).putInt(frequency.toInt())
            .putShort(500).put(emittedFrames.toByte()).putShort(1).array()
        val body = le(25).putInt(f.run.wireOperationId!!.toInt()).put(f.run.schemaVersion!!.toByte())
            .put(0x0e).put(5).put(1).putInt(90).putShort(11).put(data).array()
        return FlipperProtocol.parseMessage(payload(body, 0x44))!!
    }

    private fun decoder(f: Fixture): FlipperMessage.ProbeObservation {
        val text = "Id:0x1A2B3C4D\nBar:2.3\nTemp:21 C".toByteArray()
        val data = le(23 + text.size).putInt(315000000).put((-50).toByte()).put(15)
            .put(text.size.toByte()).put("Schrader TPMS".toByteArray().copyOf(16)).put(text).array()
        val body = le(14 + data.size).putInt(f.run.wireOperationId!!.toInt())
            .put(f.run.schemaVersion!!.toByte()).put(0x0e).put(3).put(1).putInt(88)
            .putShort(data.size.toShort()).put(data).array()
        return FlipperProtocol.parseMessage(payload(body, 0x44)) as FlipperMessage.ProbeObservation
    }
}
