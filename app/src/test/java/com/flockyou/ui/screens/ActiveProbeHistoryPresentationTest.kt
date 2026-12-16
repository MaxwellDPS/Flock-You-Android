package com.flockyou.ui.screens

import com.flockyou.export.LocationPrecision
import com.flockyou.export.ProbeRunExportRedaction
import com.flockyou.scanner.probes.execution.ProbeExecutorKind
import com.flockyou.scanner.probes.execution.ProbeExecutionMode
import com.flockyou.scanner.probes.execution.ProbeObservation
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
import com.flockyou.scanner.probes.execution.ProbeRunSnapshot
import com.flockyou.scanner.probes.execution.ProbeTpmsListenPhase
import com.flockyou.scanner.probes.execution.ProbeTpmsWindowStatus
import com.flockyou.ui.navigation.Route
import com.flockyou.ui.navigation.activeProbeRunDetail
import com.flockyou.ui.navigation.legacyName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActiveProbeHistoryPresentationTest {

    @Test
    fun `null milestones remain unknown and complete does not mean woke`() {
        val run = run().copy(lifecycle = ProbeRunLifecycle.COMPLETE, endedAtMs = 9_000)
        val snapshot = ProbeRunSnapshot(run, emptyList())
        val milestones = activeProbeMilestones(snapshot)
        assertEquals(
            listOf("Request written", "Worker accepted", "Transmitted", "Completion ACK", "Effect observed", "Operator UNSET"),
            milestones.map { it.label }
        )
        assertTrue(milestones.take(5).all { it.timestampMs == null })
        assertTrue(milestones[2].explanation.contains("TX remains unknown"))
        assertTrue(activeProbeTerminalExplanation(run.lifecycle).contains("not target woke"))
        assertTrue(activeProbeObservationSummary(snapshot).startsWith("UNKNOWN"))
    }

    @Test
    fun `write accept TX completion and effect are independently displayed`() {
        val run = run().copy(
            lifecycle = ProbeRunLifecycle.COMPLETE,
            writeAcceptedAtMs = 2_000,
            workerAcceptedAtMs = 2_100,
            transmittedAtMs = 3_000,
            completionAckAtMs = 4_000,
            effectObservedAtMs = 5_000,
            endedAtMs = 6_000
        )
        val reading = tpmsReading(id = "obs-post", phase = ProbeObservationPhase.FOLLOW_UP, sensorId = "sensor-A")
        val milestones = activeProbeMilestones(ProbeRunSnapshot(run, listOf(reading)))
        assertEquals(listOf(2_000L, 2_100L, 3_000L, 4_000L, 5_000L), milestones.take(5).map { it.timestampMs })
        assertTrue(milestones[4].explanation.contains("TIME_WINDOW"))
        assertTrue(milestones[4].explanation.contains("not wake causality"))
    }

    @Test
    fun `covered no response is a valid complete result without inferred TX`() {
        val run = run().copy(
            lifecycle = ProbeRunLifecycle.COMPLETE,
            completionAckAtMs = 4_000,
            endedAtMs = 5_000
        )
        val window = ProbeObservation.create(
            id = "window",
            runId = run.id,
            phase = ProbeObservationPhase.FOLLOW_UP,
            kind = ProbeObservationKind.TPMS_WINDOW,
            outcome = ProbeObservationOutcome.NO_RESPONSE,
            correlation = ProbeObservationCorrelation.OPERATION_TAGGED,
            receivedAtMs = 4_500,
            payload = ProbeObservationPayload.TpmsWindow(
                listenPhase = ProbeTpmsListenPhase.POST,
                status = ProbeTpmsWindowStatus.COMPLETE,
                frequencyHz = 433_920_000,
                actualDurationMs = 1_000,
                emittedDecoderFrames = 0,
                presetMask = 1
            ),
            payloadBytes = 11,
            dedupeKey = "a".repeat(64)
        )
        val snapshot = ProbeRunSnapshot(run, listOf(window))
        assertTrue(activeProbeObservationSummary(snapshot).contains("can be COMPLETE"))
        assertNull(activeProbeMilestones(snapshot)[2].timestampMs)
        assertEquals(4_000L, activeProbeMilestones(snapshot)[3].timestampMs)
    }

    @Test
    fun `operator refuted does not erase automated effect or other milestones`() {
        val run = run().copy(
            lifecycle = ProbeRunLifecycle.COMPLETE,
            transmittedAtMs = 2_000,
            completionAckAtMs = 3_000,
            effectObservedAtMs = 4_000,
            operatorConfirmedAtMs = 4_500,
            operatorEffect = ProbeOperatorEffect.REFUTED,
            endedAtMs = 5_000
        )
        val milestones = activeProbeMilestones(ProbeRunSnapshot(run, emptyList()))
        assertEquals("Operator REFUTED", milestones.last().label)
        assertEquals(4_500L, milestones.last().timestampMs)
        assertEquals(4_000L, milestones[4].timestampMs)
        assertTrue(milestones.last().explanation.contains("independent"))
    }

    @Test
    fun `post-only reading is not called wake proof`() {
        val post = tpmsReading(id = "post", phase = ProbeObservationPhase.FOLLOW_UP, sensorId = "A")
        assertEquals(
            "Decoded after LF; baseline not observed. Post-only evidence is not proof that LF woke the sensor.",
            tpmsReadingQualification(post, listOf(post))
        )
    }

    @Test
    fun `baseline and post reading qualify correlation without causal upgrade`() {
        val pre = tpmsReading(id = "pre", phase = ProbeObservationPhase.BASELINE, sensorId = "A")
        val post = tpmsReading(id = "post", phase = ProbeObservationPhase.FOLLOW_UP, sensorId = "A")
        assertEquals(
            "Decoded before and after LF; correlation is not proof that LF woke the sensor.",
            tpmsReadingQualification(post, listOf(pre, post))
        )
        assertTrue(tpmsReadingQualification(pre, listOf(pre, post))!!.contains("pre-LF baseline"))
    }

    @Test
    fun `operator notes are bounded by UTF8 bytes rather than characters`() {
        assertEquals("wheel checked", normalizeOperatorNote("  wheel checked  ").getOrThrow())
        assertNull(normalizeOperatorNote("  ").getOrThrow())
        val max = "é".repeat(256)
        val over = "é".repeat(257)
        assertEquals(max, normalizeOperatorNote(max).getOrThrow())
        assertTrue(normalizeOperatorNote(over).isFailure)
        assertTrue(activeProbeOperatorNoteError(over)!!.contains("512"))
    }

    @Test
    fun `dropped observation bound is surfaced in history summary`() {
        val window = ProbeObservation.create(
            id = "window",
            runId = RUN_ID,
            phase = ProbeObservationPhase.BASELINE,
            kind = ProbeObservationKind.TPMS_WINDOW,
            outcome = ProbeObservationOutcome.UNKNOWN,
            correlation = ProbeObservationCorrelation.TIME_WINDOW,
            receivedAtMs = 2_000,
            payload = ProbeObservationPayload.TpmsWindow(
                ProbeTpmsListenPhase.PRE,
                ProbeTpmsWindowStatus.COVERAGE_UNKNOWN,
                315_000_000,
                500,
                0,
                0
            ),
            payloadBytes = 11,
            dedupeKey = "b".repeat(64)
        )
        val snapshot = ProbeRunSnapshot(run().copy(observationsDropped = true), listOf(window))
        assertTrue(activeProbeObservationSummary(snapshot).contains("dropped"))
    }

    @Test
    fun `run routes accept only UUID identity and round trip escaped legacy names`() {
        val route = Route.activeProbeRunDetail(RUN_ID)
        assertTrue(Route.isValidActiveProbeRunId(RUN_ID))
        assertEquals(route, Route.fromLegacyName(route.legacyName))
        assertEquals("active_probe_history", Route.ActiveProbeHistory.legacyName)
        assertFalse(Route.isValidActiveProbeRunId("12345678"))
        assertFalse(Route.isValidActiveProbeRunId("ble:AA:BB"))
        assertNull(Route.fromLegacyName("active_probe_run?id=123"))
        assertNull(Route.fromLegacyName("active_probe_run"))
        assertEquals("flockyou-probe-run-$RUN_ID.fyeb", suggestedRunExportFileName(RUN_ID))
    }

    @Test
    fun `run export redaction defaults are sensitive safe`() {
        val redaction = ProbeRunExportRedaction()
        assertEquals(LocationPrecision.REMOVED, redaction.location)
        assertFalse(redaction.includeAuthorizationNote)
        assertFalse(redaction.includeUserNotes)
        assertFalse(redaction.includeIdentifiers)
        assertFalse(redaction.includeRawObservationText)
    }

    private fun run(): ProbeRun = ProbeRun.created(
        ProbeRunCreation(
            id = RUN_ID,
            probeId = "tire_kicker",
            executorKind = ProbeExecutorKind.FLIPPER,
            radioResource = ProbeRadioResource.FLIPPER_RFID_LF_AND_CC1101,
            ownerKey = "ui.flipper",
            executionMode = ProbeExecutionMode.LEGACY,
            parametersJson = "{}",
            authorizationTimestampMs = 1_000,
            authorizationExpiresAtMs = 2_000
        ),
        atMs = 1_500
    )

    private fun tpmsReading(id: String, phase: ProbeObservationPhase, sensorId: String) = ProbeObservation.create(
        id = id,
        runId = RUN_ID,
        phase = phase,
        kind = ProbeObservationKind.TPMS_READING,
        outcome = ProbeObservationOutcome.OBSERVED,
        correlation = ProbeObservationCorrelation.TIME_WINDOW,
        receivedAtMs = 5_000,
        payload = ProbeObservationPayload.TpmsReading(
            sensorId = sensorId,
            protocolName = "test-decoder",
            pressureKpa = null,
            temperatureC = null,
            frequencyHz = 433_920_000,
            rssi = -60,
            rawDecoderText = "id=$sensorId",
            listenPhase = if (phase == ProbeObservationPhase.BASELINE) {
                ProbeTpmsListenPhase.PRE
            } else {
                ProbeTpmsListenPhase.POST
            },
            windowStartedAtMs = 4_000,
            windowEndedAtMs = 5_000
        ),
        payloadBytes = 20,
        dedupeKey = if (id == "pre") "c".repeat(64) else "d".repeat(64)
    )

    private companion object {
        const val RUN_ID = "3f2b8c1e-9a4d-4e7f-b2c1-0a9d8e7f6c5b"
    }
}
