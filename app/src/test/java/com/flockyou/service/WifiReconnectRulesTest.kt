package com.flockyou.service

import com.flockyou.service.RogueWifiMonitor.AnomalyConfidence
import com.flockyou.service.WifiReconnectRules.Drop
import com.flockyou.service.WifiReconnectRules.Evidence
import com.flockyou.service.WifiReconnectRules.Reconnect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rating of a link drop followed by a reconnection to the same name ([WifiReconnectRules]). Addresses are made up. */
class WifiReconnectRulesTest {

    private val t0 = 1_800_000_000_000L
    private val hour = 60 * 60_000L
    private val home = "A0:11:22:33:44:80"
    private val sameVendor = "A0:11:22:AB:CD:10"
    private val otherVendor = "C4:55:66:77:88:10"

    private fun drop(rssi: Int? = -55, security: WifiSecurity = WifiSecurity.WPA_PSK) =
        Drop(t0, rssi, home, "Hollis742", security)

    private fun back(bssid: String, security: WifiSecurity = WifiSecurity.WPA_PSK, afterMs: Long = 8_000, ssid: String = "Hollis742") =
        Reconnect(t0 + afterMs, bssid, ssid, security, -40)

    /** The monitor has watched this place for hours and the new access point was never there. */
    private val newHere = Evidence(oldApKnownForMs = 5 * hour, newApKnownForMs = null)

    @Test
    fun `back on the same access point with the same security is nothing`() {
        assertNull(WifiReconnectRules.verdict(drop(), back(home), newHere))
        assertNull(WifiReconnectRules.verdict(drop(), back(home.lowercase()), newHere))
    }

    @Test
    fun `another name, a late reconnection and another radio of the same router are nothing`() {
        assertNull(WifiReconnectRules.verdict(drop(), back(otherVendor, ssid = "Cafe"), newHere))
        assertNull(WifiReconnectRules.verdict(drop(), back(otherVendor, afterMs = WifiReconnectRules.WINDOW_MS + 1), newHere))
        assertNull(WifiReconnectRules.verdict(drop(), back(otherVendor, afterMs = -1), newHere))
        assertNull(WifiReconnectRules.verdict(drop(), back(sameVendor), newHere.copy(sameRadio = true)))
        assertNull(WifiReconnectRules.verdict(Drop(t0, -55, home, null), back(otherVendor), newHere))
    }

    @Test
    fun `roam at weak signal to a long-known access point of the network is not reported`() {
        val mesh = Evidence(oldApKnownForMs = 5 * hour, newApKnownForMs = 5 * hour, newApJoinedBefore = true)
        assertNull(WifiReconnectRules.verdict(drop(rssi = -82), back(sameVendor), mesh))
        // At good signal it is still below the reporting floor: band steering kicks clients too
        assertNull(WifiReconnectRules.verdict(drop(rssi = -50), back(sameVendor), mesh))
    }

    @Test
    fun `new access point of another vendor after a drop at good signal is MEDIUM`() {
        val v = WifiReconnectRules.verdict(drop(), back(otherVendor), newHere)!!
        assertEquals(25 + 10 + 15, v.points)
        assertEquals(AnomalyConfidence.MEDIUM, v.confidence)
        assertTrue(v.changedAccessPoint && v.newApRecent)
        assertFalse(v.weakerSecurity)
        assertTrue(v.factors.any { it.contains("no deauthentication frame was observed") })
        assertEquals("WiFi dropped and reconnected to an access point that is new for this network", WifiReconnectRules.description(v))
    }

    @Test
    fun `new here needs the monitor to have watched long enough and no earlier connection`() {
        val justStarted = Evidence(oldApKnownForMs = 60_000, newApKnownForMs = null)
        assertFalse(WifiReconnectRules.verdict(drop(), back(otherVendor), justStarted)!!.newApRecent)
        val joined = newHere.copy(newApJoinedBefore = true)
        val v = WifiReconnectRules.verdict(drop(), back(otherVendor), joined)!!
        assertFalse(v.newApRecent)
        assertEquals(AnomalyConfidence.LOW, v.confidence)
        assertTrue(v.factors.any { it.contains("connected to the new access point before") })
    }

    @Test
    fun `rejoining the same name open on a new access point is HIGH, not CRITICAL without independent evidence`() {
        val v = WifiReconnectRules.verdict(drop(), back(otherVendor, WifiSecurity.OPEN), newHere)!!
        assertEquals(50 + 25 + 10 + 15, v.points)
        assertTrue(v.points >= WifiReconnectRules.CRITICAL_POINTS)
        assertEquals(AnomalyConfidence.HIGH, v.confidence)
        assertTrue(v.nowInsecure)
        assertTrue(v.threatScore in 70..89)
    }

    @Test
    fun `captured deauth frames or an evil twin report make it CRITICAL`() {
        val frames = WifiReconnectRules.verdict(drop(), back(otherVendor, WifiSecurity.OPEN), newHere.copy(deauthFramesSeen = true))!!
        assertEquals(AnomalyConfidence.CRITICAL, frames.confidence)
        assertTrue(frames.threatScore >= 90)
        assertFalse(frames.factors.any { it.contains("no deauthentication frame was observed") })

        val twin = WifiReconnectRules.verdict(drop(), back(otherVendor), newHere.copy(evilTwinSeen = true, dropsInWindow = 3))!!
        assertEquals(25 + 10 + 15 + 25 + 10, twin.points)
        assertEquals(AnomalyConfidence.HIGH, twin.confidence)
    }

    @Test
    fun `weaker security on the same access point is reported LOW`() {
        val v = WifiReconnectRules.verdict(drop(rssi = -85, security = WifiSecurity.WPA3_SAE), back(home), newHere)!!
        assertFalse(v.changedAccessPoint)
        assertTrue(v.weakerSecurity)
        assertEquals(20, v.points)
        assertEquals(AnomalyConfidence.LOW, v.confidence)
        assertEquals("WiFi dropped and reconnected with weaker security", WifiReconnectRules.description(v))
    }

    @Test
    fun `unknown security is never called weaker`() {
        val v = WifiReconnectRules.verdict(drop(security = WifiSecurity.UNKNOWN), back(otherVendor, WifiSecurity.OPEN), newHere)!!
        assertFalse(v.weakerSecurity)
        assertFalse(v.nowInsecure)
        assertNull(WifiReconnectRules.verdict(drop(), back(home, WifiSecurity.UNKNOWN), newHere))
    }

    @Test
    fun `hardware profile difference adds to the rating`() {
        val same = WifiReconnectRules.verdict(drop(rssi = -85), back(sameVendor), newHere)!!
        val differs = WifiReconnectRules.verdict(
            drop(rssi = -85), back(sameVendor), newHere.copy(hardwareDifferences = listOf("WPS manufacturer differs (A / B)"))
        )!!
        assertEquals(same.points + 10, differs.points)
        assertTrue(differs.factors.any { it.contains("WPS manufacturer differs") })
    }

    @Test
    fun `storm rule rates drops with captured deauth frames HIGH and says so`() {
        val drops = (0 until 3).map { WifiDisconnectRules.Disconnect(t0 - it * 10_000L, -85, home, "Hollis742") }
        val inferred = WifiDisconnectRules.verdict(drops, t0, evilTwinSeen = false)!!
        assertEquals(AnomalyConfidence.LOW, inferred.confidence)
        val frames = WifiDisconnectRules.verdict(drops, t0, evilTwinSeen = false, deauthFramesSeen = true)!!
        assertEquals(AnomalyConfidence.HIGH, frames.confidence)
        assertTrue(WifiDisconnectRules.technicalDetails(frames).contains("counted deauthentication frames"))
        assertFalse(WifiDisconnectRules.technicalDetails(frames).contains("cannot see deauthentication frames"))
        assertTrue(WifiDisconnectRules.technicalDetails(inferred).contains("cannot see deauthentication frames"))
    }
}
