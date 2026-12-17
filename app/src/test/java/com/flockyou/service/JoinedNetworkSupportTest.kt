package com.flockyou.service

import com.flockyou.data.DetectionSettings
import com.flockyou.data.ProtectionPreset
import com.flockyou.data.WifiPattern
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.JoinedNetworkAddresses as Addr
import com.flockyou.service.RogueWifiMonitor.WifiAnomalyType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Address helpers, neighbour-table parsers, fingerprint store and report mapping. */
class JoinedNetworkSupportTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // ==================== Addresses ====================

    @Test
    fun `normalize accepts ip literals only`() {
        assertEquals("192.168.1.1", Addr.normalize(" 192.168.1.1 "))
        assertEquals("fe80::1", Addr.normalize("FE80:0:0:0:0:0:0:1%wlan0"))
        assertEquals("2001:4860:4860::8888", Addr.normalize("2001:4860:4860:0:0:0:0:8888"))
        assertNull(Addr.normalize("router.lan"))
        assertNull(Addr.normalize("999.1.1.1"))
        assertNull(Addr.normalize("1.2.3"))
        assertNull(Addr.normalize(""))
        assertNull(Addr.normalize(null))
    }

    @Test
    fun `well-known resolvers are stored in normalized form`() {
        assertTrue("8.8.8.8" in Addr.WELL_KNOWN_RESOLVERS)
        assertTrue(Addr.normalize("2606:4700:4700:0:0:0:0:1111") in Addr.WELL_KNOWN_RESOLVERS)
        assertFalse("192.168.1.1" in Addr.WELL_KNOWN_RESOLVERS)
    }

    @Test
    fun `on-link test respects the prefix length`() {
        val link = listOf("192.168.1.23/24", "2001:db8:1::99/64", "10.8.0.5/30")
        assertTrue(Addr.isOnLink("192.168.1.200", link))
        assertFalse(Addr.isOnLink("192.168.2.1", link))
        assertTrue(Addr.isOnLink("10.8.0.6", link))
        assertFalse(Addr.isOnLink("10.8.0.9", link))
        assertTrue(Addr.isOnLink("2001:db8:1::1", link))
        assertFalse(Addr.isOnLink("2001:db8:2::1", link))
        assertTrue("link-local is always on-link", Addr.isOnLink("fe80::abcd", emptyList()))
        assertFalse(Addr.isOnLink("8.8.8.8", link))
        assertFalse(Addr.isOnLink("not-an-ip", link))
    }

    @Test
    fun `private ranges`() {
        listOf("10.1.2.3", "172.16.0.1", "172.31.255.1", "192.168.0.1", "100.64.0.1", "169.254.1.1", "fd00::1", "fe80::1")
            .forEach { assertTrue(it, Addr.isPrivate(it)) }
        listOf("8.8.8.8", "172.32.0.1", "100.128.0.1", "2001:db8::1")
            .forEach { assertFalse(it, Addr.isPrivate(it)) }
    }

    @Test
    fun `mac and vendor prefix`() {
        assertEquals("aa:bb:cc:dd:ee:ff", Addr.normalizeMac("AA-BB-CC-DD-EE-FF"))
        assertNull(Addr.normalizeMac("00:00:00:00:00:00"))
        assertNull(Addr.normalizeMac("aa:bb:cc"))
        assertNull(Addr.normalizeMac(null))
        // Locally administered variant of the same radio is the same vendor
        assertEquals(Addr.vendorPrefix("a8:bb:cc:00:00:01"), Addr.vendorPrefix("aa:bb:cc:00:00:02"))
        assertNotEquals(Addr.vendorPrefix("a8:bb:cc:00:00:01"), Addr.vendorPrefix("00:11:22:00:00:01"))
        assertEquals("a2b3c4fffed5e6f7", Addr.interfaceId("fe80::a2b3:c4ff:fed5:e6f7"))
        assertNull(Addr.interfaceId("192.168.1.1"))
    }

    // ==================== Security ====================

    @Test
    fun `security from platform type and from capability string`() {
        assertEquals(WifiSecurity.OPEN, WifiSecurity.fromSecurityType(0))
        assertEquals(WifiSecurity.WEP, WifiSecurity.fromSecurityType(1))
        assertEquals(WifiSecurity.WPA_PSK, WifiSecurity.fromSecurityType(2))
        assertEquals(WifiSecurity.ENTERPRISE, WifiSecurity.fromSecurityType(3))
        assertEquals(WifiSecurity.WPA3_SAE, WifiSecurity.fromSecurityType(4))
        assertEquals(WifiSecurity.OWE, WifiSecurity.fromSecurityType(6))
        assertEquals(WifiSecurity.UNKNOWN, WifiSecurity.fromSecurityType(-1))

        assertEquals(WifiSecurity.OPEN, WifiSecurity.fromCapabilities("[ESS]"))
        assertEquals(WifiSecurity.WEP, WifiSecurity.fromCapabilities("[WEP][ESS]"))
        assertEquals(WifiSecurity.WPA_PSK, WifiSecurity.fromCapabilities("[WPA2-PSK-CCMP][ESS]"))
        assertEquals(WifiSecurity.WPA_PSK, WifiSecurity.fromCapabilities("[WPA2-PSK-CCMP][RSN-SAE-CCMP][ESS]"))
        assertEquals(WifiSecurity.WPA3_SAE, WifiSecurity.fromCapabilities("[RSN-SAE-CCMP][ESS]"))
        assertEquals(WifiSecurity.ENTERPRISE, WifiSecurity.fromCapabilities("[WPA2-EAP-CCMP][ESS]"))
        assertEquals(WifiSecurity.OWE, WifiSecurity.fromCapabilities("[RSN-OWE-CCMP][ESS]"))
        assertEquals(WifiSecurity.UNKNOWN, WifiSecurity.fromCapabilities(null))
        assertTrue(WifiSecurity.OPEN.isInsecure && WifiSecurity.WEP.isInsecure)
        assertFalse(WifiSecurity.OWE.isInsecure || WifiSecurity.WPA_PSK.isInsecure)
        assertTrue(WifiSecurity.WPA_PSK.rank > WifiSecurity.OWE.rank && WifiSecurity.OWE.rank > WifiSecurity.WEP.rank)
    }

    // ==================== Neighbour table ====================

    @Test
    fun `proc net arp keeps complete entries of the interface`() {
        val text = """
            IP address       HW type     Flags       HW address            Mask     Device
            192.168.1.1      0x1         0x2         AA:BB:CC:DD:EE:FF     *        wlan0
            192.168.1.50     0x1         0x0         00:00:00:00:00:00     *        wlan0
            192.168.1.60     0x1         0x2         11:22:33:44:55:66     *        wlan0
            10.0.0.1         0x1         0x2         77:88:99:aa:bb:cc     *        rmnet0
            garbage line
        """.trimIndent()
        assertEquals(
            mapOf("192.168.1.1" to "aa:bb:cc:dd:ee:ff", "192.168.1.60" to "11:22:33:44:55:66"),
            JoinedNetworkNeighbors.parseProcNetArp(text, "wlan0")
        )
        assertEquals(3, JoinedNetworkNeighbors.parseProcNetArp(text, null).size)
        assertTrue(JoinedNetworkNeighbors.parseProcNetArp("", "wlan0").isEmpty())
    }

    @Test
    fun `ip neigh skips unresolved entries`() {
        val text = """
            192.168.1.1 dev wlan0 lladdr aa:bb:cc:dd:ee:ff REACHABLE
            fe80::1 dev wlan0 lladdr aa:bb:cc:dd:ee:ff router STALE
            192.168.1.77 dev wlan0  FAILED
            192.168.1.78 dev wlan0 lladdr 11:22:33:44:55:66 INCOMPLETE
            Permission denied
        """.trimIndent()
        assertEquals(
            mapOf("192.168.1.1" to "aa:bb:cc:dd:ee:ff", "fe80::1" to "aa:bb:cc:dd:ee:ff"),
            JoinedNetworkNeighbors.parseIpNeigh(text)
        )
    }

    @Test
    fun `neighbour table is not attempted for a sideloaded app on android 10 and later`() {
        assertFalse(JoinedNetworkNeighbors(privileged = false, sdkInt = 29).available)
        assertFalse(JoinedNetworkNeighbors(privileged = false, sdkInt = 34).available)
        assertTrue(JoinedNetworkNeighbors(privileged = false, sdkInt = 28).available)
        assertTrue(JoinedNetworkNeighbors(privileged = true, sdkInt = 34).available)
        assertTrue(JoinedNetworkNeighbors(privileged = false, sdkInt = 34).read("wlan0").isEmpty())
    }

    // ==================== Store ====================

    private fun snapshot(t: Long = 1_000) = LinkSnapshot(
        timestampMs = t, networkHandle = 1, ssid = "HomeNet", bssid = "aa:bb:cc:11:22:33",
        security = WifiSecurity.WPA_PSK, gateways = listOf("192.168.1.1"),
        neighbors = mapOf("192.168.1.1" to "aa:bb:cc:00:00:01"), dnsServers = listOf("192.168.1.1"), validated = true
    )

    @Test
    fun `key hides the ssid and groups access points of one vendor`() {
        val key = JoinedNetworkStore.keyFor("HomeNet", "aa:bb:cc:11:22:33")!!
        assertEquals(64, key.length)
        assertFalse(key.contains("HomeNet"))
        assertEquals(key, JoinedNetworkStore.keyFor("HomeNet", "AA:BB:CC:99:88:77"))
        assertNotEquals(key, JoinedNetworkStore.keyFor("HomeNet", "00:11:22:33:44:55"))
        assertNotEquals(key, JoinedNetworkStore.keyFor("Other", "aa:bb:cc:11:22:33"))
        assertNull(JoinedNetworkStore.keyFor(null, "aa:bb:cc:11:22:33"))
        assertNull(JoinedNetworkStore.keyFor("HomeNet", null))
    }

    @Test
    fun `fingerprints survive a reload and clear removes the file`() {
        val file = File(tmp.root, "fp.json")
        val key = JoinedNetworkStore.keyFor("HomeNet", "aa:bb:cc:11:22:33")!!
        val fp = NetworkFingerprint(key = key).mergedWith(snapshot())
        JoinedNetworkStore(file).put(fp)
        assertTrue(file.exists())
        assertFalse("SSID must not be written", file.readText().contains("HomeNet"))

        val reloaded = JoinedNetworkStore(file)
        assertEquals(fp, reloaded.get(key))
        reloaded.clear()
        assertFalse(file.exists())
        assertNull(JoinedNetworkStore(file).get(key))
    }

    @Test
    fun `ephemeral store never touches the disk`() {
        val file = File(tmp.root, "fp.json")
        val store = JoinedNetworkStore(file, persist = false)
        val fp = NetworkFingerprint(key = "k").mergedWith(snapshot())
        store.put(fp)
        assertFalse(file.exists())
        assertEquals(fp, store.get("k"))
    }

    @Test
    fun `switching to memory only deletes the file and keeps what is known in memory`() {
        val file = File(tmp.root, "fp.json")
        val store = JoinedNetworkStore(file)
        val fp = NetworkFingerprint(key = "k").mergedWith(snapshot())
        store.put(fp)
        assertTrue(file.exists())
        store.setPersist(false)
        assertFalse(file.exists())
        assertEquals(fp, store.get("k"))
        store.put(NetworkFingerprint(key = "k2").mergedWith(snapshot()))
        assertFalse(file.exists())
    }

    @Test
    fun `leaving memory only forgets what was seen meanwhile instead of writing it`() {
        val file = File(tmp.root, "fp.json")
        val store = JoinedNetworkStore(file, persist = false)
        store.put(NetworkFingerprint(key = "seenInEphemeral").mergedWith(snapshot()))
        store.setPersist(true)
        assertNull(store.get("seenInEphemeral"))
        store.put(NetworkFingerprint(key = "after").mergedWith(snapshot()))
        assertTrue(file.exists())
        assertFalse(file.readText().contains("seenInEphemeral"))
        assertNull(JoinedNetworkStore(file).get("seenInEphemeral"))
        assertNotNull(JoinedNetworkStore(file).get("after"))
    }

    @Test
    fun `corrupt or partial file is tolerated`() {
        val file = File(tmp.root, "fp.json")
        file.writeText("{not json")
        assertNull(JoinedNetworkStore(file).get("k"))
        file.writeText("""[{"key":"k","gateways":["192.168.1.1"]},{"gateways":[]},null]""")
        val store = JoinedNetworkStore(file)
        val fp = store.get("k")
        assertNotNull(fp)
        assertEquals(listOf("192.168.1.1"), fp!!.gateways)
        assertTrue(fp.dnsServers.isEmpty() && fp.gatewayMacs.isEmpty() && fp.securities.isEmpty())
        assertEquals(1, store.size())
    }

    @Test
    fun `name-wide and joined access point keys hide what they are made from`() {
        val name = JoinedNetworkStore.nameKeyFor("HomeNet")!!
        assertFalse(name.contains("HomeNet"))
        assertNotEquals(name, JoinedNetworkStore.keyFor("HomeNet", "aa:bb:cc:11:22:33"))
        assertNotEquals(name, JoinedNetworkStore.nameKeyFor("Other"))
        assertNull(JoinedNetworkStore.nameKeyFor(null))
        assertNull(JoinedNetworkStore.nameKeyFor(""))

        val store = JoinedNetworkStore(null)
        val ap = store.joinedKeyFor("AA:BB:CC:11:22:33")!!
        assertEquals(ap, store.joinedKeyFor("aa-bb-cc-11-22-33"))
        assertFalse(ap.contains("aa:bb", ignoreCase = true))
        assertNotEquals(ap, store.joinedKeyFor("aa:bb:cc:11:22:34"))
        assertNull(store.joinedKeyFor(null))
        assertNull(store.joinedKeyFor("00:00:00:00:00:00"))
    }

    @Test
    fun `joined access point key is keyed per install, not a plain hash of the address`() {
        val mac = "aa:bb:cc:11:22:33"
        val plain = "b" + java.security.MessageDigest.getInstance("SHA-256")
            .digest("ap|$mac".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        val file = File(tmp.root, "keyed.json")
        val store = JoinedNetworkStore(file)
        store.noteJoinedBssid(mac, 1_000)
        val key = store.joinedKeyFor(mac)!!
        assertNotEquals(plain, key)
        assertFalse(file.readText().contains(plain.drop(1)))
        // Another install derives another key for the same address
        assertNotEquals(key, JoinedNetworkStore(File(tmp.root, "other.json")).joinedKeyFor(mac))
        // The key survives a reload with the store, and goes with it
        val keyFile = File(tmp.root, "keyed.json" + JoinedNetworkStore.KEY_FILE_SUFFIX)
        assertTrue(keyFile.exists())
        assertEquals(key, JoinedNetworkStore(file).joinedKeyFor(mac))
        JoinedNetworkStore(file).clear()
        assertFalse(keyFile.exists())
        assertFalse(JoinedNetworkStore(file).wasJoinedBefore(mac, Long.MAX_VALUE))
    }

    @Test
    fun `unkeyed joined access point entries of older versions are dropped on load`() {
        val mac = "aa:bb:cc:11:22:33"
        val plain = "b" + java.security.MessageDigest.getInstance("SHA-256")
            .digest("ap|$mac".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        val file = File(tmp.root, "legacy.json")
        file.writeText("""[{"key":"$plain","firstSeenMs":1000,"lastSeenMs":1000,"sessions":1},{"key":"k","gateways":[]}]""")
        val store = JoinedNetworkStore(file)
        assertNull(store.get(plain))
        assertNotNull(store.get("k"))
        assertFalse(store.wasJoinedBefore(mac, Long.MAX_VALUE))
    }

    @Test
    fun `joined access points known before memory-only mode keep matching in it`() {
        val file = File(tmp.root, "eph.json")
        val store = JoinedNetworkStore(file)
        store.noteJoinedBssid("aa:bb:cc:11:22:33", 1_000)
        store.setPersist(false)
        assertFalse(File(tmp.root, "eph.json" + JoinedNetworkStore.KEY_FILE_SUFFIX).exists())
        assertTrue(store.wasJoinedBefore("aa:bb:cc:11:22:33", Long.MAX_VALUE))
    }

    @Test
    fun `joined access points survive a reload, without the address in the file, and are cleared`() {
        val file = File(tmp.root, "joined.json")
        val store = JoinedNetworkStore(file)
        store.noteJoinedBssid("AA:BB:CC:11:22:33", 1_000)
        // Staying connected does not rewrite the entry or move its first-seen time
        store.noteJoinedBssid("AA:BB:CC:11:22:33", 2_000)
        store.noteJoinedBssid(null, 2_000)
        assertEquals(1, store.size())
        assertFalse(file.readText().contains("aa:bb:cc", ignoreCase = true))

        val reloaded = JoinedNetworkStore(file)
        assertTrue(reloaded.wasJoinedBefore("aa:bb:cc:11:22:33", Long.MAX_VALUE))
        assertTrue(reloaded.wasJoinedBefore("aa:bb:cc:11:22:33", 1_001))
        assertFalse("first joined at that moment is not before it", reloaded.wasJoinedBefore("aa:bb:cc:11:22:33", 1_000))
        assertFalse(reloaded.wasJoinedBefore("aa:bb:cc:11:22:34", Long.MAX_VALUE))
        assertFalse(reloaded.wasJoinedBefore(null, Long.MAX_VALUE))

        reloaded.clear()
        assertFalse(reloaded.wasJoinedBefore("aa:bb:cc:11:22:33", Long.MAX_VALUE))
        assertFalse(JoinedNetworkStore(file).wasJoinedBefore("aa:bb:cc:11:22:33", Long.MAX_VALUE))
    }

    @Test
    fun `store is bounded and drops the least recently seen network`() {
        val store = JoinedNetworkStore(null)
        for (i in 0..JoinedNetworkStore.MAX_NETWORKS) {
            store.put(NetworkFingerprint(key = "k$i", lastSeenMs = i.toLong()))
        }
        assertEquals(JoinedNetworkStore.MAX_NETWORKS, store.size())
        assertNull(store.get("k0"))
        assertNotNull(store.get("k${JoinedNetworkStore.MAX_NETWORKS}"))
    }

    @Test
    fun `merging keeps values bounded and remembers gateway macs`() {
        var fp = NetworkFingerprint(key = "k")
        for (i in 1..20) {
            fp = fp.mergedWith(snapshot(i.toLong()).copy(gateways = listOf("192.168.1.$i"), neighbors = mapOf("192.168.1.$i" to "aa:bb:cc:00:00:%02x".format(i))))
        }
        assertEquals(NetworkFingerprint.MAX_VALUES, fp.gateways.size)
        assertEquals("192.168.1.20", fp.gateways.last())
        assertTrue(fp.gatewayMacs.size <= NetworkFingerprint.MAX_VALUES)
        assertEquals(listOf("aa:bb:cc:00:00:14"), fp.gatewayMacs["192.168.1.20"])
        assertEquals(20, fp.sessions)
        assertEquals(1L, fp.firstSeenMs)
        assertEquals(20L, fp.lastSeenMs)
    }

    // ==================== Report / settings mapping ====================

    @Test
    fun `every joined-network anomaly type maps to a method, a device type and the settings toggle`() {
        for (type in JoinedNetworkReport.ANOMALY_TYPES) {
            assertNotNull(type.name, JoinedNetworkReport.detectionMethod(type))
            assertNotNull(type.name, JoinedNetworkReport.deviceType(type))
            assertEquals(type.name, WifiPattern.JOINED_NETWORK_MITM, DetectionSettingsGate.wifiAnomalyPattern(type.name))
        }
        assertEquals(DeviceType.ROGUE_AP, JoinedNetworkReport.deviceType(WifiAnomalyType.SECURITY_DOWNGRADE))
        assertEquals(DeviceType.MAN_IN_MIDDLE, JoinedNetworkReport.deviceType(WifiAnomalyType.NETWORK_MITM))
        assertEquals(DetectionMethod.WIFI_NETWORK_MITM, JoinedNetworkReport.detectionMethod(WifiAnomalyType.NETWORK_MITM))
        // Scan-based types are not touched
        assertNull(JoinedNetworkReport.detectionMethod(WifiAnomalyType.EVIL_TWIN))
        assertNull(JoinedNetworkReport.deviceType(WifiAnomalyType.EVIL_TWIN))
        // ... and have their own toggle
        assertEquals(WifiPattern.EVIL_TWIN, DetectionSettingsGate.wifiAnomalyPattern("EVIL_TWIN"))
    }

    @Test
    fun `toggle is on by default and in every preset`() {
        assertTrue(WifiPattern.JOINED_NETWORK_MITM in DetectionSettings().enabledWifiPatterns)
        for (preset in ProtectionPreset.values()) {
            assertTrue(preset.name, WifiPattern.JOINED_NETWORK_MITM in preset.getEnabledWifiPatterns())
        }
    }

    @Test
    fun `report texts carry the evidence and the privilege note`() {
        val s = snapshot().copy(neighbors = emptyMap(), httpProxy = "192.168.1.66:3128")
        val indicators = listOf(
            LinkIndicator(LinkIndicatorType.DNS_CHANGED, 1, "8.8.8.8 -> 192.168.1.66"),
            LinkIndicator(LinkIndicatorType.PROXY_APPEARED, 2, "none -> 192.168.1.66:3128")
        )
        val a = LinkAssessment(35, ThreatLevel.LOW, indicators, indicators, s)
        assertEquals(WifiAnomalyType.NETWORK_MITM, JoinedNetworkReport.anomalyType(a))
        assertTrue(JoinedNetworkReport.description(a).contains("\"HomeNet\""))
        val factors = JoinedNetworkReport.factors(a)
        assertEquals(2, factors.size)
        assertTrue("strongest first", factors.first().contains("proxy", ignoreCase = true))
        val unreadable = JoinedNetworkReport.technicalDetails(a, gatewayMacReadable = false)
        assertTrue(unreadable.contains("not readable on this install"))
        assertTrue(unreadable.contains("HTTP proxy: 192.168.1.66:3128"))
        val readable = JoinedNetworkReport.technicalDetails(a.copy(snapshot = snapshot()), gatewayMacReadable = true)
        assertTrue(readable.contains("192.168.1.1 at aa:bb:cc:00:00:01"))
        assertEquals(RogueWifiMonitor.AnomalyConfidence.CRITICAL, JoinedNetworkReport.confidence(ThreatLevel.CRITICAL))
        assertEquals(RogueWifiMonitor.AnomalyConfidence.LOW, JoinedNetworkReport.confidence(ThreatLevel.LOW))
    }
}
