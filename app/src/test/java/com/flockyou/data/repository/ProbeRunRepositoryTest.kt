package com.flockyou.data.repository

import com.flockyou.scanner.probes.execution.ProbeExecutionMode
import com.flockyou.scanner.probes.execution.ProbeExecutorKind
import com.flockyou.scanner.probes.execution.ProbeLiveIdentity
import com.flockyou.scanner.probes.execution.ProbeRadioResource
import com.flockyou.scanner.probes.execution.ProbeRun
import com.flockyou.scanner.probes.execution.ProbeRunCreation
import com.flockyou.scanner.probes.execution.ProbeRunLifecycle
import com.flockyou.scanner.probes.execution.ProbeRunStorage
import com.flockyou.scanner.probes.execution.ProbeTerminal
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class ProbeRunRepositoryTest {
    private lateinit var runDao: ProbeRunDao
    private lateinit var observationDao: ProbeObservationDao
    private lateinit var session: SessionProbeRunStore
    private lateinit var repository: ProbeRunRepository
    private val durableRuns = linkedMapOf<String, ProbeRunEntity>()
    private val durableObservations = linkedMapOf<String, MutableList<ProbeObservationEntity>>()
    private var insertCalls = 0

    @Before
    fun setUp() {
        durableRuns.clear()
        durableObservations.clear()
        insertCalls = 0
        runDao = mockk(relaxed = true)
        observationDao = mockk(relaxed = true)
        session = SessionProbeRunStore()
        coEvery { runDao.insertPending(any()) } answers {
            insertCalls++
            val run = firstArg<ProbeRunEntity>()
            check(durableRuns.put(run.id, run) == null) { "Duplicate run" }
        }
        coEvery { runDao.getRun(any()) } answers { durableRuns[firstArg()] }
        coEvery { runDao.getNonterminalRunsForOwner(any()) } answers {
            durableRuns.values.filter {
                it.ownerKey == firstArg<String>() && it.lifecycle in setOf("PENDING", "SENT", "LISTENING")
            }
        }
        coEvery { runDao.recoverInterrupted(any(), any(), any()) } answers {
            val owner = firstArg<String>()
            val at = secondArg<Long>()
            val matches = durableRuns.values.filter {
                it.ownerKey == owner && it.lifecycle in setOf("PENDING", "SENT", "LISTENING")
            }
            matches.forEach { entity ->
                durableRuns[entity.id] = entity.copy(
                    lifecycle = "INTERRUPTED", terminalDetail = thirdArg(), endedAtMs = at, updatedAtMs = at
                )
            }
            matches.size
        }
        coEvery { observationDao.getForRun(any()) } answers {
            durableObservations[firstArg()].orEmpty().toList()
        }
        coEvery { runDao.deleteAll() } answers {
            val count = durableRuns.size
            durableRuns.clear()
            durableObservations.clear()
            count
        }
        coEvery { runDao.deleteOlderThan(any()) } answers {
            val cutoff = firstArg<Long>()
            val old = durableRuns.values.filter { it.createdAtMs < cutoff }.map { it.id }
            old.forEach(durableRuns::remove)
            old.forEach(durableObservations::remove)
            old.size

        }
        repository = ProbeRunRepository(
            runDao,
            observationDao,
            session,
            mockk(relaxed = true),
            object : ProbeRunTransactionRunner {
                override suspend fun <T> run(block: suspend () -> T): T = block()
            }
        )
    }

    @Test
    fun `durable-required failure is returned before execution and never downgrades to memory`() = runTest {
        coEvery { runDao.insertPending(any()) } answers {
            insertCalls++
            throw IOException("database locked")
        }
        val run = testRun("audit")
        try {
            repository.createPending(run, ProbeRunStorage.DURABLE_REQUIRED)
            fail("Expected insert failure")
        } catch (expected: IOException) {
            assertEquals("database locked", expected.message)
        }
        assertNull(session.getRunSnapshot(run.id))
        assertEquals(1, insertCalls)
    }

    @Test
    fun `memory creation performs no durable insert and pending exists after return`() = runTest {
        val run = testRun("memory")
        repository.createPending(run, ProbeRunStorage.MEMORY_ONLY)
        assertEquals(0, insertCalls)
        assertEquals(ProbeRunLifecycle.PENDING, repository.getRunSnapshot(run.id)!!.run.lifecycle)
    }

    @Test
    fun `late event after durable deletion updates existing mirror but never reinserts`() = runTest {
        val run = testRun("deleted")
        repository.createPending(run, ProbeRunStorage.DURABLE_REQUIRED)
        durableRuns.remove(run.id) // Ephemeral purge in this or another process.
        repository.markTransmitted(run.id, ProbeLiveIdentity.from(run), 50)
        assertNull(durableRuns[run.id])
        assertEquals(1, insertCalls)
        assertEquals(50L, session.getRunSnapshot(run.id)!!.run.transmittedAtMs)
    }

    @Test
    fun `failed later durable write preserves live milestone and exposes warning`() = runTest {
        val run = testRun("warning")
        repository.createPending(run, ProbeRunStorage.DURABLE_REQUIRED)
        coEvery { runDao.markTransmitted(any(), any(), any(), any(), any()) } throws IOException("full")
        repository.markTransmitted(run.id, ProbeLiveIdentity.from(run), 60)
        assertEquals(60L, repository.getRunSnapshot(run.id)!!.run.transmittedAtMs)
        assertTrue(repository.persistenceWarnings.value.containsKey(run.id))
    }

    @Test
    fun `committed row replaces mirror even when its timestamp is not newer`() = runTest {
        val run = testRun("same-ms")
        repository.createPending(run, ProbeRunStorage.DURABLE_REQUIRED)
        val identity = ProbeLiveIdentity.from(run)
        coEvery { runDao.markListening(any(), any(), any(), any(), any()) } answers {
            val entity = durableRuns.getValue(firstArg())
            durableRuns[entity.id] = entity.copy(lifecycle = "LISTENING", updatedAtMs = arg(4))
            1
        }
        coEvery { runDao.finish(any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            val entity = durableRuns.getValue(firstArg())
            durableRuns[entity.id] = entity.copy(lifecycle = arg(4), endedAtMs = arg(7), updatedAtMs = arg(7))
            1
        }
        repository.markListening(run.id, identity, 1005)
        assertEquals(ProbeRunLifecycle.LISTENING, session.getRunSnapshot(run.id)!!.run.lifecycle)
        // An older wall-clock stamp than the milestone: a strictly-newer check kept the mirror LISTENING.
        assertTrue(repository.finish(run.id, identity, ProbeTerminal.complete(), 1000))
        assertEquals("COMPLETE", durableRuns.getValue(run.id).lifecycle)
        assertEquals(ProbeRunLifecycle.COMPLETE, session.getRunSnapshot(run.id)!!.run.lifecycle)
        assertTrue(repository.persistenceWarnings.value.isEmpty())
    }

    @Test
    fun `stale callback does not settle memory or durable state`() = runTest {
        val run = testRun("stale")
        repository.createPending(run, ProbeRunStorage.DURABLE_REQUIRED)
        val stale = ProbeLiveIdentity(run.id, transportGeneration = 999, wireOperationId = 7, schemaVersion = 1)
        coEvery { runDao.finish(any(), any(), any(), any(), any(), any(), any(), any()) } returns 0
        assertFalse(repository.finish(run.id, stale, ProbeTerminal.complete(), 70))
        assertEquals(ProbeRunLifecycle.PENDING, repository.getRunSnapshot(run.id)!!.run.lifecycle)
        assertNull(repository.getRunSnapshot(run.id)!!.run.transmittedAtMs)
    }

    @Test
    fun `recovery touches only owner and never reconstructs a wire resend`() = runTest {
        val mine = testRun("mine", owner = "ui.flipper")
        val other = testRun("other", owner = "scanning.direct-esp")
        repository.createPending(mine, ProbeRunStorage.DURABLE_REQUIRED)
        repository.createPending(other, ProbeRunStorage.MEMORY_ONLY)
        val recovered = repository.recoverInterrupted("ui.flipper", 100)
        assertEquals(listOf("mine"), recovered.map { it.id })
        assertEquals(ProbeRunLifecycle.INTERRUPTED, session.getRunSnapshot("mine")!!.run.lifecycle)
        assertEquals(ProbeRunLifecycle.PENDING, session.getRunSnapshot("other")!!.run.lifecycle)
        assertEquals(1, insertCalls)
        assertEquals(SessionProbeRunStore.RECOVERY_DETAIL, durableRuns.getValue("mine").terminalDetail)
        assertTrue(repository.recoverInterrupted("ui.flipper", 101).isEmpty())
        assertNull(session.getRunSnapshot("mine")!!.run.transmittedAtMs)
    }

    @Test
    fun `retention and wipe clear mirrors with their durable rows`() = runTest {
        repository.createPending(testRun("old", createdAt = 1), ProbeRunStorage.DURABLE_REQUIRED)
        repository.createPending(testRun("new", createdAt = 100), ProbeRunStorage.DURABLE_REQUIRED)
        repository.deleteOlderThan(50)
        assertNull(repository.getRunSnapshot("old"))
        assertEquals(ProbeRunLifecycle.PENDING, repository.getRunSnapshot("new")!!.run.lifecycle)
        repository.wipeSessionAndDurable()
        assertTrue(durableRuns.isEmpty())
        assertNull(repository.getRunSnapshot("new"))
    }

    @Test
    fun `failed Room wipe still clears live session and reports error`() = runTest {
        val run = testRun("wipe")
        repository.createPending(run, ProbeRunStorage.DURABLE_REQUIRED)
        coEvery { runDao.deleteAll() } answers {
            durableRuns.clear()
            throw IOException("cannot delete")
        }
        try {
            repository.wipeSessionAndDurable()
            fail("Expected wipe failure")
        } catch (expected: IOException) {
            // The live store is fenced even if nuke also has to remove a damaged database file.
        }
        assertNull(repository.getRunSnapshot(run.id))
        coVerify(exactly = 1) { runDao.deleteAll() }
    }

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
            authorizationExpiresAtMs = 1000,
            authorizationNote = null
        ), createdAt)
}
