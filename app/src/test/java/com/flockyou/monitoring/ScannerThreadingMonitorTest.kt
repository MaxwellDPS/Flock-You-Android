package com.flockyou.monitoring

import android.os.Debug
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ScannerThreadingMonitorTest {

    @Before
    fun setUp() {
        mockkStatic(Debug::class)
        every { Debug.getNativeHeapAllocatedSize() } returns 64L * 1024 * 1024
    }

    @After
    fun tearDown() = unmockkStatic(Debug::class)

    @Test
    fun `nothing is reported before the first sample`() {
        assertNull(ScannerThreadingMonitor().systemState.value)
    }

    @Test
    fun `a sample holds measured figures`() {
        val monitor = ScannerThreadingMonitor()
        monitor.updateIpcClientCount(2)

        monitor.captureSnapshot(now = 1_000L)

        val state = monitor.systemState.value!!
        assertEquals(1_000L, state.timestamp)
        assertEquals(2, state.ipcConnectedClients)
        assertEquals(64L, state.nativeHeapMb)
        assertTrue(state.heapMaxMb > 0)
        assertTrue(state.processThreadCount!! > 0)
    }
}
