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
    fun `mesh node of a vendor already in the network that is found later is not an outsider`() {
        // Two OUIs of one mesh system; a further node of the second OUI is first seen a day later
        val nodeB = "A4:11:23:00:00:21"
        val nodeC = "A4:11:23:00:09:77"
        history(home24, seenCount = 400, ageMs = 30 * 24 * hour)
        history(home5, seenCount = 400, ageMs = 30 * 24 * hour)
        history(nodeB, seenCount = 300, ageMs = 30 * 24 * hour)
        history(nodeC, seenCount = 1, ageMs = 30_000L)
        val aps = homeAps() +
            ApDetails(nodeB, rssi = -60, frequency = 5180, capabilities = wpa2) +
            ApDetails(nodeC, rssi = -35, frequency = 5745, capabilities = wpa2)

        assertNull(monitor.findMeshOutsider(aps.toList()))
        assertTrue(monitor.isLikelyMeshNetwork(ssid, aps.toList()))
        evaluate(*aps)
        assertTrue(evilTwins().isEmpty())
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
