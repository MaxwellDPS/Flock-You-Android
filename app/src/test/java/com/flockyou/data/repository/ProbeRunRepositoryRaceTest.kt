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
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ProbeRunRepositoryRaceTest {
    @Test
    fun `losing later terminal reloads first terminal instead of applying stale session mutation`() = runTest {
        val runDao = mockk<ProbeRunDao>(relaxed = true)
        val observationDao = mockk<ProbeObservationDao>(relaxed = true)
        val durableRuns = linkedMapOf<String, ProbeRunEntity>()
        coEvery { runDao.insertPending(any()) } answers {
            val entity = firstArg<ProbeRunEntity>()
            durableRuns[entity.id] = entity
        }
        coEvery { runDao.getRun(any()) } answers { durableRuns[firstArg()] }
        coEvery { observationDao.getForRun(any()) } returns emptyList()
        coEvery {
            runDao.finish(any(), any(), any(), any(), any(), any(), any(), any())
        } answers {
            val current = durableRuns[firstArg()] ?: return@answers 0
            if (!current.toDomain().isTerminal) {
                durableRuns[current.id] = current.copy(
                    lifecycle = arg<String>(4),
                    terminalErrorCode = arg<Int?>(5),
                    terminalDetail = arg<String?>(6),
                    endedAtMs = arg<Long>(7),
                    updatedAtMs = arg<Long>(7)
                )
                1
            } else 0
        }
        var transaction = 0
        val session = SessionProbeRunStore()
        val repository = ProbeRunRepository(
            runDao,
            observationDao,
            session,
            mockk(relaxed = true),
            object : ProbeRunTransactionRunner {
                override suspend fun <T> run(block: suspend () -> T): T {
                    transaction++
                    if (transaction == 2) {
                        // Process B commits COMPLETE after A's initial PENDING read but before A's SQL update.
                        durableRuns["race"] = durableRuns.getValue("race").copy(
                            lifecycle = "COMPLETE",
                            terminalDetail = "peer won",
                            endedAtMs = 5,
                            updatedAtMs = 5
                        )
                    }
                    return block()
                }
            }
        )
        val run = ProbeRun.created(ProbeRunCreation(
            id = "race",
            probeId = "tire_kicker",
            executorKind = ProbeExecutorKind.FLIPPER,
            radioResource = ProbeRadioResource.FLIPPER_RFID_LF_AND_CC1101,
            ownerKey = "ui.flipper",
            executionMode = ProbeExecutionMode.CORRELATED,
            schemaVersion = 1,
            wireOperationId = 7,
            transportGeneration = 2,
            parametersJson = "{}",
            authorizationTimestampMs = 1,
            authorizationExpiresAtMs = 1000,
            authorizationNote = null
        ), 1)
        repository.createPending(run, ProbeRunStorage.DURABLE_REQUIRED)

        assertFalse(repository.finish(
            run.id,
            ProbeLiveIdentity.from(run),
            ProbeTerminal(ProbeRunLifecycle.REFUSED, detail = "later loser"),
            6
        ))

        val snapshot = repository.getRunSnapshot(run.id)!!
        assertEquals(ProbeRunLifecycle.COMPLETE, snapshot.run.lifecycle)
        assertEquals(5L, snapshot.run.updatedAtMs)
        assertEquals(5L, snapshot.run.endedAtMs)
        assertEquals("peer won", snapshot.run.terminalDetail)
    }
}
