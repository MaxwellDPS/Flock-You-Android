package com.flockyou.data.repository

import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.MatchedPatterns
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.fpReasonText
import com.flockyou.data.model.storedAnalysisText
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Data-layer fixes from the 2026-12-20 drive corpus: assessment time, FP analysis reset,
 * first location, deviceKey identity, spam isolation, the insert race and pattern merging.
 * Addresses, names and keys here are invented.
 */
class DetectionPipelineFixesTest {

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

    private val t0 = 10_000_000L

    private fun det(
        id: String = java.util.UUID.randomUUID().toString(),
        level: ThreatLevel = ThreatLevel.MEDIUM,
        method: DetectionMethod = DetectionMethod.UNKNOWN_TRACKER,
        type: DeviceType = DeviceType.GENERIC_BLE_TRACKER,
        mac: String? = "02:00:00:00:00:01",
        rssi: Int = -70,
        score: Int = 55,
        at: Long = t0,
        protocol: DetectionProtocol = DetectionProtocol.BLUETOOTH_LE,
        deviceKey: String? = null,
        lat: Double? = null,
        lon: Double? = null
    ) = Detection(
        id = id,
        timestamp = at,
        lastSeenTimestamp = at,
        protocol = protocol,
        detectionMethod = method,
        deviceType = type,
        macAddress = mac,
        rssi = rssi,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = level,
        threatScore = score,
        deviceKey = deviceKey,
        latitude = lat,
        longitude = lon
    )

    private fun noThrottle(): DetectionDeduplicator = mockk(relaxed = true) {
        every { shouldThrottle(any()) } returns false
        every { findMatch(any(), any()) } returns null
    }

    // ---------------- Assessment time ----------------

    @Test
    fun `a new row is assessed at its sighting and gets its first location`() {
        val d = DetectionUpsertPolicy.prepareNew(det(lat = 1.5, lon = 2.5).copy(lastSeenTimestamp = t0 + 5))
        assertEquals(t0 + 5, d.levelAssessedAt)
        assertEquals(1.5, d.firstLatitude!!, 0.0)
        assertEquals(2.5, d.firstLongitude!!, 0.0)
    }

    @Test
    fun `a mere re-sighting does not reassess, a re-firing behavioural method does`() {
        val stored = DetectionUpsertPolicy.prepareNew(det(level = ThreatLevel.CRITICAL, method = DetectionMethod.WIFI_FOLLOWING,
            type = DeviceType.TRACKING_DEVICE, protocol = DetectionProtocol.WIFI, score = 90))
        val passive = det(level = ThreatLevel.LOW, method = DetectionMethod.MAC_PREFIX, type = DeviceType.TRACKING_DEVICE,
            protocol = DetectionProtocol.WIFI, score = 35, at = t0 + 86_400_000L * 2)
        val m1 = DetectionUpsertPolicy.merge(stored, passive)
        assertFalse(m1.reassessed)
        assertEquals(t0, m1.row.levelAssessedAt)

        val refire = det(level = ThreatLevel.CRITICAL, method = DetectionMethod.WIFI_FOLLOWING, type = DeviceType.TRACKING_DEVICE,
            protocol = DetectionProtocol.WIFI, score = 90, at = t0 + 86_400_000L * 2)
        val m2 = DetectionUpsertPolicy.merge(stored, refire)
        assertTrue(m2.reassessed)
        assertEquals(t0 + 86_400_000L * 2, m2.row.levelAssessedAt)
    }

    @Test
    fun `an escalation reassesses`() {
        val stored = DetectionUpsertPolicy.prepareNew(det())
        val following = det(level = ThreatLevel.HIGH, method = DetectionMethod.TRACKER_FOLLOWING, score = 80, at = t0 + 1_000)
        val m = DetectionUpsertPolicy.merge(stored, following)
        assertTrue(m.escalated != null && m.reassessed)
        assertEquals(t0 + 1_000, m.row.levelAssessedAt)
    }

    // ---------------- First location ----------------

    @Test
    fun `first location is set once and never follows later sightings`() {
        val stored = DetectionUpsertPolicy.prepareNew(det(lat = 1.0, lon = 1.0))
        val m = DetectionUpsertPolicy.merge(stored, det(lat = 9.0, lon = 9.0, at = t0 + 1))
        assertEquals(9.0, m.row.latitude!!, 0.0)
        assertEquals(1.0, m.row.firstLatitude!!, 0.0)
        // A row stored before schema 18 has a (last) location but no first one: it stays unknown
        val legacy = det(lat = 4.0, lon = 4.0)
        assertNull(DetectionUpsertPolicy.merge(legacy, det(lat = 5.0, lon = 5.0, at = t0 + 1)).row.firstLatitude)
        // A row that never had a location takes the first one it gets
        val noFix = DetectionUpsertPolicy.prepareNew(det())
        assertEquals(6.0, DetectionUpsertPolicy.merge(noFix, det(lat = 6.0, lon = 7.0, at = t0 + 1)).row.firstLatitude!!, 0.0)
    }

    // ---------------- FP analysis reset ----------------

    private fun weakSignalScored(rssi: Int = -92, seen: Int = 1) =
        DetectionUpsertPolicy.prepareNew(det(rssi = rssi).copy(fpScore = 0.7f, fpReason = "Very weak signal", fpCategory = "WEAK_SIGNAL",
            analyzedAt = t0, seenCount = seen))

    @Test
    fun `a stale weak-signal score is cleared when the tracker is 10 dB stronger`() {
        val stored = weakSignalScored()
        assertEquals(-92, stored.fpBasisRssi)
        assertFalse(DetectionUpsertPolicy.merge(stored, det(rssi = -85, at = t0 + 1)).fpReset)
        val m = DetectionUpsertPolicy.merge(stored, det(rssi = -75, at = t0 + 1))
        assertTrue(m.fpReset)
        assertNull(m.row.fpScore)
        assertNull(m.row.analyzedAt)
        assertNull(m.row.fpCategory)
    }

    @Test
    fun `the analysis is redone when the seen count reaches 10 and on escalation`() {
        assertTrue(DetectionUpsertPolicy.merge(weakSignalScored(seen = 9), det(rssi = -92, at = t0 + 1)).fpReset)
        assertFalse(DetectionUpsertPolicy.merge(weakSignalScored(seen = 10), det(rssi = -92, at = t0 + 1)).fpReset)
        val up = DetectionUpsertPolicy.merge(weakSignalScored(),
            det(level = ThreatLevel.HIGH, method = DetectionMethod.TRACKER_FOLLOWING, score = 80, rssi = -92, at = t0 + 1))
        assertTrue(up.fpReset)
        assertNull(up.row.fpScore)
    }

    @Test
    fun `the user's own verdict is never reset`() {
        val marked = weakSignalScored().copy(fpCategory = "USER_MARKED_FP", fpScore = 1f)
        val m = DetectionUpsertPolicy.merge(marked,
            det(level = ThreatLevel.HIGH, method = DetectionMethod.TRACKER_FOLLOWING, score = 80, rssi = -40, at = t0 + 1))
        assertFalse(m.fpReset)
        assertEquals(1f, m.row.fpScore)
    }

    @Test
    fun `db - a reset is written with the targeted reset query`() = runTest {
        val dao = mockk<DetectionDao>(relaxed = true)
        val stored = weakSignalScored()
        coEvery { dao.getUpsertMatchByMac(stored.macAddress!!, false) } returns stored
        val result = DetectionRepository(dao, noThrottle()).upsertDetectionWithResult(det(rssi = -60, at = t0 + 1))
        assertNull(result.detection.fpScore)
        coVerify { dao.resetFpAnalysis(stored.id) }
    }

    @Test
    fun `ephemeral - a stale score stops hiding the row`() = runTest {
        val repo = EphemeralDetectionRepository(noThrottle())
        repo.insertDetection(weakSignalScored())
        repo.upsertDetectionWithResult(det(rssi = -60, at = t0 + 1))
        assertNull(repo.getAllDetectionsSnapshot().single().fpScore)
    }

    @Test
    fun `db - a false positive from the alert button is the same verdict as Safe in the app`() = runTest {
        val dao = mockk<DetectionDao>(relaxed = true)
        DetectionRepository(dao, noThrottle()).markAsFalsePositive("d1")
        coVerify { dao.updateFpAnalysis("d1", 1.0f, any(), "USER_MARKED_FP", any(), false) }
        coVerify { dao.updateConfirmedThreat("d1", false) }
        coVerify { dao.markInactiveById("d1") }
    }

    @Test
    fun `db - mark reviewed on an alert stores a verdict, dismissing a Flipper alert does not`() = runTest {
        val dao = mockk<DetectionDao>(relaxed = true)
        val repo = DetectionRepository(dao, noThrottle())
        repo.markReviewed("d1")
        coVerify { dao.markReviewedById("d1", any(), any()) }
        repo.dismiss("d2")
        coVerify { dao.markInactiveById("d2") }
        coVerify(exactly = 0) { dao.markReviewedById("d2", any(), any()) }
        coVerify(exactly = 0) { dao.updateConfirmedThreat(any(), any()) }
    }

    // ---------------- Analysis text ----------------

    @Test
    fun `a legacy description in fpReason reads as analysis text, not as an FP reason`() {
        val legacy = det(level = ThreatLevel.CRITICAL).copy(llmAnalyzed = true, fpScore = 0f, fpReason = "## Tracker nearby\nText")
        assertEquals("## Tracker nearby\nText", legacy.storedAnalysisText())
        assertNull(legacy.fpReasonText())
        val scored = det().copy(fpScore = 0.7f, fpReason = "Very weak signal", fpCategory = "WEAK_SIGNAL")
        assertNull(scored.storedAnalysisText())
        assertEquals("Very weak signal", scored.fpReasonText())
        val current = det().copy(analysisText = "Description", fpReason = DetectionColumnsMigration.NOT_CHECKED_REASON, llmAnalyzed = true)
        assertEquals("Description", current.storedAnalysisText())
        assertEquals(DetectionColumnsMigration.NOT_CHECKED_REASON, current.fpReasonText())
    }

    // ---------------- deviceKey identity ----------------

    @Test
    fun `ephemeral - a rotated address with the same deviceKey updates the row without a new alert`() = runTest {
        val repo = EphemeralDetectionRepository(noThrottle())
        val first = det(mac = "5A:00:00:00:00:01", deviceKey = "tracker:k1")
        assertEquals(UpsertResult.Outcome.NEW, repo.upsertDetectionWithResult(first).outcome)
        val rotated = det(mac = "5A:00:00:00:00:02", deviceKey = "tracker:k1", at = t0 + 900_000)
        val r = repo.upsertDetectionWithResult(rotated)
        assertEquals(UpsertResult.Outcome.SEEN_AGAIN, r.outcome)
        assertFalse(r.shouldAlert)
        val row = repo.getAllDetectionsSnapshot().single()
        assertEquals(first.id, row.id)
        assertEquals("5A:00:00:00:00:02", row.macAddress)
        assertEquals(listOf("5A:00:00:00:00:01"), MatchedPatterns.parse(row.previousAddresses))
        assertEquals(2, row.seenCount)
        // An escalation through the key still alerts
        val following = det(mac = "5A:00:00:00:00:03", deviceKey = "tracker:k1", level = ThreatLevel.HIGH,
            method = DetectionMethod.TRACKER_FOLLOWING, score = 80, at = t0 + 1_800_000)
        assertEquals(UpsertResult.Outcome.ESCALATED, repo.upsertDetectionWithResult(following).outcome)
        assertEquals(listOf("5A:00:00:00:00:02", "5A:00:00:00:00:01"),
            MatchedPatterns.parse(repo.getAllDetectionsSnapshot().single().previousAddresses))
    }

    @Test
    fun `the same address under a new key re-keys the row, another match does not`() {
        val stored = det(mac = "5A:00:00:00:00:01", deviceKey = "tracker:k1")
        // Same address, producer re-keyed the device: the row follows
        val rekeyed = det(mac = "5a:00:00:00:00:01", deviceKey = "tracker:k9")
        assertEquals("tracker:k9", DetectionUpsertPolicy.identityUpdate(stored, rekeyed, matchedByDeviceKey = false)!!.third)
        // Same address, no key: nothing changes
        assertEquals(null, DetectionUpsertPolicy.identityUpdate(stored, det(mac = "5A:00:00:00:00:01"), matchedByDeviceKey = false))
        // Another address matched some other way (UUID, composite key): row keeps key and address
        val other = det(mac = "5A:00:00:00:00:07", deviceKey = "tracker:k9")
        assertEquals(null, DetectionUpsertPolicy.identityUpdate(stored, other, matchedByDeviceKey = false))
    }

    @Test
    fun `deviceKey never merges across device types, protocols or test data`() {
        val stored = det(deviceKey = "beacon:k2", type = DeviceType.BLUETOOTH_BEACON)
        assertTrue(DetectionUpsertPolicy.mayMergeByDeviceKey(det(mac = "02:00:00:00:00:09", deviceKey = "beacon:k2", type = DeviceType.BLUETOOTH_BEACON), stored))
        assertFalse(DetectionUpsertPolicy.mayMergeByDeviceKey(det(deviceKey = "beacon:k2", type = DeviceType.AIRTAG), stored))
        assertFalse(DetectionUpsertPolicy.mayMergeByDeviceKey(det(deviceKey = "beacon:k3", type = DeviceType.BLUETOOTH_BEACON), stored))
        assertFalse(DetectionUpsertPolicy.mayMergeByDeviceKey(
            det(deviceKey = "beacon:k2", type = DeviceType.BLUETOOTH_BEACON).copy(matchedPatterns = "[TEST_MODE]"), stored))
        // Two consumer tracker types are one family
        assertTrue(DetectionUpsertPolicy.mayMergeByDeviceKey(
            det(deviceKey = "t:1", type = DeviceType.APPLE_FIND_MY_DEVICE), det(deviceKey = "t:1", type = DeviceType.AIRTAG)))
    }

    @Test
    fun `db - deviceKey match writes the identity and does not insert`() = runTest {
        val dao = mockk<DetectionDao>(relaxed = true)
        val stored = det(mac = "5A:00:00:00:00:01", deviceKey = "tracker:k1")
        coEvery { dao.getUpsertMatchByMac(any(), false) } returns null
        coEvery { dao.getUpsertCandidatesByDeviceKey("tracker:k1", false) } returns listOf(stored)
        val r = DetectionRepository(dao, noThrottle())
            .upsertDetectionWithResult(det(mac = "5A:00:00:00:00:02", deviceKey = "tracker:k1", at = t0 + 1))
        assertEquals(UpsertResult.Outcome.SEEN_AGAIN, r.outcome)
        coVerify(exactly = 0) { dao.insertDetection(any()) }
        coVerify { dao.updateIdentity(stored.id, "5A:00:00:00:00:02", "[\"5A:00:00:00:00:01\"]", "tracker:k1") }
    }

    // ---------------- Spam isolation ----------------

    @Test
    fun `a spam detection is never merged into another device type's row with the same address`() = runTest {
        val repo = EphemeralDetectionRepository(noThrottle())
        val headphones = det(mac = "02:00:00:00:00:42", type = DeviceType.AIRTAG, method = DetectionMethod.AIRTAG_DETECTED, level = ThreatLevel.LOW, score = 30)
        repo.upsertDetectionWithResult(headphones)
        val spam = det(mac = "02:00:00:00:00:42", type = DeviceType.FLIPPER_ZERO_SPAM, method = DetectionMethod.FLIPPER_FAST_PAIR_SPAM,
            level = ThreatLevel.HIGH, score = 75, at = t0 + 1)
        assertEquals(UpsertResult.Outcome.NEW, repo.upsertDetectionWithResult(spam).outcome)
        val rows = repo.getAllDetectionsSnapshot()
        assertEquals(2, rows.size)
        assertEquals(ThreatLevel.LOW, rows.single { it.id == headphones.id }.threatLevel)

        // The DB path skips the newest row of another type and finds the spam row behind it
        val dao = mockk<DetectionDao>(relaxed = true)
        val spamRow = spam.copy(id = "spam-row")
        coEvery { dao.getUpsertMatchByMac("02:00:00:00:00:42", false) } returns headphones
        coEvery { dao.getUpsertMatchesByMac("02:00:00:00:00:42", false) } returns listOf(headphones, spamRow)
        val r = DetectionRepository(dao, noThrottle()).upsertDetectionWithResult(spam.copy(id = "new", lastSeenTimestamp = t0 + 2))
        assertEquals("spam-row", r.detection.id)
    }

    // ---------------- Insert race ----------------

    @Test
    fun `two sightings of one device stored at the same moment make one row`() = runTest {
        val rows = mutableListOf<Detection>()
        val dao = mockk<DetectionDao>(relaxed = true)
        coEvery { dao.getUpsertMatchByMac(any(), any()) } coAnswers {
            yield()
            rows.lastOrNull { it.macAddress == firstArg<String>() }
        }
        coEvery { dao.insertDetection(any()) } coAnswers {
            yield()
            rows += firstArg<Detection>()
        }
        val repo = DetectionRepository(dao, noThrottle())
        val outcomes = listOf(det(id = "a"), det(id = "b", at = t0 + 1))
            .map { async { repo.upsertDetectionWithResult(it).outcome } }.awaitAll()
        assertEquals(1, rows.size)
        assertEquals(listOf(UpsertResult.Outcome.NEW, UpsertResult.Outcome.SEEN_AGAIN), outcomes)
    }

    // ---------------- Matched patterns ----------------

    @Test
    fun `signal verdicts replace each other and place counts are one line`() {
        val stored = MatchedPatterns.toJson(listOf("Tracker", "Weak/variable signal suggests passing traffic", "Detected at 2 distinct locations"))
        val incoming = MatchedPatterns.toJson(listOf(
            "Signal stays strong (average -50 dBm over 12 readings) - may be in your possession",
            "Detected at 4 distinct locations",
            "FOLLOWING: Detected at 4 distinct locations",
            "PROXIMITY: Signal has stayed strong over 12 readings - the tracker may be on your person or in your bag"
        ))
        val merged = MatchedPatterns.parse(MatchedPatterns.merge(stored, incoming))
        assertEquals(
            listOf(
                "Tracker",
                "Signal stays strong (average -50 dBm over 12 readings) - may be in your possession",
                "PROXIMITY: Signal has stayed strong over 12 readings - the tracker may be on your person or in your bag",
                "FOLLOWING: Detected at 4 distinct locations"
            ),
            merged
        )
        assertFalse(merged.any { it.startsWith("Weak/variable") })
    }

    @Test
    fun `comma text from subsystem monitors is stored as a JSON array, test data is left alone`() {
        assertEquals("[\"Cell changed while stationary\",\"New cell tower (trust: 30%)\"]",
            MatchedPatterns.normalise("Cell changed while stationary, New cell tower (trust: 30%)"))
        assertEquals("[\"a\"]", MatchedPatterns.normalise("[\"a\"]"))
        assertEquals("[TEST_MODE,EVIL_TWIN]", MatchedPatterns.normalise("[TEST_MODE,EVIL_TWIN]"))
        assertNull(MatchedPatterns.normalise(null))
        val inserted = DetectionUpsertPolicy.prepareNew(det().copy(matchedPatterns = "a, b"))
        assertEquals("[\"a\",\"b\"]", inserted.matchedPatterns)
        assertNotEquals("a, b", inserted.matchedPatterns)
    }

    // ---------------- second row of a device that was linked later ----------------

    @Test
    fun `ephemeral - a row stored before its address was linked is folded into the device's row`() = runTest {
        val repo = EphemeralDetectionRepository(noThrottle())
        val first = det(mac = "5A:00:00:00:00:01", deviceKey = "tracker:k1")
        repo.upsertDetectionWithResult(first)
        repo.upsertDetectionWithResult(det(mac = "5A:00:00:00:00:02", deviceKey = "tracker:k2", at = t0 + 100_000))
        assertEquals(2, repo.getAllDetectionsSnapshot().size)
        // The producer links the two: same address, the earlier device's key
        val r = repo.upsertDetectionWithResult(det(mac = "5A:00:00:00:00:02", deviceKey = "tracker:k1", at = t0 + 400_000))
        assertEquals(UpsertResult.Outcome.SEEN_AGAIN, r.outcome)
        val row = repo.getAllDetectionsSnapshot().single()
        assertEquals(first.id, row.id)
        assertEquals("5A:00:00:00:00:02", row.macAddress)
        assertEquals(listOf("5A:00:00:00:00:01"), MatchedPatterns.parse(row.previousAddresses))
        assertEquals(3, row.seenCount)
    }

    @Test
    fun `db - folding deletes the second row and moves its sightings and address`() = runTest {
        val dao = mockk<DetectionDao>(relaxed = true)
        val first = det(mac = "5A:00:00:00:00:01", deviceKey = "tracker:k1")
        val twin = det(mac = "5A:00:00:00:00:02", deviceKey = "tracker:k2", at = t0 + 100_000).copy(seenCount = 7)
        coEvery { dao.getUpsertMatchByMac(any(), false) } returns twin
        coEvery { dao.getUpsertCandidatesByDeviceKey("tracker:k1", false) } returns listOf(first)
        val r = DetectionRepository(dao, noThrottle())
            .upsertDetectionWithResult(det(mac = "5A:00:00:00:00:02", deviceKey = "tracker:k1", at = t0 + 400_000))
        assertEquals(first.id, r.detection.id)
        coVerify { dao.addSeenCount(first.id, 7) }
        coVerify { dao.deleteDetection(twin) }
        coVerify { dao.updateIdentity(first.id, "5A:00:00:00:00:02", "[\"5A:00:00:00:00:01\"]", "tracker:k1") }
    }

    @Test
    fun `a second row is kept when folding it would lose something`() {
        val earlier = det(mac = "5A:00:00:00:00:01", deviceKey = "tracker:k1")
        val twin = det(mac = "5A:00:00:00:00:02", deviceKey = "tracker:k2", at = t0 + 100_000)
        val now = det(mac = "5A:00:00:00:00:02", deviceKey = "tracker:k1", at = t0 + 400_000)
        fun fold(t: Detection, e: Detection = earlier) = DetectionUpsertPolicy.earlierRowOfSameDevice(now, t, listOf(t, e))
        assertEquals(earlier.id, fold(twin)?.id)
        assertEquals("note", null, fold(twin.copy(userNote = "seen at the gate")))
        assertEquals("verdict", null, fold(twin.copy(fpCategory = "USER_REVIEWED")))
        assertEquals("confirmed", null, fold(twin.copy(confirmedThreat = true)))
        assertEquals("higher level", null, fold(twin.copy(threatLevel = ThreatLevel.HIGH)))
        assertEquals("present at the same time", null, fold(twin, earlier.copy(lastSeenTimestamp = t0 + 200_000)))
        assertEquals("already the same key", null, fold(twin.copy(deviceKey = "tracker:k1")))
    }
}
