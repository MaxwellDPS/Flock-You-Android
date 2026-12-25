package com.flockyou.scanner.monitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InputStream

/** Leaving monitor mode: the connection stays open until the daemon has read `STOP wifi=on`. */
class WifiMonitorLeaveTest {

    private var now = 0L

    /** Each step takes some time and then returns bytes, end of stream (-1) or a timeout (null). */
    private inner class Steps(vararg val steps: Pair<Long, Int?>) : InputStream() {
        var reads = 0
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray): Int {
            val (took, result) = steps[minOf(reads++, steps.size - 1)]
            now += took
            return result ?: throw IOException("Try again")
        }
    }

    private fun drain(input: InputStream, maxMs: Long = 40_000L) =
        WifiMonitorModeScanner.drainUntilClosed(input, maxMs) { now }

    @Test
    fun `waits through frames and read timeouts until the daemon closes`() {
        val input = Steps(1_000L to null, 1_000L to null, 5L to 4096, 5L to -1)
        assertTrue(drain(input))
        assertEquals(4, input.reads)
    }

    @Test
    fun `a broken connection ends the wait at once`() {
        val input = Steps(0L to null)
        assertTrue(drain(input))
        assertEquals(1, input.reads)
    }

    @Test
    fun `a daemon that never answers does not hold the connection for ever`() {
        val input = Steps(1_000L to null)
        assertFalse(drain(input))
        assertEquals(40, input.reads)
    }

    @Test
    fun `endless frames do not hold the connection for ever`() {
        assertFalse(drain(Steps(100L to 4096), maxMs = 1_000L))
        assertEquals(1_000L, now)
    }
}
