package com.flockyou.data.repository

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the in-memory store drops when it is full, and what must never be merged. Invented data. */
class EphemeralEvictionPolicyTest {

    private fun detection(
        id: String,
        lastSeen: Long,
        level: ThreatLevel = ThreatLevel.LOW,
        note: String? = null,
        confirmed: Boolean = false,
        mac: String? = "02:00:00:00:00:01",
        ssid: String? = null
    ) = Detection(
        id = id,
        timestamp = 1_000L,
        protocol = DetectionProtocol.WIFI,
        detectionMethod = DetectionMethod.SSID_PATTERN,
        deviceType = DeviceType.FLOCK_SAFETY_CAMERA,
        macAddress = mac,
        ssid = ssid,
        rssi = -70,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = level,
        lastSeenTimestamp = lastSeen,
        userNote = note,
        confirmedThreat = confirmed
    )

    @Test
    fun `a list inside the cap is untouched`() {
        val list = (1..10).map { detection("d$it", it.toLong()) }
        val result = EphemeralEvictionPolicy.trim(list, max = 10, batch = 3)
        assertSame(list, result.kept)
        assertEquals(0, result.evicted)
    }

    @Test
    fun `the rows not seen for the longest time go, not the ones inserted first`() {
        // Newest inserted first. d1 was inserted first but is still being seen.
        val list = listOf(
            detection("d5", lastSeen = 50),
            detection("d4", lastSeen = 40),
            detection("d3", lastSeen = 30),
            detection("d2", lastSeen = 20),
            detection("d1", lastSeen = 99)
        )
        val result = EphemeralEvictionPolicy.trim(list, max = 4, batch = 2)
        assertEquals(2, result.evicted)
        assertEquals(listOf("d5", "d4", "d1"), result.kept.map { it.id })
    }

    @Test
    fun `serious, confirmed and annotated rows go last`() {
        val list = listOf(
            detection("new", lastSeen = 90),
            detection("high", lastSeen = 1, level = ThreatLevel.HIGH),
            detection("critical", lastSeen = 2, level = ThreatLevel.CRITICAL),
            detection("confirmed", lastSeen = 3, confirmed = true),
            detection("noted", lastSeen = 4, note = "seen at the corner"),
            detection("old-low", lastSeen = 5),
            detection("old-medium", lastSeen = 6, level = ThreatLevel.MEDIUM)
        )
        val result = EphemeralEvictionPolicy.trim(list, max = 6, batch = 2)
        assertEquals(listOf("new", "high", "critical", "confirmed", "noted"), result.kept.map { it.id })

        // Only protected rows left: the least recently seen of them goes
        val onlyProtected = list.filter { it.id in setOf("high", "critical", "confirmed", "noted") }
        val second = EphemeralEvictionPolicy.trim(onlyProtected, max = 3, batch = 1)
        assertEquals(listOf("critical", "confirmed", "noted"), second.kept.map { it.id })
    }

    @Test
    fun `a full store is trimmed by a batch, so the next inserts do not trim again`() {
        val list = (1..101).map { detection("d$it", it.toLong()) }
        val result = EphemeralEvictionPolicy.trim(list, max = 100, batch = 10)
        assertEquals(10, result.evicted)
        assertEquals(91, result.kept.size)
        assertEquals(0, EphemeralEvictionPolicy.trim(result.kept + detection("x", 500), max = 100, batch = 10).evicted)
    }

    // ---- merge rules (DetectionUpsertPolicy) ----

    @Test
    fun `two devices with different addresses are never merged by the fuzzy fallback`() {
        val a = detection("a", 10, mac = "02:00:00:00:00:01")
        val b = detection("b", 20, mac = "02:00:00:00:00:02")
        assertTrue(DetectionUpsertPolicy.haveDifferentAddresses(a, b))
        assertFalse(DetectionUpsertPolicy.canFuzzyMerge(a, b))
    }

    @Test
    fun `the fuzzy fallback still applies when an address is missing or the same`() {
        val a = detection("a", 10, mac = "02:00:00:00:00:01")
        assertTrue(DetectionUpsertPolicy.canFuzzyMerge(a, detection("b", 20, mac = null)))
        assertTrue(DetectionUpsertPolicy.canFuzzyMerge(a, detection("c", 20, mac = "")))
        assertTrue(DetectionUpsertPolicy.canFuzzyMerge(a, detection("d", 20, mac = "02:00:00:00:00:01".lowercase())))
    }

    @Test
    fun `a hidden network's empty name is not an identity`() {
        assertEquals(null, DetectionUpsertPolicy.ssidIdentity(detection("a", 10, ssid = "")))
        assertEquals(null, DetectionUpsertPolicy.ssidIdentity(detection("a", 10, ssid = "  ")))
        assertEquals(null, DetectionUpsertPolicy.ssidIdentity(detection("a", 10, ssid = null)))
        assertEquals("Example-Net", DetectionUpsertPolicy.ssidIdentity(detection("a", 10, ssid = "Example-Net")))
    }
}
