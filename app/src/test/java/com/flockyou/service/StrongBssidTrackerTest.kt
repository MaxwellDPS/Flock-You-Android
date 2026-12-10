package com.flockyou.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Jammer evidence (audit 165) from [StrongBssidTracker]. */
class StrongBssidTrackerTest {

    private val strong = (1..6).associate { "AA:00:00:00:00:0$it" to -55 }
    private val weak = (1..10).associate { "BB:00:00:00:00:%02d".format(it) to -88 }

    @Test
    fun `strong stable networks vanishing at once indicate jamming`() {
        val tracker = StrongBssidTracker()
        repeat(5) { tracker.update(strong + weak) }
        // Jammer: everything goes, including the networks that were strong a moment ago
        val evidence = tracker.update(emptyMap())
        assertEquals(6, evidence.lostStrong)
        assertTrue(StrongBssidTracker.indicatesJamming(evidence))
    }

    @Test
    fun `partial jamming that leaves a few strong networks still counts`() {
        val tracker = StrongBssidTracker()
        repeat(5) { tracker.update(strong) }
        val survivors = strong.entries.take(2).associate { it.key to it.value }
        val evidence = tracker.update(survivors)
        assertEquals(4, evidence.lostStrong)
        assertTrue(StrongBssidTracker.indicatesJamming(evidence))
    }

    @Test
    fun `networks fading out as the user drives away do not indicate jamming`() {
        val tracker = StrongBssidTracker()
        repeat(5) { tracker.update(strong) }
        // Signals weaken over several scans before they are lost
        tracker.update(strong.mapValues { -72 })
        tracker.update(strong.mapValues { -84 })
        val evidence = tracker.update(emptyMap())
        assertEquals(0, evidence.lostStrong)
        assertFalse(StrongBssidTracker.indicatesJamming(evidence))
    }

    @Test
    fun `losing weak networks only does not indicate jamming`() {
        val tracker = StrongBssidTracker()
        repeat(5) { tracker.update(strong + weak) }
        val evidence = tracker.update(strong)
        assertEquals(0, evidence.lostStrong)
        assertFalse(StrongBssidTracker.indicatesJamming(evidence))
    }

    @Test
    fun `a single lost strong network is not enough`() {
        val tracker = StrongBssidTracker()
        repeat(5) { tracker.update(strong) }
        val evidence = tracker.update(strong - "AA:00:00:00:00:01")
        assertEquals(1, evidence.lostStrong)
        assertFalse(StrongBssidTracker.indicatesJamming(evidence))
    }

    @Test
    fun `clear forgets history`() {
        val tracker = StrongBssidTracker()
        repeat(5) { tracker.update(strong) }
        tracker.clear()
        assertEquals(0, tracker.update(emptyMap()).lostStrong)
    }
}
