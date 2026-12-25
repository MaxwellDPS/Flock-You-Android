package com.flockyou.service

import com.flockyou.service.CellularMonitor.AnomalyType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ServingCellEvidence and CampedTestNetworkReports (CellularEvidence.kt). */
class CellularEvidenceTest {

    private fun obs(fact: CellFact, text: String = fact.name) =
        FactObservation(fact, AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA, text)

    @Test
    fun `facts of one cell accumulate across passes and restatements count once`() {
        val evidence = ServingCellEvidence()
        val first = evidence.observe("cell", 0L, listOf(obs(CellFact.NEW_CELL_HERE), obs(CellFact.NEW_CELL_HERE, "again")))
        assertEquals(1, first.count)
        val second = evidence.observe("cell", 30_000L, listOf(obs(CellFact.FOREIGN_AREA_CODE)))
        assertEquals(2, second.count)
        assertEquals(setOf(CellFact.FOREIGN_AREA_CODE), second.newFacts)
        val third = evidence.observe("cell", 60_000L, listOf(obs(CellFact.PLACE_MISMATCH), obs(CellFact.NEW_CELL_HERE)))
        assertEquals(3, third.count)
        assertEquals(CellularScoring.corroborationFloor(3), 50)
        // Another cell has its own evidence
        assertEquals(1, evidence.observe("other", 60_000L, listOf(obs(CellFact.PROXIMITY))).count)
    }

    @Test
    fun `facts expire after their lifetime and a reported level is remembered until then`() {
        val evidence = ServingCellEvidence(lifetimeMs = 60_000L)
        evidence.observe("cell", 0L, listOf(obs(CellFact.NEW_CELL_HERE), obs(CellFact.PROXIMITY)))
        evidence.markReported("cell", 2)
        assertEquals(2, evidence.observe("cell", 30_000L, emptyList()).reportedSeverity)
        assertTrue(evidence.holds("cell", CellFact.PROXIMITY, 30_000L))
        val later = evidence.observe("cell", 200_000L, listOf(obs(CellFact.NO_NEIGHBOURS)))
        assertEquals(1, later.count)
        assertFalse(evidence.holds("cell", CellFact.PROXIMITY, 200_000L))
        evidence.clear()
        assertFalse(evidence.holds("cell", CellFact.NO_NEIGHBOURS, 200_000L))
    }

    @Test
    fun `the reported level is forgotten with the last fact although the phone stays on the cell`() {
        val evidence = ServingCellEvidence(lifetimeMs = 60_000L)
        evidence.observe("cell", 0L, listOf(obs(CellFact.NEW_CELL_HERE)))
        evidence.markReported("cell", 2)
        for (t in 3_000L..57_000L step 3_000L) assertEquals(2, evidence.observe("cell", t, emptyList()).reportedSeverity)
        assertEquals(-1, evidence.observe("cell", 60_000L, emptyList()).reportedSeverity)
    }

    @Test
    fun `a camped test network is reported once, re-sighted at most every minute`() {
        val camps = CampedTestNetworkReports()
        var reports = 0
        var resights = 0
        var t = 0L
        repeat(200) { // ten minutes of 3 s polls
            camps.onServing("cell", t)
            when (val d = camps.onTestNetwork("cell", t)) {
                CampedTestNetworkReports.Decision.Report -> { reports++; camps.reported("cell", "id-1", t) }
                is CampedTestNetworkReports.Decision.Resight -> { resights++; assertEquals("id-1", d.anomalyId) }
                CampedTestNetworkReports.Decision.Quiet -> Unit
            }
            t += 3_000L
        }
        assertEquals(1, reports)
        assertEquals(9, resights)
    }

    @Test
    fun `leaving the cell and coming back later is a new report, a short bounce is not`() {
        val camps = CampedTestNetworkReports()
        camps.onServing("cell", 0L)
        assertEquals(CampedTestNetworkReports.Decision.Report, camps.onTestNetwork("cell", 0L))
        camps.reported("cell", "id-1", 0L)
        // 30 s on another cell and back: the same camp
        camps.onServing("other", 10_000L)
        camps.onServing("cell", 40_000L)
        assertFalse(camps.onTestNetwork("cell", 40_000L) is CampedTestNetworkReports.Decision.Report)
        // Five minutes away and back: a new arrival
        camps.onServing("other", 50_000L)
        camps.onServing("cell", 350_000L)
        assertEquals(CampedTestNetworkReports.Decision.Report, camps.onTestNetwork("cell", 350_000L))
    }

    @Test
    fun `staying on the cell for hours reports again after the re-alert interval`() {
        val camps = CampedTestNetworkReports()
        camps.onServing("cell", 0L)
        camps.reported("cell", "id-1", 0L)
        assertEquals(
            CampedTestNetworkReports.Decision.Report,
            camps.onTestNetwork("cell", CampedTestNetworkReports.REALERT_MS)
        )
    }

    @Test
    fun `per-type intervals - downgrade and test network are not rate limited, the rest are`() {
        assertEquals(0L, anomalyTypeIntervalMs(AnomalyType.ENCRYPTION_DOWNGRADE, 3_000L))
        assertEquals(0L, anomalyTypeIntervalMs(AnomalyType.SUSPICIOUS_NETWORK, 3_000L))
        assertEquals(3_000L, anomalyTypeIntervalMs(AnomalyType.SIGNAL_SPIKE, 3_000L))
    }
}
