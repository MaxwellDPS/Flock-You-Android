package com.flockyou.scanner.probes.execution

import com.flockyou.detection.tpms.TpmsFrameParser
import com.flockyou.scanner.flipper.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import javax.inject.Inject
import javax.inject.Singleton

/** Real Flipper adapter moved out of the ViewModel. No executor path automatically retransmits. */
@Singleton
class FlipperProbeExecutor @Inject constructor(
    private val manager: FlipperScannerManager
) : ProbeExecutor {
    override val kind = ProbeExecutorKind.FLIPPER

    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var writer = FlipperProbeWriteActor(scope)
    private val tracker = FlipperProbeOperationTracker()
    private val activeRuns = java.util.concurrent.ConcurrentHashMap<String, ActiveRun>()
    private var clock: () -> Long = System::currentTimeMillis
    private var delayMs: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) }

    internal constructor(
        manager: FlipperScannerManager,
        testScope: CoroutineScope,
        clock: () -> Long,
        delayMs: suspend (Long) -> Unit
    ) : this(manager) {
        val productionScope = scope
        scope = testScope
        writer = FlipperProbeWriteActor(testScope)
        productionScope.cancel()
        this.clock = clock
        this.delayMs = delayMs
    }

    /** Generate from the current tracker's bounded outstanding set; IDs are generation-local. */
    fun nextOperationId(client: FlipperClient): Long = synchronized(tracker) {
        tracker.advanceGeneration(client.transportGeneration.value)
        FlipperProbeProtocol.nextOperationId(tracker.outstanding.firstOrNull { it.isV2 }?.opId)
    }

    override suspend fun execute(launch: ProbeRunLaunch, sink: ProbeEventSink): ProbeTerminal {
        val run = launch.run
        val client = manager.client ?: return refused(WRITE_FAILED, "Flipper is not connected")
        val currentGeneration = client.transportGeneration.value
        if (run.transportGeneration != null && run.transportGeneration != currentGeneration) {
            return ProbeTerminal(ProbeRunLifecycle.INTERRUPTED, detail = "Transport changed before request write")
        }
        val params = try {
            if (run.executionMode == ProbeExecutionMode.CORRELATED) {
                launch.inputs.correlatedParameters(run.schemaVersion ?: FlipperProbeProtocol.SCHEMA)
            } else launch.inputs.legacyParameters()
        } catch (e: IllegalArgumentException) {
            return refused(ProbeExecutorLocalError.UNSUPPORTED_INPUT, e.message ?: "Invalid typed inputs")
        }
        val operation = synchronized(tracker) {
            tracker.advanceGeneration(currentGeneration)
            if (run.executionMode == ProbeExecutionMode.CORRELATED) {
                tracker.registerV2(run.wireOperationId ?: return@synchronized null, run.innerType(launch.inputs),
                    run.schemaVersion ?: FlipperProbeProtocol.SCHEMA)
            } else tracker.registerLegacy(run.innerType(launch.inputs))
        } ?: return refused(ProbeExecutorLocalError.SERIALIZER_BUSY, "Flipper operation slot is busy")

        val active = ActiveRun(launch, sink, operation)
        if (activeRuns.putIfAbsent(run.id, active) != null) {
            synchronized(tracker) { tracker.abandon(operation) }
            return refused(ProbeExecutorLocalError.SERIALIZER_BUSY, "Run already executing")
        }
        val frames = try {
            if (operation.isV2) {
                FlipperProbeProtocol.createRequestFrames(operation.opId, operation.innerType, params,
                    operation.requestedSchema)
            } else listOf(FlipperProbeProtocol.createLegacyRequest(operation.innerType, params))
        } catch (e: IllegalArgumentException) {
            cleanup(active)
            return refused(ProbeExecutorLocalError.UNSUPPORTED_INPUT, e.message ?: "Invalid probe body")
        }

        val remote = CompletableDeferred<RemoteCompletion>()
        val collector = scope.async(start = CoroutineStart.UNDISPATCHED) {
            collectInputs(client, active, remote)
        }
        try {
            if (isLocalWindowProbe(launch)) runLocalWindows(active, ProbeObservationPhase.BASELINE)
            val timeout = if (operation.isV2) launch.deadlineMs else LEGACY_DEADLINE_MS
            val deadlineStartedAt = clock()
            val sent = enqueueRequest(client, active, frames)
            val completion = if (!sent) {
                if (client.transportGeneration.value != operation.generation) {
                    RemoteCompletion(ProbeTerminal(ProbeRunLifecycle.INTERRUPTED,
                        detail = "Transport changed during request write"), false)
                } else RemoteCompletion(refused(WRITE_FAILED, "Flipper request write failed"), false)
            } else {
                val remaining = (timeout - (clock() - deadlineStartedAt)).coerceAtLeast(1L)
                withTimeoutOrNull(remaining) { remote.await() } ?: RemoteCompletion(
                    ProbeTerminal(ProbeRunLifecycle.TIMED_OUT, FlipperProtocolError.TIMEOUT,
                        "No matching Flipper terminal before deadline"), false
                )
            }
            // Old peers/schema 1 have no operation-tagged receive schedule. Complete the explicit
            // bounded app-side post windows before finishing even when NO_RESPONSE is UNKNOWN.
            // A refused, interrupted or cancelled request never transmitted: a post window then
            // would label unrelated traffic as POST evidence. A timeout leaves TX state unknown,
            // so its bounded post windows are still recorded (as TIME_WINDOW / UNKNOWN coverage).
            val mayHaveTransmitted = completion.terminal.lifecycle == ProbeRunLifecycle.COMPLETE ||
                completion.terminal.lifecycle == ProbeRunLifecycle.TIMED_OUT
            if (sent && isLocalWindowProbe(launch)) {
                if (mayHaveTransmitted) runLocalWindows(active, ProbeObservationPhase.FOLLOW_UP)
            } else if (sent && launch.inputs is TireKickerInputs &&
                launch.inputs.frequencies.isEmpty() && run.schemaVersion == FlipperProbeProtocol.SCHEMA_2
            ) {
                // The peer emits no window for an empty mask; retain the explicit local LF-only outcome.
                runLocalWindows(active, ProbeObservationPhase.BASELINE)
            }
            return completion.terminal.withDroppedDetail(active)
        } finally {
            collector.cancel()
            cleanup(active)
        }
    }

    override fun cancel(runId: String): Boolean {
        val active = activeRuns[runId] ?: return false
        if (!active.operation.isV2) return false
        synchronized(active) {
            if (remoteReceived(active)) return false
            val marked = synchronized(tracker) { tracker.markCancelling(active.operation.opId) }
            if (!marked && !active.cancelRequested) return false
            active.cancelRequested = true
            return enqueueCancelIfRequestQueued(active, manager.client ?: return false)
        }
    }

    override fun recover(ownerKey: String) {
        // Normally empty after process death. Abandon correlation only; recovery of Room rows is
        // owned by the application coordinator and never reconstructs/retransmits an operation.
        activeRuns.values.filter { it.launch.run.ownerKey == ownerKey }.forEach { active ->
            synchronized(tracker) { tracker.abandon(active.operation) }
        }
    }

    private suspend fun enqueueRequest(
        client: FlipperClient,
        active: ActiveRun,
        frames: List<ByteArray>
    ): Boolean {
        val request = FlipperProbeWriteActor.Write.Request(
            generation = active.operation.generation,
            currentGeneration = { client.transportGeneration.value },
            writeFrame = client::sendRawCommand,
            frames = frames,
            onFirstWriteAccepted = {
                scope.launch(start = CoroutineStart.UNDISPATCHED) { active.sink.writeAccepted(clock()) }
            }
        )
        var queued: Boolean
        synchronized(active) {
            active.requestQueued = true
            queued = writer.trySend(request)
            if (!queued) request.completion.complete(false)
            if (active.cancelRequested) enqueueCancelIfRequestQueued(active, client)
        }
        return request.completion.await()
    }

    private fun enqueueCancelIfRequestQueued(active: ActiveRun, client: FlipperClient): Boolean {
        if (!active.requestQueued) return true // enqueueRequest sends it immediately after the request
        if (active.cancelEnqueued) return true
        val queued = writer.trySend(
            FlipperProbeWriteActor.Write.Cancel(
                active.operation.generation,
                { client.transportGeneration.value },
                client::sendRawCommand,
                FlipperProbeProtocol.createCancel(active.operation.opId)
            )
        )
        if (queued) active.cancelEnqueued = true
        return queued
    }

    private suspend fun collectInputs(
        client: FlipperClient,
        active: ActiveRun,
        remote: CompletableDeferred<RemoteCompletion>
    ) {
        // Assigned before constructing the cold merged inputs, hence before every frame write.
        active.remote = remote
        val messages = manager.probeMessages.map { RunInput.Message(it) }
        val frames = manager.probeDecodedFrames.map { RunInput.Decoded(it) }
        val generations = client.transportGeneration.drop(1).map { RunInput.Generation(it) }
        merge(messages, frames, generations).collect { input ->
            if (remote.isCompleted && active.operation.isV2 && input !is RunInput.Decoded) return@collect
            when (input) {
                is RunInput.Generation -> {
                    if (input.value != active.operation.generation) completeInterrupted(active, input.value)
                }
                is RunInput.Message -> {
                    if (client.transportGeneration.value != active.operation.generation) {
                        completeInterrupted(active, client.transportGeneration.value)
                        if (remote.isCompleted) return@collect
                    }
                    handleMessage(active, input.value)
                }
                is RunInput.Decoded -> handleDecoded(active, input.value)
            }
        }
    }

    private fun completeInterrupted(active: ActiveRun, newGeneration: Long) {
        val event = synchronized(tracker) {
            tracker.advanceGeneration(newGeneration)
        }.firstOrNull { sameOperation(it.operation, active.operation) }
        if (event != null || active.operation.generation != newGeneration) {
            active.remote.completeIfFirst(
                RemoteCompletion(ProbeTerminal(ProbeRunLifecycle.INTERRUPTED,
                    detail = "Transport/firmware changed; not retransmitted automatically"), false)
            )
        }
    }

    private suspend fun handleMessage(active: ActiveRun, message: FlipperMessage) {
        // accept() mutates/removes the tracker's shared operation. A non-owning collector must not
        // consume the event before the collector which will route it to that operation's run.
        if (!addressesOperation(message, active.operation)) return
        val event = synchronized(tracker) { tracker.accept(message) } ?: return
        if (!sameOperation(event.operation, active.operation)) return
        active.observationsDropped = active.observationsDropped || event.operation.observationsDropped
        when (event) {
            is FlipperProbeOperationTracker.Event.Accepted -> active.sink.workerAccepted(clock())
            is FlipperProbeOperationTracker.Event.Observed -> {
                val observation = (message as FlipperMessage.ProbeObservation).observation
                // Manager stores decoder evidence before publishing this raw message, and messages
                // are ordered against the terminal result while the separate decoded-frame flow is
                // not. Map the evidence here, in message order, so a terminal or RF STOP in the same
                // notification cannot overtake it; the decoded-frame flow copy is then a no-op.
                if (observation.data is FlipperProbeObservationData.SubGhzDecoderText) {
                    manager.decodedFrameFor(observation)?.let { handleDecoded(active, it) }
                    return
                }
                mapObservation(active, observation)?.let { mapped ->
                    if (mapped.first == ProbeObservationKind.RF_OUTPUT) {
                        val data = observation.data as FlipperProbeObservationData.RfOutput
                        val domain = mapped.second
                        if (observation.schema == FlipperProbeProtocol.SCHEMA_2 && data.isStart) {
                            active.phase = ProbeObservationPhase.TRANSMIT
                            active.sink.transmitted(clock(), domain)
                        } else {
                            if (!data.isStart) active.phase = ProbeObservationPhase.FOLLOW_UP
                            active.sink.observation(domain)
                        }
                    } else active.sink.observation(mapped.second)
                }
            }
            is FlipperProbeOperationTracker.Event.LegacyDone -> {
                active.sink.completionAck(clock())
                active.remote.completeIfFirst(RemoteCompletion(ProbeTerminal.complete(), true))
            }
            is FlipperProbeOperationTracker.Event.LegacyRefused -> active.remote.completeIfFirst(
                RemoteCompletion(refused(event.error.code, event.error.message), false)
            )
            is FlipperProbeOperationTracker.Event.Interrupted -> active.remote.completeIfFirst(
                RemoteCompletion(ProbeTerminal(ProbeRunLifecycle.INTERRUPTED), false)
            )
            is FlipperProbeOperationTracker.Event.Terminal -> {
                val result = event.result
                if (result.result == FlipperProbeResultCode.COMPLETED) active.sink.completionAck(clock())
                val terminal = when (result.result) {
                    FlipperProbeResultCode.COMPLETED -> ProbeTerminal.complete()
                    FlipperProbeResultCode.REFUSED -> refused(result.errorCode, result.detail)
                    FlipperProbeResultCode.CANCELLED -> ProbeTerminal(ProbeRunLifecycle.CANCELLED,
                        result.errorCode.takeIf { it != 0 }, result.detail)
                    FlipperProbeResultCode.TIMEOUT -> ProbeTerminal(ProbeRunLifecycle.TIMED_OUT,
                        result.errorCode, result.detail.ifBlank { "Probe timed out on the Flipper" })
                    FlipperProbeResultCode.INTERRUPTED -> ProbeTerminal(ProbeRunLifecycle.INTERRUPTED,
                        result.errorCode.takeIf { it != 0 }, result.detail)
                    FlipperProbeResultCode.ACCEPTED -> return
                }
                active.remote.completeIfFirst(RemoteCompletion(terminal, result.result == FlipperProbeResultCode.COMPLETED))
            }
        }
    }

    private suspend fun handleDecoded(active: ActiveRun, evidence: FlipperProbeDecodedFrame) {
        val inputs = active.launch.inputs as? TireKickerInputs ?: return
        val source = evidence.sourceObservation
        // Operation evidence can arrive twice (ordered message path and decoded-frame flow).
        if (source != null && !active.mappedDecoded.add(evidence)) return
        val local = active.localWindow
        val phase: ProbeObservationPhase
        val listenPhase: ProbeTpmsListenPhase
        val started: Long?
        val ended: Long?
        val correlation: ProbeObservationCorrelation
        if (source != null && active.operation.isV2) {
            if (remoteReceived(active) || source.opId != active.operation.opId ||
                source.schema != active.operation.requestedSchema || source.innerType != active.operation.innerType ||
                source.observedUptimeMs !in 0..0xffff_ffffL
            ) return
            phase = active.phase
            listenPhase = if (phase == ProbeObservationPhase.BASELINE) ProbeTpmsListenPhase.PRE
            else ProbeTpmsListenPhase.POST
            started = null
            ended = null
            correlation = if (source.operationTagged) ProbeObservationCorrelation.OPERATION_TAGGED
            else ProbeObservationCorrelation.TIME_WINDOW
        } else if (local != null && evidence.receivedAtMs >= local.startedAtMs &&
            evidence.receivedAtMs <= local.endedAtMs && local.frequency.frequencyHz == evidence.frame.frequency
        ) {
            phase = local.phase
            listenPhase = if (phase == ProbeObservationPhase.BASELINE) ProbeTpmsListenPhase.PRE
            else ProbeTpmsListenPhase.POST
            started = local.startedAtMs
            ended = local.endedAtMs
            correlation = ProbeObservationCorrelation.TIME_WINDOW
        } else return
        if (inputs.frequenciesInWireOrder.none { it.frequencyHz == evidence.frame.frequency }) return

        val sourceOp = source?.opId ?: active.operation.opId
        val raw = observation(
            active, phase, ProbeObservationKind.SUBGHZ_DECODER, ProbeObservationOutcome.OBSERVED,
            correlation, evidence.receivedAtMs, source?.observedUptimeMs,
            ProbeObservationPayload.SubGhzDecoder(
                evidence.frame.frequency, evidence.frame.rssi, evidence.frame.protocolId,
                evidence.frame.protocolName, evidence.frame.text
            ), source?.rawBytes() ?: evidence.frame.text.toByteArray().let {
                // A legacy 0x41 body is larger than decoder text; exact body identity still includes
                // every decoder field below in the dedupe payload.
                ProbeObservationJson.encode(
                    ProbeObservationPayload.SubGhzDecoder(
                        evidence.frame.frequency, evidence.frame.rssi, evidence.frame.protocolId,
                        evidence.frame.protocolName, evidence.frame.text
                    )
                ).toByteArray()
            }, source?.observationType ?: 0x41, sourceOp, evidence.storedDetectionIds.firstOrNull()
        )
        active.sink.observation(raw)
        val reading = TpmsFrameParser.parse(
            evidence.frame.protocolId, evidence.frame.protocolName, evidence.frame.text
        ) ?: return
        active.sink.observation(
            observation(
                active, phase, ProbeObservationKind.TPMS_READING, ProbeObservationOutcome.OBSERVED,
                correlation, evidence.receivedAtMs, source?.observedUptimeMs,
                ProbeObservationPayload.TpmsReading(
                    reading.sensorId, reading.protocol, reading.pressureKpa, reading.temperatureC,
                    evidence.frame.frequency, evidence.frame.rssi, evidence.frame.text,
                    listenPhase, started, ended
                ), source?.rawBytes() ?: raw.payloadJson.toByteArray(), source?.observationType ?: 0x41,
                sourceOp, evidence.storedDetectionIds.firstOrNull(), dedupeSalt = "reading"
            )
        )
    }

    private suspend fun mapObservation(active: ActiveRun, wire: FlipperProbeObservation):
            Pair<ProbeObservationKind, ProbeObservation>? {
        val correlation = if (wire.operationTagged) ProbeObservationCorrelation.OPERATION_TAGGED
        else ProbeObservationCorrelation.TIME_WINDOW
        val at = clock()
        return when (val data = wire.data) {
            is FlipperProbeObservationData.RunLogText -> observation(
                active, active.phase, ProbeObservationKind.RUN_LOG, ProbeObservationOutcome.OBSERVED,
                correlation, at, wire.observedUptimeMs, ProbeObservationPayload.RunLog(data.text),
                wire.rawBytes(), wire.observationType, wire.opId
            ) toKind ProbeObservationKind.RUN_LOG
            is FlipperProbeObservationData.RfOutput -> observation(
                active, active.phase, ProbeObservationKind.RF_OUTPUT, ProbeObservationOutcome.OBSERVED,
                correlation, at, wire.observedUptimeMs,
                ProbeObservationPayload.RfOutput(
                    if (data.isStart) ProbeRfOutputEvent.START else ProbeRfOutputEvent.STOP,
                    data.frequency, data.plannedDurationMs, stopReason(data.stopReason)
                ), wire.rawBytes(), wire.observationType, wire.opId
            ) toKind ProbeObservationKind.RF_OUTPUT
            is FlipperProbeObservationData.TpmsListenWindow -> {
                if (data.phase == FlipperProbeObservationData.TpmsListenWindow.PHASE_PRE) {
                    active.phase = ProbeObservationPhase.BASELINE
                } else active.phase = ProbeObservationPhase.FOLLOW_UP
                active.sink.listening(at)
                observation(
                    active, active.phase, ProbeObservationKind.TPMS_WINDOW,
                    // Frames the firmware decoder emitted in this window are not "no response", even
                    // when none of them parsed into (or fitted the budget as) a stored reading.
                    if (data.windowStatus == FlipperProbeObservationData.TpmsListenWindow.COMPLETE &&
                        data.emittedDecoderFrames == 0
                    ) {
                        ProbeObservationOutcome.NO_RESPONSE
                    } else ProbeObservationOutcome.UNKNOWN,
                    correlation, at, wire.observedUptimeMs,
                    ProbeObservationPayload.TpmsWindow(
                        if (data.phase == 1) ProbeTpmsListenPhase.PRE else ProbeTpmsListenPhase.POST,
                        windowStatus(data.windowStatus), data.frequency, data.actualDurationMs,
                        data.emittedDecoderFrames, data.presetMask
                    ), wire.rawBytes(), wire.observationType, wire.opId
                ) toKind ProbeObservationKind.TPMS_WINDOW
            }
            is FlipperProbeObservationData.WifiManagement -> observation(
                active, active.phase, ProbeObservationKind.WIFI_MANAGEMENT, ProbeObservationOutcome.OBSERVED,
                correlation, at, wire.observedUptimeMs,
                ProbeObservationPayload.WifiManagement(data.frameControl, data.rssi, data.channel,
                    data.source, data.destination, data.bssid, data.ssid), wire.rawBytes(), wire.observationType, wire.opId
            ) toKind ProbeObservationKind.WIFI_MANAGEMENT
            is FlipperProbeObservationData.BleScanResponse -> observation(
                active, active.phase, ProbeObservationKind.BLE_SCAN_RESPONSE, ProbeObservationOutcome.OBSERVED,
                correlation, at, wire.observedUptimeMs,
                ProbeObservationPayload.BleScanResponse(data.address, data.addressType, data.rssi, data.name,
                    data.manufacturerId, data.manufacturerData.toHex()), wire.rawBytes(), wire.observationType, wire.opId
            ) toKind ProbeObservationKind.BLE_SCAN_RESPONSE
            is FlipperProbeObservationData.SubGhzDecoderText -> null // handled with stored IDs above
            is FlipperProbeObservationData.Unknown -> observation(
                active, active.phase, ProbeObservationKind.UNKNOWN_RAW, ProbeObservationOutcome.UNKNOWN,
                correlation, at, wire.observedUptimeMs,
                ProbeObservationPayload.UnknownRaw(data.type, data.bytes.toHex()), wire.rawBytes(), wire.observationType, wire.opId
            ) toKind ProbeObservationKind.UNKNOWN_RAW
        }
    }

    private suspend fun runLocalWindows(active: ActiveRun, phase: ProbeObservationPhase) {
        val inputs = active.launch.inputs as? TireKickerInputs ?: return
        if (inputs.frequencies.isEmpty()) {
            if (phase == ProbeObservationPhase.BASELINE) active.sink.observation(
                observation(active, ProbeObservationPhase.EXECUTION, ProbeObservationKind.TPMS_WINDOW,
                    ProbeObservationOutcome.NOT_APPLICABLE, ProbeObservationCorrelation.TIME_WINDOW, clock(), null,
                    ProbeObservationPayload.TpmsWindow(ProbeTpmsListenPhase.PRE,
                        ProbeTpmsWindowStatus.COVERAGE_UNKNOWN, null, 0, 0, 0),
                    ByteArray(11), LOCAL_WINDOW_SOURCE, active.operation.opId, dedupeSalt = "lf-only")
            )
            return
        }
        for (frequency in inputs.frequenciesInWireOrder) {
            val duration = if (phase == ProbeObservationPhase.BASELINE) inputs.preListenMsPerFrequency
            else inputs.postListenMsPerFrequency
            val started = clock()
            val ended = started + duration
            active.sink.listening(started)
            active.localWindow = LocalWindow(frequency, phase, started, ended)
            delayMs(duration.toLong())
            val actual = (clock() - started).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
            active.localWindow = null
            active.sink.observation(
                observation(active, phase, ProbeObservationKind.TPMS_WINDOW, ProbeObservationOutcome.UNKNOWN,
                    ProbeObservationCorrelation.TIME_WINDOW, clock(), null,
                    ProbeObservationPayload.TpmsWindow(
                        if (phase == ProbeObservationPhase.BASELINE) ProbeTpmsListenPhase.PRE else ProbeTpmsListenPhase.POST,
                        ProbeTpmsWindowStatus.COVERAGE_UNKNOWN, frequency.frequencyHz, actual, 0, 0
                    ), ByteArray(11), LOCAL_WINDOW_SOURCE, active.operation.opId,
                    dedupeSalt = "${phase.name}:${frequency.name}:$started")
            )
        }
    }

    private fun observation(
        active: ActiveRun,
        phase: ProbeObservationPhase,
        kind: ProbeObservationKind,
        outcome: ProbeObservationOutcome,
        correlation: ProbeObservationCorrelation,
        receivedAtMs: Long,
        uptimeMs: Long?,
        payload: ProbeObservationPayload,
        sourceBytes: ByteArray,
        sourceType: Int,
        sourceOpId: Long,
        detectionId: String? = null,
        dedupeSalt: String = "raw"
    ): ProbeObservation {
        val source = sourceBytes
        return ProbeObservation.create(
            active.launch.run.id, phase, kind, outcome, correlation, receivedAtMs, payload,
            source.size.coerceAtMost(256),
            ProbeObservation.dedupeKey(
                active.launch.run.id, "flipper:$dedupeSalt", phase, active.operation.generation,
                sourceOpId, uptimeMs ?: receivedAtMs, sourceType, source
            ), firmwareUptimeMs = uptimeMs, detectionId = detectionId
        )
    }

    private fun ProbeTerminal.withDroppedDetail(active: ActiveRun): ProbeTerminal =
        if (active.observationsDropped && detail?.contains("observations dropped") != true) {
            copy(detail = listOfNotNull(detail, "observations dropped").joinToString("; ").take(512))
        } else this

    private fun cleanup(active: ActiveRun) {
        activeRuns.remove(active.launch.run.id, active)
        synchronized(tracker) { tracker.abandon(active.operation) }
    }

    private fun remoteReceived(active: ActiveRun) = active.remote.isCompleted

    private fun addressesOperation(message: FlipperMessage, operation: FlipperProbeOperation): Boolean =
        when (message) {
            is FlipperMessage.ProbeDone -> !operation.isV2 &&
                operation.innerType == message.probeType
            is FlipperMessage.Error -> !operation.isV2
            is FlipperMessage.ProbeResult -> operation.isV2 &&
                operation.opId == message.result.opId &&
                operation.innerType == message.result.innerType &&
                operation.requestedSchema == message.result.schema
            is FlipperMessage.ProbeObservation -> operation.isV2 &&
                operation.opId == message.observation.opId &&
                operation.innerType == message.observation.innerType &&
                operation.requestedSchema == message.observation.schema
            else -> false
        }

    private fun sameOperation(a: FlipperProbeOperation, b: FlipperProbeOperation): Boolean =
        a.generation == b.generation && a.opId == b.opId && a.innerType == b.innerType &&
            a.kind == b.kind && a.requestedSchema == b.requestedSchema

    private fun isLocalWindowProbe(launch: ProbeRunLaunch): Boolean =
        launch.inputs is TireKickerInputs && launch.run.schemaVersion != FlipperProbeProtocol.SCHEMA_2

    private fun FlipperProbeObservation.rawBytes(): ByteArray =
        if (rawData.size == dataLength) rawData else ProbeObservationJson.encode(
            when (val d = data) {
                is FlipperProbeObservationData.Unknown -> ProbeObservationPayload.UnknownRaw(d.type, d.bytes.toHex())
                else -> ProbeObservationPayload.RunLog(d.toString())
            }
        ).toByteArray().let { if (it.size > dataLength) it.copyOf(dataLength) else it }

    private data class LocalWindow(
        val frequency: TpmsFrequency,
        val phase: ProbeObservationPhase,
        val startedAtMs: Long,
        val endedAtMs: Long
    )

    private class ActiveRun(
        val launch: ProbeRunLaunch,
        val sink: ProbeEventSink,
        val operation: FlipperProbeOperation,
        @Volatile var remote: CompletableDeferred<RemoteCompletion> = CompletableDeferred()
    ) {
        @Volatile var phase = if (launch.inputs is TireKickerInputs) ProbeObservationPhase.BASELINE
        else ProbeObservationPhase.EXECUTION
        @Volatile var localWindow: LocalWindow? = null
        @Volatile var requestQueued = false
        @Volatile var cancelRequested = false
        @Volatile var cancelEnqueued = false
        @Volatile var observationsDropped = false
        /** Identity, not equality: two equal-looking RF receptions are distinct evidence. */
        val mappedDecoded: MutableSet<FlipperProbeDecodedFrame> = java.util.Collections.synchronizedSet(
            java.util.Collections.newSetFromMap(java.util.IdentityHashMap())
        )
    }

    private data class RemoteCompletion(val terminal: ProbeTerminal, val completionAck: Boolean)

    private sealed interface RunInput {
        data class Message(val value: FlipperMessage) : RunInput
        data class Decoded(val value: FlipperProbeDecodedFrame) : RunInput
        data class Generation(val value: Long) : RunInput
    }

    companion object {
        const val WRITE_FAILED = -1007
        private const val LOCAL_WINDOW_SOURCE = 0x100
        private const val LEGACY_DEADLINE_MS = FlipperProtocol.MAX_PROBE_AIRTIME_MS + 4000L
    }
}

private object FlipperProtocolError { const val TIMEOUT = 5 }

private fun stopReason(value: Int): ProbeRfStopReason = when (value) {
    0 -> ProbeRfStopReason.NORMAL
    1 -> ProbeRfStopReason.CANCELLED
    2 -> ProbeRfStopReason.DISARMED
    3 -> ProbeRfStopReason.DEADLINE
    else -> ProbeRfStopReason.RADIO_HARDWARE_ERROR
}
private fun windowStatus(value: Int): ProbeTpmsWindowStatus = when (value) {
    1 -> ProbeTpmsWindowStatus.COMPLETE
    2 -> ProbeTpmsWindowStatus.CANCELLED
    3 -> ProbeTpmsWindowStatus.RADIO_ERROR
    4 -> ProbeTpmsWindowStatus.NO_TPMS_DECODER
    else -> ProbeTpmsWindowStatus.COVERAGE_UNKNOWN
}

private fun ProbeRun.innerType(inputs: ProbeInputs): Int = inputs.innerType
private infix fun ProbeObservation.toKind(kind: ProbeObservationKind) = kind to this
private fun refused(code: Int, detail: String) = ProbeTerminal(ProbeRunLifecycle.REFUSED, code, detail)
private fun <T> CompletableDeferred<T>.completeIfFirst(value: T) = complete(value)
private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
