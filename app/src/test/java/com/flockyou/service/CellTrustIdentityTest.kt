package com.flockyou.service

import android.content.Context
import android.telephony.TelephonyManager
import android.util.Log
import com.flockyou.data.repository.CellularDao
import com.flockyou.data.repository.FlockYouDatabase
import com.flockyou.data.repository.TrustedCellEntity
import com.flockyou.service.CellularMonitor.CellSnapshot
import com.flockyou.service.CellularMonitor.Companion.TRUSTED_CELL_RECOUNT_INTERVAL_MS
import com.flockyou.service.CellularMonitor.TrustedCellInfo
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkConstructor
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Cell trust: it is keyed by the whole cell identity (PLMN, TAC/LAC, cell ID, radio type), a
 * visit that raises an anomaly does not count toward it, and a saved row is not overwritten
 * by a session that never loaded it. All identifiers are made up.
 */
class CellTrustIdentityTest {

    private val lte = TelephonyManager.NETWORK_TYPE_LTE
    private val gsm = TelephonyManager.NETWORK_TYPE_GSM

    private var clock = 3_600_000L
    private val dao = mockk<CellularDao>(relaxed = true)
    private lateinit var monitor: CellularMonitor

    private fun cell(
        cellId: Long,
        mcc: String = "734",
        mnc: String = "56",
        tac: Int? = 4100,
        lac: Int? = null,
        networkType: Int = lte
    ) = CellSnapshot(
        timestamp = clock, cellId = cellId, lac = lac, tac = tac, mcc = mcc, mnc = mnc,
        signalStrength = -95, networkType = networkType, latitude = null, longitude = null
    )

    private val homeCell get() = cell(7_001_001L)
    private val otherCell get() = cell(7_001_002L)
    /** On a test network ID (001-01): every arrival on it is reported as a suspicious network. */
    private val fakeCell get() = cell(9_900_001L, mcc = "001", mnc = "01", tac = 1)

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.v(any(), any()) } returns 0
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        val database = mockk<FlockYouDatabase>(relaxed = true)
        every { database.cellularDao() } returns dao
        mockkObject(FlockYouDatabase.Companion)
        every { FlockYouDatabase.getDatabase(any()) } returns database
        val context = mockk<Context>(relaxed = true)
        every { context.applicationContext } returns context
        every { context.getSystemService(Context.TELEPHONY_SERVICE) } returns mockk<TelephonyManager>(relaxed = true)
        monitor = CellularMonitor(context, null)
        // Replay session: no telephony listener, nothing written to the database
        monitor.beginReplaySession { clock }
    }

    @After
    fun tearDown() {
        monitor.cancelPersistence()
        unmockkObject(FlockYouDatabase.Companion)
        unmockkStatic(Log::class)
    }

    /** The phone moves to [snapshot] a minute after the previous sample. */
    private fun visit(snapshot: () -> CellSnapshot) {
        clock += 60_000L
        monitor.processSnapshot(snapshot())
    }

    private fun seenCount(snapshot: CellSnapshot) = monitor.trustedInfoFor(snapshot)?.seenCount ?: 0

    private fun awaitPersistence() = runBlocking {
        monitor.persistenceScope.coroutineContext.job.children.toList().joinAll()
    }

    // ==================== Trust does not learn the attacker ====================

    @Test
    fun `cell that raises an anomaly on every visit never becomes trusted`() {
        // The phone is pulled onto the fake cell and falls back to the real one, six times
        repeat(6) {
            visit { homeCell }
            visit { fakeCell }
        }
        assertTrue("the visits were reported", monitor.anomalies.value.isNotEmpty())
        assertEquals(0, seenCount(fakeCell))
        assertFalse(monitor.isCellTrusted(fakeCell))
        // ... while the real cell, visited as often, earned its trust as before
        assertEquals(6, seenCount(homeCell))
        assertTrue(monitor.isCellTrusted(homeCell))
    }

    @Test
    fun `camping on a cell that raised an anomaly does not make it trusted`() {
        visit { homeCell }
        visit { fakeCell }
        // An hour on the cell: the camped re-count would have reached the threshold
        repeat(7) {
            clock += TRUSTED_CELL_RECOUNT_INTERVAL_MS
            monitor.processSnapshot(fakeCell)
        }
        assertFalse(monitor.isCellTrusted(fakeCell))
    }

    @Test
    fun `sightings count again once the hold has run out`() {
        val hold = CellTrustHold(holdMs = 1_000L)
        hold.onAnomaly(42L, now = 10_000L)
        assertTrue(hold.isHeld(42L, now = 10_999L))
        assertFalse(hold.isHeld(42L, now = 11_000L))
        assertFalse("another cell is not held", hold.isHeld(43L, now = 10_500L))
        assertTrue(hold.anomalySince(42L, since = 10_000L))
        assertFalse(hold.anomalySince(42L, since = 10_001L))
    }

    // ==================== The benign case is unchanged ====================

    @Test
    fun `home cell revisited five times becomes trusted`() {
        repeat(4) {
            visit { homeCell }
            visit { otherCell }
        }
        assertEquals(4, seenCount(homeCell))
        assertFalse(monitor.isCellTrusted(homeCell))
        visit { homeCell }
        assertEquals(5, seenCount(homeCell))
        assertTrue(monitor.isCellTrusted(homeCell))
        assertTrue("no anomaly for ordinary handoffs", monitor.anomalies.value.isEmpty())
    }

    @Test
    fun `signal updates on the serving cell count once per visit and every ten minutes camped`() {
        visit { homeCell }
        repeat(20) {
            clock += 5_000L
            monitor.processSnapshot(homeCell)
        }
        assertEquals(1, seenCount(homeCell))
        clock += TRUSTED_CELL_RECOUNT_INTERVAL_MS
        monitor.processSnapshot(homeCell)
        assertEquals(2, seenCount(homeCell))
    }

    // ==================== Trust is keyed by the whole identity ====================

    @Test
    fun `fake cell with the cell ID of a trusted cell is not trusted`() {
        monitor.getOrCreateTrustedCellInfo(monitor.trustKey(homeCell)!!).seenCount = 40
        assertTrue(monitor.isCellTrusted(homeCell))

        val id = homeCell.cellId!!
        assertFalse("other tracking area", monitor.isCellTrusted(cell(id, tac = 4999)))
        assertFalse("other PLMN", monitor.isCellTrusted(cell(id, mcc = "735")))
        assertFalse("other MNC", monitor.isCellTrusted(cell(id, mnc = "57")))
        assertFalse("other radio type", monitor.isCellTrusted(cell(id, tac = null, lac = 4100, networkType = gsm)))
        assertNull(monitor.trustedInfoFor(cell(id, tac = 4999)))
    }

    @Test
    fun `key holds every identity field and never equals a bare cell ID`() {
        val key = CellTrust.key("734", "56", null, 4100, 7_001_001L, lte)!!
        assertTrue(CellTrust.isCurrentKey(key))
        assertNotEquals(key, CellTrust.key("734", "56", null, 4101, 7_001_001L, lte))
        assertNotEquals(key, CellTrust.key("734", "57", null, 4100, 7_001_001L, lte))
        assertNotEquals(key, CellTrust.key("734", "56", null, 4100, 7_001_001L, gsm))
        assertNotEquals(key, CellTrust.key(null, null, null, 4100, 7_001_001L, lte))
        // 2G/3G cells carry a LAC instead of a TAC
        assertNotEquals(
            CellTrust.key("734", "56", 12, null, 5L, gsm), CellTrust.key("734", "56", 13, null, 5L, gsm)
        )
        assertNull(CellTrust.key("734", "56", null, 4100, null, lte))
        assertFalse("row of an older build", CellTrust.isCurrentKey("7001001"))
    }

    // ==================== Saved table ====================

    @Test
    fun `row saved under the old cell-ID key is ignored and removed, not trusted`() {
        val id = homeCell.cellId!!
        val current = monitor.trustKey(otherCell)!!
        coEvery { dao.getAllTrustedCellsSnapshot() } returns listOf(
            TrustedCellEntity(id.toString(), 37, 1_000L, 2_000L, "[[1.5,2.5]]", "Made Up Mobile", "LTE"),
            TrustedCellEntity(current, 9, 1_000L, 2_000L, "not json", null, "LTE")
        )
        monitor.ephemeralModeEnabled = false

        runBlocking { monitor.loadBaselineFromDatabase() }

        assertFalse(monitor.isCellTrusted(homeCell))
        assertFalse(monitor.trustedCells.containsKey(id.toString()))
        assertEquals(9, seenCount(otherCell))
        assertTrue(monitor.isCellTrusted(otherCell))
        coVerify(exactly = 1) { dao.deleteTrustedCellsWithoutKeyPrefix(CellTrust.KEY_PREFIX) }
    }

    @Test
    fun `first sighting does not overwrite a saved row that was never loaded`() {
        // The load failed or timed out: the gate opened without the saved table
        monitor.ephemeralModeEnabled = false
        monitor.isDataLoaded = false
        val key = monitor.trustKey(homeCell)!!
        coEvery { dao.getTrustedCell(key) } returns TrustedCellEntity(key, 37, 1_000L, 2_000L, "[]", null, "LTE")

        visit { homeCell }
        awaitPersistence()
        assertEquals(1, seenCount(homeCell))
        coVerify(exactly = 0) { dao.insertTrustedCell(any()) }

        // With the table loaded the same write goes through
        // (org.json is a stub in unit tests; no locations are involved here)
        mockkConstructor(JSONArray::class)
        try {
            every { anyConstructed<JSONArray>().toString() } returns "[]"
            monitor.isDataLoaded = true
            monitor.persistTrustedCell(key, TrustedCellInfo(cellId = key, seenCount = 38))
            awaitPersistence()
            coVerify(exactly = 1) { dao.insertTrustedCell(match { it.cellId == key && it.seenCount == 38 }) }
        } finally {
            unmockkConstructor(JSONArray::class)
        }
    }
}
