package com.flockyou.data.repository

import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Upsert merge rules: escalation of a known device, no downgrade, method-aware throttle, and
 * test-mode / real isolation. Exercises both repositories and the shared policy.
 */
class DetectionUpsertTest {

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

    private fun airTag(
        level: ThreatLevel,
        method: DetectionMethod,
        score: Int,
        patterns: String? = null,
        mac: String = "11:22:33:44:55:66",
        timestamp: Long = System.currentTimeMillis()
    ) = Detection(
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = method,
        deviceType = DeviceType.AIRTAG,
        macAddress = mac,
        rssi = -60,
        signalStrength = SignalStrength.GOOD,
        threatLevel = level,
        threatScore = score,
        matchedPatterns = patterns,
        timestamp = timestamp,
        lastSeenTimestamp = timestamp
    )

    // ---------------- Ephemeral repository ----------------

    @Test
    fun `ephemeral - LOW then HIGH same MAC escalates and updates row`() = runTest {
        val repo = EphemeralDetectionRepository(DetectionDeduplicator())
        val low = airTag(ThreatLevel.LOW, DetectionMethod.BLE_DEVICE_NAME, 30)
        assertEquals(UpsertResult.Outcome.NEW, repo.upsertDetectionWithResult(low).outcome)

        val high = airTag(ThreatLevel.HIGH, DetectionMethod.TRACKER_FOLLOWING, 85, patterns = "[following]")
        val result = repo.upsertDetectionWithResult(high)

        assertEquals(UpsertResult.Outcome.ESCALATED, result.outcome)
        assertTrue(result.shouldAlert)
        assertEquals(low.id, result.detection.id)

        val stored = repo.getAllDetectionsSnapshot().single()
        assertEquals(ThreatLevel.HIGH, stored.threatLevel)
        assertEquals(DetectionMethod.TRACKER_FOLLOWING, stored.detectionMethod)
        assertEquals(85, stored.threatScore)
        assertEquals(2, stored.seenCount)
    }

    @Test
    fun `ephemeral - HIGH then LOW never downgrades`() = runTest {
        val repo = EphemeralDetectionRepository(DetectionDeduplicator())
        val high = airTag(ThreatLevel.HIGH, DetectionMethod.TRACKER_FOLLOWING, 85)
        repo.upsertDetectionWithResult(high)

        // Different method so the per-method throttle does not hide it
        val low = airTag(ThreatLevel.LOW, DetectionMethod.BLE_DEVICE_NAME, 30)
        val result = repo.upsertDetectionWithResult(low)

        assertEquals(UpsertResult.Outcome.SEEN_AGAIN, result.outcome)
        assertFalse(result.shouldAlert)
        assertFalse(repo.upsertDetection(airTag(ThreatLevel.LOW, DetectionMethod.BLE_SERVICE_UUID, 10)))

        val stored = repo.getAllDetectionsSnapshot().single()
        assertEquals(ThreatLevel.HIGH, stored.threatLevel)
        assertEquals(DetectionMethod.TRACKER_FOLLOWING, stored.detectionMethod)
        assertEquals(85, stored.threatScore)
    }

    @Test
    fun `ephemeral - same method same level within throttle window is throttled`() = runTest {
        val repo = EphemeralDetectionRepository(DetectionDeduplicator())
        repo.upsertDetectionWithResult(airTag(ThreatLevel.LOW, DetectionMethod.BLE_DEVICE_NAME, 30))
        val again = repo.upsertDetectionWithResult(airTag(ThreatLevel.LOW, DetectionMethod.BLE_DEVICE_NAME, 30))
        assertEquals(UpsertResult.Outcome.THROTTLED, again.outcome)
    }

    @Test
    fun `ephemeral - test mode and real rows never merge`() = runTest {
        val repo = EphemeralDetectionRepository(DetectionDeduplicator())
        val real = airTag(ThreatLevel.HIGH, DetectionMethod.BLE_DEVICE_NAME, 80)
        repo.upsertDetectionWithResult(real)

        val test = airTag(ThreatLevel.MEDIUM, DetectionMethod.BLE_SERVICE_UUID, 50, patterns = "[TEST_MODE]")
        assertEquals(UpsertResult.Outcome.NEW, repo.upsertDetectionWithResult(test).outcome)

        val realAgain = airTag(ThreatLevel.HIGH, DetectionMethod.TRACKER_FOLLOWING, 90)
        val r = repo.upsertDetectionWithResult(realAgain)
        assertEquals(real.id, r.detection.id)

        val rows = repo.getAllDetectionsSnapshot()
        assertEquals(2, rows.size)
        val realRow = rows.single { !DetectionUpsertPolicy.isTestMode(it) }
        assertEquals(real.id, realRow.id)
        assertEquals(1, rows.single { DetectionUpsertPolicy.isTestMode(it) }.seenCount)
    }

    // ---------------- Database repository ----------------

    @Test
    fun `db - LOW then HIGH same MAC escalates via targeted update`() = runTest {
        val dao = mockk<DetectionDao>(relaxed = true)
        val repo = DetectionRepository(dao, DetectionDeduplicator())
        val storedLow = airTag(ThreatLevel.LOW, DetectionMethod.BLE_DEVICE_NAME, 30)
        coEvery { dao.getUpsertMatchByMac(storedLow.macAddress!!, false) } returns storedLow

        val high = airTag(ThreatLevel.HIGH, DetectionMethod.TRACKER_FOLLOWING, 85)
        val result = repo.upsertDetectionWithResult(high)

        assertEquals(UpsertResult.Outcome.ESCALATED, result.outcome)
        assertEquals(storedLow.id, result.detection.id)
        coVerify {
            dao.updateEscalationById(
                id = storedLow.id,
                timestamp = high.timestamp,
                rssi = high.rssi,
                signalStrength = "GOOD",
                latitude = null,
                longitude = null,
                threatLevel = ThreatLevel.HIGH,
                threatScore = 85,
                detectionMethod = DetectionMethod.TRACKER_FOLLOWING,
                matchedPatterns = null
            )
        }
        coVerify(exactly = 0) { dao.updateSeenById(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `db - HIGH then LOW only records the sighting`() = runTest {
        val dao = mockk<DetectionDao>(relaxed = true)
        val repo = DetectionRepository(dao, DetectionDeduplicator())
        val storedHigh = airTag(ThreatLevel.HIGH, DetectionMethod.TRACKER_FOLLOWING, 85)
        coEvery { dao.getUpsertMatchByMac(storedHigh.macAddress!!, false) } returns storedHigh

        val low = airTag(ThreatLevel.LOW, DetectionMethod.BLE_DEVICE_NAME, 30)
        val result = repo.upsertDetectionWithResult(low)

        assertEquals(UpsertResult.Outcome.SEEN_AGAIN, result.outcome)
        assertEquals(ThreatLevel.HIGH, result.detection.threatLevel)
        coVerify { dao.updateSeenById(storedHigh.id, low.timestamp, low.rssi, "GOOD", null, null) }
        coVerify(exactly = 0) { dao.updateEscalationById(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `db - test mode detection looks up only test rows`() = runTest {
        val dao = mockk<DetectionDao>(relaxed = true)
        val repo = DetectionRepository(dao, DetectionDeduplicator())
        coEvery { dao.getUpsertMatchByMac(any(), true) } returns null
        coEvery { dao.getRecentDetectionsByType(any(), any()) } returns listOf(
            airTag(ThreatLevel.HIGH, DetectionMethod.BLE_DEVICE_NAME, 80, mac = "AA:AA:AA:AA:AA:AA")
        )

        val test = airTag(ThreatLevel.MEDIUM, DetectionMethod.BLE_SERVICE_UUID, 50, patterns = "[TEST_MODE]")
        assertTrue(repo.upsertDetection(test))
        coVerify { dao.getUpsertMatchByMac(test.macAddress!!, true) }
        coVerify(exactly = 0) { dao.getUpsertMatchByMac(any(), false) }
        // Stored as given, plus its assessment time (DetectionUpsertPolicy.prepareNew)
        coVerify { dao.insertDetection(match { it.id == test.id && it.matchedPatterns == "[TEST_MODE]" && it.levelAssessedAt == test.timestamp }) }
    }

    // ---------------- Policy ----------------

    @Test
    fun `policy - method change at same level escalates only with higher score`() {
        val stored = airTag(ThreatLevel.HIGH, DetectionMethod.BLE_DEVICE_NAME, 70)
        assertNull(DetectionUpsertPolicy.escalate(stored, airTag(ThreatLevel.HIGH, DetectionMethod.BLE_SERVICE_UUID, 70)))
        val up = DetectionUpsertPolicy.escalate(stored, airTag(ThreatLevel.HIGH, DetectionMethod.TRACKER_FOLLOWING, 90))
        assertEquals(DetectionMethod.TRACKER_FOLLOWING, up?.detectionMethod)
        assertNull(DetectionUpsertPolicy.escalate(stored, airTag(ThreatLevel.MEDIUM, DetectionMethod.TRACKER_FOLLOWING, 95)))
    }

    @Test
    fun `policy - test marker counts only where the app writes it`() {
        // Written by test mode and by replay
        assertTrue(DetectionUpsertPolicy.isTestModePatterns("[TEST_MODE]"))
        assertTrue(DetectionUpsertPolicy.isTestModePatterns("[TEST_MODE] Flock Safety camera"))
        assertTrue(DetectionUpsertPolicy.isTestModePatterns("[TEST_MODE,EVIL_TWIN]"))
        assertTrue(DetectionUpsertPolicy.isTestModePatterns("[\"[TEST_MODE,REPLAY]\",\"SSID pattern\"]"))
        // Real detections: the marker inside device-supplied or user-supplied text must not
        // turn a real detection into test data, which never alerts.
        assertFalse(DetectionUpsertPolicy.isTestModePatterns(null))
        assertFalse(DetectionUpsertPolicy.isTestModePatterns("[]"))
        assertFalse(DetectionUpsertPolicy.isTestModePatterns("[\"SSID: [TEST_MODE]\"]"))
        assertFalse(DetectionUpsertPolicy.isTestModePatterns("[\"Name pattern\",\"[TEST_MODE,REPLAY]\"]"))
        assertFalse(DetectionUpsertPolicy.isTestModePatterns("Device [TEST_MODE] nearby"))
        assertFalse(DetectionUpsertPolicy.isTestModePatterns("[\"[SIGNATURE_PACK] [TEST_MODE] v1\"]"))
    }

    @Test
    fun `policy - matched patterns are merged`() {
        assertEquals("[\"a\",\"b\"]", DetectionUpsertPolicy.mergeMatchedPatterns("[a]", "[b, a]"))
        assertEquals("x", DetectionUpsertPolicy.mergeMatchedPatterns(null, "x"))
        assertEquals("x", DetectionUpsertPolicy.mergeMatchedPatterns("x", null))
        // A pattern containing a comma is not cut in two by the merge
        assertEquals(
            listOf("Strong consistent signal (-48dBm, low variance)", "b"),
            com.flockyou.data.model.MatchedPatterns.parse(
                DetectionUpsertPolicy.mergeMatchedPatterns("[\"Strong consistent signal (-48dBm, low variance)\"]", "[\"b\"]")
            )
        )
    }

    // ---------------- Re-sighting bookkeeping (test drive item 7) ----------------

    /** Real merge rules without the 5 s rapid-detection throttle, so re-sightings get through. */
    private fun noThrottle(): DetectionDeduplicator = mockk(relaxed = true) {
        every { shouldThrottle(any()) } returns false
        every { findMatch(any(), any()) } returns null
    }

    @Test
    fun `ephemeral - re-sighting advances last seen and count even when timestamp is first seen`() = runTest {
        val repo = EphemeralDetectionRepository(noThrottle())
        val t0 = 1_000_000L
        repo.upsertDetectionWithResult(airTag(ThreatLevel.HIGH, DetectionMethod.TRACKER_FOLLOWING, 80,
            patterns = "[\"Detected at 3 distinct locations\",\"Present for extended period\"]", timestamp = t0))
        // Handler shape: timestamp = when first seen, lastSeenTimestamp = now
        val later = airTag(ThreatLevel.HIGH, DetectionMethod.TRACKER_FOLLOWING, 80,
            patterns = "[\"Detected at 5 distinct locations\",\"Present for 31 minutes\"]", timestamp = t0)
            .copy(lastSeenTimestamp = t0 + 600_000L)
        val r = repo.upsertDetectionWithResult(later)
        assertEquals(UpsertResult.Outcome.SEEN_AGAIN, r.outcome)

        val stored = repo.getAllDetectionsSnapshot().single()
        assertEquals(2, stored.seenCount)
        assertEquals(t0, stored.timestamp)
        assertEquals(t0 + 600_000L, stored.lastSeenTimestamp)
        assertEquals(
            listOf("Detected at 5 distinct locations", "Present for 31 minutes"),
            com.flockyou.data.model.MatchedPatterns.parse(stored.matchedPatterns)
        )
    }

    @Test
    fun `db - same-method re-sighting stores refreshed patterns, other methods leave them`() = runTest {
        val dao = mockk<DetectionDao>(relaxed = true)
        val repo = DetectionRepository(dao, noThrottle())
        val t0 = 2_000_000L
        val stored = airTag(ThreatLevel.HIGH, DetectionMethod.TRACKER_FOLLOWING, 80,
            patterns = "[\"Detected at 3 distinct locations\"]", timestamp = t0)
        coEvery { dao.getUpsertMatchByMac(stored.macAddress!!, false) } returns stored

        val again = airTag(ThreatLevel.HIGH, DetectionMethod.TRACKER_FOLLOWING, 80,
            patterns = "[\"Detected at 5 distinct locations\"]", timestamp = t0).copy(lastSeenTimestamp = t0 + 5_000L)
        repo.upsertDetectionWithResult(again)
        coVerify {
            dao.updateSeenWithPatternsById(stored.id, t0 + 5_000L, again.rssi, "GOOD", null, null, "[\"Detected at 5 distinct locations\"]")
        }

        val nameOnly = airTag(ThreatLevel.LOW, DetectionMethod.BLE_DEVICE_NAME, 30, patterns = "[\"AirTag name\"]", timestamp = t0 + 9_000L)
        repo.upsertDetectionWithResult(nameOnly)
        coVerify { dao.updateSeenById(stored.id, t0 + 9_000L, nameOnly.rssi, "GOOD", null, null) }
    }

    @Test
    fun `subsystem re-sighting is recorded instead of dropped`() = runTest {
        val repo = EphemeralDetectionRepository(noThrottle())
        val t0 = 3_000_000L
        val first = airTag(ThreatLevel.MEDIUM, DetectionMethod.WIFI_FOLLOWING, 60, patterns = "Seen at 3 distinct locations", timestamp = t0)
        repo.insertDetection(first)
        val again = first.copy(id = "other-anomaly-id", timestamp = t0 + 300_000L, lastSeenTimestamp = t0 + 300_000L,
            matchedPatterns = "Seen at 16 distinct locations", rssi = -30)
        val updated = repo.recordResighting(first, again)

        val stored = repo.getAllDetectionsSnapshot().single()
        assertEquals(updated, stored)
        assertEquals(first.id, stored.id)
        assertEquals(t0, stored.timestamp)
        assertEquals(t0 + 300_000L, stored.lastSeenTimestamp)
        assertEquals(2, stored.seenCount)
        assertEquals(-30, stored.rssi)
        assertEquals(listOf("Seen at 16 distinct locations"), com.flockyou.data.model.MatchedPatterns.parse(stored.matchedPatterns))

        val dao = mockk<DetectionDao>(relaxed = true)
        DetectionRepository(dao, noThrottle()).recordResighting(first, again)
        coVerify {
            dao.updateResightingById(first.id, t0 + 300_000L, -30, "GOOD", null, null,
                "[\"Seen at 16 distinct locations\"]", null, 60)
        }
    }

    @Test
    fun `unknown signal on a re-sighting keeps the stored rssi and strength`() = runTest {
        val repo = EphemeralDetectionRepository(noThrottle())
        val t0 = 4_000_000L
        val first = airTag(ThreatLevel.HIGH, DetectionMethod.TRACKER_FOLLOWING, 80, timestamp = t0)
            .copy(rssi = -71, signalStrength = SignalStrength.MEDIUM)
        repo.insertDetection(first)
        // A subsystem / anomaly sighting with no measurement
        val noSignal = first.copy(timestamp = t0 + 1_000L, lastSeenTimestamp = t0 + 1_000L,
            rssi = 0, signalStrength = SignalStrength.UNKNOWN)
        repo.upsertDetectionWithResult(noSignal)
        var stored = repo.getAllDetectionsSnapshot().single()
        assertEquals(-71, stored.rssi)
        assertEquals(SignalStrength.MEDIUM, stored.signalStrength)
        assertEquals(2, stored.seenCount)

        // A measured sighting moves rssi and strength together
        repo.upsertDetectionWithResult(first.copy(timestamp = t0 + 2_000L, lastSeenTimestamp = t0 + 2_000L,
            rssi = -45, signalStrength = SignalStrength.UNKNOWN))
        stored = repo.getAllDetectionsSnapshot().single()
        assertEquals(-45, stored.rssi)
        assertEquals(SignalStrength.EXCELLENT, stored.signalStrength)

        val dao = mockk<DetectionDao>(relaxed = true)
        coEvery { dao.getUpsertMatchByMac(first.macAddress!!, false) } returns first
        DetectionRepository(dao, noThrottle()).upsertDetectionWithResult(noSignal)
        coVerify { dao.updateSeenById(first.id, t0 + 1_000L, null, null, null, null) }
    }

    @Test
    fun `subsystem re-sighting never lowers the score and keeps level and id`() = runTest {
        val repo = EphemeralDetectionRepository(noThrottle())
        val first = airTag(ThreatLevel.HIGH, DetectionMethod.TRACKER_FOLLOWING, 85, timestamp = 5_000_000L)
            .copy(rawData = "analysis v1")
        repo.insertDetection(first)
        val weaker = first.copy(id = "x", threatLevel = ThreatLevel.LOW, threatScore = 35, rawData = "analysis v2",
            timestamp = 5_100_000L, lastSeenTimestamp = 5_100_000L)
        repo.recordResighting(first, weaker)
        var stored = repo.getAllDetectionsSnapshot().single()
        assertEquals(first.id, stored.id)
        assertEquals(ThreatLevel.HIGH, stored.threatLevel)
        assertEquals(85, stored.threatScore)
        assertEquals("analysis v2", stored.rawData)

        // A higher score is kept, but inside the HIGH band (level stays authoritative)
        repo.recordResighting(stored, weaker.copy(threatScore = 97))
        stored = repo.getAllDetectionsSnapshot().single()
        assertEquals(ThreatLevel.HIGH, stored.threatLevel)
        assertEquals(89, stored.threatScore)
        assertEquals(3, stored.seenCount)
    }
}
