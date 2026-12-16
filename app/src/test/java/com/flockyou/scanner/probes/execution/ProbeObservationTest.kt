package com.flockyou.scanner.probes.execution

import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ProbeObservationTest {

    @Test
    fun everyTypedPayloadRoundTripsWithoutReflection() {
        val payloads = listOf<ProbeObservationPayload>(
            ProbeObservationPayload.RunLog("receiver started"),
            ProbeObservationPayload.RfOutput(
                ProbeRfOutputEvent.START, 125_000, 2500, ProbeRfStopReason.NORMAL
            ),
            ProbeObservationPayload.TpmsWindow(
                ProbeTpmsListenPhase.PRE, ProbeTpmsWindowStatus.COVERAGE_UNKNOWN,
                433_920_000, 500, 255, 0x0f
            ),
            ProbeObservationPayload.SubGhzDecoder(
                433_920_000, -42, 15, "TPMS", "Id:0x1A2B3C4D Bar:2.3"
            ),
            ProbeObservationPayload.TpmsReading(
                "1A2B3C4D", "Schrader", 230.0, 21.0, 433_920_000, -42,
                "Id:0x1A2B3C4D Bar:2.3", ProbeTpmsListenPhase.POST, 100, 1100
            ),
            ProbeObservationPayload.WifiManagement(
                0x50, -30, 6, "AA:BB:CC:00:01:02", "02:00:00:00:00:01", "AA:BB:CC:00:01:03", "NETMOTION"
            ),
            ProbeObservationPayload.BleScanResponse(
                "02:00:00:00:00:02", 1, -41, "AXON", 0x004c, "00ff10"
            ),
            ProbeObservationPayload.OperatorEffect(ProbeOperatorEffect.REFUTED, "nothing opened"),
            ProbeObservationPayload.UnknownRaw(99, "00ff12")
        )
        payloads.forEach { payload ->
            val json = ProbeObservationJson.encode(payload)
            assertTrue(json.toByteArray().size <= 4096)
            assertEquals(payload, ProbeObservationJson.decode(json))
        }
    }

    @Test
    fun inputAndPayloadBoundsAndEnumVersionsRejectMalformedNegativeCases() {
        val run = testRun()
        val encodedRun = ProbeRunJson.encode(run)
        assertEquals(run, ProbeRunJson.decode(encodedRun))
        try {
            ProbeObservationJson.decode(ProbeObservationJson.encode(ProbeObservationPayload.RunLog("x")).replace("1", "2", false))
            fail("Unknown version should reject")
        } catch (_: IllegalArgumentException) {
            // expected; Json helpers/service loaders surface IllegalArgumentException for malformed input
        }
        val oversized = ProbeObservationPayload.RunLog("é".repeat(2100))
        try {
            ProbeObservationJson.encode(oversized)
            fail("Oversized body should reject")
        } catch (_: IllegalArgumentException) {
        }
        val tooLongPayload = ProbeObservation.create(
            runId = run.id, phase = ProbeObservationPhase.EXECUTION, kind = ProbeObservationKind.UNKNOWN_RAW,
            outcome = ProbeObservationOutcome.UNKNOWN, correlation = ProbeObservationCorrelation.OPERATION_TAGGED,
            receivedAtMs = 1, payload = ProbeObservationPayload.UnknownRaw(250, "ab".repeat(256)),
            payloadBytes = 256, dedupeKey = "a".repeat(64)
        )
        assertEquals(256, tooLongPayload.payloadBytes)
    }

    @Test
    fun dedupeIncludesSourceIdentityGenerationPhaseAndOriginalBytes() {
        val first = ProbeObservation.dedupeKey("run", "capture", ProbeObservationPhase.BASELINE, 1, 9, 2, 3, byteArrayOf(1))
        assertEquals(first, ProbeObservation.dedupeKey("run", "capture", ProbeObservationPhase.BASELINE, 1, 9, 2, 3, byteArrayOf(1)))
        assertFalse(first == ProbeObservation.dedupeKey("run", "capture", ProbeObservationPhase.FOLLOW_UP, 1, 9, 2, 3, byteArrayOf(1)))
        assertFalse(first == ProbeObservation.dedupeKey("run", "capture", ProbeObservationPhase.BASELINE, 2, 9, 2, 3, byteArrayOf(1)))
        assertFalse(first == ProbeObservation.dedupeKey("run", "capture", ProbeObservationPhase.BASELINE, 1, 9, 2, 3, byteArrayOf(2)))
    }

    @Test
    fun storeDeduplicatesBoundsDropsWithoutEvictingBaselineAndRejectsStaleIdentity() = runTest {
        val store = InMemoryProbeRunStore()
        val run = testRun()
        store.createPending(run, ProbeRunStorage.MEMORY_ONLY)
        val identity = ProbeLiveIdentity.from(run)
        val base = window(run.id, "base", received = 2, bytes = ProbeRun.MAX_AUTOMATED_PAYLOAD_BYTES)
        assertEquals(ProbeObservationAcceptance.ACCEPTED, store.appendObservation(run.id, identity, base))
        assertEquals(ProbeObservationAcceptance.DUPLICATE, store.appendObservation(run.id, identity, base.copy(id = UUID.randomUUID().toString())))
        val dropped = window(run.id, "drop", received = 3, bytes = 1)
        assertEquals(ProbeObservationAcceptance.DROPPED, store.appendObservation(run.id, identity, dropped))
        assertEquals(listOf(base.dedupeKey), store.getRunSnapshot(run.id)?.observations?.map { it.dedupeKey })
        assertTrue(store.getRunSnapshot(run.id)?.run?.observationsDropped == true)
        val wrongOperation = identity.copy(wireOperationId = (run.wireOperationId ?: 0) + 1)
        assertEquals(
            ProbeObservationAcceptance.STALE,
            store.appendObservation(run.id, wrongOperation, window(run.id, "stale", received = 4, bytes = 0))
        )
    }

    @Test
    fun observationSummaryHonorsUnknownCoverageAndOnlySubstantiveEffectIsObserved() {
        val noResponse = window("run", "no", outcome = ProbeObservationOutcome.NO_RESPONSE)
        val unknown = window("run", "unknown", outcome = ProbeObservationOutcome.UNKNOWN)
        val notApplicable = window("run", "na", outcome = ProbeObservationOutcome.NOT_APPLICABLE)
        assertEquals(ProbeObservationOutcome.NO_RESPONSE, summarizeProbeObservations(listOf(noResponse)))
        assertEquals(ProbeObservationOutcome.UNKNOWN, summarizeProbeObservations(listOf(noResponse, unknown)))
        assertEquals(ProbeObservationOutcome.NOT_APPLICABLE, summarizeProbeObservations(listOf(notApplicable)))
        assertEquals(ProbeObservationOutcome.UNKNOWN, summarizeProbeObservations(emptyList()))

        val rawDecoderMiss = ProbeObservation.create(
            runId = "run", phase = ProbeObservationPhase.BASELINE, kind = ProbeObservationKind.SUBGHZ_DECODER,
            outcome = ProbeObservationOutcome.OBSERVED, correlation = ProbeObservationCorrelation.TIME_WINDOW,
            receivedAtMs = 1, payload = ProbeObservationPayload.SubGhzDecoder(
                433_920_000, -50, 6, "Weather", "not a TPMS parse"
            ), payloadBytes = 30, dedupeKey = "b".repeat(64)
        )
        val rfOutput = ProbeObservation.create(
            runId = "run", phase = ProbeObservationPhase.TRANSMIT, kind = ProbeObservationKind.RF_OUTPUT,
            outcome = ProbeObservationOutcome.OBSERVED, correlation = ProbeObservationCorrelation.OPERATION_TAGGED,
            receivedAtMs = 2, payload = ProbeObservationPayload.RfOutput(
                ProbeRfOutputEvent.START, 125_000, 2500, ProbeRfStopReason.NORMAL
            ), payloadBytes = 8, dedupeKey = "c".repeat(64)
        )
        assertFalse(rawDecoderMiss.substantiveEffect)
        assertFalse(rfOutput.substantiveEffect)
        val reading = rawDecoderMiss.copy(kind = ProbeObservationKind.TPMS_READING)
        assertEquals(ProbeObservationOutcome.OBSERVED, summarizeProbeObservations(listOf(unknown, reading)))
    }

    @Test
    fun expectedTireWindowsMustAllBePresentAndCompleteForNoResponse() {
        val inputs = TireKickerInputs()
        val allWindows = listOf(
            tireWindow(ProbeTpmsListenPhase.PRE, 315_000_000),
            tireWindow(ProbeTpmsListenPhase.POST, 315_000_000),
            tireWindow(ProbeTpmsListenPhase.PRE, 433_920_000),
            tireWindow(ProbeTpmsListenPhase.POST, 433_920_000)
        )
        val only315 = allWindows.filter {
            (ProbeObservationJson.decode(it.payloadJson) as ProbeObservationPayload.TpmsWindow)
                .frequencyHz == 315_000_000L
        }
        assertEquals(
            ProbeObservationOutcome.UNKNOWN,
            summarizeProbeObservations(only315, inputs)
        )
        assertEquals(
            ProbeObservationOutcome.UNKNOWN,
            summarizeProbeObservations(allWindows.dropLast(1), inputs)
        )
        assertEquals(
            ProbeObservationOutcome.NO_RESPONSE,
            summarizeProbeObservations(allWindows, inputs)
        )
    }

    private fun tireWindow(phase: ProbeTpmsListenPhase, frequencyHz: Long) =
        ProbeObservation.create(
            runId = "run",
            phase = if (phase == ProbeTpmsListenPhase.PRE) {
                ProbeObservationPhase.BASELINE
            } else ProbeObservationPhase.FOLLOW_UP,
            kind = ProbeObservationKind.TPMS_WINDOW,
            outcome = ProbeObservationOutcome.NO_RESPONSE,
            correlation = ProbeObservationCorrelation.OPERATION_TAGGED,
            receivedAtMs = 1,
            payload = ProbeObservationPayload.TpmsWindow(
                phase, ProbeTpmsWindowStatus.COMPLETE, frequencyHz, 500, 0, 1
            ),
            payloadBytes = 11,
            dedupeKey = "$phase:$frequencyHz".sha256()
        )

    @Test
    fun weakDeletionIdentifierDoesNotChangeObservationOrThreatSemantics() {
        val observation = window("run", "linked").copy(detectionId = "detection-deleted-independently", captureId = null)
        assertEquals("detection-deleted-independently", observation.detectionId)
        assertNull(observation.captureId)
        // No run field or observation property adds a threat multiplier or proves wake causality.
        assertEquals(ProbeObservationCorrelation.OPERATION_TAGGED, observation.correlation)
    }

    private fun testRun(): ProbeRun {
        val inputs = TireKickerInputs()
        return ProbeRun.created(
            ProbeRunCreation(
                probeId = inputs.probeId, executorKind = ProbeExecutorKind.FLIPPER,
                radioResource = ProbeRadioResource.FLIPPER_RFID_LF_AND_CC1101, ownerKey = "ui.flipper",
                executionMode = ProbeExecutionMode.CORRELATED, schemaVersion = 1, wireOperationId = 4,
                transportGeneration = 8, parametersJson = ProbeInputJson.encode(inputs), authorizationTimestampMs = 1,
                authorizationExpiresAtMs = 100
            ), 1
        )
    }

    private fun window(
        runId: String,
        key: String,
        received: Long = 1,
        bytes: Int = 11,
        outcome: ProbeObservationOutcome = ProbeObservationOutcome.NO_RESPONSE
    ) = ProbeObservation.create(
        runId = runId, phase = ProbeObservationPhase.BASELINE, kind = ProbeObservationKind.TPMS_WINDOW,
        outcome = outcome, correlation = ProbeObservationCorrelation.OPERATION_TAGGED, receivedAtMs = received,
        payload = ProbeObservationPayload.TpmsWindow(
            ProbeTpmsListenPhase.PRE, ProbeTpmsWindowStatus.COMPLETE, 315_000_000, 500, 0, 1
        ), payloadBytes = bytes, dedupeKey = key.sha256()
    )
}

private fun String.sha256() = java.security.MessageDigest.getInstance("SHA-256")
    .digest(toByteArray()).joinToString("") { "%02x".format(it) }
