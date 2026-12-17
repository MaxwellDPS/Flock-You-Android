package com.flockyou.detection.framework

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The ledger's history is rebuilt from its sighting records ([TrackerFollowingLedger.records]
 * / [TrackerFollowingLedger.restore]): what the scanning service stores so that following
 * detection survives a restart of its process. Addresses are made up.
 */
class TrackerFollowingLedgerRestoreTest {

    private val t0 = 1_700_000_000_000L
    private val min = 60_000L
    private val mac = "C4:00:00:00:00:01"

    private fun TrackerFollowingLedger.seen(address: String, at: Long, place: Int, rssi: Int = -60) =
        record(address, "TILE_TRACKER", "tile", rssi, 10.0 + place * 0.01, 20.0, at)

    private fun atThreePlaces() = TrackerFollowingLedger().apply {
        seen(mac, t0, place = 0)
        seen(mac, t0 + 6 * min, place = 1)
        seen(mac, t0 + 12 * min, place = 2)
    }

    @Test
    fun `a restored ledger has the same places presence and sightings`() {
        val before = atThreePlaces()
        val summary = before.summary(mac)!!
        assertEquals(3, summary.distinctPlaces)

        val after = TrackerFollowingLedger()
        assertEquals(3, after.restore(before.records(), now = t0 + 13 * min))

        val restored = after.summary(mac)!!
        assertEquals(summary.distinctPlaces, restored.distinctPlaces)
        assertEquals(summary.presenceStart, restored.presenceStart)
        assertEquals(summary.firstSeen, restored.firstSeen)
        assertEquals(summary.lastSeen, restored.lastSeen)
        assertEquals(summary.sightings, restored.sightings)
        assertEquals(before.records(), after.records())
    }

    @Test
    fun `records carry type family signal position and motion`() {
        val ledger = TrackerFollowingLedger()
        ledger.record("c4:00:00:00:00:02", "AIRTAG", "findmy", -47, 1.5, 2.5, t0, accuracyMeters = 12f, lastMotionAt = t0 - 5)
        assertEquals(
            listOf(TrackerFollowingLedger.SightingRecord("C4:00:00:00:00:02", "AIRTAG", "findmy", -47, 1.5, 2.5, t0, 12f, t0 - 5)),
            ledger.records()
        )
    }

    @Test
    fun `restoring twice changes nothing`() {
        val stored = atThreePlaces().records()
        val ledger = TrackerFollowingLedger()
        ledger.restore(stored, now = t0 + 13 * min)
        assertEquals(3, ledger.restore(stored, now = t0 + 13 * min))
        assertEquals(3, ledger.summary(mac)!!.sightings.size)
        assertEquals(3, ledger.summary(mac)!!.distinctPlaces)
    }

    @Test
    fun `stored history is merged in time order with what was heard since the start`() {
        val stored = atThreePlaces().records().take(2)
        val live = TrackerFollowingLedger()
        // Heard after the restart, before the stored rows were read
        live.seen(mac, t0 + 12 * min, place = 2)
        assertEquals(1, live.summary(mac)!!.distinctPlaces)

        assertEquals(3, live.restore(stored, now = t0 + 13 * min))
        val summary = live.summary(mac)!!
        assertEquals(3, summary.distinctPlaces)
        assertEquals(listOf(t0, t0 + 6 * min, t0 + 12 * min), summary.sightings.map { it.timestamp })
    }

    @Test
    fun `records older than the ledger window are not restored`() {
        val stored = atThreePlaces().records()
        val ledger = TrackerFollowingLedger()
        val later = t0 + TrackerFollowingLedger.DEFAULT_MAX_AGE_MS + 13 * min
        assertEquals(0, ledger.restore(stored, now = later))
        assertNull(ledger.summary(mac))
    }

    @Test
    fun `records without a position restore presence but no place`() {
        val stored = atThreePlaces().records().map { it.copy(latitude = null, longitude = null) }
        val ledger = TrackerFollowingLedger()
        ledger.restore(stored, now = t0 + 13 * min)
        val summary = ledger.summary(mac)
        assertNotNull(summary)
        assertEquals(0, summary!!.distinctPlaces)
        assertEquals(t0, summary.firstSeen)
        assertEquals(3, summary.sightings.size)
    }

    @Test
    fun `different trackers stay different devices after a restore`() {
        val before = atThreePlaces()
        before.record("C4:00:00:00:00:09", "AIRTAG", "findmy", -70, 10.0, 20.0, t0 + min)
        val after = TrackerFollowingLedger()
        after.restore(before.records(), now = t0 + 13 * min)
        assertEquals(2, after.summaries().size)
        assertEquals(1, after.summary("C4:00:00:00:00:09")!!.sightings.size)
    }
}
