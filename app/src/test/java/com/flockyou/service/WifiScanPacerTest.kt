package com.flockyou.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiScanPacerTest {

    private val t0 = 1_000_000L

    @Test
    fun `first request is allowed immediately`() {
        val pacer = WifiScanPacer()
        assertEquals(0L, pacer.waitMs(t0, 20_000L, throttled = true))
    }

    @Test
    fun `throttled interval is never shorter than a quarter of the window`() {
        val pacer = WifiScanPacer()
        assertEquals(30_000L, pacer.effectiveIntervalMs(20_000L, throttled = true))
        assertEquals(60_000L, pacer.effectiveIntervalMs(60_000L, throttled = true))
    }

    @Test
    fun `unthrottled interval honours the configured value`() {
        val pacer = WifiScanPacer()
        assertEquals(10_000L, pacer.effectiveIntervalMs(10_000L, throttled = false))
        assertEquals(WifiScanPacer.MIN_UNTHROTTLED_INTERVAL_MS, pacer.effectiveIntervalMs(0L, throttled = false))
    }

    @Test
    fun `wait is anchored on the last request`() {
        val pacer = WifiScanPacer()
        pacer.recordRequest(t0)
        assertEquals(20_000L, pacer.waitMs(t0 + 10_000L, 20_000L, throttled = true))
        assertEquals(0L, pacer.waitMs(t0 + 30_000L, 20_000L, throttled = true))
    }

    @Test
    fun `no more than four requests per two minutes while throttled`() {
        val pacer = WifiScanPacer()
        var now = t0
        val requests = mutableListOf<Long>()
        // Simulate ten minutes in one-second steps
        repeat(600) {
            if (pacer.waitMs(now, 20_000L, throttled = true) == 0L) {
                pacer.recordRequest(now)
                requests += now
            }
            now += 1_000L
        }
        assertTrue(requests.size >= 16)
        for (start in requests) {
            val inWindow = requests.count { it >= start && it < start + WifiScanPacer.THROTTLE_WINDOW_MS }
            assertTrue("window starting $start has $inWindow requests", inWindow <= WifiScanPacer.THROTTLE_MAX_REQUESTS)
        }
    }

    @Test
    fun `failures back off up to the cap and success resets`() {
        val pacer = WifiScanPacer()
        pacer.recordFailure()
        assertEquals(60_000L, pacer.effectiveIntervalMs(20_000L, throttled = true))
        pacer.recordFailure()
        assertEquals(120_000L, pacer.effectiveIntervalMs(20_000L, throttled = true))
        repeat(5) { pacer.recordFailure() }
        assertEquals(WifiScanPacer.MAX_BACKOFF_MS, pacer.effectiveIntervalMs(20_000L, throttled = true))
        pacer.recordSuccess()
        assertEquals(30_000L, pacer.effectiveIntervalMs(20_000L, throttled = true))
    }

    @Test
    fun `unthrottled requests are not limited by the window`() {
        val pacer = WifiScanPacer()
        var now = t0
        var count = 0
        repeat(120) {
            if (pacer.waitMs(now, 10_000L, throttled = false) == 0L) {
                pacer.recordRequest(now)
                count++
            }
            now += 1_000L
        }
        assertEquals(12, count)
    }
}
