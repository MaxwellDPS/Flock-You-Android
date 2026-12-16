package com.flockyou.export

import com.flockyou.data.model.Detection
import com.flockyou.scanner.probes.execution.ProbeExecutionEnvironment
import com.flockyou.scanner.probes.execution.ProbeExecutionMode
import com.flockyou.scanner.probes.execution.ProbeExecutorKind
import com.flockyou.scanner.probes.execution.ProbeInputJson
import com.flockyou.scanner.probes.execution.ProbeObservation
import com.flockyou.scanner.probes.execution.ProbeObservationCorrelation
import com.flockyou.scanner.probes.execution.ProbeObservationJson
import com.flockyou.scanner.probes.execution.ProbeObservationKind
import com.flockyou.scanner.probes.execution.ProbeObservationOutcome
import com.flockyou.scanner.probes.execution.ProbeObservationPayload
import com.flockyou.scanner.probes.execution.ProbeObservationPhase
import com.flockyou.scanner.probes.execution.ProbeRun
import com.flockyou.scanner.probes.execution.ProbeRunCreation
import com.flockyou.scanner.probes.execution.ProbeRunSnapshot
import com.flockyou.scanner.probes.execution.ProbeRadioResource
import com.flockyou.scanner.probes.execution.ProbeTpmsListenPhase
import com.flockyou.scanner.probes.execution.TireKickerInputs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbeRunExportRedactionTest {
    private val sensorId = "A1B2C3D4"
    private val decoderText = "Schrader ID=$sensorId pressure=245 raw-location 40.123456"
    private val observation = ProbeObservation.create(
        id = "observation-1",
        runId = "run-1",
        phase = ProbeObservationPhase.FOLLOW_UP,
        kind = ProbeObservationKind.TPMS_READING,
        outcome = ProbeObservationOutcome.OBSERVED,
        correlation = ProbeObservationCorrelation.OPERATION_TAGGED,
        receivedAtMs = T0 + 2_000,
        payload = ProbeObservationPayload.TpmsReading(
            sensorId = sensorId,
            protocolName = "Schrader",
            pressureKpa = 245.0,
            temperatureC = 22.5,
            frequencyHz = 315_000_000,
            rssi = -50,
            rawDecoderText = decoderText,
            listenPhase = ProbeTpmsListenPhase.POST,
            windowStartedAtMs = T0 + 1_000,
            windowEndedAtMs = T0 + 2_000
        ),
        payloadBytes = 200,
        dedupeKey = "a".repeat(64),
        detectionId = "detection-source",
        captureId = "capture-source"
    )
    private val linked = detection(
        id = "detection-source",
        mac = "AA:BB:CC:DD:EE:FF",
        name = "sensor-name",
        rawData = "raw-$sensorId",
        note = "private detection note"
    )

    private fun snapshot(vararg observations: ProbeObservation): ProbeRunSnapshot {
        val run = ProbeRun.created(
            ProbeRunCreation(
                id = "run-1",
                probeId = "tire_kicker",
                executorKind = ProbeExecutorKind.FLIPPER,
                radioResource = ProbeRadioResource.FLIPPER_RFID_LF_AND_CC1101,
                ownerKey = "ui.flipper",
                executionMode = ProbeExecutionMode.CORRELATED,
                schemaVersion = 2,
                wireOperationId = 42,
                transportGeneration = 7,
                parametersJson = ProbeInputJson.encode(TireKickerInputs()),
                authorizationTimestampMs = T0,
                authorizationExpiresAtMs = T0 + 100_000,
                authorizationTokenHash = "f".repeat(64),
                authorizationNote = "stored authorization plaintext",
                latitude = 40.123456,
                longitude = -75.123456,
                environment = ProbeExecutionEnvironment(firmwareIdentity = "bench-firmware")
            ),
            atMs = T0
        ).copy(terminalDetail = "raw terminal $sensorId", observationCount = observations.size)
        return ProbeRunSnapshot(run, observations.toList())
    }

    @Test
    fun `defaults pseudonymize identifiers remove notes locations and raw text`() {
        val out = ProbeRunExportRedaction().apply(snapshot(observation), listOf(linked))
        val run = out.snapshot.run
        val obs = out.snapshot.observations.single()
        val payload = ProbeObservationJson.decode(obs.payloadJson) as ProbeObservationPayload.TpmsReading

        assertNull(run.authorizationNote)
        assertNull(run.latitude)
        assertNull(run.longitude)
        assertNull(run.terminalDetail)
        assertFalse(payload.sensorId.contains(sensorId))
        assertEquals(32, payload.sensorId.length)
        assertEquals("", payload.rawDecoderText)
        assertEquals(obs.detectionId, out.linkedDetections.single().id)
        // Capture links stay present, but never expose the original identifier by default.
        assertTrue(obs.captureId != "capture-source")
        assertNull(out.linkedDetections.single().rawData)
        assertNull(out.linkedDetections.single().userNote)
        assertFalse(out.snapshot.run.parametersJson.contains("stored authorization plaintext"))
    }

    @Test
    fun `same source has same pseudonym and different domains remain domain separated`() {
        val scope = newProbeRunPseudonymScope()
        val other = observation.copy(id = "observation-2", dedupeKey = "b".repeat(64))
        val out = ProbeRunExportRedaction().apply(snapshot(observation, other), listOf(linked), pseudonymScope = scope)
        val readings = out.snapshot.observations.map {
            ProbeObservationJson.decode(it.payloadJson) as ProbeObservationPayload.TpmsReading
        }
        assertEquals(readings[0].sensorId, readings[1].sensorId)
        assertEquals(32, out.pseudonymSaltHex.length)
        assertFalse(out.linkedDetections.single().id == readings[0].sensorId)
    }

    @Test
    fun `explicit opt ins preserve stored fields without inventing missing values`() {
        val options = ProbeRunExportRedaction(
            location = LocationPrecision.EXACT,
            includeAuthorizationNote = true,
            includeUserNotes = true,
            includeIdentifiers = true,
            includeRawObservationText = true
        )
        val out = options.apply(snapshot(observation), listOf(linked))
        assertEquals("stored authorization plaintext", out.snapshot.run.authorizationNote)
        assertEquals(40.123456, out.snapshot.run.latitude!!, 1e-9)
        assertEquals(-75.123456, out.snapshot.run.longitude!!, 1e-9)
        assertEquals(sensorId, (ProbeObservationJson.decode(out.snapshot.observations.single().payloadJson)
                as ProbeObservationPayload.TpmsReading).sensorId)
        assertEquals(decoderText, (ProbeObservationJson.decode(out.snapshot.observations[0].payloadJson)
                as ProbeObservationPayload.TpmsReading).rawDecoderText)
        assertEquals("private detection note", out.linkedDetections.single().userNote)

        val neverStored = options.apply(snapshot(observation).let {
            it.copy(run = it.run.copy(authorizationNote = null))
        }, listOf(linked))
        assertNull(neverStored.snapshot.run.authorizationNote)
    }

    @Test
    fun `operator notes need their own opt in`() {
        val operator = observation.copy(
            kind = ProbeObservationKind.OPERATOR_EFFECT,
            phase = ProbeObservationPhase.OPERATOR,
            correlation = ProbeObservationCorrelation.OPERATOR,
            payloadJson = ProbeObservationJson.encode(ProbeObservationPayload.OperatorEffect(
                com.flockyou.scanner.probes.execution.ProbeOperatorEffect.CONFIRMED,
                "operator-only plaintext"
            ))
        )
        val without = ProbeRunExportRedaction().apply(snapshot(operator), emptyList())
        assertNull((ProbeObservationJson.decode(without.snapshot.observations[0].payloadJson)
                as ProbeObservationPayload.OperatorEffect).note)
        val with = ProbeRunExportRedaction(includeUserNotes = true).apply(snapshot(operator), emptyList())
        assertEquals("operator-only plaintext", (ProbeObservationJson.decode(with.snapshot.observations[0].payloadJson)
                as ProbeObservationPayload.OperatorEffect).note)
    }

    @Test
    fun `approximate location rounds and location storage off always removes`() {
        val approx = ProbeRunExportRedaction(location = LocationPrecision.APPROXIMATE)
            .apply(snapshot(observation), listOf(linked))
        assertEquals(40.12, approx.snapshot.run.latitude!!, 1e-9)
        assertEquals(-75.12, approx.snapshot.run.longitude!!, 1e-9)
        assertEquals(40.0, approx.linkedDetections.single().latitude!!, 1e-9)

        val removed = ProbeRunExportRedaction(location = LocationPrecision.EXACT)
            .apply(snapshot(observation), listOf(linked), storeLocationWithDetections = false)
        assertNull(removed.snapshot.run.latitude)
        assertNull(removed.linkedDetections.single().latitude)
        assertEquals(LocationPrecision.REMOVED, removed.redaction.location)
    }

    @Test
    fun `deleted weak links are documented and unrelated detections never exported`() {
        val unrelated = detection("unrelated")
        val out = ProbeRunExportRedaction().apply(snapshot(observation), listOf(unrelated))
        assertTrue(out.linkedDetections.isEmpty())
        assertEquals(1, out.omittedLinkedDetectionIds.size)
        assertEquals(out.snapshot.observations.single().detectionId, out.omittedLinkedDetectionIds.single())
        assertFalse(out.linkedDetections.any { it.id == "unrelated" })
    }

    @Test
    fun `unknown payload falls back to bounded metadata with no raw JSON leak`() {
        val unknown = observation.copy(
            kind = ProbeObservationKind.UNKNOWN_RAW,
            outcome = ProbeObservationOutcome.UNKNOWN,
            payloadJson = "{\"formatVersion\":99,\"sensitive\":\"raw unknown $sensorId\"}",
            detectionId = null,
            captureId = null
        )
        val out = ProbeRunExportRedaction().apply(snapshot(unknown), emptyList())
        assertEquals("{}", out.snapshot.observations.single().payloadJson)
        assertEquals(ProbeObservationOutcome.UNKNOWN, out.snapshot.observations.single().outcome)
    }

    @Test
    fun `empty and disabled raw text remains explicitly empty not source data`() {
        val raw = observation.copy(
            kind = ProbeObservationKind.UNKNOWN_RAW,
            payloadJson = ProbeObservationJson.encode(ProbeObservationPayload.UnknownRaw(44, "a1b2c3d4"))
        )
        val hidden = ProbeRunExportRedaction().apply(snapshot(raw), emptyList())
        assertEquals("", (ProbeObservationJson.decode(hidden.snapshot.observations[0].payloadJson)
                as ProbeObservationPayload.UnknownRaw).dataHex)
        val shown = ProbeRunExportRedaction(includeRawObservationText = true).apply(snapshot(raw), emptyList())
        assertEquals("a1b2c3d4", (ProbeObservationJson.decode(shown.snapshot.observations[0].payloadJson)
                as ProbeObservationPayload.UnknownRaw).dataHex)
    }
}
