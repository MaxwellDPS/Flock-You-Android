package com.flockyou.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The BLE scanner is asked for at every scan start, so a service started while Bluetooth was
 * off scans again once Bluetooth is on, and never reports a scan it has no scanner for.
 */
class BleScannerAccessTest {

    /** Stand-in for the adapter: hands out a scanner only while Bluetooth is on. */
    private class FakeAdapter(var enabled: Boolean, var hasLeScanner: Boolean = true) {
        val scanner = Any()
        var acquisitions = 0
        fun leScanner(): Any? {
            acquisitions++
            return if (enabled && hasLeScanner) scanner else null
        }
    }

    private fun start(adapter: FakeAdapter) = BleScannerAccess.resolve(adapter.enabled) { adapter.leScanner() }

    @Test
    fun `Bluetooth off at service start then switched on - the next scan start gets the scanner`() {
        val adapter = FakeAdapter(enabled = false)
        assertSame(BleScannerAccess.BluetoothOff, start(adapter))

        adapter.enabled = true
        val outcome = start(adapter)

        assertTrue(outcome is BleScannerAccess.Ready)
        assertSame(adapter.scanner, (outcome as BleScannerAccess.Ready).scanner)
    }

    @Test
    fun `Bluetooth off is reported as off and the adapter is not asked for a scanner`() {
        val adapter = FakeAdapter(enabled = false)
        assertSame(BleScannerAccess.BluetoothOff, start(adapter))
        assertEquals(0, adapter.acquisitions)
    }

    @Test
    fun `Bluetooth on without a scanner is not a running scan`() {
        val adapter = FakeAdapter(enabled = true, hasLeScanner = false)
        assertSame(BleScannerAccess.ScannerUnavailable, start(adapter))
    }

    @Test
    fun `Bluetooth on - every start acquires the scanner (unchanged normal case)`() {
        val adapter = FakeAdapter(enabled = true)
        repeat(3) { assertTrue(start(adapter) is BleScannerAccess.Ready) }
        assertEquals(3, adapter.acquisitions)
    }

    @Test
    fun `Bluetooth switched off again stops handing out the scanner`() {
        val adapter = FakeAdapter(enabled = true)
        assertTrue(start(adapter) is BleScannerAccess.Ready)
        adapter.enabled = false
        assertSame(BleScannerAccess.BluetoothOff, start(adapter))
    }
}
