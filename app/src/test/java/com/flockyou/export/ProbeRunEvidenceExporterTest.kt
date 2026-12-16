package com.flockyou.export

import com.flockyou.data.PrivacySettings
import com.flockyou.data.PrivacySettingsRepository
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.data.repository.EphemeralDetectionRepository
import com.flockyou.data.repository.ProbeRunRepository
import com.flockyou.export.evidence.EvidenceBundle
import com.flockyou.export.evidence.EvidenceContainer
import com.flockyou.export.evidence.EvidenceContainerException
import com.flockyou.export.evidence.EvidenceMetadata
import com.flockyou.export.evidence.ProbeRunEvidenceContent
import com.flockyou.export.evidence.ProbeRunEvidenceExporter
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
import com.google.gson.JsonParser
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ProbeRunEvidenceExporterTest {
    private val iterations = 1_000
    private val passphrase = "run evidence passphrase".toCharArray()
    private val sensor = "DEADBEEF42"
    private val decoder = "decoder sensor=$sensor raw-private-text"
    private val tpms = ProbeObservation.create(
        id = "obs-tpms",
        runId = "run-export",
        phase = ProbeObservationPhase.BASELINE,
        kind = ProbeObservationKind.TPMS_READING,
        outcome = ProbeObservationOutcome.OBSERVED,
        correlation = ProbeObservationCorrelation.TIME_WINDOW,
        receivedAtMs = T0 + 100,
        payload = ProbeObservationPayload.TpmsReading(
            sensor, "TestDecoder", 240.0, 20.0, 315_000_000, -45,
            decoder, ProbeTpmsListenPhase.PRE, T0, T0 + 100
        ),
        payloadBytes = 180,
        dedupeKey = "1".repeat(64),
        detectionId = "linked-id",
        captureId = "capture-private"
    )
    private val runLog = ProbeObservation.create(
        id = "obs-log",
        runId = "run-export",
        phase = ProbeObservationPhase.EXECUTION,
        kind = ProbeObservationKind.RUN_LOG,
        outcome = ProbeObservationOutcome.UNKNOWN,
        correlation = ProbeObservationCorrelation.OPERATION_TAGGED,
        receivedAtMs = T0 + 200,
        payload = ProbeObservationPayload.RunLog("private-log-$sensor"),
        payloadBytes = 40,
        dedupeKey = "2".repeat(64)
    )
    private val linked = detection(
        "linked-id", mac = "10:20:30:40:50:60", name = "private-device",
        rawData = "linked-raw-$sensor", note = "private-user-note"
    )

    private fun snapshot(): ProbeRunSnapshot {
        val run = ProbeRun.created(
            ProbeRunCreation(
                id = "run-export", probeId = "tire_kicker",
                executorKind = ProbeExecutorKind.FLIPPER,
                radioResource = ProbeRadioResource.FLIPPER_RFID_LF_AND_CC1101,
                ownerKey = "ui.flipper", executionMode = ProbeExecutionMode.CORRELATED,
                schemaVersion = 2, wireOperationId = 1234, transportGeneration = 9,
                parametersJson = ProbeInputJson.encode(TireKickerInputs()),
                authorizationTimestampMs = T0, authorizationExpiresAtMs = T0 + MIN,
                authorizationTokenHash = "a".repeat(64),
                authorizationNote = "authorization-private",
                latitude = 51.501234, longitude = -0.141234
            ), atMs = T0
        ).copy(terminalDetail = "terminal-$sensor", observationCount = 2, observationPayloadBytes = 220)
        return ProbeRunSnapshot(run, listOf(tpms, runLog))
    }

    private fun metadata() = EvidenceMetadata(
        appName = "Flock-You", appVersion = "2.0", appVersionCode = 2,
        buildMode = "test", privilegeMode = "Sideload",
        capabilities = mapOf("realMacAddresses" to false), enabledFeatures = emptyList(),
        deviceManufacturer = "Test", deviceModel = "Bench", androidRelease = "15", androidSdk = 35,
        createdAtMs = T0, selectionDescription = "memory-session run",
        locationPrecision = LocationPrecision.EXACT, userNotesIncluded = true,
        ephemeralMode = true, caseNote = null
    )

    private fun create(
        options: ProbeRunExportRedaction = ProbeRunExportRedaction(),
        snapshots: List<ProbeRunSnapshot> = listOf(snapshot()),
        detections: List<com.flockyou.data.model.Detection> = listOf(linked),
        storeLocation: Boolean = true
    ): ByteArray = ProbeRunEvidenceExporter.createFromSnapshots(
        snapshots = snapshots,
        linkedDetections = detections,
        metadata = metadata(),
        passphrase = passphrase,
        redaction = options,
        storeLocationWithDetections = storeLocation,
        iterations = iterations,
        minIterations = iterations
    )

    private fun open(container: ByteArray): EvidenceBundle.Verified {
        val plain = EvidenceContainer.decrypt(container, passphrase, minIterations = iterations)
        try {
            return EvidenceBundle.read(plain)
        } finally {
            plain.fill(0)
        }
    }

    private fun text(verified: EvidenceBundle.Verified, name: String) =
        String(verified.members.getValue(name), Charsets.UTF_8)

    private fun allText(verified: EvidenceBundle.Verified) = verified.members
        .filterKeys { it != EvidenceBundle.MANIFEST_NAME }
        .values.joinToString("\n") { String(it, Charsets.UTF_8) }

    @Test
    fun `real encrypted bundle has exact members and intact generated manifest`() {
        val verified = open(create())
        assertTrue(verified.intact)
        assertEquals(listOf("README.txt", "metadata.json", "probe-run.json", "probe-observations.json",
            "linked-detections.json", "report.html", "redaction.json"), verified.manifest.members.map { it.name })
        assertEquals(setOf("README.txt", "metadata.json", "probe-run.json", "probe-observations.json",
            "linked-detections.json", "report.html", "redaction.json", "manifest.json"), verified.members.keys)
        verified.manifest.members.forEach { entry ->
            assertEquals(EvidenceBundle.sha256Hex(verified.members.getValue(entry.name)), entry.sha256)
            assertEquals(verified.members.getValue(entry.name).size.toLong(), entry.size)
        }
        assertTrue(text(verified, "README.txt").contains("not a digital signature"))
        assertTrue(text(verified, "README.txt").contains("proves wake causality"))
        assertEquals(1, JsonParser.parseString(text(verified, "metadata.json")).asJsonObject
            .get("runExportSchemaVersion").asInt)
    }

    @Test
    fun `default portable plaintext contains no sensitive source values`() {
        val verified = open(create())
        val portable = allText(verified)
        listOf("authorization-private", sensor, decoder, "private-log-", "private-user-note",
            "private-device", "10:20:30:40:50:60", "capture-private", "linked-id", "linked-raw-", "terminal-").forEach {
            assertFalse("default export leaked $it", portable.contains(it))
        }
        val run = JsonParser.parseString(text(verified, "probe-run.json")).asJsonArray[0].asJsonObject
        assertTrue(run.get("authorizationNote").isJsonNull)
        assertTrue(run.get("latitude").isJsonNull)
        assertTrue(run.get("longitude").isJsonNull)
        val observation = JsonParser.parseString(text(verified, "probe-observations.json"))
            .asJsonArray[0].asJsonObject
        val sensorPseudonym = observation.getAsJsonObject("payload").get("sensorId").asString
        assertEquals(32, sensorPseudonym.length)
        assertEquals(observation.get("detectionId").asString,
            JsonParser.parseString(text(verified, "linked-detections.json")).asJsonArray[0].asJsonObject.get("id").asString)
        assertTrue(text(verified, "report.html").startsWith("<!doctype html>"))
        assertFalse(text(verified, "report.html").contains("https://"))
    }

    @Test
    fun `all opt ins and approximate location affect every writer consistently`() {
        val options = ProbeRunExportRedaction(
            location = LocationPrecision.APPROXIMATE,
            includeAuthorizationNote = true,
            includeUserNotes = true,
            includeIdentifiers = true,
            includeRawObservationText = true
        )
        val verified = open(create(options))
        val portable = allText(verified)
        listOf("authorization-private", sensor, decoder, "private-log-", "private-user-note",
            "private-device", "10:20:30:40:50:60", "capture-private", "linked-id", "linked-raw-", "terminal-").forEach {
            assertTrue("opt-in missing $it", portable.contains(it))
        }
        val run = JsonParser.parseString(text(verified, "probe-run.json")).asJsonArray[0].asJsonObject
        assertEquals(51.5, run.get("latitude").asDouble, 1e-9)
        assertEquals(-0.14, run.get("longitude").asDouble, 1e-9)
        val detectionRow = JsonParser.parseString(text(verified, "linked-detections.json"))
            .asJsonArray[0].asJsonObject
        assertEquals(40.0, detectionRow.get("latitude").asDouble, 1e-9)
        assertEquals("private-user-note", detectionRow.get("userNote").asString)
        assertEquals("private-log-$sensor", JsonParser.parseString(text(verified, "probe-observations.json"))
            .asJsonArray[1].asJsonObject.getAsJsonObject("payload").get("text").asString)
    }

    @Test
    fun `location storage off forces removal and deletion leaves a documented weak link`() {
        val verified = open(create(storeLocation = false))
        val run = JsonParser.parseString(text(verified, "probe-run.json")).asJsonArray[0].asJsonObject
        assertTrue(run.get("latitude").isJsonNull)
        assertEquals("REMOVED", JsonParser.parseString(text(verified, "metadata.json")).asJsonObject
            .getAsJsonObject("privacy").get("locationPrecision").asString)

        val deleted = open(create(detections = emptyList()))
        assertEquals(0, JsonParser.parseString(text(deleted, "linked-detections.json")).asJsonArray.size())
        assertTrue(text(deleted, "redaction.json").contains("omittedLinkedDetectionIds"))
        assertTrue(text(deleted, "redaction.json").contains("Missing weak links are documented"))
        assertTrue("an unrelated row is not pulled in", !allText(deleted).contains("unrelated"))
        assertTrue(JsonParser.parseString(text(deleted, "probe-observations.json"))
            .asJsonArray[1].asJsonObject.get("detectionId").isJsonNull)
    }

    @Test
    fun `memory only snapshot export works without Room and unknown payloads stay bounded`() {
        val unknown = runLog.copy(
            id = "obs-unknown", kind = ProbeObservationKind.UNKNOWN_RAW,
            outcome = ProbeObservationOutcome.UNKNOWN,
            payloadJson = ProbeObservationJson.encode(ProbeObservationPayload.UnknownRaw(99, "cafe$sensor")),
            payloadBytes = 12, dedupeKey = "3".repeat(64)
        )
        val memory = snapshot().copy(observations = listOf(tpms, unknown))
        val verified = open(create(snapshots = listOf(memory)))
        assertTrue(verified.intact)
        assertTrue(text(verified, "metadata.json").contains("memory-session run"))
        assertFalse(allText(verified).contains("cafe$sensor"))
        assertTrue(allText(verified).contains("UNKNOWN_RAW"))
    }

    @Test
    fun `integrity detects tampering without claiming RF causality`() {
        val container = create()
        container[container.lastIndex] = (container.last().toInt() xor 1).toByte()
        try {
            open(container)
            fail("Tampering was accepted")
        } catch (expected: EvidenceContainerException) {
            assertEquals(EvidenceContainerException.Reason.WRONG_PASSPHRASE_OR_TAMPERED, expected.reason)
        }
        val verified = open(create())
        assertTrue(text(verified, "README.txt").contains("An intact bundle says nothing about RF causality"))
        assertTrue(text(verified, "metadata.json").contains("none proves wake causality"))
    }

    @Test
    fun `ephemeral repository create includes existing linked detections from memory after redaction`() = runTest {
        val repository = mockk<ProbeRunRepository>()
        val detections = mockk<DetectionRepository>()
        val ephemeralDetections = mockk<EphemeralDetectionRepository>()
        val privacy = mockk<PrivacySettingsRepository>()
        val manager = mockk<ExportManager>()
        coEvery { repository.getRunSnapshot("run-export") } returns snapshot()
        coEvery { ephemeralDetections.getDetectionById("linked-id") } returns linked
        every { privacy.settings } returns flowOf(
            PrivacySettings(ephemeralModeEnabled = true, storeLocationWithDetections = true)
        )
        every { manager.evidenceMetadata(any(), any(), any(), any(), any()) } returns metadata()
        val exporter = ProbeRunEvidenceExporter(repository, detections, ephemeralDetections, privacy, manager)

        val verified = open(exporter.create(listOf("run-export"), passphrase,
            iterations = iterations, minIterations = iterations))

        assertTrue(verified.intact)
        val linkedRows = JsonParser.parseString(text(verified, "linked-detections.json")).asJsonArray
        assertEquals(1, linkedRows.size())
        assertFalse(linkedRows[0].asJsonObject.get("id").asString.contains("linked-id"))
        val omitted = JsonParser.parseString(text(verified, "redaction.json")).asJsonObject
            .getAsJsonArray("runs")[0].asJsonObject.getAsJsonArray("omittedLinkedDetectionIds")
        assertEquals(0, omitted.size())
        coVerify(exactly = 1) { repository.getRunSnapshot("run-export") }
        coVerify(exactly = 1) { ephemeralDetections.getDetectionById("linked-id") }
        coVerify(exactly = 0) { detections.getDetectionById(any()) }
        coVerify(exactly = 0) { detections.getAllDetectionsSnapshot() }
    }

    @Test
    fun `selection and source bounds are checked before encryption`() {
        val many = (0 until 65).map { index ->
            snapshot().let { selected ->
                selected.copy(
                    run = selected.run.copy(id = "run-$index"),
                    observations = selected.observations.map { it.copy(runId = "run-$index") }
                )
            }
        }
        try {
            create(snapshots = many)
            fail("65 runs accepted")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("1..64"))
        }
        val wrongRun = snapshot().let { it.copy(observations = listOf(it.observations[0].copy(runId = "wrong"))) }
        try {
            create(snapshots = listOf(wrongRun), detections = emptyList())
            fail("cross-run observation accepted")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("another run"))
        }
    }
}
