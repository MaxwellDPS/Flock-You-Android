package com.flockyou.service

import com.flockyou.detection.config.DetectionConstants
import com.flockyou.integrity.TwoGStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The place-based neighbour rules, the timing advance history, their weights, the SIM watch
 * plan and the 2G guidance wording: production objects, plain data in. All identifiers and
 * coordinates are made up.
 */
class CellularNeighbourhoodWatchTest {

    private val r = NeighbourhoodRules
    private val home = "25000:6500"
    private var now = 1_000_000L

    private fun lte(pci: Int, arfcn: Int = 1850, cellId: Long? = null) =
        CellSight(generation = 4, pci = pci, arfcn = arfcn, cellId = cellId, plmn = "73456")

    private fun gsm(bsic: Int, arfcn: Int = 62, cellId: Long? = null) =
        CellSight(generation = 2, pci = bsic, arfcn = arfcn, cellId = cellId, plmn = "73456")

    private fun CellNeighbourhoodWatch.sample(
        serving: CellSight,
        neighbours: List<CellSight>? = emptyList(),
        place: String? = home,
        stepMs: Long = 30_000L
    ): NeighbourhoodVerdict {
        now += stepMs
        return onSample(NeighbourhoodSample(now, 0L, place, serving, neighbours))
    }

    /** 25 observations over 12.5 minutes on cell 7001 (PCI 101) with two neighbours on its channel. */
    private fun CellNeighbourhoodWatch.learnHome() {
        repeat(25) { sample(lte(101, cellId = 7001L), listOf(lte(102), lte(103))) }
    }

    // ==================== serving cell never seen ====================

    @Test
    fun `a cell never listed at a known place on a measured channel is flagged after two samples`() {
        val watch = CellNeighbourhoodWatch()
        watch.learnHome()

        val first = watch.sample(lte(250, cellId = 9009L), listOf(lte(102)))
        assertFalse("one sample is not judged", first.servingNeverSeen)
        val second = watch.sample(lte(250, cellId = 9009L), listOf(lte(102)))
        assertTrue(second.servingNeverSeen)
        assertEquals(setOf(NeighbourhoodRule.SERVING_NEVER_SEEN), second.fired)
        assertEquals(3, second.knownCellsOnChannel)
        // Reported once per visit
        assertTrue(watch.sample(lte(250, cellId = 9009L)).fired.isEmpty())
        assertTrue(watch.current.servingNeverSeen)
    }

    @Test
    fun `a cell that was a neighbour here is not flagged when it starts serving`() {
        val watch = CellNeighbourhoodWatch()
        watch.learnHome()
        watch.sample(lte(102, cellId = 7002L))
        assertFalse(watch.sample(lte(102, cellId = 7002L)).any)
    }

    @Test
    fun `a new cell on a channel never measured here proves nothing`() {
        val watch = CellNeighbourhoodWatch()
        watch.learnHome()
        watch.sample(lte(250, arfcn = 5230, cellId = 9009L))
        assertFalse(watch.sample(lte(250, arfcn = 5230, cellId = 9009L)).servingNeverSeen)
    }

    @Test
    fun `a place seen only briefly is not known`() {
        val watch = CellNeighbourhoodWatch()
        repeat(25) { watch.sample(lte(101, cellId = 7001L), listOf(lte(102)), stepMs = 3_000L) } // 75 s
        watch.sample(lte(250, cellId = 9009L))
        assertFalse(watch.sample(lte(250, cellId = 9009L)).servingNeverSeen)
    }

    @Test
    fun `without a position nothing is judged or learned`() {
        val watch = CellNeighbourhoodWatch()
        repeat(25) { watch.sample(lte(101, cellId = 7001L), listOf(lte(102)), place = null) }
        watch.sample(lte(250, cellId = 9009L), place = null)
        assertFalse(watch.sample(lte(250, cellId = 9009L), place = null).any)
    }

    @Test
    fun `stale and repeated cell info is ignored`() {
        val watch = CellNeighbourhoodWatch()
        watch.learnHome()
        watch.sample(lte(250, cellId = 9009L))
        // Same cell info delivered again (age grows with the clock): not a second observation
        now += 30_000L
        val repeated = watch.onSample(NeighbourhoodSample(now, 30_000L, home, lte(250, cellId = 9009L), emptyList()))
        assertFalse(repeated.servingNeverSeen)
        now += 30_000L
        val unknownAge = watch.onSample(NeighbourhoodSample(now, null, home, lte(250, cellId = 9009L), emptyList()))
        assertFalse(unknownAge.servingNeverSeen)
    }

    // ==================== identity reused ====================

    @Test
    fun `known physical identity with a different cell ID is flagged`() {
        val watch = CellNeighbourhoodWatch()
        watch.learnHome()
        watch.sample(lte(101, cellId = 5_550_001L))
        val verdict = watch.sample(lte(101, cellId = 5_550_001L))
        assertTrue(verdict.identityReused)
        assertTrue(NeighbourhoodRule.IDENTITY_REUSED in verdict.fired)
        // The physical cell is known here, so it is not also "never seen"
        assertFalse(verdict.servingNeverSeen)
    }

    @Test
    fun `the conflicting cell ID does not become the owner by staying`() {
        val watch = CellNeighbourhoodWatch()
        watch.learnHome()
        repeat(10) { watch.sample(lte(101, cellId = 5_550_001L)) }
        // Back on the real cell, then the copy again an hour later: flagged again
        repeat(3) { watch.sample(lte(101, cellId = 7001L)) }
        watch.sample(lte(101, cellId = 5_550_001L), stepMs = 3_600_000L)
        assertTrue(watch.sample(lte(101, cellId = 5_550_001L)).identityReused)
        // The real cell is never the conflict
        watch.sample(lte(101, cellId = 7001L))
        assertFalse(watch.sample(lte(101, cellId = 7001L)).identityReused)
    }

    @Test
    fun `a reported conflict is remembered for a day, for its cell ID and level only`() {
        val watch = CellNeighbourhoodWatch()
        watch.learnHome()
        val signs = setOf("PLACE_MISMATCH")
        fun visit(cellId: Long) = repeat(2) { watch.sample(lte(101, cellId = cellId)) }
        visit(5_550_001L)
        assertEquals(EarlierCell(listOf(7001L), 101, 1850), watch.current.earlierCell)
        assertFalse(watch.reuseAlreadyReported(2, signs, now))
        watch.reuseReported(2, signs, now)
        val reportedAt = now
        visit(7001L)
        assertFalse("the real cell has no conflict", watch.reuseAlreadyReported(2, signs, now))
        visit(5_550_001L)
        assertTrue(watch.current.identityReused)
        assertTrue(watch.reuseAlreadyReported(2, signs, now))
        assertFalse("another sign is new", watch.reuseAlreadyReported(2, signs + "PROXIMITY", now))
        assertFalse("a higher level is new", watch.reuseAlreadyReported(3, signs, now))
        watch.reuseReported(2, signs, now) // does not move the window
        assertFalse(watch.reuseAlreadyReported(2, signs, reportedAt + r.REUSE_REPORT_INTERVAL_MS))
        visit(5_550_002L)
        assertFalse("another cell ID is new", watch.reuseAlreadyReported(2, signs, now))
        visit(5_550_001L)
        watch.pruneOlderThan(reportedAt + 1)
        assertFalse(watch.reuseAlreadyReported(2, signs, now))
    }

    @Test
    fun `another operator's cell ID on a shared radio cell is not a conflict`() {
        val watch = CellNeighbourhoodWatch()
        watch.learnHome()
        val other = CellSight(4, 101, 1850, cellId = 8_800_001L, plmn = "73499")
        watch.sample(other)
        assertFalse(watch.sample(other).identityReused)
    }

    // ==================== only 2G ====================

    @Test
    fun `only 2G cells where 4G was the norm holds after three samples over thirty seconds`() {
        val watch = CellNeighbourhoodWatch()
        watch.learnHome()
        assertFalse(watch.sample(gsm(11, cellId = 301L), listOf(gsm(12))).only2g)
        assertFalse(watch.sample(gsm(11, cellId = 301L), listOf(gsm(12)), stepMs = 5_000L).only2g)
        val third = watch.sample(gsm(11, cellId = 301L), listOf(gsm(12)))
        assertTrue(third.only2g)
        assertTrue(NeighbourhoodRule.ONLY_2G in third.fired)
        assertEquals(100, third.modernSharePercent)
        // A long downgrade does not unlearn the expectation
        repeat(100) { watch.sample(gsm(11, cellId = 301L), listOf(gsm(12))) }
        assertTrue(watch.current.only2g)
    }

    @Test
    fun `a 4G cell still listed while on 2G is not a 2G-only neighbourhood`() {
        val watch = CellNeighbourhoodWatch()
        watch.learnHome()
        repeat(5) { assertFalse(watch.sample(gsm(11, cellId = 301L), listOf(gsm(12), lte(102))).only2g) }
    }

    @Test
    fun `2G at a place where 2G is ordinary is not flagged`() {
        val watch = CellNeighbourhoodWatch()
        repeat(25) { watch.sample(gsm(11, cellId = 301L), listOf(gsm(12))) }
        repeat(5) { assertFalse(watch.sample(gsm(13, cellId = 302L), listOf(gsm(12))).only2g) }
    }

    @Test
    fun `an unreadable neighbour list is not a 2G-only neighbourhood`() {
        val watch = CellNeighbourhoodWatch()
        watch.learnHome()
        repeat(5) { assertFalse(watch.sample(gsm(11, cellId = 301L), neighbours = null).only2g) }
    }

    @Test
    fun `clear forgets the places, resetStreaks keeps them`() {
        val watch = CellNeighbourhoodWatch()
        watch.learnHome()
        watch.resetStreaks()
        watch.sample(lte(250, cellId = 9009L))
        assertTrue(watch.sample(lte(250, cellId = 9009L)).servingNeverSeen)
        watch.clear()
        watch.sample(lte(251, cellId = 9010L))
        assertFalse(watch.sample(lte(251, cellId = 9010L)).any)
    }

    @Test
    fun `place key is a grid square and null without coordinates`() {
        assertNull(r.placeKey(null, 13.0))
        assertNull(r.placeKey(0.0, 0.0))
        assertEquals(r.placeKey(50.0001, 13.0001), r.placeKey(50.0009, 13.0009))
        assertFalse(r.placeKey(50.0001, 13.0001) == r.placeKey(50.0101, 13.0001))
    }

    // ==================== timing advance ====================

    @Test
    fun `timing advance distances handle ranges and the unavailable marker`() {
        assertNull(TimingAdvanceDistance.lte(Int.MAX_VALUE))
        assertNull(TimingAdvanceDistance.lte(null))
        assertNull(TimingAdvanceDistance.lte(-1))
        assertNull(TimingAdvanceDistance.lte(1283))
        assertEquals(TimingAdvanceDistance(0, 78), TimingAdvanceDistance.lte(0))
        assertEquals(780, TimingAdvanceDistance.lte(10)!!.meters)
        assertNull(TimingAdvanceDistance.gsm(220))
        assertEquals(554 * 3, TimingAdvanceDistance.gsm(3)!!.meters)
        assertNull(TimingAdvanceDistance.gsm(Int.MAX_VALUE))
    }

    private fun TimingAdvanceHistory.reading(
        lteTa: Int?,
        cell: String? = "cell-a",
        lat: Double? = 50.0,
        lon: Double? = 13.0,
        stepMs: Long = 60_000L
    ): TimingAdvanceVerdict {
        now += stepMs
        return onSample(TimingAdvanceSample(now, 0L, cell, TimingAdvanceDistance.lte(lteTa), lat, lon))
    }

    @Test
    fun `a cell that suddenly reads far nearer than its own history is flagged`() {
        val history = TimingAdvanceHistory()
        repeat(12) { history.reading(38 + it % 3) } // about 3 km, 12 minutes
        assertFalse(history.reading(1, stepMs = 20_000L).mismatch)
        assertFalse(history.reading(0, stepMs = 20_000L).mismatch)
        val third = history.reading(1, stepMs = 20_000L)
        assertTrue(third.mismatch)
        assertTrue(third.fired)
        assertEquals(78, third.nowMeters)
        assertEquals(38 * 78, third.earlierMinMeters)
        assertEquals(40 * 78, third.earlierMaxMeters)
        assertFalse("reported once", history.reading(1, stepMs = 20_000L).fired)
        // Back in range: over
        assertFalse(history.reading(39).mismatch)
    }

    @Test
    fun `a mismatch against an hour of readings has a solid history, against twelve minutes not`() {
        val long = TimingAdvanceHistory()
        repeat(13) { long.reading(10, stepMs = 5 * 60_000L) } // 60 minutes at about 800 m
        repeat(2) { long.reading(40, stepMs = 20_000L) }
        val verdict = long.reading(40, stepMs = 20_000L)
        assertTrue(verdict.mismatch)
        assertTrue(verdict.solidHistory)

        val short = TimingAdvanceHistory()
        repeat(12) { short.reading(10) } // 11 minutes
        repeat(2) { short.reading(40, stepMs = 20_000L) }
        val shortVerdict = short.reading(40, stepMs = 20_000L)
        assertTrue(shortVerdict.mismatch)
        assertFalse(shortVerdict.solidHistory)
    }

    @Test
    fun `retention prunes timing advance readings and place records`() {
        val history = TimingAdvanceHistory()
        repeat(12) { history.reading(38) }
        history.pruneOlderThan(now + 1)
        // Nothing left to compare against
        repeat(5) { assertFalse(history.reading(1, stepMs = 20_000L).mismatch) }
    }

    @Test
    fun `jitter of a few steps and idle gaps are not a mismatch`() {
        val history = TimingAdvanceHistory()
        repeat(12) { history.reading(38) }
        repeat(6) { assertFalse(history.reading(38 + (it % 2) * 6).mismatch) } // +470 m
        repeat(3) { assertFalse(history.reading(null).mismatch) }
    }

    @Test
    fun `readings from another spot or another cell are not compared`() {
        val history = TimingAdvanceHistory()
        repeat(12) { history.reading(38) }
        repeat(5) { assertFalse(history.reading(1, lat = 50.02).mismatch) }      // 2 km away
        repeat(5) { assertFalse(history.reading(1, cell = "cell-b").mismatch) }
        repeat(5) { assertFalse(history.reading(1, lat = null, lon = null).mismatch) }
    }

    @Test
    fun `too little history is not a reference`() {
        val history = TimingAdvanceHistory()
        repeat(4) { history.reading(38) }
        repeat(5) { assertFalse(history.reading(1).mismatch) }
    }

    // ==================== weights ====================

    @Test
    fun `weights and indicator counts are as documented`() {
        val s = NeighbourhoodScoring
        assertEquals(0, s.points(false, false, false, false))
        assertEquals(15, s.points(true, false, false, false))
        assertEquals(30, s.points(false, true, false, false))
        assertEquals(10, s.points(false, false, true, false))
        assertEquals(15, s.points(false, false, false, true))
        assertEquals(70, s.points(true, true, true, true))
        // Never-seen and identity-reused are one fact; the others count separately
        assertEquals(1, s.indicators(true, true, false, false))
        assertEquals(3, s.indicators(true, false, true, true))
        assertEquals(0, s.indicators(false, false, false, false))
    }

    @Test
    fun `weak rules alone cannot lift a score above MEDIUM and never lower one`() {
        val cap = DetectionConstants.Cellular.RADIO_RULES_ALONE_MAX_SCORE
        val s = NeighbourhoodScoring
        assertEquals(35, s.withWeakRules(20, 15, otherFactors = 0, aloneCap = cap))
        assertEquals(cap, s.withWeakRules(60, 30, otherFactors = 0, aloneCap = cap))
        assertEquals(90, s.withWeakRules(60, 30, otherFactors = 2, aloneCap = cap))
        assertEquals(75, s.withWeakRules(75, 10, otherFactors = 0, aloneCap = cap))
        assertEquals(100, s.withWeakRules(95, 30, otherFactors = 1, aloneCap = cap))
        assertEquals(42, s.withWeakRules(42, 0, otherFactors = 0, aloneCap = cap))
        assertTrue(cap < DetectionConstants.Cellular.IMSI_HIGH_THRESHOLD)
    }

    @Test
    fun `factor texts do not hit the words the analysis matches on`() {
        val factors = listOf(
            NeighbourhoodFactors.neverSeen(3),
            NeighbourhoodFactors.IDENTITY_REUSED,
            NeighbourhoodFactors.only2g(96),
            NeighbourhoodFactors.timingAdvanceMismatch(78, 2964, 3120)
        )
        for (factor in factors) {
            assertFalse(factor, factor.contains("unknown", ignoreCase = true))
            assertFalse(factor, factor.contains("signal spiked", ignoreCase = true))
            assertFalse(factor, factor.startsWith("Cell changed while", ignoreCase = true))
            assertFalse(factor, factor.startsWith("Note:"))
        }
        assertTrue(factors[3], factors[3].contains("0.1 km") && factors[3].contains("3.0-3.1 km"))
    }

    // ==================== SIM watch plan ====================

    @Test
    fun `every active SIM is watched and the default data SIM is the primary`() {
        assertEquals(SimWatchPlan.Plan(4, listOf(2)), SimWatchPlan.plan(listOf(2, 4), defaultDataId = 4, defaultVoiceId = 2))
        assertEquals(SimWatchPlan.Plan(2, listOf(4)), SimWatchPlan.plan(listOf(2, 4), defaultDataId = 9, defaultVoiceId = 2))
        assertEquals(SimWatchPlan.Plan(2, listOf(4)), SimWatchPlan.plan(listOf(2, 4, 2), DEFAULT_SIM, DEFAULT_SIM))
        assertEquals(listOf(4, 2), SimWatchPlan.plan(listOf(2, 4), 4, 2).all)
    }

    @Test
    fun `without a subscription list there is one default watcher`() {
        assertEquals(SimWatchPlan.Plan(DEFAULT_SIM, emptyList()), SimWatchPlan.plan(emptyList(), 3, 3))
        assertEquals(SimWatchPlan.Plan(DEFAULT_SIM, emptyList()), SimWatchPlan.plan(listOf(DEFAULT_SIM), 3, 3))
    }

    // ==================== 2G guidance ====================

    @Test
    fun `a sideload install is told where the switch is and never what its position is`() {
        val text = TwoGGuidance.text(TwoGStatus.UNKNOWN, sdkInt = 34, lockoutSupported = false)
        assertNotNull(text)
        assertTrue(text!!, text.contains("cannot read whether 2G is allowed"))
        assertTrue(text, text.contains("Allow 2G"))
        assertFalse(text, text.contains("is switched on"))
        assertFalse(text, text.contains("reads as switched off"))
    }

    @Test
    fun `before Android 12 the text says there is no switch`() {
        val text = TwoGGuidance.text(TwoGStatus.UNKNOWN, sdkInt = 30, lockoutSupported = false)!!
        assertTrue(text, text.contains("no \"Allow 2G\" switch"))
    }

    @Test
    fun `a privileged install reports the state it read, and the lockout only where supported`() {
        val allowed = TwoGGuidance.text(TwoGStatus.ALLOWED, 34, lockoutSupported = false)!!
        assertTrue(allowed, allowed.contains("is switched on"))
        assertFalse(allowed, allowed.contains("lockout"))
        val withLockout = TwoGGuidance.text(TwoGStatus.ALLOWED, 34, lockoutSupported = true)!!
        assertTrue(withLockout, withLockout.contains("Temporarily disable 2G after a forced downgrade"))
        assertTrue(withLockout, withLockout.contains("if you enabled"))
        val off = TwoGGuidance.text(TwoGStatus.DISABLED, 34, lockoutSupported = true)!!
        assertTrue(off, off.contains("reads as switched off"))
    }

    @Test
    fun `no guidance where 2G does not exist`() {
        assertNull(TwoGGuidance.text(TwoGStatus.NO_TELEPHONY, 34, false))
        assertNull(TwoGGuidance.text(TwoGStatus.NOT_SUPPORTED, 34, true))
    }
}
