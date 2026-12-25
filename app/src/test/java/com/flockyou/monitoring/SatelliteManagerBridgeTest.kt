package com.flockyou.monitoring

import android.content.Context
import android.content.pm.PackageManager
import android.os.IBinder
import android.util.Log
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.Executor

/** Registration, retry and loss of the SatelliteManager callbacks, and what the monitor keeps of them. */
class SatelliteManagerBridgeTest {

    interface ModemCallback {
        fun onSatelliteModemStateChanged(state: Int)
    }

    interface ProvisionCallback {
        fun onSatelliteProvisionStateChanged(provisioned: Boolean)
    }

    interface StateListener {
        fun onEnabledStateChanged(enabled: Boolean)
    }

    /** Stands in for SatelliteManager: the bridge only looks methods up by name. */
    @Suppress("unused", "UNUSED_PARAMETER")
    class FakeManager {
        var modemResult = 0
        var refuse = false
        val modem = mutableListOf<ModemCallback>()
        val provision = mutableListOf<ProvisionCallback>()
        val state = mutableListOf<StateListener>()

        fun registerForModemStateChanged(executor: Executor, callback: ModemCallback): Int {
            if (refuse) throw SecurityException("no permission")
            modem += callback // kept even when the phone process refuses, as the platform does
            return modemResult
        }
        fun unregisterForModemStateChanged(callback: ModemCallback) { modem.removeAll { it === callback } }
        fun registerForProvisionStateChanged(executor: Executor, callback: ProvisionCallback): Int {
            provision += callback
            return 0
        }
        fun unregisterForProvisionStateChanged(callback: ProvisionCallback) { provision.removeAll { it === callback } }
        fun registerStateChangeListener(executor: Executor, listener: StateListener) { state += listener }
        fun unregisterStateChangeListener(listener: StateListener) { state.removeAll { it === listener } }
    }

    private class Heard : SatelliteManagerBridge.Listener {
        val modem = mutableListOf<String>()
        var lost = 0
        override fun onModemState(rawState: Int, stateName: String) { modem += stateName }
        override fun onNtnSignalLevel(level: Int) {}
        override fun onProvisionedChanged(provisioned: Boolean) {}
        override fun onEnabledChanged(enabled: Boolean) {}
        override fun onCallbacksLost() { lost++ }
    }

    private val executor = Executor { it.run() }
    private val manager = FakeManager()
    private val heard = Heard()
    private val death = slot<IBinder.DeathRecipient>()
    private val phone = mockk<IBinder>()

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { phone.linkToDeath(capture(death), any()) } just Runs
        every { phone.unlinkToDeath(any(), any()) } returns true
    }

    @After
    fun tearDown() = unmockkStatic(Log::class)

    private fun bridge(): SatelliteManagerBridge {
        val context = mockk<Context>()
        every { context.checkSelfPermission(any()) } returns PackageManager.PERMISSION_GRANTED
        return SatelliteManagerBridge(context, manager, FakeManager::class.java, heard, sdkInt = 36, phoneService = { phone })
    }

    @Test
    fun `a failed modem registration is reported apart and a retry adds only what is missing`() {
        manager.modemResult = 14
        val bridge = bridge()
        bridge.registerAll(executor)
        assertFalse(bridge.modemStateRegistered)
        assertEquals("provisioning did register", 1, bridge.privilegedRegistrations)
        assertTrue(bridge.needsRetry)
        assertTrue("the failed attempt is taken out again", manager.modem.isEmpty())

        manager.modemResult = 0
        bridge.registerMissing(executor)
        bridge.registerMissing(executor)
        assertTrue(bridge.modemStateRegistered)
        assertFalse(bridge.needsRetry)
        assertEquals(listOf(1, 1, 1), listOf(manager.modem.size, manager.provision.size, manager.state.size))
    }

    @Test
    fun `a refused permission is not retried`() {
        manager.refuse = true
        val bridge = bridge()
        bridge.registerAll(executor)
        assertFalse(bridge.modemStateRegistered)
        assertFalse(bridge.needsRetry)
    }

    @Test
    fun `the phone process dying drops its callbacks and a retry registers them once`() {
        val bridge = bridge()
        bridge.registerAll(executor)
        val old = manager.modem.single()
        old.onSatelliteModemStateChanged(7)
        assertEquals(listOf("CONNECTED"), heard.modem)

        death.captured.binderDied()
        assertEquals(1, heard.lost)
        assertFalse(bridge.modemStateRegistered)
        assertEquals("the public listener stays", 1, bridge.publicRegistrations)
        old.onSatelliteModemStateChanged(7) // still queued from the dead process
        assertEquals(1, heard.modem.size)

        assertTrue(bridge.needsRetry)
        bridge.registerMissing(executor)
        assertTrue(bridge.modemStateRegistered)
        assertEquals(listOf(1, 1, 1), listOf(manager.modem.size, manager.provision.size, manager.state.size))
        manager.modem.single().onSatelliteModemStateChanged(4)
        assertEquals(listOf("CONNECTED", "OFF"), heard.modem)
    }

    @Test
    fun `nothing is registered after unregisterAll`() {
        val bridge = bridge()
        bridge.registerAll(executor)
        bridge.unregisterAll()
        assertEquals(0, bridge.registerMissing(executor))
        assertTrue(manager.modem.isEmpty() && manager.provision.isEmpty() && manager.state.isEmpty())
        death.captured.binderDied()
        assertEquals(0, heard.lost)
    }

    // ---------- What the monitor keeps ----------

    @Test
    fun `satellite switched off clears a link the modem callback never ended`() {
        val monitor = SatelliteMonitor(mockk(relaxed = true))
        val listener = monitor.satelliteManagerListener
        listener.onEnabledChanged(true)
        listener.onModemState(7, "CONNECTED")
        assertTrue(monitor.modemReportsSatelliteLink == true && monitor.modemSessionOpen)
        listener.onEnabledChanged(false)
        assertFalse(monitor.modemReportsSatelliteLink == true || monitor.modemSessionOpen)
        assertEquals(SatelliteMonitor.SatelliteModemState.DISABLED, monitor.satelliteState.value.modemState)

        // The old "off" arriving while the modem is already switching on does not close the session
        listener.onModemState(8, "ENABLING_SATELLITE")
        listener.onEnabledChanged(false)
        assertTrue(monitor.modemSessionOpen)
    }

    @Test
    fun `lost callbacks leave no link, session or enabled state behind`() {
        val monitor = SatelliteMonitor(mockk(relaxed = true))
        val listener = monitor.satelliteManagerListener
        listener.onEnabledChanged(true)
        listener.onModemState(7, "CONNECTED")
        listener.onCallbacksLost()
        assertEquals(null, monitor.modemReportsSatelliteLink)
        assertEquals(null, monitor.satelliteEnabled)
        assertFalse(monitor.modemSessionOpen || monitor.modemStateFromPlatform)
    }

    @Test
    fun `only the off states close a session`() {
        for (open in listOf("IDLE", "NOT_CONNECTED", "ENABLING_SATELLITE", "DISABLING_SATELLITE", "CONNECTED", "LISTENING")) {
            assertTrue(open, SatelliteManagerBridge.isSessionOpen(open))
        }
        for (off in listOf("OFF", "UNAVAILABLE", "UNKNOWN")) assertFalse(off, SatelliteManagerBridge.isSessionOpen(off))
    }
}
