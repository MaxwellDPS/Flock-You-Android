package com.flockyou.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProbeRunDaoTest {
    private lateinit var database: FlockYouDatabase
    private lateinit var runDao: ProbeRunDao
    private lateinit var observationDao: ProbeObservationDao
    private lateinit var session: SessionProbeRunStore
    private lateinit var repository: ProbeRunRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, FlockYouDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        runDao = database.probeRunDao()
        observationDao = database.probeObservationDao()
        session = SessionProbeRunStore()
        repository = ProbeRunRepository(runDao, observationDao, session, database)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun conditionalUpdatesCheckSchemaGenerationOperationAndFirstTerminal() = runTest {
        val run = androidTestRun("identity")
        runDao.insertPending(run.toEntity())
        val correct = ProbeLiveIdentity.from(run)
        val stale = correct.copy(transportGeneration = 999)
        assertEquals(0, runDao.markWriteAccepted(run.id, stale.transportGeneration, 7, 1, 10))
        assertNull(runDao.getRun(run.id)!!.writeAcceptedAtMs)
        assertEquals(1, runDao.markWriteAccepted(run.id, 2, 7, 1, 11))
        assertEquals(0, runDao.markWriteAccepted(run.id, 2, 7, 2, 12))
        assertEquals(1, runDao.markTransmitted(run.id, 2, 7, 1, 13))

        coroutineScope {
            listOf(
                async { runDao.finish(run.id, 2, 7, 1, "COMPLETE", null, null, 20) },
                async { runDao.finish(run.id, 2, 7, 1, "REFUSED", -1, "late", 21) }
            ).awaitAll()
        }
        assertFalse(repository.finish(run.id, correct, ProbeTerminal.complete(), 22))
        val stored = runDao.getRun(run.id)!!
        assertTrue(stored.lifecycle == "COMPLETE" || stored.lifecycle == "REFUSED")
        assertTrue(stored.endedAtMs == 20L || stored.endedAtMs == 21L)
        assertEquals(13L, stored.transmittedAtMs)
        // A late milestone changes only its own timestamp, never the first terminal state.
        runDao.markCompletionAck(run.id, 2, 7, 1, 23)
        runDao.markListening(run.id, 2, 7, 1, 24)
        assertEquals(stored.lifecycle, runDao.getRun(run.id)!!.lifecycle)
    }

    @Test
    fun observationUniqueConstraintDedupesPerRunAndWeakIdsHaveNoDetectionFk() = runTest {
        val first = androidTestRun("first")
        val second = androidTestRun("second")
        runDao.insertPending(first.toEntity())
        runDao.insertPending(second.toEntity())
        val observation = androidTestObservation(first.id, "same", 10).copy(
            detectionId = "ordinary-detection",
            captureId = "ordinary-capture"
        )
        assertTrue(observationDao.insertIfAbsent(observation.toEntity()) >= 0)
        assertEquals(-1L, observationDao.insertIfAbsent(observation.copy(id = "different-id").toEntity()))
        assertTrue(observationDao.insertIfAbsent(observation.copy(id = "other-obs", runId = second.id).toEntity()) >= 0)
        assertEquals(1, observationDao.countForRun(first.id))

        database.openHelper.writableDatabase.execSQL("DELETE FROM detections WHERE id = 'ordinary-detection'")
        assertEquals("ordinary-detection", observationDao.getForRun(first.id).single().detectionId)
    }

    @Test
    fun repositoryEnforcesObservationBoundsDuplicatesStaleTerminalAndOperatorException() = runTest {
        val run = androidTestRun("bounds")
        repository.createPending(run, ProbeRunStorage.DURABLE_REQUIRED)
        val identity = ProbeLiveIdentity.from(run)
        repeat(ProbeRun.MAX_AUTOMATED_OBSERVATIONS) { index ->
            assertEquals(ProbeObservationAcceptance.ACCEPTED, repository.appendObservation(
                run.id, identity, androidTestObservation(run.id, "obs-$index", 10 + index.toLong(), 115)
            ))
        }
        assertEquals(ProbeObservationAcceptance.DROPPED, repository.appendObservation(
            run.id, identity, androidTestObservation(run.id, "overflow", 100, 1)
        ))
        assertEquals(ProbeObservationAcceptance.DUPLICATE, repository.appendObservation(
            run.id, identity, androidTestObservation(run.id, "obs-0", 101, 115)
        ))
        var snapshot = repository.getRunSnapshot(run.id)!!
        assertEquals(31, snapshot.observations.size)
        assertEquals(31, snapshot.run.observationCount)
        assertEquals(31 * 115, snapshot.run.observationPayloadBytes)
        assertTrue(snapshot.run.observationsDropped)

        assertTrue(repository.finish(run.id, identity, ProbeTerminal.complete("no effect required"), 200))
        assertEquals(ProbeObservationAcceptance.STALE, repository.appendObservation(
            run.id, identity, androidTestObservation(run.id, "late", 201)
        ))
        assertTrue(repository.confirmOperatorEffect(
            run.id, ProbeOperatorEffect.CONFIRMED, null,
            androidTestObservation(run.id, "operator", 202).copy(
                phase = ProbeObservationPhase.OPERATOR,
                kind = ProbeObservationKind.OPERATOR_EFFECT,
                correlation = ProbeObservationCorrelation.OPERATOR
            ), 202
        ))
        snapshot = repository.getRunSnapshot(run.id)!!
        assertEquals(ProbeRunLifecycle.COMPLETE, snapshot.run.lifecycle)
        assertEquals(202L, snapshot.run.operatorConfirmedAtMs)
        assertEquals(202L, snapshot.run.effectObservedAtMs)
        assertNull(snapshot.run.transmittedAtMs)
        assertNull(snapshot.run.completionAckAtMs)
        // One slot is reserved for the operator record, so it is stored on a full run.
        assertEquals(32, snapshot.observations.size)
        assertTrue(snapshot.observations.any { it.kind == ProbeObservationKind.OPERATOR_EFFECT })
        assertTrue(snapshot.run.observationsDropped)
    }

    @Test
    fun retentionDeletesByCreationAndCascadeWithoutTouchingRecentRows() = runTest {
        repository.createPending(androidTestRun("old", createdAt = 1), ProbeRunStorage.DURABLE_REQUIRED)
        repository.createPending(androidTestRun("recent", createdAt = 100), ProbeRunStorage.DURABLE_REQUIRED)
        repository.appendObservation("old", ProbeLiveIdentity.from(repository.getRunSnapshot("old")!!.run),
            androidTestObservation("old", "old-evidence", 2))
        repository.deleteOlderThan(50)
        assertNull(runDao.getRun("old"))
        assertTrue(observationDao.getForRun("old").isEmpty())
        assertTrue(repository.getRunSnapshot("old") == null)
        assertEquals("recent", runDao.getHistorySnapshot().single().id)
    }

    @Test
    fun recoveryOnlyInterruptsOwnerAndCannotResurrectPurgedRows() = runTest {
        val mine = androidTestRun("mine", owner = "ui.flipper")
        val other = androidTestRun("other", owner = "scanning.direct-esp")
        repository.createPending(mine, ProbeRunStorage.DURABLE_REQUIRED)
        repository.createPending(other, ProbeRunStorage.DURABLE_REQUIRED)
        assertEquals(listOf("mine"), repository.recoverInterrupted("ui.flipper", 300).map { it.id })
        assertTrue(repository.recoverInterrupted("ui.flipper", 301).isEmpty())
        assertEquals("INTERRUPTED", runDao.getRun("mine")!!.lifecycle)
        assertEquals("PENDING", runDao.getRun("other")!!.lifecycle)
        assertNull(runDao.getRun("mine")!!.transmittedAtMs)

        repository.purgeDurable()
        repository.markTransmitted(mine.id, ProbeLiveIdentity.from(mine), 302)
        assertNull(runDao.getRun(mine.id))
        assertNull(repository.getRunSnapshot(mine.id)) // Purged durable mirror is not reinserted.
    }
}

internal fun androidTestRun(id: String, createdAt: Long = 1, owner: String = "ui.flipper"): ProbeRun =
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
        authorizationExpiresAtMs = 1000,
        authorizationNote = null
    ), createdAt)

internal fun androidTestObservation(runId: String, key: String, at: Long, bytes: Int = 1): ProbeObservation =
    ProbeObservation.create(
        runId = runId,
        phase = ProbeObservationPhase.BASELINE,
        kind = ProbeObservationKind.RUN_LOG,
        outcome = ProbeObservationOutcome.UNKNOWN,
        correlation = ProbeObservationCorrelation.TIME_WINDOW,
        receivedAtMs = at,
        payload = ProbeObservationPayload.RunLog(key),
        payloadBytes = bytes,
        dedupeKey = MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    )
