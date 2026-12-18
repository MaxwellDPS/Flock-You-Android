package com.flockyou.service

import android.content.Context
import android.telephony.TelephonyManager
import android.util.Log
import com.flockyou.data.repository.CellularDao
import com.flockyou.data.repository.FlockYouDatabase
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * Detector health heartbeat of CellularMonitor. The start-up snapshot used to be the only
 * success it reported, so the watchdog called it stalled two minutes after every start and
 * restarted it until the restart budget ran out (seen on a Pixel 8 without a SIM).
 */
class CellularMonitorHeartbeatTest {

    private var clock = 3_600_000L
    private lateinit var monitor: CellularMonitor
    private val callback = mockk<DetectorCallback>(relaxed = true)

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
        monitor = CellularMonitor(context, callback)
        monitor.beginReplaySession { clock }
    }

    @After
    fun tearDown() {
        monitor.cancelPersistence()
        unmockkObject(FlockYouDatabase.Companion)
        unmockkStatic(Log::class)
    }

    @Test
    fun `an answered cell request with no registered cell counts as a scan`() {
        // No SIM / no coverage: the modem answers with no registered cell
        monitor.processCellInfoChange(emptyList())
        verify(exactly = 1) { callback.onScanSuccess(DetectorHealthStatus.DETECTOR_CELLULAR) }
    }

    @Test
    fun `heartbeats are throttled but arrive well inside the stall threshold`() {
        monitor.processCellInfoChange(emptyList())
        clock += 3_000L
        monitor.processCellInfoChange(emptyList())
        clock += 3_000L
        monitor.processCellInfoChange(emptyList())
        verify(exactly = 1) { callback.onScanSuccess(DetectorHealthStatus.DETECTOR_CELLULAR) }

        clock += CellularMonitor.CELL_HEARTBEAT_INTERVAL_MS
        monitor.processCellInfoChange(emptyList())
        verify(exactly = 2) { callback.onScanSuccess(DetectorHealthStatus.DETECTOR_CELLULAR) }
        assert(CellularMonitor.CELL_HEARTBEAT_INTERVAL_MS < ScanningService.DETECTOR_STALE_THRESHOLD_MS)
    }
}
