package com.flockyou.service

import android.content.Context
import android.telephony.TelephonyManager
import android.util.Log
import com.flockyou.data.repository.CellularDao
import com.flockyou.data.repository.FlockYouDatabase
import com.flockyou.service.CellularMonitor.CellSnapshot
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Movement as the cellular rules see it when cell snapshots (every 3 s) arrive far more often
 * than location fixes (every 21 s), so consecutive snapshots carry the same fix. Identifiers
 * and coordinates are made up.
 */
class CellularMovementPipelineTest {

    private val lte = TelephonyManager.NETWORK_TYPE_LTE
    private var clock = 3_600_000L
    private lateinit var monitor: CellularMonitor

    private var fixLat = 10.0
    private val fixLon = 20.0
    private var fixTime = 0L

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
        every { database.cellularDao() } returns mockk<CellularDao>(relaxed = true)
        mockkObject(FlockYouDatabase.Companion)
        every { FlockYouDatabase.getDatabase(any()) } returns database
        val context = mockk<Context>(relaxed = true)
        every { context.applicationContext } returns context
        every { context.getSystemService(Context.TELEPHONY_SERVICE) } returns mockk<TelephonyManager>(relaxed = true)
        monitor = CellularMonitor(context, null)
        monitor.beginReplaySession { clock }
    }

    @After
    fun tearDown() {
        monitor.cancelPersistence()
        unmockkObject(FlockYouDatabase.Companion)
        unmockkStatic(Log::class)
    }

    private fun snapshot(cellId: Long) = CellSnapshot(
        timestamp = clock, cellId = cellId, lac = null, tac = 4100, mcc = "734", mnc = "56",
        signalStrength = -95, networkType = lte, latitude = fixLat, longitude = fixLon,
        cellInfoAgeMs = 0L, locationAccuracyM = 5f, locationFixElapsedMs = fixTime
    )

    /**
     * 3 minutes of snapshots every 3 s, the serving cell changing on every snapshot, a new fix
     * every 21 s moved [metresPerFix] north.
     */
    private fun run(metresPerFix: Double) {
        fixTime = clock
        monitor.updateLocation(fixLat, fixLon, fixTime, 5f)
        for (i in 1..60) {
            clock += 3_000L
            if (i % 7 == 0) {
                fixLat += metresPerFix / 111_000.0
                fixTime = clock
                monitor.updateLocation(fixLat, fixLon, fixTime, 5f)
            }
            monitor.processSnapshot(snapshot(9_100_000L + (i % 6)))
        }
    }

    private fun stationaryFactors() = monitor.anomalies.value.flatMap { it.contributingFactors }
        .filter { it.contains("standing still") || it.contains("while stationary") }

    @Test
    fun `snapshots sharing one fix at 100 km per h are not read as stationary`() {
        // 100 km/h for 21 s = 583 m between fixes
        run(metresPerFix = 583.0)
        assertTrue(stationaryFactors().toString(), stationaryFactors().isEmpty())
    }

    @Test
    fun `a phone that really stands still with rapid cell changes is still stationary and reported`() {
        run(metresPerFix = 0.0)
        assertTrue(
            "anomalies: ${monitor.anomalies.value.map { it.contributingFactors }}",
            stationaryFactors().isNotEmpty()
        )
    }
}
