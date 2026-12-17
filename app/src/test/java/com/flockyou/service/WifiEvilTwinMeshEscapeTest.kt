package com.flockyou.service

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import com.flockyou.service.RogueWifiMonitor.ApDetails
import com.flockyou.service.RogueWifiMonitor.WifiAnomalyType
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The mesh exemption of the evil-twin check excused any same-SSID set with at most two OUIs,
 * two bands, or three sightings per AP: a dual-band home AP plus one rogue AP was "a mesh".
 * An AP that does not fit the network it joined (other vendor arriving late, or weaker
 * security) must be evaluated; a real mesh must stay quiet. All addresses and names are made up.
 */
class WifiEvilTwinMeshEscapeTest {

    private val ssid = "Marlow58"
    private val wpa2 = "[WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS]"
    private val open = "[ESS]"

    // One dual-band router: same OUI, last octets too far apart to be virtual BSSIDs of one radio
    private val home24 = "A0:11:22:33:44:10"
    private val home5 = "A0:11:22:33:44:40"
    // Another vendor's hardware
    private val rogue = "5C:77:88:01:02:03"

    private val hour = 60 * 60_000L

    private lateinit var monitor: RogueWifiMonitor

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.v(any(), any()) } returns 0
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        val context = mockk<Context>(relaxed = true)
        every { context.applicationContext } returns context
        every { context.getSystemService(Context.WIFI_SERVICE) } returns mockk<WifiManager>(relaxed = true)
        monitor = RogueWifiMonitor(context)
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun history(bssid: String, seenCount: Int, ageMs: Long) {
        val now = System.currentTimeMillis()
        monitor.networkHistory[bssid] = RogueWifiMonitor.NetworkHistory(
            bssid = bssid, ssid = ssid, firstSeen = now - ageMs, lastSeen = now, seenCount = seenCount
        )
    }

    private fun evaluate(vararg aps: ApDetails) {
        monitor.evaluateEvilTwin(ssid, aps.toList(), aps.map { it.bssid })
    }

    private fun evilTwins() = monitor.anomalies.value.filter { it.type == WifiAnomalyType.EVIL_TWIN }

    private fun homeAps() = arrayOf(
        ApDetails(home24, rssi = -72, frequency = 2437, capabilities = wpa2),
        ApDetails(home5, rssi = -75, frequency = 5180, capabilities = wpa2)
    )

    // ==================== The threat is caught ====================

    @Test
    fun `rogue AP of another vendor next to a dual-band home AP is an evil twin, not a mesh`() {
        history(home24, seenCount = 400, ageMs = 30 * 24 * hour)
        history(home5, seenCount = 400, ageMs = 30 * 24 * hour)
        history(rogue, seenCount = 1, ageMs = 30_000L)
        val aps = homeAps() + ApDetails(rogue, rssi = -40, frequency = 2437, capabilities = wpa2)

        // 3 BSSIDs, 2 OUIs, 2 bands: the old heuristics alone call this a mesh
        assertEquals(rogue, monitor.findMeshOutsider(aps.toList())?.bssid)
        assertFalse(monitor.isLikelyMeshNetwork(ssid, aps.toList()))

        evaluate(*aps)
        assertEquals(rogue, evilTwins().single().bssid)
    }

    @Test
    fun `rogue AP that stays for three scans is still evaluated`() {
        // "All APs seen 3+ times" used to be enough to be a mesh
        history(home24, seenCount = 400, ageMs = 30 * 24 * hour)
        history(home5, seenCount = 400, ageMs = 30 * 24 * hour)
        history(rogue, seenCount = 3, ageMs = 2 * 60_000L)
        val aps = homeAps() + ApDetails(rogue, rssi = -40, frequency = 2462, capabilities = wpa2)

        assertFalse(monitor.isLikelyMeshNetwork(ssid, aps.toList()))
        evaluate(*aps)
        assertEquals(rogue, evilTwins().single().bssid)
    }

    @Test
    fun `open AP among protected ones is not a mesh node even when seen from the start`() {
        // Same first-seen time for all three: only the weaker security sets it apart
        history(home24, seenCount = 6, ageMs = 10 * 60_000L)
        history(home5, seenCount = 6, ageMs = 10 * 60_000L)
        history(rogue, seenCount = 6, ageMs = 10 * 60_000L)
        val aps = homeAps() + ApDetails(rogue, rssi = -40, frequency = 2437, capabilities = open)

        assertEquals(rogue, monitor.findMeshOutsider(aps.toList())?.bssid)
        assertFalse(monitor.isLikelyMeshNetwork(ssid, aps.toList()))
    }

    // ==================== A real mesh stays quiet ====================

    @Test
    fun `mixed-vendor multi-AP network seen together from the start is still a mesh`() {
        // Router of one vendor and an extender of another, both there from the first sightings
        history(home24, seenCount = 40, ageMs = 5 * hour)
        history(home5, seenCount = 40, ageMs = 5 * hour)
        history(rogue, seenCount = 40, ageMs = 5 * hour - 60_000L)
        val aps = homeAps() + ApDetails(rogue, rssi = -40, frequency = 2437, capabilities = wpa2)

        assertNull(monitor.findMeshOutsider(aps.toList()))
        assertTrue(monitor.isLikelyMeshNetwork(ssid, aps.toList()))
        evaluate(*aps)
        assertTrue(evilTwins().isEmpty())
    }

    @Test
    fun `mesh node of a vendor already in the network found later at a comparable level is not an outsider`() {
        // Two OUIs of one mesh system; a further node of the second OUI is first seen a day later
        val nodeB = "A4:11:23:00:00:21"
        val nodeC = "A4:11:23:00:09:77"
        history(home24, seenCount = 400, ageMs = 30 * 24 * hour)
        history(home5, seenCount = 400, ageMs = 30 * 24 * hour)
        history(nodeB, seenCount = 300, ageMs = 30 * 24 * hour)
        history(nodeC, seenCount = 1, ageMs = 30_000L)
        val aps = homeAps() +
            ApDetails(nodeB, rssi = -60, frequency = 5180, capabilities = wpa2) +
            ApDetails(nodeC, rssi = -52, frequency = 5745, capabilities = wpa2)

        assertNull(monitor.findMeshOutsider(aps.toList()))
        assertTrue(monitor.isLikelyMeshNetwork(ssid, aps.toList()))
        evaluate(*aps)
        assertTrue(evilTwins().isEmpty())
    }

    @Test
    fun `late node with the network's prefix that is far stronger than every node is reported at MEDIUM`() {
        // A prefix is free to copy. Same evidence as the two-AP case, which reports MEDIUM;
        // a third established node used to make it "a mesh". Not HIGH: adding a node is common.
        val nodeB = "A4:11:23:00:00:21"
        val nodeC = "A4:11:23:00:09:77"
        history(home24, seenCount = 400, ageMs = 30 * 24 * hour)
        history(home5, seenCount = 400, ageMs = 30 * 24 * hour)
        history(nodeB, seenCount = 300, ageMs = 30 * 24 * hour)
        history(nodeC, seenCount = 1, ageMs = 30_000L)
        val aps = homeAps() +
            ApDetails(nodeB, rssi = -60, frequency = 5180, capabilities = wpa2) +
            ApDetails(nodeC, rssi = -35, frequency = 5745, capabilities = wpa2)

        assertEquals(nodeC, monitor.findMeshOutsider(aps.toList())?.bssid)
        assertFalse(monitor.isLikelyMeshNetwork(ssid, aps.toList()))
        evaluate(*aps)
        val twin = evilTwins().single()
        assertEquals(nodeC, twin.bssid)
        assertEquals(RogueWifiMonitor.AnomalyConfidence.MEDIUM, twin.confidence)
    }

    @Test
    fun `far stronger late node is reported even when the gap stays under the large-deployment gate`() {
        // Nodes at -60/-62/-64 and a newcomer of their prefix at -44: 20 dB spread, under the
        // 30 dB gate for three or more devices, but 16 dB above every established node
        val n1 = "A0:11:22:33:44:10"
        val n2 = "A0:11:22:55:66:10"
        val n3 = "A0:11:22:77:88:10"
        val late = "A0:11:22:99:AA:10"
        history(n1, seenCount = 400, ageMs = 30 * 24 * hour)
        history(n2, seenCount = 400, ageMs = 30 * 24 * hour)
        history(n3, seenCount = 400, ageMs = 30 * 24 * hour)
        history(late, seenCount = 1, ageMs = 30_000L)
        evaluate(
            ApDetails(n1, rssi = -60, frequency = 2437, capabilities = wpa2),
            ApDetails(n2, rssi = -62, frequency = 2412, capabilities = wpa2),
            ApDetails(n3, rssi = -64, frequency = 2462, capabilities = wpa2),
            ApDetails(late, rssi = -44, frequency = 2437, capabilities = wpa2)
        )
        val twin = evilTwins().single()
        assertEquals(late, twin.bssid)
        assertEquals(RogueWifiMonitor.AnomalyConfidence.MEDIUM, twin.confidence)
    }

    @Test
    fun `WPA2 and WPA3 nodes of one network are the same security`() {
        history(home24, seenCount = 40, ageMs = 5 * hour)
        history(home5, seenCount = 40, ageMs = 5 * hour)
        history(rogue, seenCount = 40, ageMs = 5 * hour)
        val aps = homeAps() + ApDetails(rogue, rssi = -40, frequency = 5975, capabilities = "[RSN-SAE-CCMP][ESS]")

        assertNull(monitor.findMeshOutsider(aps.toList()))
    }
}
