package com.flockyou.ai.correlation

import com.flockyou.ai.correlation.CorrelationAlertGate.Companion.CO_PRESENCE_COOLDOWN_MS
import com.flockyou.ai.correlation.CorrelationAlertGate.Companion.FORGET_AFTER_UNSEEN_MS
import com.flockyou.util.NotificationIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Invented ids and coordinates only. */
class CorrelationAlertGateTest {

    private var now = 1_000_000L
    private val gate = CorrelationAlertGate { now }
    private val minute = 60_000L

    /** ~111 m per 0.001 degree of latitude. */
    private fun cluster(vararg members: String, lat: Double? = 10.0, lon: Double? = 20.0) = CorrelationAlertCandidate(
        type = CorrelationType.SPATIAL_CLUSTERING,
        id = stableCorrelationId("cluster", members.toList()),
        memberIds = members.toSet(),
        latitude = lat,
        longitude = lon
    )

    private fun candidate(type: CorrelationType, vararg members: String, lat: Double? = null, lon: Double? = null) =
        CorrelationAlertCandidate(type, stableCorrelationId(type.name, members.toList()), members.toSet(), lat, lon)

    @Test
    fun `a standing cluster alerts once however many passes see it`() {
        assertTrue(gate.shouldAlert(cluster("a", "b", "c")))
        repeat(120) {
            now += minute
            assertFalse(gate.shouldAlert(cluster("a", "b", "c")))
        }
    }

    @Test
    fun `a cluster whose members churn while the user stands still alerts once`() {
        assertTrue(gate.shouldAlert(cluster("a", "b", "c")))
        now += minute
        assertFalse("two of three members shared", gate.shouldAlert(cluster("a", "b", "d")))
        now += 20 * minute
        // No member left of the alerted set, cooldown over, but the same place (about 110 m on)
        assertFalse(gate.shouldAlert(cluster("x", "y", "z", lat = 10.001)))
    }

    @Test
    fun `the drive - a new cluster at a new place every minute alerts once per cooldown, not per pass`() {
        var alerts = 0
        val alertTimes = ArrayList<Long>()
        val start = now
        repeat(31) { pass ->
            // About 1.1 km further on each pass, all members new
            val c = cluster("p$pass-1", "p$pass-2", "p$pass-3", lat = 10.0 + pass * 0.01)
            if (gate.shouldAlert(c)) {
                alerts++
                alertTimes += now - start
            }
            now += minute
        }
        assertEquals(listOf(0L, 10 * minute, 20 * minute, 30 * minute), alertTimes)
        assertEquals(4, alerts)
    }

    @Test
    fun `a held cluster alerts after the cooldown when it is still there`() {
        assertTrue(gate.shouldAlert(cluster("a", "b", "c")))
        now += 2 * minute
        val elsewhere = cluster("d", "e", "f", lat = 10.05)
        assertFalse("inside the cooldown", gate.shouldAlert(elsewhere))
        now += CO_PRESENCE_COOLDOWN_MS - 2 * minute - 1
        assertFalse("one ms before the cooldown ends", gate.shouldAlert(elsewhere))
        now += 1
        assertTrue("held, not forgotten", gate.shouldAlert(elsewhere))
        now += minute
        assertFalse(gate.shouldAlert(elsewhere))
    }

    @Test
    fun `after the cooldown a cluster with other members at another place alerts`() {
        assertTrue(gate.shouldAlert(cluster("a", "b", "c")))
        now += CO_PRESENCE_COOLDOWN_MS
        // About 550 m away: outside SAME_PLACE_METERS
        assertTrue(gate.shouldAlert(cluster("d", "e", "f", lat = 10.005)))
    }

    @Test
    fun `place is compared with the alert as raised, so a pattern cannot creep away unnoticed`() {
        assertTrue(gate.shouldAlert(cluster("a0", "b0", "c0")))
        // 220 m steps with all-new members: each step is near the previous pass, but the
        // third one is 660 m from the alerted place
        now += 11 * minute
        assertFalse(gate.shouldAlert(cluster("a1", "b1", "c1", lat = 10.002)))
        now += 11 * minute
        assertTrue(gate.shouldAlert(cluster("a3", "b3", "c3", lat = 10.006)))
    }

    @Test
    fun `without positions only member overlap and the cooldown decide`() {
        assertTrue(gate.shouldAlert(cluster("a", "b", "c", lat = null, lon = null)))
        now += minute
        assertFalse(gate.shouldAlert(cluster("a", "b", "d", lat = null, lon = null)))
        now += minute
        assertFalse("new members, inside the cooldown", gate.shouldAlert(cluster("x", "y", "z", lat = null, lon = null)))
        now += CO_PRESENCE_COOLDOWN_MS
        assertTrue(gate.shouldAlert(cluster("x", "y", "z", lat = null, lon = null)))
    }

    @Test
    fun `one shared member of four is not the same pattern`() {
        assertTrue(gate.shouldAlert(cluster("a", "b", "c", "d", lat = null, lon = null)))
        now += CO_PRESENCE_COOLDOWN_MS
        assertTrue(gate.shouldAlert(cluster("a", "x", "y", "z", lat = null, lon = null)))
    }

    @Test
    fun `another type alerts at once, also at the same place and with the same members`() {
        assertTrue(gate.shouldAlert(cluster("a", "b", "c")))
        assertTrue(gate.shouldAlert(candidate(CorrelationType.COORDINATED_SURVEILLANCE, "a", "b", "c", lat = 10.0, lon = 20.0)))
        assertTrue(gate.shouldAlert(candidate(CorrelationType.IMSI_CATCHER_COMBO, "cell-1", "gnss-1", lat = 10.0, lon = 20.0)))
    }

    @Test
    fun `every co-presence type has its own cooldown`() {
        for (type in CorrelationAlertGate.CO_PRESENCE_TYPES) {
            assertTrue(type.name, gate.shouldAlert(candidate(type, "a", "b", "c")))
            assertFalse(type.name, gate.shouldAlert(candidate(type, "d", "e", "f")))
        }
        now += CO_PRESENCE_COOLDOWN_MS
        for (type in CorrelationAlertGate.CO_PRESENCE_TYPES) {
            assertTrue(type.name, gate.shouldAlert(candidate(type, "d", "e", "f")))
        }
    }

    @Test
    fun `a new IMSI catcher combination is never held by a cooldown or by the place`() {
        assertTrue(gate.shouldAlert(candidate(CorrelationType.IMSI_CATCHER_COMBO, "cell-1", "gnss-1", lat = 10.0, lon = 20.0)))
        now += 1_000
        assertFalse("shares the cellular anomaly",
            gate.shouldAlert(candidate(CorrelationType.IMSI_CATCHER_COMBO, "cell-1", "gnss-2", lat = 10.0, lon = 20.0)))
        assertTrue("other anomalies, same place, one second later",
            gate.shouldAlert(candidate(CorrelationType.IMSI_CATCHER_COMBO, "cell-9", "gnss-9", lat = 10.0, lon = 20.0)))
    }

    @Test
    fun `a second following device alerts at once, the first one only once`() {
        assertTrue(gate.shouldAlert(candidate(CorrelationType.FOLLOWING_PATTERN, "tag-1", lat = 10.0, lon = 20.0)))
        now += minute
        assertFalse(gate.shouldAlert(candidate(CorrelationType.FOLLOWING_PATTERN, "tag-1", lat = 10.3, lon = 20.0)))
        assertTrue(gate.shouldAlert(candidate(CorrelationType.FOLLOWING_PATTERN, "tag-2", lat = 10.3, lon = 20.0)))
    }

    @Test
    fun `a pattern that was gone for an hour and returns in a new shape alerts again`() {
        assertTrue(gate.shouldAlert(cluster("a", "b", "c")))
        now += FORGET_AFTER_UNSEEN_MS + 1
        assertTrue("same place, other members", gate.shouldAlert(cluster("d", "e", "f")))
    }

    @Test
    fun `a pattern that keeps being seen is not forgotten`() {
        assertTrue(gate.shouldAlert(cluster("a", "b", "c")))
        repeat(5) {
            now += FORGET_AFTER_UNSEEN_MS / 2
            assertFalse(gate.shouldAlert(cluster("d$it", "e$it", "f$it")))
        }
    }

    @Test
    fun `the very same correlation id never alerts twice`() {
        assertTrue(gate.shouldAlert(cluster("a", "b", "c")))
        now += 5 * FORGET_AFTER_UNSEEN_MS
        assertFalse(gate.shouldAlert(cluster("a", "b", "c")))
    }

    @Test
    fun `a clock that jumps back does not block a new pattern`() {
        assertTrue(gate.shouldAlert(cluster("a", "b", "c")))
        now -= 24 * 60 * minute
        assertTrue(gate.shouldAlert(cluster("d", "e", "f", lat = 11.0)))
    }

    @Test
    fun `clear forgets everything`() {
        assertTrue(gate.shouldAlert(cluster("a", "b", "c")))
        gate.clear()
        assertTrue(gate.shouldAlert(cluster("a", "b", "c")))
    }

    @Test
    fun `notification id is one per type and does not depend on the correlation`() {
        val ids = CorrelationType.entries.map { NotificationIds.correlationAlert(it.ordinal) }
        assertEquals(CorrelationType.entries.size, ids.toSet().size)
        assertEquals(
            NotificationIds.correlationAlert(CorrelationType.SPATIAL_CLUSTERING.ordinal),
            NotificationIds.correlationAlert(CorrelationType.SPATIAL_CLUSTERING.ordinal)
        )
        assertTrue(ids.none { it == NotificationIds.SCANNING_SERVICE || it == NotificationIds.FLIPPER_DETECTION_SUMMARY })
    }
}
