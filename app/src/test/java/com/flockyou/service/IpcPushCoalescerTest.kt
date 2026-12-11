package com.flockyou.service

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The rate limit of the detection pushes to the UI process: trailing edge, forced sends,
 * unchanged lists. Invented data only.
 */
class IpcPushCoalescerTest {

    private var now = 1_000_000L
    private val window = 2_000L
    private fun coalescer() = IpcPushCoalescer(window) { now }

    /** Drives a coalescer the way the service does, with a manual clock. */
    private class Harness(val c: IpcPushCoalescer, val clock: () -> Long) {
        var sends = 0
        var dueAt: Long? = null
        var dueToken = 0L
        fun request(force: Boolean = false) {
            when (val a = c.request(force)) {
                IpcPushCoalescer.Action.SendNow -> sends++
                is IpcPushCoalescer.Action.SendLater -> { dueAt = clock() + a.delayMs; dueToken = a.token }
                IpcPushCoalescer.Action.Covered -> Unit
            }
        }
        /** Call after advancing the clock: fires the scheduled send if its time has come. */
        fun runTimers() {
            val at = dueAt ?: return
            if (clock() >= at) {
                dueAt = null
                if (c.trailingDue(dueToken)) sends++
            }
        }
    }

    @Test
    fun `the first request is sent at once`() {
        assertEquals(IpcPushCoalescer.Action.SendNow, coalescer().request())
    }

    @Test
    fun `a burst gives one immediate and one trailing send`() {
        val h = Harness(coalescer()) { now }
        repeat(50) { h.request(); now += 10 } // 50 requests in half a second
        assertEquals(1, h.sends)
        assertEquals("one send scheduled for the end of the window", 1_002_000L, h.dueAt)
        now = 1_001_999L; h.runTimers()
        assertEquals(1, h.sends)
        now = 1_002_000L; h.runTimers()
        assertEquals(2, h.sends)
    }

    @Test
    fun `a request inside the window is deferred to the end of the window, not dropped`() {
        val c = coalescer()
        c.request()
        now += 500
        val later = c.request() as IpcPushCoalescer.Action.SendLater
        assertEquals(1_500L, later.delayMs)
        now += 100
        assertEquals(IpcPushCoalescer.Action.Covered, c.request())
        now += 1_400
        assertTrue(c.trailingDue(later.token))
        assertFalse("only once", c.trailingDue(later.token))
    }

    @Test
    fun `nothing is lost when requests stop`() {
        val h = Harness(coalescer()) { now }
        h.request()              // sent
        now += 100; h.request()  // the last change, inside the window
        // no further requests: the trailing send still happens
        now += 5_000; h.runTimers()
        assertEquals(2, h.sends)
        // and the next request after that is immediate again
        now += window; h.request()
        assertEquals(3, h.sends)
    }

    @Test
    fun `steady requests are sent once per window`() {
        val h = Harness(coalescer()) { now }
        // 5 requests a second for 20 seconds
        repeat(100) { h.request(); now += 200; h.runTimers() }
        now += window; h.runTimers()
        assertTrue("sends=${h.sends}", h.sends in 10..11)
    }

    @Test
    fun `a forced send goes through at once and starts a new window`() {
        val h = Harness(coalescer()) { now }
        h.request()
        now += 100
        h.request(force = true)
        assertEquals(2, h.sends)
        // the window now counts from the forced send
        now += 1_950
        h.request()
        assertEquals(2, h.sends)
        assertEquals(1_000_100L + window, h.dueAt)
        now = 1_000_100L + window; h.runTimers()
        assertEquals(3, h.sends)
    }

    @Test
    fun `a forced send takes over a scheduled trailing send`() {
        val c = coalescer()
        c.request()
        now += 100
        val later = c.request() as IpcPushCoalescer.Action.SendLater
        now += 100
        assertEquals(IpcPushCoalescer.Action.SendNow, c.request(force = true))
        now += 2_000
        assertFalse("the forced send carried the same state", c.trailingDue(later.token))
        // a request after the forced one gets its own trailing send
        now -= 1_500
        val next = c.request() as IpcPushCoalescer.Action.SendLater
        assertNotEquals(later.token, next.token)
        now += 1_500
        assertTrue(c.trailingDue(next.token))
    }

    @Test
    fun `forced sends are never delayed`() {
        val c = coalescer()
        repeat(10) { assertEquals(IpcPushCoalescer.Action.SendNow, c.request(force = true)); now += 1 }
    }

    @Test
    fun `a clock set back does not block sends`() {
        val c = coalescer()
        c.request()
        now -= 3_600_000
        assertEquals(IpcPushCoalescer.Action.SendNow, c.request())
    }

    @Test
    fun `concurrent requests in one window give one immediate send and one scheduled send`() {
        val c = IpcPushCoalescer(60_000L)
        val sendNow = AtomicInteger(); val later = AtomicInteger(); val covered = AtomicInteger()
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        repeat(8) {
            pool.execute {
                start.await()
                repeat(500) {
                    when (c.request()) {
                        IpcPushCoalescer.Action.SendNow -> sendNow.incrementAndGet()
                        is IpcPushCoalescer.Action.SendLater -> later.incrementAndGet()
                        IpcPushCoalescer.Action.Covered -> covered.incrementAndGet()
                    }
                }
            }
        }
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS))
        assertEquals(1, sendNow.get())
        assertEquals(1, later.get())
        assertEquals(3_998, covered.get())
    }

    // ---- unchanged lists ----

    private fun detection(id: String, seen: Int = 1, lastSeen: Long = 5_000L, note: String? = null) = Detection(
        id = id,
        timestamp = 1_000L,
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.AIRTAG_DETECTED,
        deviceType = DeviceType.AIRTAG,
        macAddress = "02:00:00:00:00:0A",
        rssi = -70,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = ThreatLevel.MEDIUM,
        seenCount = seen,
        lastSeenTimestamp = lastSeen,
        userNote = note
    )

    @Test
    fun `an unchanged list is not sent again, a forced push always is`() {
        val delivered = LastDelivered<DetectionListFingerprint.Value>()
        val list = listOf(detection("a"), detection("b"))
        assertTrue(delivered.shouldDeliver(DetectionListFingerprint.of(list), force = false))
        assertFalse(delivered.shouldDeliver(DetectionListFingerprint.of(list.toList()), force = false))
        assertTrue(delivered.shouldDeliver(DetectionListFingerprint.of(list), force = true))
        assertFalse(delivered.shouldDeliver(DetectionListFingerprint.of(list), force = false))
    }

    @Test
    fun `any change to the list changes the fingerprint`() {
        val base = listOf(detection("a"), detection("b"))
        val fp = DetectionListFingerprint.of(base)
        assertEquals(fp, DetectionListFingerprint.of(listOf(detection("a"), detection("b"))))
        val changed = listOf(
            "re-sighting" to listOf(detection("a", seen = 2, lastSeen = 6_000L), detection("b")),
            "last seen only" to listOf(detection("a", lastSeen = 6_000L), detection("b")),
            "a field outside the sighting fields" to listOf(detection("a", note = "n"), detection("b")),
            "raised level" to listOf(detection("a").copy(threatLevel = ThreatLevel.HIGH), detection("b")),
            "new row" to base + detection("c"),
            "removed row" to listOf(detection("a")),
            "other row" to listOf(detection("a"), detection("c")),
            "order" to listOf(detection("b"), detection("a")),
            "empty" to emptyList()
        )
        for ((what, list) in changed) assertNotEquals(what, fp, DetectionListFingerprint.of(list))
    }

    @Test
    fun `an empty list after a purge is delivered once`() {
        val delivered = LastDelivered<DetectionListFingerprint.Value>()
        assertTrue(delivered.shouldDeliver(DetectionListFingerprint.of(listOf(detection("a"))), force = false))
        assertTrue(delivered.shouldDeliver(DetectionListFingerprint.of(emptyList()), force = false))
        assertFalse(delivered.shouldDeliver(DetectionListFingerprint.of(emptyList()), force = false))
    }

    @Test
    fun `list pushes have the longest window and every window is short enough for a live list`() {
        assertTrue(DetectionIpcPushes.LIST_WINDOW_MS >= DetectionIpcPushes.LAST_DETECTION_WINDOW_MS)
        assertTrue(DetectionIpcPushes.LAST_DETECTION_WINDOW_MS >= DetectionIpcPushes.REFRESH_WINDOW_MS)
        assertTrue(DetectionIpcPushes.LIST_WINDOW_MS <= 3_000L)
    }
}
