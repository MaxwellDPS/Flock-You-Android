package com.flockyou.service

import android.content.Context
import android.util.Log
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.repository.TrackerSightingDao
import com.flockyou.data.repository.TrackerSightingEntity
import com.flockyou.data.repository.TrackerSightingRepository
import com.flockyou.data.repository.TrackerSightingWriter
import com.flockyou.detection.config.DetectionConstants
import com.flockyou.detection.framework.TrackerFollowingLedger
import com.flockyou.detection.handler.BleDetectionContext
import com.flockyou.detection.handler.BleDetectionHandler
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The BLE tracker sighting history across a start of scanning, a wipe and the retention period
 * (service/BleTrackerPersistence.kt, TrackerFollowingLedger).
 */
class TrackerHistoryLifecycleTest {

    private val t0 = 1_700_000_000_000L
    private val min = 60_000L
    private val key = "AB".repeat(24)

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private class FakeDao : TrackerSightingDao {
        val rows = mutableListOf<TrackerSightingEntity>()
        private var nextId = 1L
        override suspend fun loadSince(since: Long, limit: Int) =
            rows.filter { it.timestamp >= since }.sortedBy { it.timestamp }.take(limit)
        override suspend fun insert(sighting: TrackerSightingEntity): Long {
            val id = nextId++
            rows.add(sighting.copy(id = id))
            return id
        }
        override suspend fun count(): Int = rows.size
        override suspend fun trimTo(keep: Int) = Unit
        override suspend fun deleteOlderThan(before: Long) {
            rows.removeAll { it.timestamp < before }
        }
        override suspend fun deleteAll() = rows.clear()
    }

    private fun airTag(mac: String, place: Int, at: Long) = BleDetectionContext(
        macAddress = mac,
        deviceName = null,
        rssi = -70,
        serviceUuids = emptyList(),
        manufacturerData = mapOf(DetectionConstants.Ble.MANUFACTURER_ID_APPLE to "121910$key"),
        advertisingRate = 1f,
        timestamp = at,
        latitude = 10.0 + place * 0.01,
        longitude = 20.0
    )

    // ---- Toggle off at the start of scanning ----

    @Test
    fun `toggle off at start - so no row is written and what is stored is deleted`() {
        // What startTrackerSightingPersistence does before the toggle is read
        val handler = BleDetectionHandler(mockk<Context>(relaxed = true))
        var now = t0
        handler.trackerClock = { now }
        handler.trackerHistoryEnabled = false
        handler.trackerHistorySettingKnown = false
        val dao = FakeDao()
        val writer = TrackerSightingWriter(TrackerSightingRepository { dao })
        handler.onTrackerSightingRecorded = { record ->
            runBlocking { writer.write(record, writer.ticket(), { true }, { true }) }
        }

        // A tracker heard before the setting is known: detected, nothing kept
        assertNotNull(handler.handleDetection(airTag("D8:00:00:00:20:01", 0, now)))
        assertNull(handler.trackerLedger.summary("D8:00:00:00:20:01"))
        assertTrue(dao.rows.isEmpty())

        // The toggle is read as off: the start deletes what an earlier off left behind
        assertEquals(
            TrackerHistoryToggle.Action.CLEAR,
            TrackerHistoryToggle.onToggle(wasEnabled = false, enabled = false, wasKnown = false)
        )
        // Read as on: the stored rows are loaded
        assertEquals(
            TrackerHistoryToggle.Action.RESTORE,
            TrackerHistoryToggle.onToggle(wasEnabled = false, enabled = true, wasKnown = false)
        )

        // Once known and on, sightings are kept and stored again
        handler.trackerHistoryEnabled = true
        handler.trackerHistorySettingKnown = true
        now += min
        handler.handleDetection(airTag("D8:00:00:00:20:02", 0, now))
        assertNotNull(handler.trackerLedger.summary("D8:00:00:00:20:02"))
        assertEquals(1, dao.rows.size)
    }

    @Test
    fun `an unconfigured handler records as before`() {
        val handler = BleDetectionHandler(mockk<Context>(relaxed = true))
        assertTrue(handler.trackerHistoryEnabled)
        assertTrue(handler.trackerHistorySettingKnown)
    }

    // ---- Wipe ----

    @Test
    fun `a wipe clears the ledger and invalidates pending writes`() {
        val ledger = TrackerFollowingLedger()
        ledger.record("D8:00:00:00:21:01", "AIRTAG", "f", -60, 10.0, 20.0, t0)
        val dao = FakeDao()
        val writer = TrackerSightingWriter(TrackerSightingRepository { dao })
        val record = ledger.records().single()
        // Taken when the sighting was made, before the wipe
        val ticket = writer.ticket()

        dropTrackerMemory(ledger, writer)

        assertNull(ledger.summary("D8:00:00:00:21:01"))
        assertTrue(ledger.records().isEmpty())
        assertFalse(runBlocking { writer.write(record, ticket, { true }, { true }) })
        assertTrue(dao.rows.isEmpty())
        // A sighting made after the wipe is stored
        assertTrue(runBlocking { writer.write(record, writer.ticket(), { true }, { true }) })
    }

    // ---- Retention ----

    @Test
    fun `a retention period shorter than the ledger window prunes the ledger`() {
        val ledger = TrackerFollowingLedger()
        val mac = "D8:00:00:00:22:01"
        // Three places, the first five hours ago
        ledger.record(mac, "AIRTAG", "f", -60, 10.0, 20.0, t0)
        ledger.record(mac, "AIRTAG", "f", -60, 10.01, 20.0, t0 + 4 * 60 * min)
        ledger.record(mac, "AIRTAG", "f", -60, 10.02, 20.0, t0 + 5 * 60 * min)
        val now = t0 + 5 * 60 * min
        assertEquals(3, ledger.summary(mac)!!.sightings.size)

        ledger.pruneOlderThan(trackerRetentionCutoff(now, retentionHours = 4))

        val summary = ledger.summary(mac)!!
        assertEquals(listOf(t0 + 4 * 60 * min, t0 + 5 * 60 * min), summary.sightings.map { it.timestamp })
        // Nothing older than the cutoff is kept, not even the anchor the age limit would keep
        assertTrue(ledger.records().none { it.timestamp < now - 4 * 60 * min })
    }

    @Test
    fun `retention forgets devices and old addresses heard only before the cutoff`() {
        val ledger = TrackerFollowingLedger()
        ledger.record("D8:00:00:00:23:01", "AIRTAG", "f", -60, 10.0, 20.0, t0)
        ledger.record("D8:00:00:00:23:02", "AIRTAG", "g", -60, 10.0, 20.0, t0 + 5 * 60 * min)
        ledger.pruneOlderThan(t0 + 60 * min)
        assertNull(ledger.summary("D8:00:00:00:23:01"))
        assertNotNull(ledger.summary("D8:00:00:00:23:02"))
    }

    @Test
    fun `retention of a day or more leaves the ledger window as it was`() {
        val now = t0
        assertTrue(trackerRetentionCutoff(now, 24) <= now - TrackerFollowingLedger.DEFAULT_MAX_AGE_MS)
        assertEquals(now - 4 * 3_600_000L, trackerRetentionCutoff(now, 4))
    }

    @Test
    fun `the handler still reports a tracker it may not remember`() {
        val handler = BleDetectionHandler(mockk<Context>(relaxed = true))
        handler.trackerHistoryEnabled = false
        val row = handler.handleDetection(airTag("D8:00:00:00:24:01", 0, t0))!!.detection
        assertEquals(DetectionMethod.AIRTAG_DETECTED, row.detectionMethod)
    }
}
