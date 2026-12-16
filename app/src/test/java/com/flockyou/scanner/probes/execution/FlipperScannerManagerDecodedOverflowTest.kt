package com.flockyou.scanner.probes.execution

import android.content.Context
import com.flockyou.detection.tpms.TpmsMonitor
import com.flockyou.scanner.flipper.*
import io.mockk.every
import io.mockk.mockk
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class FlipperScannerManagerDecodedOverflowTest {
    @After fun clearMocks() = io.mockk.unmockkAll()

    private class Sink : ProbeEventSink {
        val observations = mutableListOf<ProbeObservation>()
        override suspend fun writeAccepted(atMs: Long) {}
        override suspend fun workerAccepted(atMs: Long) {}
        override suspend fun transmitted(atMs: Long, evidence: ProbeObservation?) {
            evidence?.let(observations::add)
        }
        override suspend fun listening(atMs: Long) {}
        override suspend fun observation(observation: ProbeObservation) { observations += observation }
        override suspend fun completionAck(atMs: Long) {}
    }

    @Test
    fun rawTpmsObservationSurvivesDecodedOverflowWithoutDuplicateDelivery() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val settings = mockk<FlipperSettingsRepository>(relaxed = true)
        every { settings.settings } returns flowOf(FlipperSettings())
        val manager = FlipperScannerManager(
            mockk<Context>(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            settings, mockk(relaxed = true), mockk(relaxed = true), mockk<TpmsMonitor>(relaxed = true)
        )
        val generation = MutableStateFlow(7L)
        val client = mockk<FlipperClient>(relaxUnitFun = true)
        every { client.transportGeneration } returns generation
        every { client.sendRawCommand(any()) } returns true
        manager.javaClass.getDeclaredField("flipperClient").apply {
            isAccessible = true
            set(manager, client)
        }
        val inputs = TireKickerInputs(
            preListenMsPerFrequency = 0, postListenMsPerFrequency = 0,
            frequencies = setOf(TpmsFrequency.MHZ_315)
        )
        val run = ProbeRun.created(ProbeRunCreation(
            id = "decoded-overflow", probeId = inputs.probeId,
            executorKind = ProbeExecutorKind.FLIPPER,
            radioResource = ProbeRadioResource.FLIPPER_RFID_LF_AND_CC1101,
            ownerKey = "ui.flipper", executionMode = ProbeExecutionMode.CORRELATED,
            schemaVersion = 2, wireOperationId = 42, transportGeneration = 7,
            parametersJson = ProbeInputJson.encode(inputs),
            authorizationTimestampMs = 900, authorizationExpiresAtMs = 20_000
        ), 1000)
        val executor = FlipperProbeExecutor(
            manager, CoroutineScope(backgroundScope.coroutineContext + dispatcher), { 1000L }, {}
        )
        val sink = Sink()
        var terminal: ProbeTerminal? = null
        val job = launch { terminal = executor.execute(ProbeRunLaunch(run, inputs), sink) }
        runCurrent()

        // No scheduler yield: the first valid frame is evicted by the 33rd decoded fanout.
        repeat(33) { index ->
            val sensor = if (index == 0) "0DEADBEE" else "%08X".format(index + 1)
            dispatch(manager, decoder(run, sensor, uptime = 100L + index))
        }
        runCurrent()
        assertEquals(33, sink.observations.count { it.kind == ProbeObservationKind.SUBGHZ_DECODER })
        assertEquals(33, sink.observations.count { it.kind == ProbeObservationKind.TPMS_READING })
        val recovered = sink.observations.filter { it.kind == ProbeObservationKind.TPMS_READING }
            .map { ProbeObservationJson.decode(it.payloadJson) as ProbeObservationPayload.TpmsReading }
            .single { it.sensorId == "0DEADBEE" }
        assertEquals(230.0, recovered.pressureKpa!!, 0.001)

        rawMessages(manager).emit(listenWindow(run, phase = 1))
        rawMessages(manager).emit(listenWindow(run, phase = 2))
        rawMessages(manager).emit(result(run, FlipperProbeResultCode.COMPLETED))
        advanceUntilIdle()
        job.join()
        assertEquals(ProbeRunLifecycle.COMPLETE, terminal?.lifecycle)
        assertTrue("terminal=$terminal", terminal?.detail?.contains("observations dropped") == true)
        assertEquals(ProbeObservationOutcome.OBSERVED, summarizeProbeObservations(sink.observations))
    }

    @Test
    fun rawObservationWithoutOverflowIsDeliveredOnce() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val settings = mockk<FlipperSettingsRepository>(relaxed = true)
        every { settings.settings } returns flowOf(FlipperSettings())
        val manager = FlipperScannerManager(
            mockk<Context>(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            settings, mockk(relaxed = true), mockk(relaxed = true), mockk<TpmsMonitor>(relaxed = true)
        )
        val client = mockk<FlipperClient>(relaxUnitFun = true)
        every { client.transportGeneration } returns MutableStateFlow(7L)
        every { client.sendRawCommand(any()) } returns true
        manager.javaClass.getDeclaredField("flipperClient").apply {
            isAccessible = true
            set(manager, client)
        }
        val inputs = TireKickerInputs(
            preListenMsPerFrequency = 0, postListenMsPerFrequency = 0,
            frequencies = setOf(TpmsFrequency.MHZ_315)
        )
        val run = ProbeRun.created(ProbeRunCreation(
            id = "decoded-dedupe", probeId = inputs.probeId,
            executorKind = ProbeExecutorKind.FLIPPER,
            radioResource = ProbeRadioResource.FLIPPER_RFID_LF_AND_CC1101,
            ownerKey = "ui.flipper", executionMode = ProbeExecutionMode.CORRELATED,
            schemaVersion = 2, wireOperationId = 42, transportGeneration = 7,
            parametersJson = ProbeInputJson.encode(inputs),
            authorizationTimestampMs = 900, authorizationExpiresAtMs = 20_000
        ), 1000)
        val executor = FlipperProbeExecutor(
            manager, CoroutineScope(backgroundScope.coroutineContext + dispatcher), { 1000L }, {}
        )
        val sink = Sink()
        var terminal: ProbeTerminal? = null
        val job = launch { terminal = executor.execute(ProbeRunLaunch(run, inputs), sink) }
        runCurrent()
        dispatch(manager, decoder(run, "0DEADBEE", 100))
        runCurrent()
        rawMessages(manager).emit(result(run, FlipperProbeResultCode.COMPLETED))
        advanceUntilIdle()
        job.join()
        assertEquals(1, sink.observations.count { it.kind == ProbeObservationKind.SUBGHZ_DECODER })
        assertEquals(1, sink.observations.count { it.kind == ProbeObservationKind.TPMS_READING })
        assertFalse(terminal?.detail?.contains("observations dropped") == true)
    }

    private suspend fun dispatch(manager: FlipperScannerManager, message: FlipperMessage.ProbeObservation) {
        callSuspend(manager, "handleFlipperMessage", message)
        rawMessages(manager).emit(message)
    }

    @Suppress("UNCHECKED_CAST")
    private fun rawMessages(manager: FlipperScannerManager): MutableSharedFlow<FlipperMessage> =
        manager.javaClass.getDeclaredField("_probeMessages").apply { isAccessible = true }
            .get(manager) as MutableSharedFlow<FlipperMessage>

    private suspend fun callSuspend(receiver: Any, name: String, vararg args: Any?) =
        suspendCoroutine<Unit> { continuation: Continuation<Unit> ->
            val method = receiver.javaClass.declaredMethods.single {
                it.name == name && it.parameterTypes.size == args.size + 1
            }
            method.isAccessible = true
            val immediate = method.invoke(receiver, *args, continuation)
            if (immediate !== COROUTINE_SUSPENDED) continuation.resume(Unit)
        }

    private fun payload(bytes: ByteArray, type: Int): ByteArray =
        byteArrayOf(1, type.toByte(), (bytes.size and 0xff).toByte(), (bytes.size ushr 8).toByte()) + bytes

    private fun le(size: Int): ByteBuffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    private fun decoder(run: ProbeRun, sensor: String, uptime: Long): FlipperMessage.ProbeObservation {
        val text = "Id:0x$sensor\nBar:2.3\nTemp:21 C".toByteArray()
        val data = le(23 + text.size).putInt(315000000).put((-50).toByte()).put(15)
            .put(text.size.toByte()).put("Schrader TPMS".toByteArray().copyOf(16)).put(text).array()
        val body = le(14 + data.size).putInt(run.wireOperationId!!.toInt()).put(run.schemaVersion!!.toByte())
            .put(0x0e).put(3).put(1).putInt(uptime.toInt()).putShort(data.size.toShort()).put(data).array()
        return FlipperProtocol.parseMessage(payload(body, 0x44)) as FlipperMessage.ProbeObservation
    }

    private fun result(run: ProbeRun, code: FlipperProbeResultCode): FlipperMessage {
        val body = le(13).putInt(run.wireOperationId!!.toInt()).put(run.schemaVersion!!.toByte())
            .put(0x0e).put(code.wireValue.toByte()).put(0).putInt(123).put(0).array()
        return FlipperProtocol.parseMessage(payload(body, 0x43))!!
    }

    private fun listenWindow(run: ProbeRun, phase: Int): FlipperMessage {
        val data = le(11).put(phase.toByte()).put(1).putInt(315000000).putShort(500).put(0).putShort(1).array()
        val body = le(25).putInt(run.wireOperationId!!.toInt()).put(run.schemaVersion!!.toByte())
            .put(0x0e).put(5).put(1).putInt(90).putShort(11).put(data).array()
        return FlipperProtocol.parseMessage(payload(body, 0x44))!!
    }
}
