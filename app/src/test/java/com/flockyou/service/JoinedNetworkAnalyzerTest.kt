package com.flockyou.service

import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.LinkIndicatorType as T
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic link-state sequences through [JoinedNetworkAnalyzer]. */
class JoinedNetworkAnalyzerTest {

    private val gwMac = "aa:bb:cc:00:00:01"
    private val attackerMac = "de:ad:be:ef:00:66"

    private fun home(t: Long) = LinkSnapshot(
        timestampMs = t,
        networkHandle = 100L,
        ssid = "HomeNet",
        bssid = "aa:bb:cc:11:22:33",
        security = WifiSecurity.WPA_PSK,
        linkAddresses = listOf("192.168.1.23/24", "fe80::1234/64"),
        gateways = listOf("192.168.1.1"),
        neighbors = mapOf("192.168.1.1" to gwMac),
        dnsServers = listOf("192.168.1.1"),
        privateDnsActive = false,
        validated = true
    )

    private val keyOf: (LinkSnapshot) -> String? = { JoinedNetworkStore.keyFor(it.ssid, it.bssid) }

    /** Runs link setup and the first post-settle evaluation; returns that result. */
    private fun JoinedNetworkAnalyzer.settle(
        first: LinkSnapshot,
        known: NetworkFingerprint? = null
    ): JoinedNetworkAnalyzer.Result {
        onSnapshot(first, known, keyOf)
        return onSnapshot(first.copy(timestampMs = first.timestampMs + 30_000), known, keyOf)
    }

    private fun types(a: LinkAssessment?) = a?.indicators?.map { it.type }?.toSet().orEmpty()

    // ==================== Quiet cases ====================

    @Test
    fun `first sight of a network is never an alert`() {
        val a = JoinedNetworkAnalyzer()
        val open = home(0).copy(security = WifiSecurity.OPEN, captivePortal = true, validated = false, httpProxy = "10.0.0.1:8080")
        assertNull(a.settle(open).assessment)
    }

    @Test
    fun `changes during link setup are ignored`() {
        val a = JoinedNetworkAnalyzer()
        a.onSnapshot(home(0).copy(gateways = emptyList(), dnsServers = emptyList(), validated = false), null)
        val r1 = a.onSnapshot(home(2_000).copy(validated = false), null)
        val r2 = a.onSnapshot(home(5_000).copy(gateways = listOf("192.168.1.1", "fe80::1"), dnsServers = listOf("192.168.1.1", "fe80::1")), null)
        assertNull(r1.assessment)
        assertNull(r2.assessment)
    }

    @Test
    fun `stable network produces nothing and is learned`() {
        val a = JoinedNetworkAnalyzer()
        assertNull(a.settle(home(0)).learn)
        var learned: NetworkFingerprint? = null
        for (t in 60_000L..600_000L step 20_000L) {
            val r = a.onSnapshot(home(t), learned, keyOf)
            assertNull(r.assessment)
            if (r.learn != null) {
                assertNull("learned once per session", learned)
                learned = r.learn
            }
        }
        assertNotNull(learned)
        assertEquals(listOf("192.168.1.1"), learned!!.gateways)
        assertEquals(listOf(gwMac), learned.gatewayMacs["192.168.1.1"])
        assertEquals(listOf("WPA_PSK"), learned.securities)
        assertEquals(1, learned.sessions)
    }

    @Test
    fun `network without readable ssid is watched but not learned`() {
        val a = JoinedNetworkAnalyzer()
        val anon = home(0).copy(ssid = null, bssid = null)
        a.settle(anon)
        val r = a.onSnapshot(anon.copy(timestampMs = 900_000), null, keyOf)
        assertNull(r.learn)
        val changed = a.onSnapshot(anon.copy(timestampMs = 920_000, gateways = listOf("192.168.1.254"), neighbors = emptyMap()), null, keyOf)
        assertTrue(T.GATEWAY_IP_CHANGED in types(changed.assessment))
    }

    @Test
    fun `validation flap and vpn switched off stay below reporting`() {
        val a = JoinedNetworkAnalyzer()
        a.settle(home(0).copy(vpnActive = true))
        val r1 = a.onSnapshot(home(60_000).copy(vpnActive = true, validated = false), null)
        val r2 = a.onSnapshot(home(80_000).copy(vpnActive = false, validated = true), null)
        assertNull(r1.assessment)
        assertNull(r2.assessment)
    }

    @Test
    fun `late ipv6 resolver that is the gateway itself is not a dns change`() {
        val a = JoinedNetworkAnalyzer()
        val v6 = home(0).copy(gateways = listOf("192.168.1.1", "fe80::a2b3:c4ff:fed5:e6f7"),
            linkAddresses = listOf("192.168.1.23/24", "2001:db8:1::99/64"))
        a.settle(v6)
        // Router announces its own global address (same interface id) as resolver
        val r = a.onSnapshot(v6.copy(timestampMs = 60_000, dnsServers = listOf("192.168.1.1", "2001:db8:1::a2b3:c4ff:fed5:e6f7")), null)
        assertNull(r.assessment)
    }

    // ==================== Single indicators ====================

    @Test
    fun `lone dns change on dhcp renewal is low`() {
        val a = JoinedNetworkAnalyzer()
        a.settle(home(0).copy(dnsServers = listOf("8.8.8.8")))
        val r = a.onSnapshot(home(60_000).copy(dnsServers = listOf("1.1.1.1")), null)
        val assessment = r.assessment!!
        assertEquals(ThreatLevel.LOW, assessment.level)
        assertEquals(setOf(T.DNS_CHANGED), types(assessment))
        assertEquals(RogueWifiMonitor.WifiAnomalyType.DNS_TAMPERING, JoinedNetworkReport.anomalyType(assessment))
    }

    @Test
    fun `same change is not reported twice`() {
        val a = JoinedNetworkAnalyzer()
        a.settle(home(0).copy(dnsServers = listOf("8.8.8.8")))
        assertNotNull(a.onSnapshot(home(60_000).copy(dnsServers = listOf("1.1.1.1")), null).assessment)
        assertNull(a.onSnapshot(home(80_000).copy(dnsServers = listOf("1.1.1.1")), null).assessment)
    }

    @Test
    fun `flapping dns does not add up`() {
        val a = JoinedNetworkAnalyzer()
        a.settle(home(0).copy(dnsServers = listOf("8.8.8.8")))
        var worst = ThreatLevel.INFO
        var t = 60_000L
        repeat(6) { i ->
            val dns = if (i % 2 == 0) "1.1.1.1" else "8.8.8.8"
            a.onSnapshot(home(t).copy(dnsServers = listOf(dns)), null).assessment?.let {
                if (it.level.severity > worst.severity) worst = it.level
            }
            t += 20_000
        }
        assertEquals(ThreatLevel.LOW, worst)
    }

    @Test
    fun `dns switching to an on-link host that is not the gateway is medium`() {
        val a = JoinedNetworkAnalyzer()
        a.settle(home(0).copy(dnsServers = listOf("8.8.8.8")))
        val r = a.onSnapshot(home(60_000).copy(dnsServers = listOf("192.168.1.66")), null).assessment!!
        assertEquals(setOf(T.DNS_ONLINK_HOST, T.DNS_CHANGED), types(r))
        assertEquals(ThreatLevel.MEDIUM, r.level)
    }

    @Test
    fun `pi-hole style resolver present from the start is not an indicator`() {
        val a = JoinedNetworkAnalyzer()
        a.settle(home(0).copy(dnsServers = listOf("192.168.1.2")))
        assertNull(a.onSnapshot(home(60_000).copy(dnsServers = listOf("192.168.1.2")), null).assessment)
    }

    @Test
    fun `dns moving from a well-known resolver to an unfamiliar public one is flagged`() {
        val a = JoinedNetworkAnalyzer()
        a.settle(home(0).copy(dnsServers = listOf("8.8.8.8")))
        val r = a.onSnapshot(home(60_000).copy(dnsServers = listOf("203.0.113.53")), null).assessment!!
        assertEquals(setOf(T.DNS_CHANGED, T.DNS_UNKNOWN_RESOLVER), types(r))
        // Private (enterprise) resolvers are not "unfamiliar public"
        val b = JoinedNetworkAnalyzer()
        b.settle(home(0).copy(dnsServers = listOf("8.8.8.8")))
        val r2 = b.onSnapshot(home(60_000).copy(dnsServers = listOf("10.20.30.40")), null).assessment!!
        assertEquals(setOf(T.DNS_CHANGED), types(r2))
    }

    @Test
    fun `gateway mac change alone is medium and named gateway change`() {
        val a = JoinedNetworkAnalyzer()
        a.settle(home(0))
        val r = a.onSnapshot(home(60_000).copy(neighbors = mapOf("192.168.1.1" to attackerMac)), null).assessment!!
        assertEquals(setOf(T.GATEWAY_MAC_CHANGED), types(r))
        assertEquals(ThreatLevel.MEDIUM, r.level)
        assertEquals(RogueWifiMonitor.WifiAnomalyType.GATEWAY_CHANGE, JoinedNetworkReport.anomalyType(r))
    }

    @Test
    fun `gateway mac unreadable means no mac indicator`() {
        val a = JoinedNetworkAnalyzer()
        a.settle(home(0).copy(neighbors = emptyMap()))
        assertNull(a.onSnapshot(home(60_000).copy(neighbors = emptyMap()), null).assessment)
        // Table becomes readable later: still nothing to compare with
        assertNull(a.onSnapshot(home(80_000), null).assessment)
    }

    @Test
    fun `arp poisoning pattern - gateway and attacker share a mac - is high`() {
        val a = JoinedNetworkAnalyzer()
        a.settle(home(0).copy(neighbors = mapOf("192.168.1.1" to gwMac, "192.168.1.66" to attackerMac)))
        val r = a.onSnapshot(
            home(60_000).copy(neighbors = mapOf("192.168.1.1" to attackerMac, "192.168.1.66" to attackerMac)), null
        ).assessment!!
        assertEquals(setOf(T.GATEWAY_MAC_CHANGED, T.GATEWAY_MAC_DUPLICATE), types(r))
        // One category of evidence: HIGH at most, however high the score
        assertEquals(ThreatLevel.HIGH, r.level)
    }

    @Test
    fun `gateway ip change on same access point versus on roam`() {
        val a = JoinedNetworkAnalyzer()
        a.settle(home(0))
        val same = a.onSnapshot(home(60_000).copy(gateways = listOf("192.168.1.254"), neighbors = emptyMap()), null).assessment!!
        assertEquals(setOf(T.GATEWAY_IP_CHANGED), types(same))

        val b = JoinedNetworkAnalyzer()
        b.settle(home(0))
        val roam = b.onSnapshot(
            home(60_000).copy(bssid = "aa:bb:cc:11:22:44", gateways = listOf("192.168.1.254"), neighbors = emptyMap()), null
        ).assessment!!
        assertEquals(setOf(T.GATEWAY_IP_CHANGED_ON_ROAM), types(roam))
        assertTrue(roam.score < same.score)
    }

    @Test
    fun `rogue router advertisement adds an ipv6 router`() {
        val a = JoinedNetworkAnalyzer()
        a.settle(home(0))
        val r = a.onSnapshot(home(60_000).copy(gateways = listOf("192.168.1.1", "fe80::bad")), null).assessment!!
        assertEquals(setOf(T.IPV6_ROUTER_APPEARED), types(r))
        assertEquals(ThreatLevel.LOW, r.level)
    }

    @Test
    fun `opportunistic private dns no longer used is reported`() {
        val a = JoinedNetworkAnalyzer()
        a.settle(home(0).copy(privateDnsActive = true))
        val r = a.onSnapshot(home(60_000).copy(privateDnsActive = false), null).assessment!!
        assertEquals(setOf(T.PRIVATE_DNS_DOWNGRADED), types(r))
    }

    @Test
    fun `strict private dns failing validation is reported, user removing the host is not`() {
        val a = JoinedNetworkAnalyzer()
        a.settle(home(0).copy(privateDnsActive = true, privateDnsServerName = "dns.example.net"))
        val r = a.onSnapshot(
            home(60_000).copy(privateDnsActive = true, privateDnsServerName = "dns.example.net", validated = false), null
        ).assessment!!
        assertTrue(T.PRIVATE_DNS_STRICT_FAILING in types(r))

        val b = JoinedNetworkAnalyzer()
        b.settle(home(0).copy(privateDnsActive = true, privateDnsServerName = "dns.example.net"))
        assertNull(b.onSnapshot(home(60_000).copy(privateDnsActive = false), null).assessment)
    }

    @Test
    fun `captive portal appearing on a validated connection is reported`() {
        val a = JoinedNetworkAnalyzer()
        a.settle(home(0))
        val r = a.onSnapshot(home(60_000).copy(validated = false, captivePortal = true), null).assessment!!
        assertEquals(setOf(T.VALIDATION_LOST, T.CAPTIVE_PORTAL_AFTER_VALIDATION), types(r))
        assertEquals(RogueWifiMonitor.WifiAnomalyType.LINK_STATE_ANOMALY, JoinedNetworkReport.anomalyType(r))
    }

    @Test
    fun `captive portal on a hotel network that was never validated is not reported`() {
        val a = JoinedNetworkAnalyzer()
        val hotel = home(0).copy(security = WifiSecurity.OPEN, validated = false)
        a.settle(hotel)
        assertNull(a.onSnapshot(hotel.copy(timestampMs = 60_000, captivePortal = true), null).assessment)
    }

    @Test
    fun `partial connectivity and proxy appearing are reported`() {
        val a = JoinedNetworkAnalyzer()
        a.settle(home(0))
        val partial = a.onSnapshot(home(60_000).copy(partialConnectivity = true), null).assessment!!
        assertEquals(setOf(T.PARTIAL_CONNECTIVITY), types(partial))
        val proxy = a.onSnapshot(home(80_000).copy(partialConnectivity = true, httpProxy = "http://wpad.lan/wpad.dat"), null).assessment!!
        assertTrue(T.PROXY_APPEARED in types(proxy))
        // Two categories now: an interception finding
        assertEquals(RogueWifiMonitor.WifiAnomalyType.NETWORK_MITM, JoinedNetworkReport.anomalyType(proxy))
    }

    // ==================== Access point / security ====================

    @Test
    fun `roam to an open access point of another vendor`() {
        val a = JoinedNetworkAnalyzer()
        a.settle(home(0))
        val r = a.onSnapshot(home(60_000).copy(bssid = "00:11:22:33:44:55", security = WifiSecurity.OPEN), null).assessment!!
        assertEquals(setOf(T.SECURITY_DOWNGRADE, T.ROAM_DIFFERENT_VENDOR), types(r))
        assertEquals(ThreatLevel.MEDIUM, r.level)
        assertEquals(RogueWifiMonitor.WifiAnomalyType.SECURITY_DOWNGRADE, JoinedNetworkReport.anomalyType(r))
    }

    @Test
    fun `wpa3 to wpa2 on the same vendor is only a weak signal`() {
        val a = JoinedNetworkAnalyzer()
        a.settle(home(0).copy(security = WifiSecurity.WPA3_SAE))
        // Virtual BSSID of the same radio (differs in the locally administered bit only)
        val r = a.onSnapshot(home(60_000).copy(bssid = "a8:bb:cc:11:22:34", security = WifiSecurity.WPA_PSK), null).assessment!!
        assertEquals(setOf(T.SECURITY_WEAKENED), types(r))
        assertEquals(ThreatLevel.LOW, r.level)
    }

    @Test
    fun `roam within the vendor or to a remembered access point is not an indicator`() {
        val a = JoinedNetworkAnalyzer()
        a.settle(home(0))
        assertNull(a.onSnapshot(home(60_000).copy(bssid = "aa:bb:cc:99:88:77"), null).assessment)
        // Another vendor, but this network is remembered with it (router plus extender)
        val other = home(80_000).copy(bssid = "00:11:22:33:44:55")
        assertNull(a.onSnapshot(other, NetworkFingerprint(key = keyOf(other)!!), keyOf).assessment)
        // Stronger security is not one either
        assertNull(a.onSnapshot(other.copy(timestampMs = 90_000, security = WifiSecurity.WPA3_SAE), null).assessment)
    }

    @Test
    fun `roam to another vendor's access point that is not remembered is a LOW access point change`() {
        val a = JoinedNetworkAnalyzer()
        a.settle(home(0))
        val r = a.onSnapshot(home(60_000).copy(bssid = "00:11:22:33:44:55"), null).assessment!!
        assertEquals(setOf(T.ROAM_TO_NEW_VENDOR), types(r))
        assertEquals(ThreatLevel.LOW, r.level)
        assertEquals(RogueWifiMonitor.WifiAnomalyType.ACCESS_POINT_CHANGE, JoinedNetworkReport.anomalyType(r))
        assertEquals(
            com.flockyou.data.model.DetectionMethod.WIFI_ROGUE_AP,
            JoinedNetworkReport.detectionMethod(RogueWifiMonitor.WifiAnomalyType.ACCESS_POINT_CHANGE)
        )
        assertTrue(JoinedNetworkReport.description(r).contains("hardware not seen on it before"))
        // Reported once, not at every later evaluation
        assertNull(a.onSnapshot(home(80_000).copy(bssid = "00:11:22:33:44:55"), null).assessment)
    }

    @Test
    fun `known name on a new vendor with weaker security is compared with the name-wide fingerprint`() {
        val nameWide = NetworkFingerprint(key = JoinedNetworkStore.nameKeyFor("HomeNet")!!).mergedNameWide(home(0))
        assertEquals(listOf("WPA_PSK"), nameWide.securities)
        assertTrue("only what holds for every access point of a name", nameWide.gateways.isEmpty() && nameWide.dnsServers.isEmpty())

        val twin = home(0).copy(bssid = "00:11:22:33:44:55", security = WifiSecurity.OPEN, captivePortal = true, validated = false)
        val a = JoinedNetworkAnalyzer()
        assertNull(a.onSnapshot(twin, null, keyOf, knownForName = nameWide).assessment)
        val r = a.onSnapshot(twin.copy(timestampMs = 30_000), null, keyOf, knownForName = nameWide).assessment!!
        assertEquals(setOf(T.SECURITY_DOWNGRADE, T.CAPTIVE_PORTAL_ON_KNOWN, T.KNOWN_NAME_NEW_VENDOR), types(r))
        assertTrue(r.level.severity >= ThreatLevel.MEDIUM.severity)

        // The same without a name-wide fingerprint is a first sight
        val b = JoinedNetworkAnalyzer()
        b.onSnapshot(twin, null, keyOf)
        assertNull(b.onSnapshot(twin.copy(timestampMs = 30_000), null, keyOf).assessment)
    }

    @Test
    fun `known name on a new vendor with the same security is not reported`() {
        val nameWide = NetworkFingerprint(key = JoinedNetworkStore.nameKeyFor("HomeNet")!!).mergedNameWide(home(0))
        val other = home(0).copy(bssid = "00:11:22:33:44:55")
        val a = JoinedNetworkAnalyzer()
        a.onSnapshot(other, null, keyOf, knownForName = nameWide)
        assertNull(a.onSnapshot(other.copy(timestampMs = 30_000), null, keyOf, knownForName = nameWide).assessment)
    }

    @Test
    fun `reconnect to an open twin is compared with the previous connection`() {
        val a = JoinedNetworkAnalyzer()
        a.settle(home(0))
        a.onSnapshot(home(60_000), null)
        // Deauthenticated, then joined to the open network of the same name: new network handle
        val twin = home(90_000).copy(networkHandle = 101L, bssid = "00:11:22:33:44:55", security = WifiSecurity.OPEN,
            neighbors = mapOf("192.168.1.1" to attackerMac), evilTwinReportedForSsid = true)
        assertNull(a.onSnapshot(twin, null).assessment)
        val r = a.onSnapshot(twin.copy(timestampMs = 120_000), null).assessment!!
        assertEquals(
            setOf(T.SECURITY_DOWNGRADE, T.ROAM_DIFFERENT_VENDOR, T.GATEWAY_MAC_CHANGED, T.EVIL_TWIN_CORROBORATION),
            types(r)
        )
        assertEquals(ThreatLevel.CRITICAL, r.level)
        assertEquals(RogueWifiMonitor.WifiAnomalyType.NETWORK_MITM, JoinedNetworkReport.anomalyType(r))
    }

    @Test
    fun `a different network is not compared with the previous one`() {
        val a = JoinedNetworkAnalyzer()
        a.settle(home(0))
        val cafe = home(60_000).copy(networkHandle = 101L, ssid = "Cafe", bssid = "00:11:22:33:44:55",
            security = WifiSecurity.OPEN, gateways = listOf("10.0.0.1"), dnsServers = listOf("10.0.0.1"),
            linkAddresses = listOf("10.0.0.50/24"), neighbors = emptyMap(), evilTwinReportedForSsid = true)
        assertNull(a.onSnapshot(cafe, null).assessment)
        assertNull(a.onSnapshot(cafe.copy(timestampMs = 90_000), null).assessment)
    }

    @Test
    fun `evil twin finding alone does not raise anything`() {
        val a = JoinedNetworkAnalyzer()
        a.settle(home(0))
        assertNull(a.onSnapshot(home(60_000).copy(evilTwinReportedForSsid = true), null).assessment)
    }

    // ==================== Escalation ====================

    @Test
    fun `gateway mac change plus dns change plus security downgrade is critical`() {
        val a = JoinedNetworkAnalyzer()
        a.settle(home(0))
        val step1 = a.onSnapshot(home(60_000).copy(dnsServers = listOf("192.168.1.1", "203.0.113.5")), null).assessment!!
        assertEquals(ThreatLevel.LOW, step1.level)
        val step2 = a.onSnapshot(
            home(80_000).copy(dnsServers = listOf("192.168.1.1", "203.0.113.5"), neighbors = mapOf("192.168.1.1" to attackerMac)), null
        ).assessment!!
        assertEquals(ThreatLevel.MEDIUM, step2.level)
        assertEquals(1, step2.newIndicators.size)
        val step3 = a.onSnapshot(
            home(100_000).copy(dnsServers = listOf("192.168.1.1", "203.0.113.5"), neighbors = mapOf("192.168.1.1" to attackerMac),
                bssid = "00:11:22:33:44:55", security = WifiSecurity.OPEN), null
        ).assessment!!
        assertEquals(ThreatLevel.CRITICAL, step3.level)
        assertTrue(step3.categories.size >= 3)
        assertTrue(step3.score >= JoinedNetworkAnalyzer.SCORE_CRITICAL)
    }

    @Test
    fun `indicators outside the correlation window do not escalate`() {
        val a = JoinedNetworkAnalyzer()
        a.settle(home(0))
        a.onSnapshot(home(60_000).copy(neighbors = mapOf("192.168.1.1" to attackerMac)), null)
        val later = 60_000L + 11 * 60_000L
        val r = a.onSnapshot(
            home(later).copy(neighbors = mapOf("192.168.1.1" to attackerMac), dnsServers = listOf("9.9.9.9")), null
        ).assessment!!
        assertEquals(setOf(T.DNS_CHANGED), types(r))
        assertEquals(ThreatLevel.LOW, r.level)
    }

    @Test
    fun `a session with a mid-session change is not learned`() {
        val a = JoinedNetworkAnalyzer()
        a.settle(home(0))
        val tampered = home(60_000).copy(neighbors = mapOf("192.168.1.1" to attackerMac))
        a.onSnapshot(tampered, null, keyOf)
        for (t in 80_000L..1_200_000L step 20_000L) {
            assertNull(a.onSnapshot(tampered.copy(timestampMs = t), null, keyOf).learn)
        }
    }

    // ==================== Remembered fingerprint ====================

    private fun learnedHome(): NetworkFingerprint =
        NetworkFingerprint(key = keyOf(home(0))!!).mergedWith(home(0).copy(privateDnsActive = true))

    @Test
    fun `known network coming back unchanged is quiet`() {
        val a = JoinedNetworkAnalyzer()
        assertNull(a.settle(home(1_000_000).copy(privateDnsActive = true), learnedHome()).assessment)
    }

    @Test
    fun `known network with another gateway mac, dns host and no encryption is critical`() {
        val a = JoinedNetworkAnalyzer()
        val evil = home(1_000_000).copy(
            security = WifiSecurity.OPEN,
            neighbors = mapOf("192.168.1.1" to attackerMac),
            dnsServers = listOf("192.168.1.66"),
            privateDnsActive = false
        )
        val r = a.settle(evil, learnedHome()).assessment!!
        assertEquals(
            setOf(T.KNOWN_GATEWAY_MAC_DIFFERS, T.KNOWN_DNS_DIFFERS, T.DNS_ONLINK_HOST, T.SECURITY_DOWNGRADE, T.PRIVATE_DNS_DOWNGRADED),
            types(r)
        )
        assertEquals(ThreatLevel.CRITICAL, r.level)
    }

    @Test
    fun `known network with a new gateway address only is low and is learned afterwards`() {
        val a = JoinedNetworkAnalyzer()
        val known = learnedHome()
        val moved = home(1_000_000).copy(gateways = listOf("192.168.1.254"), dnsServers = listOf("192.168.1.1"),
            neighbors = emptyMap(), privateDnsActive = true)
        val r = a.settle(moved, known).assessment!!
        assertEquals(setOf(T.KNOWN_GATEWAY_DIFFERS), types(r))
        assertEquals(ThreatLevel.LOW, r.level)
        // Alerted once; a quiet session then updates the fingerprint
        val learned = a.onSnapshot(moved.copy(timestampMs = 1_000_000 + 400_000), known, keyOf).learn
        assertNotNull(learned)
        assertTrue("192.168.1.254" in learned!!.gateways)
        assertTrue("192.168.1.1" in learned.gateways)
    }

    @Test
    fun `captive portal and proxy on a known network that never had them`() {
        val a = JoinedNetworkAnalyzer()
        val r = a.settle(
            home(1_000_000).copy(privateDnsActive = true, captivePortal = true, validated = false, httpProxy = "192.168.1.66:3128"),
            learnedHome()
        ).assessment!!
        assertEquals(setOf(T.CAPTIVE_PORTAL_ON_KNOWN, T.PROXY_APPEARED), types(r))
        assertEquals(ThreatLevel.MEDIUM, r.level)
    }

    // ==================== Scoring helpers ====================

    @Test
    fun `level bands and caps`() {
        fun ind(vararg t: T) = t.map { LinkIndicator(it, 0, "") }
        assertEquals(ThreatLevel.INFO, JoinedNetworkAnalyzer.levelFor(5, ind(T.VALIDATION_LOST)))
        assertEquals(ThreatLevel.INFO, JoinedNetworkAnalyzer.levelFor(15, ind(T.VALIDATION_LOST, T.VPN_DROPPED, T.PRIVATE_DNS_TURNED_OFF)))
        assertEquals(ThreatLevel.MEDIUM, JoinedNetworkAnalyzer.levelFor(50, ind(T.GATEWAY_MAC_DUPLICATE)))
        assertEquals(ThreatLevel.HIGH, JoinedNetworkAnalyzer.levelFor(125, ind(T.GATEWAY_MAC_DUPLICATE, T.GATEWAY_MAC_CHANGED, T.GATEWAY_IP_CHANGED)))
        assertEquals(ThreatLevel.CRITICAL, JoinedNetworkAnalyzer.levelFor(105, ind(T.GATEWAY_MAC_DUPLICATE, T.GATEWAY_MAC_CHANGED, T.DNS_CHANGED)))
        assertEquals(ThreatLevel.HIGH, JoinedNetworkAnalyzer.levelFor(75, ind(T.GATEWAY_MAC_CHANGED, T.DNS_ONLINK_HOST)))
    }

    @Test
    fun `threat score stays inside the band of its level`() {
        assertTrue(JoinedNetworkAnalyzer.threatScore(ThreatLevel.LOW, 10) in 30..49)
        assertTrue(JoinedNetworkAnalyzer.threatScore(ThreatLevel.LOW, 39) in 30..49)
        assertTrue(JoinedNetworkAnalyzer.threatScore(ThreatLevel.MEDIUM, 45) in 50..69)
        assertTrue(JoinedNetworkAnalyzer.threatScore(ThreatLevel.HIGH, 125) in 70..89)
        assertTrue(JoinedNetworkAnalyzer.threatScore(ThreatLevel.CRITICAL, 100) in 90..100)
        assertTrue(JoinedNetworkAnalyzer.threatScore(ThreatLevel.CRITICAL, 400) in 90..100)
    }
}
