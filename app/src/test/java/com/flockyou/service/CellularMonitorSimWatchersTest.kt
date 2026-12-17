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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Per-SIM watcher plan and re-registration (CellularMonitorSubscriptions.kt), through the
 * production replanWatchers with the listener registration replaced by a hook.
 */
class CellularMonitorSimWatchersTest {

    private var clock = 3_600_000L
    private lateinit var monitor: CellularMonitor
    private val registered = mutableListOf<Int>()
    private var failPrimary = false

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

    private fun plan(primary: Int, vararg secondary: Int) = SimWatchPlan.Plan(primary, secondary.toList())

    private fun hook() {
        monitor.registerListenerHook = { track ->
            if (failPrimary && track.subscriptionId == monitor.primarySim.subscriptionId) {
                throw SecurityException("test")
            }
            registered += track.subscriptionId
        }
    }

    @Test
    fun `a failed re-registration is reported and an identical plan is tried again`() {
        hook()
        failPrimary = true
        assertFalse(monitor.replanWatchers(plan(1), emptyMap()))
        assertFalse(monitor.listenersRegistered.value)
        assertNull(monitor.watchedPlan)

        // Same plan again: not "already done", because no listener is registered
        failPrimary = false
        assertTrue(monitor.replanWatchers(plan(1), emptyMap()))
        assertTrue(monitor.listenersRegistered.value)
        assertEquals(plan(1), monitor.watchedPlan)
        assertEquals(listOf(1), registered)
    }

    @Test
    fun `an unchanged plan with listeners in place registers nothing again`() {
        hook()
        assertTrue(monitor.replanWatchers(plan(1, 2), mapOf(1 to 0, 2 to 1)))
        registered.clear()
        assertTrue(monitor.replanWatchers(plan(1, 2), mapOf(1 to 0, 2 to 1)))
        assertTrue(registered.isEmpty())
    }

    @Test
    fun `a removed SIM is no longer watched`() {
        hook()
        monitor.replanWatchers(plan(1, 2), mapOf(1 to 0, 2 to 1))
        assertEquals(setOf(2), monitor.secondarySims.keys)
        monitor.replanWatchers(plan(1), mapOf(1 to 0))
        assertTrue(monitor.secondarySims.isEmpty())
        assertEquals(1, monitor.primarySim.subscriptionId)
    }

    @Test
    fun `a swapped default SIM gets a fresh primary track`() {
        hook()
        monitor.replanWatchers(plan(1, 2), mapOf(1 to 0, 2 to 1))
        val before = monitor.primarySim
        monitor.replanWatchers(plan(2, 1), mapOf(1 to 0, 2 to 1))
        assertEquals(2, monitor.primarySim.subscriptionId)
        assertNotSame(before, monitor.primarySim)
        assertEquals(1, monitor.primarySim.slotIndex)
        assertEquals(setOf(1), monitor.secondarySims.keys)
        assertTrue(monitor.listenersRegistered.value)
    }
}
