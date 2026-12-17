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
