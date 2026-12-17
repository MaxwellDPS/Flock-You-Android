package com.flockyou.service

import com.flockyou.detection.config.DetectionConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The neighbour-list-collapse and timing-advance rules. Every cell id, operator code and
 * signal value here is made up.
 */
class CellularNeighbourWatchTest {

    private val c = DetectionConstants.Cellular
    private val watch = CellularNeighbourWatch()
    private var now = 1_000_000L

    private companion object {
        const val LTE = 13
        const val NR = 20
        const val CELL_A = 111_001L
        const val CELL_B = 111_002L
        const val STRONG = -80
        const val WEAK = -108
        const val STEP_MS = 15_000L
    }

    /** One sample [STEP_MS] after the previous one. */
    private fun sample(
        neighbours: Int? = null,
        ta: Int? = null,
        cell: Long = CELL_A,
        signal: Int = STRONG,
        rat: Int = LTE,
        trusted: Boolean = false,
        ageMs: Long? = 500L,
        plmn: String? = "99999"
    ): RadioWatchVerdict {
        now += STEP_MS
        return watch.onSample(
            RadioSample(
                timeMs = now, infoAgeMs = ageMs, cellKey = cell, plmn = plmn, rat = rat,
                isLte = rat == LTE, signalDbm = signal, neighbourCount = neighbours,
                timingAdvance = ta, cellTrusted = trusted
            )
        )
    }

    private fun learnNeighbours(times: Int = c.NEIGHBOUR_LEARN_MIN_SAMPLES + 2, cell: Long = CELL_A) =
        repeat(times) { sample(neighbours = 4, cell = cell) }

    /** True if any of [times] samples reports the collapse. */
    private fun anyCollapse(times: Int, block: () -> RadioWatchVerdict): Boolean =
        (1..times).map { block() }.any { it.neighbourCollapse || it.neighbourCollapseFired }

    private fun anyNear(times: Int, block: () -> RadioWatchVerdict): Boolean =
        (1..times).map { block() }.any { it.timingAdvanceNear || it.timingAdvanceNearFired }

    // ---- neighbour list collapse ----

    @Test
    fun `phone that never reports neighbours never fires and says so once`() {
        val verdicts = (1..120).map { sample(neighbours = 0) }
        assertFalse(verdicts.any { it.neighbourCollapse || it.neighbourCollapseFired })
        assertEquals(1, verdicts.count { RadioWatchNote.NO_NEIGHBOURS_REPORTED in it.notes })
    }

    @Test
    fun `flickering neighbour list does not fire`() {
        assertFalse(anyCollapse(60) { sample(neighbours = 4); sample(neighbours = 0) })
        // Longer empty stretches, but the phone shows no clear majority of full lists
        assertFalse(anyCollapse(40) {
            sample(neighbours = 3); sample(neighbours = 0); sample(neighbours = 0); sample(neighbours = 0)
        })
    }

    @Test
    fun `short dropouts on a phone that normally reports neighbours do not fire`() {
        learnNeighbours()
        assertFalse(anyCollapse(20) {
            repeat(6) { sample(neighbours = 4) }
            sample(neighbours = 0)
            sample(neighbours = 0) // two samples: below the persistence requirement
        })
    }

    @Test
    fun `persistent collapse with strong signal fires once`() {
        learnNeighbours()
        val verdicts = (1..8).map { sample(neighbours = 0) }
        // 3 samples spanning 30 s: holds from the third sample
        assertFalse(verdicts[0].neighbourCollapse)
        assertFalse(verdicts[1].neighbourCollapse)
        assertTrue(verdicts[2].neighbourCollapse)
        assertTrue(verdicts[2].neighbourCollapseFired)
        assertTrue(verdicts.drop(3).all { it.neighbourCollapse })
        assertEquals(1, verdicts.count { it.neighbourCollapseFired })
    }

    @Test
    fun `a lasting collapse does not unlearn the expectation`() {
        learnNeighbours()
        assertTrue(anyCollapse(40) { sample(neighbours = 0) })
        repeat(3) { sample(neighbours = 4) }
        // Neighbours came back and vanish again: recognised again
        val again = (1..4).map { sample(neighbours = 0) }
        assertEquals(1, again.count { it.neighbourCollapseFired })
    }

    @Test
    fun `collapse with weak signal does not fire`() {
        learnNeighbours()
        assertFalse(anyCollapse(30) { sample(neighbours = 0, signal = WEAK) })
    }

    @Test
    fun `neighbours seen only at weak signal are not an expectation for strong signal`() {
        repeat(20) { sample(neighbours = 5, signal = WEAK) }
        assertFalse(anyCollapse(10) { sample(neighbours = 0) })
    }

    @Test
    fun `collapse right after a handover waits for the settle time`() {
        learnNeighbours()
        val settleSamples = (c.NEIGHBOUR_HANDOVER_SETTLE_MS / STEP_MS).toInt()
        // First sample on the new cell starts the settle time; the samples inside it are ignored
        val during = (1..settleSamples).map { sample(neighbours = 0, cell = CELL_B) }
        assertFalse(during.any { it.neighbourCollapse })
        // Persistence is counted from the end of the settle time, not from the handover
        assertFalse(sample(neighbours = 0, cell = CELL_B).neighbourCollapse)
        assertFalse(sample(neighbours = 0, cell = CELL_B).neighbourCollapse)
        assertTrue(sample(neighbours = 0, cell = CELL_B).neighbourCollapseFired)
    }

    @Test
    fun `stale snapshots are ignored for judging`() {
        learnNeighbours()
        assertFalse(anyCollapse(20) { sample(neighbours = 0, ageMs = c.RADIO_SAMPLE_MAX_AGE_MS + 1) })
        assertFalse(anyCollapse(20) { sample(neighbours = 0, ageMs = null) })
        // and do not interrupt what fresh samples show
        assertTrue(anyCollapse(3) { sample(neighbours = 0) })
    }

    @Test
    fun `stale snapshots are ignored for learning`() {
        repeat(30) { sample(neighbours = 4, ageMs = 10 * 60_000L) }
        assertFalse(anyCollapse(10) { sample(neighbours = 0) })
    }

    @Test
    fun `the same cell info delivered again does not count twice`() {
        learnNeighbours()
        sample(neighbours = 0)
        // Re-deliveries of that one measurement: later in time, proportionally older
        val repeats = (1..10).map { i -> sample(neighbours = 0, ageMs = 500L + i * STEP_MS) }
        assertFalse(repeats.any { it.neighbourCollapse })
    }

    @Test
    fun `service state reset forgets the expectation`() {
        learnNeighbours()
        watch.reset() // out of service, emergency only, airplane mode, SIM change
        assertFalse(anyCollapse(10) { sample(neighbours = 0) })
    }

    @Test
    fun `reset ends a collapse that was holding`() {
        learnNeighbours()
        assertTrue(anyCollapse(4) { sample(neighbours = 0) })
        watch.reset()
        assertFalse(watch.current.neighbourCollapse)
    }

    @Test
    fun `change of radio technology or operator resets the watch`() {
        learnNeighbours()
        assertFalse(anyCollapse(10) { sample(neighbours = 0, rat = NR) })

        val other = CellularNeighbourWatchTest()
        other.learnNeighbours()
        assertFalse(other.anyCollapse(10) { other.sample(neighbours = 0, plmn = "99998") })
    }

    @Test
    fun `a long pause restarts the collapse streak`() {
        learnNeighbours()
        sample(neighbours = 0)
        sample(neighbours = 0)
        now += c.RADIO_SAMPLE_MAX_GAP_MS + 1
        assertFalse(sample(neighbours = 0).neighbourCollapse)
    }

    // ---- timing advance ----

    private fun seeFarTimingAdvance(cell: Long = CELL_A) =
        repeat(c.TIMING_ADVANCE_MIN_FAR_SAMPLES) { sample(ta = 9, cell = cell) }

    @Test
    fun `timing advance zero, persistent, untrusted and strong fires once`() {
        seeFarTimingAdvance()
        val verdicts = (1..6).map { sample(ta = 0, cell = CELL_B) }
        assertFalse(verdicts[0].timingAdvanceNear)
        assertFalse(verdicts[1].timingAdvanceNear)
        assertTrue(verdicts[2].timingAdvanceNearFired)
        assertEquals(1, verdicts.count { it.timingAdvanceNearFired })
        assertTrue(verdicts.drop(2).all { it.timingAdvanceNear })
    }

    @Test
    fun `timing advance zero on a trusted cell does not fire`() {
        seeFarTimingAdvance()
        assertFalse(anyNear(30) { sample(ta = 0, cell = CELL_B, trusted = true) })
    }

    @Test
    fun `timing advance zero is not believed before larger values were seen`() {
        val verdicts = (1..60).map { sample(ta = 0) }
        assertFalse(verdicts.any { it.timingAdvanceNear })
        assertEquals(1, verdicts.count { RadioWatchNote.TIMING_ADVANCE_ONLY_NEAR_ZERO in it.notes })
    }

    @Test
    fun `phone without timing advance never fires and says so once`() {
        val verdicts = (1..60).map { sample(ta = null) }
        assertFalse(verdicts.any { it.timingAdvanceNear })
        assertEquals(1, verdicts.count { RadioWatchNote.NO_TIMING_ADVANCE_REPORTED in it.notes })
    }

    @Test
    fun `timing advance zero with weak signal does not fire`() {
        seeFarTimingAdvance()
        assertFalse(anyNear(20) { sample(ta = 0, cell = CELL_B, signal = WEAK) })
    }

    @Test
    fun `a single near-zero reading or a larger value in between does not fire`() {
        seeFarTimingAdvance()
        assertFalse(anyNear(20) { sample(ta = 0, cell = CELL_B); sample(ta = 0, cell = CELL_B); sample(ta = 7, cell = CELL_B) })
    }

    @Test
    fun `unknown readings do not break a run but a cell change does`() {
        seeFarTimingAdvance()
        sample(ta = 1, cell = CELL_B)
        sample(ta = null, cell = CELL_B) // idle: no value
        sample(ta = 0, cell = CELL_B)
        assertTrue(sample(ta = 0, cell = CELL_B).timingAdvanceNear)
        assertFalse(sample(ta = 0, cell = CELL_A).timingAdvanceNear)
    }

    @Test
    fun `timing advance is judged on LTE only`() {
        seeFarTimingAdvance()
        assertFalse(anyNear(20) { sample(ta = 0, cell = CELL_B, rat = NR) })
    }

    @Test
    fun `service state reset forgets the larger values seen`() {
        seeFarTimingAdvance()
        watch.reset()
        assertFalse(anyNear(20) { sample(ta = 0, cell = CELL_B) })
    }

    @Test
    fun `unknown timing advance values are normalised`() {
        assertNull(CellularNeighbourWatch.normaliseTimingAdvance(Int.MAX_VALUE)) // CellInfo.UNAVAILABLE
        assertNull(CellularNeighbourWatch.normaliseTimingAdvance(null))
        assertNull(CellularNeighbourWatch.normaliseTimingAdvance(-1))
        assertNull(CellularNeighbourWatch.normaliseTimingAdvance(c.TIMING_ADVANCE_LTE_MAX + 1))
        assertEquals(0, CellularNeighbourWatch.normaliseTimingAdvance(0))
        assertEquals(c.TIMING_ADVANCE_LTE_MAX, CellularNeighbourWatch.normaliseTimingAdvance(c.TIMING_ADVANCE_LTE_MAX))
    }

    // ---- what the rules may raise ----

    @Test
    fun `neither rule alone nor both together lift a score above MEDIUM, nor lower one`() {
        for (base in 0..100) {
            for ((neighbour, near) in listOf(true to false, false to true, true to true)) {
                val score = RadioWatchScoring.score(base, neighbour, near, otherFactors = 0)
                if (base < c.IMSI_HIGH_THRESHOLD) {
                    assertTrue("base $base -> $score", score < c.IMSI_HIGH_THRESHOLD)
                } else {
                    // A level already earned is never cut down by the cap
                    assertEquals("base $base -> $score", base, score)
                }
            }
        }
    }

    @Test
    fun `rules add their points and corroborate other factors`() {
        assertEquals(20 + c.NEIGHBOUR_COLLAPSE_SCORE, RadioWatchScoring.score(20, true, false, otherFactors = 0))
        assertEquals(20 + c.TIMING_ADVANCE_NEAR_SCORE, RadioWatchScoring.score(20, false, true, otherFactors = 0))
        // Next to another factor the score is not capped
        assertEquals(
            60 + c.NEIGHBOUR_COLLAPSE_SCORE + c.TIMING_ADVANCE_NEAR_SCORE,
            RadioWatchScoring.score(60, true, true, otherFactors = 1)
        )
        assertEquals(100, RadioWatchScoring.score(95, true, true, otherFactors = 2))
    }

    @Test
    fun `inactive rules leave the score alone`() {
        for (base in listOf(0, 29, 55, 88, 100)) {
            assertEquals(base, RadioWatchScoring.score(base, false, false, otherFactors = 0))
            assertEquals(base, RadioWatchScoring.score(base, false, false, otherFactors = 3))
        }
    }

    @Test
    fun `new anomaly types are weak and worded without overclaiming`() {
        val collapse = CellularMonitor.AnomalyType.NEIGHBOUR_LIST_COLLAPSE
        val near = CellularMonitor.AnomalyType.TIMING_ADVANCE_NEAR_ZERO
        assertEquals(c.NEIGHBOUR_COLLAPSE_SCORE, collapse.baseScore)
        assertEquals(c.TIMING_ADVANCE_NEAR_SCORE, near.baseScore)
        assertTrue(collapse.requiresMultipleFactors && near.requiresMultipleFactors)
        assertTrue(collapse.userFriendlyExplanation.contains("can also be normal"))
        assertTrue(near.userFriendlyExplanation.contains("can also be normal"))
        // The analysis picks its primary type by these words; the factor texts must not hit them
        for (factor in listOf(NEIGHBOUR_COLLAPSE_FACTOR, TIMING_ADVANCE_NEAR_FACTOR)) {
            assertFalse(factor.contains("unknown", ignoreCase = true))
            assertFalse(factor.contains("signal spiked", ignoreCase = true))
            assertFalse(factor.startsWith("Cell changed while", ignoreCase = true))
        }
    }
}
