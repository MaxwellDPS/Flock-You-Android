package com.flockyou.service

import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.RogueWifiMonitor.AnomalyConfidence
import com.flockyou.service.WifiDisconnectRules.Disconnect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rating of repeated drops of the phone's own WiFi link ([WifiDisconnectRules]). */
class WifiDisconnectRulesTest {

    private val now = 1_800_000_000_000L

    private fun drops(count: Int, rssi: Int?, spacingMs: Long = 5_000L) = (0 until count).map {
        Disconnect(timestamp = now - it * spacingMs, rssi = rssi, bssid = "A0:11:22:33:44:80", ssid = "Hollis742")
    }

    @Test
    fun `one or two drops are a roam or a router restart`() {
        assertNull(WifiDisconnectRules.verdict(drops(1, -50), now, evilTwinSeen = true))
        assertNull(WifiDisconnectRules.verdict(drops(2, -50), now, evilTwinSeen = true))
    }

    @Test
    fun `three drops at good signal are MEDIUM`() {
        val verdict = WifiDisconnectRules.verdict(drops(3, -60), now, evilTwinSeen = false)!!
        assertEquals(AnomalyConfidence.MEDIUM, verdict.confidence)
        assertEquals(55, verdict.threatScore)
        assertEquals(3, verdict.count)
        assertEquals(3, verdict.atGoodSignal)
    }

    @Test
    fun `three drops at good signal with an evil twin of the network are HIGH`() {
        val verdict = WifiDisconnectRules.verdict(drops(3, -60), now, evilTwinSeen = true)!!
        assertEquals(AnomalyConfidence.HIGH, verdict.confidence)
        assertEquals(75, verdict.threatScore)
        assertTrue(WifiDisconnectRules.description(verdict).contains("copy of this network"))
    }

    @Test
    fun `an evil twin backs a finding only from MEDIUM up, other reports at any level`() {
        fun report(type: RogueWifiMonitor.WifiAnomalyType, level: ThreatLevel, confidence: AnomalyConfidence) =
            RogueWifiMonitor.WifiAnomaly(
                type = type, severity = level, confidence = confidence, description = "d", technicalDetails = "t",
                ssid = "Hollis742", bssid = null, rssi = null, latitude = null, longitude = null
            )
        val twin = RogueWifiMonitor.WifiAnomalyType.EVIL_TWIN
        assertFalse(WifiDisconnectRules.corroborates(report(twin, ThreatLevel.LOW, AnomalyConfidence.LOW)))
        assertTrue(WifiDisconnectRules.corroborates(report(twin, ThreatLevel.MEDIUM, AnomalyConfidence.MEDIUM)))
        assertTrue(WifiDisconnectRules.corroborates(report(twin, ThreatLevel.HIGH, AnomalyConfidence.HIGH)))
        val frames = RogueWifiMonitor.WifiAnomalyType.DEAUTH_ATTACK
        assertTrue(WifiDisconnectRules.corroborates(report(frames, ThreatLevel.LOW, AnomalyConfidence.LOW)))
    }

    @Test
    fun `three drops at weak signal are LOW, also next to an evil twin`() {
        for (twin in listOf(false, true)) {
            val verdict = WifiDisconnectRules.verdict(drops(3, -85), now, evilTwinSeen = twin)!!
            assertEquals(AnomalyConfidence.LOW, verdict.confidence)
            assertEquals(35, verdict.threatScore)
            assertEquals(0, verdict.atGoodSignal)
        }
    }

    @Test
    fun `unknown signal is not good signal`() {
        val verdict = WifiDisconnectRules.verdict(drops(4, null), now, evilTwinSeen = false)!!
        assertEquals(AnomalyConfidence.LOW, verdict.confidence)
        assertEquals(0, verdict.atGoodSignal)
    }

    @Test
    fun `five drops in a minute are MEDIUM whatever the signal`() {
        // The threshold of the rule this replaces: it must not report less than before
        val verdict = WifiDisconnectRules.verdict(drops(5, -88), now, evilTwinSeen = false)!!
        assertEquals(AnomalyConfidence.MEDIUM, verdict.confidence)
    }

    @Test
    fun `drops older than the window do not count`() {
        val old = drops(5, -50).map { it.copy(timestamp = it.timestamp - 2 * WifiDisconnectRules.WINDOW_MS) }
        assertNull(WifiDisconnectRules.verdict(old, now, evilTwinSeen = true))
        val mixed = old + drops(3, -50)
        assertEquals(3, WifiDisconnectRules.verdict(mixed, now, evilTwinSeen = false)!!.count)
    }

    @Test
    fun `wording never claims a frame was seen`() {
        for (twin in listOf(false, true)) for (rssi in listOf(-50, -90)) {
            val verdict = WifiDisconnectRules.verdict(drops(5, rssi), now, evilTwinSeen = twin)!!
            assertFalse(WifiDisconnectRules.description(verdict).contains("deauth", ignoreCase = true))
            assertTrue(WifiDisconnectRules.technicalDetails(verdict).contains("cannot see deauthentication frames"))
            assertTrue(verdict.factors.any { it.contains("no deauthentication frame was observed") })
        }
    }
}
