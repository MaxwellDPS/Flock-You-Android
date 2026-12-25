package com.flockyou.detection.handler

import com.flockyou.detection.handler.TrackerMotionEvidence.PhoneMotion
import com.flockyou.detection.handler.TrackerMotionEvidence.Reading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackerMotionEvidenceTest {

    private val t0 = 1_700_000_000_000L
    private val min = 60_000L

    @Test
    fun `no sensor is unknown`() {
        assertEquals(PhoneMotion.UNKNOWN, TrackerMotionEvidence.phoneMotion(t0, null, null))
        assertEquals(PhoneMotion.UNKNOWN, TrackerMotionEvidence.phoneMotion(t0, null, t0 - 60 * min))
    }

    @Test
    fun `motion after the tracker appeared is moved`() {
        assertEquals(PhoneMotion.MOVED, TrackerMotionEvidence.phoneMotion(t0, t0 + 5 * min, t0 - 60 * min))
        // Also when monitoring began later than the presence: the event itself is evidence
        assertEquals(PhoneMotion.MOVED, TrackerMotionEvidence.phoneMotion(t0, t0 + 5 * min, t0 + min))
    }

    @Test
    fun `no motion since the tracker appeared is stationary only when watched all along`() {
        assertEquals(PhoneMotion.STATIONARY, TrackerMotionEvidence.phoneMotion(t0, t0 - 10 * min, t0 - 60 * min))
        // Never fired since monitoring began (0), monitoring older than the presence
        assertEquals(PhoneMotion.STATIONARY, TrackerMotionEvidence.phoneMotion(t0, 0L, t0 - 60 * min))
        // The process (and its monitoring) started after the tracker appeared: not known
        assertEquals(PhoneMotion.UNKNOWN, TrackerMotionEvidence.phoneMotion(t0, 0L, t0 + 2 * min))
        assertEquals(PhoneMotion.UNKNOWN, TrackerMotionEvidence.phoneMotion(t0, t0 - 10 * min, null))
    }

    @Test
    fun `strong readings after motion events minutes apart stay close across motion`() {
        val readings = listOf(
            Reading(t0, -40, t0 - 10_000),
            Reading(t0 + 4 * min, -60, t0 + 4 * min - 10_000),
            Reading(t0 + 8 * min, -40, t0 + 8 * min - 10_000)
        )
        assertTrue(TrackerMotionEvidence.staysCloseAcrossMotion(readings, possessionRssi = -55))
    }

    @Test
    fun `a signal that faded after the last movement does not`() {
        val readings = listOf(
            Reading(t0, -40, t0 - 10_000),
            Reading(t0 + 4 * min, -45, t0 + 4 * min - 10_000),
            Reading(t0 + 8 * min, -70, t0 + 8 * min - 10_000)
        )
        assertFalse(TrackerMotionEvidence.staysCloseAcrossMotion(readings, possessionRssi = -55))
    }

    @Test
    fun `readings of a phone that did not move or moved only once do not`() {
        val still = (0..5).map { Reading(t0 + it * min, -45, t0 - 30 * min) }
        assertFalse(TrackerMotionEvidence.staysCloseAcrossMotion(still, -55))
        val oneBurst = listOf(
            Reading(t0, -45, t0 - 10_000),
            Reading(t0 + min, -45, t0 + 50_000),
            Reading(t0 + 2 * min, -45, t0 + 110_000)
        )
        assertFalse(TrackerMotionEvidence.staysCloseAcrossMotion(oneBurst, -55))
    }

    @Test
    fun `without the sensor or with too few readings there is no evidence`() {
        val noSensor = (0..5).map { Reading(t0 + it * 4 * min, -45, null) }
        assertFalse(TrackerMotionEvidence.staysCloseAcrossMotion(noSensor, -55))
        val never = (0..5).map { Reading(t0 + it * 4 * min, -45, 0L) }
        assertFalse(TrackerMotionEvidence.staysCloseAcrossMotion(never, -55))
        val two = listOf(Reading(t0, -45, t0 - 1), Reading(t0 + 5 * min, -45, t0 + 5 * min - 1))
        assertFalse(TrackerMotionEvidence.staysCloseAcrossMotion(two, -55))
    }

    // ---- After a restart: what the stored sightings prove ----

    private fun afterRestart(watchedAgain: Long, history: List<Reading>) = TrackerMotionEvidence.phoneMotion(
        presenceStart = t0, lastMotionAt = 0L, monitoredSince = watchedAgain, now = t0 + 40 * min, history = history
    )

    /** Heard every 5 minutes for 20 minutes, the last motion ten minutes before the first sighting. */
    private val before = (0..4).map { Reading(t0 + it * 5 * min, -70, t0 - 10 * min) }

    @Test
    fun `a short restart leaves the stillness proven but for the gap`() {
        assertEquals(PhoneMotion.STATIONARY_BUT_FOR_GAP, afterRestart(t0 + 21 * min, before))
        // The sensor had not fired since it was first watched, before the tracker appeared
        val never = before.map { it.copy(lastMotionAt = -(t0 - 60 * min)) }
        assertEquals(PhoneMotion.STATIONARY_BUT_FOR_GAP, afterRestart(t0 + 21 * min, never))
        // Never called fully still: the gap was not watched
        assertEquals(PhoneMotion.STATIONARY, afterRestart(t0 + 20 * min, before))
    }

    @Test
    fun `a longer gap, an unknown start of watching or no history stay unknown`() {
        assertEquals(PhoneMotion.UNKNOWN, afterRestart(t0 + 24 * min, before))
        assertEquals(PhoneMotion.UNKNOWN, afterRestart(t0 + 21 * min, before.map { it.copy(lastMotionAt = 0L) }))
        assertEquals(PhoneMotion.UNKNOWN, afterRestart(t0 + 21 * min, before.map { it.copy(lastMotionAt = null) }))
        assertEquals(PhoneMotion.UNKNOWN, afterRestart(t0 + 21 * min, emptyList()))
    }

    @Test
    fun `motion before the restart is still motion`() {
        val moved = before + Reading(t0 + 20 * min + 1, -70, t0 + 18 * min)
        assertEquals(PhoneMotion.MOVED, afterRestart(t0 + 21 * min, moved))
    }

    @Test
    fun `a stored sighting says since when motion was watched`() {
        val stamp = com.flockyou.detection.framework.MotionStamp
        assertEquals(null, stamp.of(null, t0))
        assertEquals(-t0, stamp.of(0L, t0))
        assertEquals(0L, stamp.of(0L, null))
        assertEquals(t0 + min, stamp.of(t0 + min, t0))
        // Re-armed after a failure: may have moved until then
        assertEquals(t0 + min, stamp.of(t0, t0 + min))
        assertEquals(null, stamp.quietSince(0L))
        assertEquals(t0, stamp.quietSince(-t0))
    }
}
