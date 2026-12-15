package com.flockyou.data.repository

import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * The in-memory (ephemeral mode) repository under a purge and at its row limit:
 * a purge is atomic with respect to writes, and the limit evicts the rows seen longest ago.
 * Addresses are made-up, locally administered values.
 */
class EphemeralDetectionRepositoryPurgeTest {

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun row(index: Int, lastSeen: Long = 1_000L + index, name: String = "row") = Detection(
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = DeviceType.AIRTAG,
        deviceName = name,
        macAddress = "02:00:00:%02X:%02X:%02X".format((index shr 16) and 0xFF, (index shr 8) and 0xFF, index and 0xFF),
        rssi = -60,
        signalStrength = SignalStrength.GOOD,
        threatLevel = ThreatLevel.LOW,
        threatScore = 30,
        timestamp = lastSeen,
        lastSeenTimestamp = lastSeen
    )

    // ---------------- Purge vs. a write in progress (finding 10) ----------------

    @Test
    fun `clearAll waits for an upsert in progress and the wiped rows do not come back`() {
        val insideWrite = CountDownLatch(1)
        val releaseWrite = CountDownLatch(1)
        val deduplicator = mockk<DetectionDeduplicator>()
        every { deduplicator.shouldThrottle(any()) } returns false
        // Called inside the repository's critical section, after it has read the list
        every { deduplicator.findMatch(any(), any()) } answers {
            insideWrite.countDown()
            releaseWrite.await(10, TimeUnit.SECONDS)
            null
        }
        val repo = EphemeralDetectionRepository(deduplicator)
        runBlocking { repeat(5) { repo.insertDetection(row(it)) } }

        val writer = thread { runBlocking { repo.upsertDetectionWithResult(row(100)) } }
        assertTrue("the upsert reached its critical section", insideWrite.await(10, TimeUnit.SECONDS))

        val cleared = AtomicBoolean(false)
        val purger = thread {
            repo.clearAll()
            cleared.set(true)
        }
        purger.join(300)
        assertFalse("the purge must not run between the writer's read and its write", cleared.get())

        releaseWrite.countDown()
        writer.join(10_000)
        purger.join(10_000)

        assertTrue(cleared.get())
        assertEquals(emptyList<Detection>(), runBlocking { repo.getAllDetectionsSnapshot() })
    }

    @Test
    fun `rows present before a purge never survive it while writers are busy`() {
        repeat(40) { round ->
            val repo = EphemeralDetectionRepository(DetectionDeduplicator())
            runBlocking { repeat(30) { repo.insertDetection(row(it, name = "old")) } }

            val start = CountDownLatch(1)
            val writers = (0 until 4).map { w ->
                thread {
                    start.await()
                    runBlocking {
                        repeat(150) { i ->
                            val detection = row(10_000 + w * 1_000 + i, name = "new")
                            when (i % 3) {
                                0 -> repo.insertDetection(detection)
                                1 -> repo.upsertDetectionWithResult(detection)
                                else -> repo.markOldInactive(Long.MAX_VALUE)
                            }
                        }
                    }
                }
            }
            val purger = thread {
                start.await()
                Thread.sleep(0, 200_000)
                repo.clearAll()
            }
            start.countDown()
            (writers + purger).forEach { it.join(20_000) }

            val survivors = runBlocking { repo.getAllDetectionsSnapshot() }.count { it.deviceName == "old" }
            assertEquals("round $round: rows wiped by the purge came back", 0, survivors)
        }
    }

    @Test
    fun `deleteAllDetections and clearAll both empty the list`() = runBlocking {
        val repo = EphemeralDetectionRepository(DetectionDeduplicator())
        repeat(3) { repo.insertDetection(row(it)) }
        repo.deleteAllDetections()
        assertEquals(0, repo.getTotalDetectionCount())
        repeat(3) { repo.insertDetection(row(it)) }
        repo.clearAll()
        assertEquals(0, repo.getTotalDetectionCount())
    }

    // ---------------- Row limit (finding 17) ----------------

    @Test
    fun `the limit evicts the row seen longest ago, not the one inserted first`() = runBlocking {
        val repo = EphemeralDetectionRepository(DetectionDeduplicator()).apply { maxDetections = 5 }
        val rows = (0 until 5).map { row(it, lastSeen = 1_000L + it) }
        rows.forEach { repo.insertDetection(it) }

        // The row inserted first is seen again, later than every other row
        repo.recordResighting(rows[0], rows[0].copy(timestamp = 9_000L, lastSeenTimestamp = 9_000L))
        repo.insertDetection(row(50, lastSeen = 9_500L))

        val ids = repo.getAllDetectionsSnapshot().map { it.id }.toSet()
        assertEquals(5, ids.size)
        assertTrue("a device still being seen is kept", rows[0].id in ids)
        assertFalse("the row seen longest ago is evicted", rows[1].id in ids)
        assertTrue(rows.drop(2).all { it.id in ids })
    }

    @Test
    fun `the limit holds for upserts and batch inserts and keeps the list order`() = runBlocking {
        val repo = EphemeralDetectionRepository(DetectionDeduplicator()).apply { maxDetections = 4 }
        repo.insertDetections((0 until 6).map { row(it, lastSeen = 1_000L + it) })
        assertEquals(
            "the four most recently seen rows, in list order",
            listOf(1_002L, 1_003L, 1_004L, 1_005L),
            repo.getAllDetectionsSnapshot().map { it.lastSeenTimestamp }
        )

        val now = System.currentTimeMillis()
        val result = repo.upsertDetectionWithResult(row(60, lastSeen = now))
        assertEquals(UpsertResult.Outcome.NEW, result.outcome)
        val after = repo.getAllDetectionsSnapshot()
        assertEquals(4, after.size)
        assertEquals("a new row goes to the front", result.detection.id, after.first().id)
        assertFalse(after.any { it.lastSeenTimestamp == 1_002L })
    }

    @Test
    fun `nothing is evicted below the limit`() = runBlocking {
        val repo = EphemeralDetectionRepository(DetectionDeduplicator()).apply { maxDetections = 10 }
        repeat(10) { repo.insertDetection(row(it)) }
        assertEquals(10, repo.getTotalDetectionCount())
        assertEquals(EphemeralDetectionRepository.MAX_DETECTIONS, 10_000)
    }
}
