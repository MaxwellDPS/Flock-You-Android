package com.flockyou.service

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.service.WifiAnomalyStorePolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which stored row a WiFi anomaly belongs to, and whether it alerts ([WifiAnomalyStorePolicy]). */
class WifiAnomalyStorePolicyTest {

    private val t0 = 1_800_000_000_000L
    private val mac = "A0:11:22:33:44:80"

    private fun row(
        method: DetectionMethod,
        macAddress: String? = mac,
        ssid: String? = "Hollis742",
        level: ThreatLevel = ThreatLevel.MEDIUM,
        score: Int = 65,
        at: Long = t0,
        patterns: String? = "factor"
    ) = Detection(
        timestamp = at, lastSeenTimestamp = at,
        protocol = DetectionProtocol.WIFI, detectionMethod = method, deviceType = DeviceType.ROGUE_AP,
        macAddress = macAddress, ssid = ssid, rssi = -60, signalStrength = rssiToSignalStrength(-60),
        threatLevel = level, threatScore = score, matchedPatterns = patterns
    )

    @Test
    fun `anomaly finds its own row next to a signature row of the same access point`() {
        // "Latest row for the BSSID" used to return the signature row, so every repeat inserted again
        val signature = row(DetectionMethod.SSID_PATTERN, at = t0 + 5_000)
        val twin = row(DetectionMethod.WIFI_EVIL_TWIN)
        val following = row(DetectionMethod.WIFI_FOLLOWING, at = t0 + 9_000)
        val incoming = row(DetectionMethod.WIFI_EVIL_TWIN, at = t0 + 60_000)
        assertSame(twin, WifiAnomalyStorePolicy.matchingRow(listOf(signature, following, twin), incoming, false))
        assertNull(WifiAnomalyStorePolicy.matchingRow(listOf(signature, following), incoming, false))
    }

    /** A row first stored a week ago and scored as a likely false positive at its old level. */
    private fun oldRow(method: DetectionMethod, level: ThreatLevel = ThreatLevel.MEDIUM) = row(method, level = level).copy(
        levelAssessedAt = t0, fpScore = 0.7f, fpCategory = "WEAK_SIGNAL", fpReason = "weak", analyzedAt = t0
    )
    private val weekLater = t0 + 7 * 86_400_000L

    @Test
    fun `a raised row counts as assessed now and loses the analysis of its old level`() {
        val incoming = row(DetectionMethod.WIFI_EVIL_TWIN, level = ThreatLevel.HIGH, score = 80, at = weekLater)
        val sound = incoming.copy(detectionMethod = DetectionMethod.ULTRASONIC_CROSS_DEVICE)
        val camera = incoming.copy(deviceType = DeviceType.HIDDEN_CAMERA)
        for (raised in listOf(
            WifiAnomalyStorePolicy.escalated(oldRow(DetectionMethod.WIFI_EVIL_TWIN), incoming),
            WifiAnomalyStorePolicy.withCameraEvidence(oldRow(DetectionMethod.SSID_PATTERN), camera, listOf("f")),
            raisedRfAnomalyRow(oldRow(DetectionMethod.RF_JAMMER), incoming),
            UltrasonicRecurrencePolicy.escalated(oldRow(DetectionMethod.ULTRASONIC_UNKNOWN), sound)
        )) {
            assertEquals(ThreatLevel.HIGH, raised.threatLevel)
            assertEquals("in Needs attention", weekLater, raised.levelAssessedAt)
            assertNull(raised.fpScore)
            assertNull(raised.analyzedAt)
        }
        // The user's own verdict stays
        val marked = oldRow(DetectionMethod.WIFI_EVIL_TWIN).copy(fpCategory = "USER_MARKED_FP", fpScore = 0.9f)
        assertEquals("USER_MARKED_FP", WifiAnomalyStorePolicy.escalated(marked, incoming).fpCategory)
    }

    @Test
    fun `the same attack back a week later counts as assessed now, a weaker report does not`() {
        val stored = oldRow(DetectionMethod.WIFI_EVIL_TWIN, ThreatLevel.HIGH)
        val again = row(DetectionMethod.WIFI_EVIL_TWIN, level = ThreatLevel.HIGH, at = weekLater)
        assertEquals(weekLater, WifiAnomalyResighting.merge(stored, again).levelAssessedAt)
        assertEquals(t0, WifiAnomalyResighting.merge(stored, again.copy(threatLevel = ThreatLevel.MEDIUM)).levelAssessedAt)
    }

    @Test
    fun `BSSID comparison ignores case and the latest matching row wins`() {
        val older = row(DetectionMethod.WIFI_EVIL_TWIN, macAddress = mac.lowercase())
        val newer = row(DetectionMethod.WIFI_EVIL_TWIN, at = t0 + 1_000)
        val incoming = row(DetectionMethod.WIFI_EVIL_TWIN, at = t0 + 60_000)
        assertSame(older, WifiAnomalyStorePolicy.matchingRow(listOf(older), incoming, false))
        assertSame(newer, WifiAnomalyStorePolicy.matchingRow(listOf(older, newer), incoming, false))
    }

    @Test
    fun `anomaly without a BSSID matches by network name, and only rows without a BSSID`() {
        val drops = row(DetectionMethod.WIFI_FORCED_DISCONNECT, macAddress = null)
        val otherName = row(DetectionMethod.WIFI_FORCED_DISCONNECT, macAddress = null, ssid = "Elsewhere")
        val withMac = row(DetectionMethod.WIFI_FORCED_DISCONNECT)
        val incoming = row(DetectionMethod.WIFI_FORCED_DISCONNECT, macAddress = null, at = t0 + 60_000)
        assertSame(drops, WifiAnomalyStorePolicy.matchingRow(listOf(otherName, withMac, drops), incoming, false))
        assertNull(WifiAnomalyStorePolicy.matchingRow(listOf(otherName, withMac), incoming, false))
    }

    @Test
    fun `anomaly with neither BSSID nor name finds the earlier row that has neither`() {
        // Disconnect storm without location permission: no address, no name
        val stored = row(DetectionMethod.WIFI_FORCED_DISCONNECT, macAddress = null, ssid = null)
        val named = row(DetectionMethod.WIFI_FORCED_DISCONNECT, macAddress = null)
        val incoming = row(DetectionMethod.WIFI_FORCED_DISCONNECT, macAddress = null, ssid = null, at = t0 + 60_000)
        assertSame(stored, WifiAnomalyStorePolicy.matchingRow(listOf(named, stored), incoming, false))
        assertNull(WifiAnomalyStorePolicy.matchingRow(listOf(named), incoming, false))
    }

    @Test
    fun `anomaly types that share a stored method get rows of their own`() {
        io.mockk.mockkStatic(android.util.Log::class)
        io.mockk.every { android.util.Log.d(any(), any()) } returns 0
        io.mockk.every { android.util.Log.i(any(), any()) } returns 0
        io.mockk.every { android.util.Log.w(any(), any<String>()) } returns 0
        io.mockk.every { android.util.Log.e(any(), any()) } returns 0
        io.mockk.every { android.util.Log.e(any(), any(), any()) } returns 0
        try {
            sharedMethodTypes()
        } finally {
            io.mockk.unmockkStatic(android.util.Log::class)
        }
    }

    private fun sharedMethodTypes() {
        val context = io.mockk.mockk<android.content.Context>(relaxed = true)
        io.mockk.every { context.applicationContext } returns context
        io.mockk.every { context.getSystemService(android.content.Context.WIFI_SERVICE) } returns
            io.mockk.mockk<android.net.wifi.WifiManager>(relaxed = true)
        val monitor = RogueWifiMonitor(context)
        fun anomaly(type: RogueWifiMonitor.WifiAnomalyType, at: Long) = RogueWifiMonitor.WifiAnomaly(
            type = type, severity = ThreatLevel.MEDIUM, confidence = RogueWifiMonitor.AnomalyConfidence.MEDIUM,
            description = "d", technicalDetails = "t", ssid = "Hollis742", bssid = mac, rssi = -60,
            latitude = null, longitude = null, contributingFactors = listOf("f"), timestamp = at
        )
        for ((first, second) in listOf(
            RogueWifiMonitor.WifiAnomalyType.FORCED_DISCONNECTS to RogueWifiMonitor.WifiAnomalyType.FORCED_RECONNECT,
            RogueWifiMonitor.WifiAnomalyType.SUSPICIOUS_OPEN_NETWORK to RogueWifiMonitor.WifiAnomalyType.ACCESS_POINT_CHANGE
        )) {
            val stored = monitor.anomalyToDetection(anomaly(first, t0))
            val incoming = monitor.anomalyToDetection(anomaly(second, t0 + 60_000))
            assertEquals(stored.detectionMethod, incoming.detectionMethod)
            assertNull(WifiAnomalyStorePolicy.matchingRow(listOf(stored), incoming, false))
            assertNull(WifiAnomalyStorePolicy.matchingRow(listOf(stored), incoming, true))
            // The same type still finds its row
            val again = monitor.anomalyToDetection(anomaly(first, t0 + 60_000))
            assertSame(stored, WifiAnomalyStorePolicy.matchingRow(listOf(stored), again, false))
        }
    }

    @Test
    fun `camera evidence from the information elements joins the signature row of the access point`() {
        val signature = row(DetectionMethod.SSID_PATTERN, level = ThreatLevel.LOW, score = 35)
            .copy(deviceType = DeviceType.HIDDEN_CAMERA, deviceName = "Camera", matchedPatterns = "[\"Hidden camera SSID\"]")
        val otherAp = signature.copy(id = "other", macAddress = "C4:55:66:77:88:10")
        val unrelated = row(DetectionMethod.SSID_PATTERN)
        val ie = row(DetectionMethod.WIFI_HIDDEN_CAMERA, level = ThreatLevel.MEDIUM, score = 60, at = t0 + 60_000)
            .copy(deviceType = DeviceType.HIDDEN_CAMERA, deviceName = "Hidden Camera")

        assertNull(WifiAnomalyStorePolicy.matchingRow(listOf(signature, otherAp, unrelated), ie, false))
        assertSame(signature, WifiAnomalyStorePolicy.signatureCameraRow(listOf(signature, otherAp, unrelated), ie))
        // Not for other finding types
        assertNull(WifiAnomalyStorePolicy.signatureCameraRow(listOf(signature), ie.copy(deviceType = DeviceType.ROGUE_AP)))

        val merged = WifiAnomalyStorePolicy.withCameraEvidence(signature, ie, listOf("Identifies itself as a camera"))
        assertEquals(signature.id, merged.id)
        assertEquals(DetectionMethod.SSID_PATTERN, merged.detectionMethod)
        assertEquals("Camera", merged.deviceName)
        assertEquals(ThreatLevel.MEDIUM, merged.threatLevel)
        assertEquals(60, merged.threatScore)
        assertEquals("[\"Hidden camera SSID\",\"Identifies itself as a camera\"]", merged.matchedPatterns)
        // Reported again: nothing repeated, the level does not drop
        val again = WifiAnomalyStorePolicy.withCameraEvidence(merged, ie.copy(threatLevel = ThreatLevel.LOW), listOf("Identifies itself as a camera"))
        assertEquals(merged.matchedPatterns, again.matchedPatterns)
        assertEquals(ThreatLevel.MEDIUM, again.threatLevel)
    }

    @Test
    fun `replayed capture rows and live rows never merge`() {
        val replayed = row(DetectionMethod.WIFI_EVIL_TWIN, patterns = "[TEST_MODE] factor")
        val live = row(DetectionMethod.WIFI_EVIL_TWIN, at = t0 + 60_000)
        assertNull(WifiAnomalyStorePolicy.matchingRow(listOf(replayed), live, false))
        assertNull(WifiAnomalyStorePolicy.matchingRow(listOf(live), replayed, false))
    }

    @Test
    fun `joined-network finding older than an hour is a past incident`() {
        val stored = row(DetectionMethod.WIFI_GATEWAY_CHANGE)
        val soon = row(DetectionMethod.WIFI_GATEWAY_CHANGE, at = t0 + 10 * 60_000L)
        val later = row(DetectionMethod.WIFI_GATEWAY_CHANGE, at = t0 + 2 * 60 * 60_000L)
        assertSame(stored, WifiAnomalyStorePolicy.matchingRow(listOf(stored), soon, true))
        assertNull(WifiAnomalyStorePolicy.matchingRow(listOf(stored), later, true))
        // Other anomalies describe an ongoing condition of the same access point
        assertSame(stored, WifiAnomalyStorePolicy.matchingRow(listOf(stored), later, false))
    }

    @Test
    fun `higher level raises the stored row instead of adding a second one`() {
        val stored = row(DetectionMethod.WIFI_EVIL_TWIN, level = ThreatLevel.LOW, score = 35)
        val high = row(DetectionMethod.WIFI_EVIL_TWIN, level = ThreatLevel.HIGH, score = 85, at = t0 + 60_000)
        assertEquals(Action.INSERT, WifiAnomalyStorePolicy.action(null, high))
        assertEquals(Action.ESCALATE, WifiAnomalyStorePolicy.action(stored, high))
        assertEquals(Action.RESIGHT, WifiAnomalyStorePolicy.action(high, stored))
        assertEquals(Action.RESIGHT, WifiAnomalyStorePolicy.action(stored, stored.copy(timestamp = t0 + 1)))

        val raised = WifiAnomalyStorePolicy.escalated(stored, high)
        assertEquals(stored.id, raised.id)
        assertEquals(stored.timestamp, raised.timestamp)
        assertEquals(ThreatLevel.HIGH, raised.threatLevel)
        assertEquals(85, raised.threatScore)
        assertEquals(stored.seenCount + 1, raised.seenCount)
        assertEquals(high.timestamp, raised.lastSeenTimestamp)
    }

    @Test
    fun `ThreatLevel is compared by severity, not declaration order`() {
        // CRITICAL is declared first: ordinal comparison would call MEDIUM -> CRITICAL a re-sighting
        val stored = row(DetectionMethod.WIFI_EVIL_TWIN, level = ThreatLevel.MEDIUM)
        val critical = row(DetectionMethod.WIFI_EVIL_TWIN, level = ThreatLevel.CRITICAL)
        assertEquals(Action.ESCALATE, WifiAnomalyStorePolicy.action(stored, critical))
    }

    @Test
    fun `HIGH and CRITICAL alert, lower levels are stored quietly`() {
        assertTrue(WifiAnomalyStorePolicy.shouldAlert(ThreatLevel.HIGH, null, isTestData = false, ownTracked = false))
        assertTrue(WifiAnomalyStorePolicy.shouldAlert(ThreatLevel.CRITICAL, 0.2f, isTestData = false, ownTracked = false))
        assertFalse(WifiAnomalyStorePolicy.shouldAlert(ThreatLevel.MEDIUM, null, isTestData = false, ownTracked = false))
        assertFalse(WifiAnomalyStorePolicy.shouldAlert(ThreatLevel.LOW, null, isTestData = false, ownTracked = false))
    }

    @Test
    fun `replayed captures, own devices and likely false positives do not alert`() {
        assertFalse(WifiAnomalyStorePolicy.shouldAlert(ThreatLevel.HIGH, null, isTestData = true, ownTracked = false))
        assertFalse(WifiAnomalyStorePolicy.shouldAlert(ThreatLevel.HIGH, null, isTestData = false, ownTracked = true))
        assertFalse(WifiAnomalyStorePolicy.shouldAlert(ThreatLevel.HIGH, 0.9f, isTestData = false, ownTracked = false))
    }
}
