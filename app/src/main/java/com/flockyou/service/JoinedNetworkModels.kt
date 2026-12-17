package com.flockyou.service

import com.flockyou.data.model.ThreatLevel

/**
 * Data model of the joined-network (network-layer man-in-the-middle) monitor.
 *
 * Everything here is plain Kotlin: [JoinedNetworkMonitor] turns Android's LinkProperties /
 * NetworkCapabilities / WifiInfo into [LinkSnapshot]s and [JoinedNetworkAnalyzer] works on
 * those only, so the scoring can be unit tested with synthetic link-state sequences.
 */

/** Security of the access point the phone is associated with, ordered by [rank]. */
enum class WifiSecurity(val rank: Int, val label: String) {
    UNKNOWN(-1, "unknown"),
    OPEN(0, "open (no encryption)"),
    WEP(1, "WEP"),
    OWE(2, "Enhanced Open (OWE)"),
    WPA_PSK(3, "WPA/WPA2-Personal"),
    WPA3_SAE(4, "WPA3-Personal"),
    ENTERPRISE(4, "Enterprise (802.1X)");

    /** No usable link-layer confidentiality: anybody in range can read or inject traffic. */
    val isInsecure: Boolean get() = this == OPEN || this == WEP

    companion object {
        /**
         * From `WifiInfo.getCurrentSecurityType()` (API 31+). The literals are the values of
         * the `WifiInfo.SECURITY_TYPE_*` constants; they are written out so this file stays
         * free of Android types.
         */
        fun fromSecurityType(type: Int): WifiSecurity = when (type) {
            0 -> OPEN                 // SECURITY_TYPE_OPEN
            1 -> WEP                  // SECURITY_TYPE_WEP
            2, 7 -> WPA_PSK           // SECURITY_TYPE_PSK, SECURITY_TYPE_WAPI_PSK
            4 -> WPA3_SAE             // SECURITY_TYPE_SAE
            6 -> OWE                  // SECURITY_TYPE_OWE
            // EAP, EAP_WPA3_ENTERPRISE_192_BIT, WAPI_CERT, EAP_WPA3_ENTERPRISE,
            // PASSPOINT_R1_R2, PASSPOINT_R3
            3, 5, 8, 9, 11, 12 -> ENTERPRISE
            else -> UNKNOWN           // SECURITY_TYPE_UNKNOWN (-1), OSEN, DPP
        }

        /**
         * From a scan result capability string such as `[WPA2-PSK-CCMP][RSN-SAE-CCMP][ESS]`
         * (used below API 31). A WPA2/WPA3 transition network is ranked as WPA2 because the
         * string does not say which one the phone negotiated.
         */
        fun fromCapabilities(capabilities: String?): WifiSecurity {
            if (capabilities == null) return UNKNOWN
            val caps = capabilities.uppercase()
            return when {
                caps.contains("EAP") -> ENTERPRISE
                caps.contains("PSK") -> WPA_PSK
                caps.contains("SAE") -> WPA3_SAE
                caps.contains("WEP") -> WEP
                caps.contains("OWE") -> OWE
                else -> OPEN
            }
        }
    }
}

/**
 * One observation of the joined WiFi network. All addresses are textual IP literals without
 * a zone id; MAC addresses are lower case and colon separated.
 */
data class LinkSnapshot(
    val timestampMs: Long,
    /** `Network.getNetworkHandle()`: changes with every new connection, not on a roam. */
    val networkHandle: Long,
    /** Null when the SSID is not readable (no location permission / location off). */
    val ssid: String? = null,
    val bssid: String? = null,
    val security: WifiSecurity = WifiSecurity.UNKNOWN,
    val rssi: Int? = null,
    /** Own addresses with prefix length, e.g. `192.168.1.23/24`. */
    val linkAddresses: List<String> = emptyList(),
    /** Next hops of the default routes (IPv4 and IPv6). */
    val gateways: List<String> = emptyList(),
    /** Neighbour (ARP/NDP) table, IP to MAC. Empty wherever the OS does not let us read it. */
    val neighbors: Map<String, String> = emptyMap(),
    val dnsServers: List<String> = emptyList(),
    /** `LinkProperties.isPrivateDnsActive`; null below API 28. */
    val privateDnsActive: Boolean? = null,
    /** Strict-mode private DNS host name, null in opportunistic mode or when off. */
    val privateDnsServerName: String? = null,
    val validated: Boolean = false,
    val captivePortal: Boolean = false,
    val partialConnectivity: Boolean = false,
    /** `host:port`, or the PAC script URL; null when the network has no proxy. */
    val httpProxy: String? = null,
    /** A VPN network is up on the device. */
    val vpnActive: Boolean = false,
    /** The scan-based evil-twin detector has an open finding for this SSID. */
    val evilTwinReportedForSsid: Boolean = false
) {
    fun gatewayMac(gateway: String): String? = neighbors[gateway]
}

enum class LinkIndicatorCategory(val label: String) {
    GATEWAY("gateway"),
    DNS("DNS"),
    VALIDATION("connectivity validation"),
    ACCESS_POINT("access point"),
    PROXY("proxy"),
    VPN("VPN")
}

/**
 * A single observed change. [weight] is the indicator's contribution to the assessment score;
 * a type counts once however often it fires. Weights are deliberately low for anything a
 * DHCP renewal, a flaky uplink or the user's own settings can cause.
 *
 * [midSession] marks changes seen while joined (as opposed to differences from the remembered
 * fingerprint of the network); a session with such a change is not learned as "known good".
 */
enum class LinkIndicatorType(
    val category: LinkIndicatorCategory,
    val weight: Int,
    val title: String,
    val midSession: Boolean = true
) {
    // --- Gateway ---
    GATEWAY_IP_CHANGED(LinkIndicatorCategory.GATEWAY, 30, "Default gateway changed while connected"),
    GATEWAY_IP_CHANGED_ON_ROAM(LinkIndicatorCategory.GATEWAY, 15, "Default gateway changed after roaming to another access point"),
    GATEWAY_MAC_CHANGED(LinkIndicatorCategory.GATEWAY, 45, "Gateway hardware address changed (ARP/NDP spoofing pattern)"),
    GATEWAY_MAC_DUPLICATE(LinkIndicatorCategory.GATEWAY, 50, "Gateway shares its hardware address with another host (ARP poisoning pattern)"),
    IPV6_ROUTER_APPEARED(LinkIndicatorCategory.GATEWAY, 15, "New IPv6 router announced itself while connected"),
    KNOWN_GATEWAY_DIFFERS(LinkIndicatorCategory.GATEWAY, 15, "Gateway differs from the one remembered for this network", midSession = false),
    KNOWN_GATEWAY_MAC_DIFFERS(LinkIndicatorCategory.GATEWAY, 40, "Gateway hardware address differs from the one remembered for this network", midSession = false),

    // --- DNS ---
    DNS_CHANGED(LinkIndicatorCategory.DNS, 10, "DNS servers changed while connected"),
    DNS_ONLINK_HOST(LinkIndicatorCategory.DNS, 30, "DNS switched to a host on the local network that is not the gateway"),
    DNS_UNKNOWN_RESOLVER(LinkIndicatorCategory.DNS, 15, "DNS switched from a well-known resolver to an unfamiliar public one"),
    DNS_V6_APPEARED(LinkIndicatorCategory.DNS, 10, "IPv6 DNS server appeared while connected"),
    PRIVATE_DNS_DOWNGRADED(LinkIndicatorCategory.DNS, 20, "Encrypted DNS (DNS-over-TLS) stopped being used"),
    PRIVATE_DNS_STRICT_FAILING(LinkIndicatorCategory.DNS, 25, "Strict private DNS can no longer be reached on this network"),
    PRIVATE_DNS_TURNED_OFF(LinkIndicatorCategory.DNS, 5, "Private DNS host name was removed"),
    KNOWN_DNS_DIFFERS(LinkIndicatorCategory.DNS, 10, "DNS servers differ from those remembered for this network", midSession = false),

    // --- Validation / captive portal (results of the OS's own connectivity probes) ---
    VALIDATION_LOST(LinkIndicatorCategory.VALIDATION, 5, "Network lost its validated internet state"),
    CAPTIVE_PORTAL_AFTER_VALIDATION(LinkIndicatorCategory.VALIDATION, 25, "Captive portal appeared on a network that was already validated"),
    CAPTIVE_PORTAL_ON_KNOWN(LinkIndicatorCategory.VALIDATION, 15, "Captive portal on a known network that never had one", midSession = false),
    PARTIAL_CONNECTIVITY(LinkIndicatorCategory.VALIDATION, 10, "Network reports partial connectivity (HTTPS probe failing)"),

    // --- Access point ---
    SECURITY_DOWNGRADE(LinkIndicatorCategory.ACCESS_POINT, 45, "Same network name is now open or WEP (security downgrade)"),
    SECURITY_WEAKENED(LinkIndicatorCategory.ACCESS_POINT, 15, "Network security is weaker than before"),
    ROAM_DIFFERENT_VENDOR(LinkIndicatorCategory.ACCESS_POINT, 10, "Weaker access point is from a different hardware vendor"),
    // The security did not change, only the hardware behind the name. Weak on its own (an
    // extender of another make), so it is LOW alone and adds to everything else. It does not
    // stop learning (midSession = false): a household with a router and an extender of two
    // makes would otherwise be told so at every roam, forever.
    ROAM_TO_NEW_VENDOR(LinkIndicatorCategory.ACCESS_POINT, 15, "Moved to an access point of a hardware vendor not seen before on this network", midSession = false),
    // Below the reporting floor on its own: public network names (eduroam, cafe chains) are
    // served by different hardware at every site. It only adds to something else.
    KNOWN_NAME_NEW_VENDOR(LinkIndicatorCategory.ACCESS_POINT, 5, "Access point hardware vendor not seen before for this network name", midSession = false),
    EVIL_TWIN_CORROBORATION(LinkIndicatorCategory.ACCESS_POINT, 25, "Scan-based detector reported an evil twin for this network name"),

    // --- Proxy / VPN ---
    PROXY_APPEARED(LinkIndicatorCategory.PROXY, 25, "HTTP proxy or PAC script now set on this network"),
    VPN_DROPPED(LinkIndicatorCategory.VPN, 5, "VPN went down while connected")
}

data class LinkIndicator(
    val type: LinkIndicatorType,
    val timestampMs: Long,
    /** Concrete values, e.g. `192.168.1.1: aa:bb:.. -> 11:22:..`. */
    val detail: String
) {
    val text: String get() = if (detail.isEmpty()) type.title else "${type.title}: $detail"
}

/** Result of scoring the indicators that are active for the current session. */
data class LinkAssessment(
    val score: Int,
    val level: ThreatLevel,
    /** All indicators inside the correlation window, oldest first. */
    val indicators: List<LinkIndicator>,
    /** The indicators that triggered this assessment. */
    val newIndicators: List<LinkIndicator>,
    val snapshot: LinkSnapshot
) {
    val categories: Set<LinkIndicatorCategory> get() = indicators.map { it.type.category }.toSet()
}

/**
 * What is remembered about a network that behaved normally, keyed by a hash of
 * SSID + BSSID vendor prefix (see [JoinedNetworkStore.keyFor]). The SSID itself is not stored.
 */
data class NetworkFingerprint(
    val key: String,
    val gateways: List<String> = emptyList(),
    /** Gateway IP to the hardware addresses seen for it (privileged builds only). */
    val gatewayMacs: Map<String, List<String>> = emptyMap(),
    val dnsServers: List<String> = emptyList(),
    /** [WifiSecurity] names seen. */
    val securities: List<String> = emptyList(),
    val proxies: List<String> = emptyList(),
    val captivePortalSeen: Boolean = false,
    val privateDnsWorked: Boolean = false,
    val firstSeenMs: Long = 0L,
    val lastSeenMs: Long = 0L,
    val sessions: Int = 0
) {
    /** Fold a normally behaving session into the fingerprint. Lists stay small and recent. */
    fun mergedWith(s: LinkSnapshot): NetworkFingerprint {
        val macs = gatewayMacs.toMutableMap()
        for (gw in s.gateways) {
            val mac = s.gatewayMac(gw) ?: continue
            macs[gw] = appendBounded(macs[gw].orEmpty(), listOf(mac))
        }
        return copy(
            gateways = appendBounded(gateways, s.gateways),
            gatewayMacs = macs.entries.toList().takeLast(MAX_VALUES).associate { it.key to it.value },
            dnsServers = appendBounded(dnsServers, s.dnsServers),
            securities = if (s.security == WifiSecurity.UNKNOWN) securities
                else appendBounded(securities, listOf(s.security.name)),
            proxies = appendBounded(proxies, listOfNotNull(s.httpProxy)),
            captivePortalSeen = captivePortalSeen || s.captivePortal,
            privateDnsWorked = s.privateDnsActive ?: privateDnsWorked,
            firstSeenMs = if (firstSeenMs == 0L) s.timestampMs else firstSeenMs,
            lastSeenMs = s.timestampMs,
            sessions = sessions + 1
        )
    }

    /**
     * Fold a normally behaving session into the fingerprint of the network NAME (whatever
     * access point vendor): only what holds for every access point of a name, i.e. the
     * security levels seen and whether a captive portal is normal there. Gateways and DNS
     * differ between sites that share a name and are not kept.
     */
    fun mergedNameWide(s: LinkSnapshot): NetworkFingerprint = copy(
        securities = if (s.security == WifiSecurity.UNKNOWN) securities
            else appendBounded(securities, listOf(s.security.name)),
        captivePortalSeen = captivePortalSeen || s.captivePortal,
        firstSeenMs = if (firstSeenMs == 0L) s.timestampMs else firstSeenMs,
        lastSeenMs = s.timestampMs,
        sessions = sessions + 1
    )

    companion object {
        const val MAX_VALUES = 8

        fun appendBounded(old: List<String>, add: List<String>): List<String> =
            (old.filter { it !in add } + add.distinct()).takeLast(MAX_VALUES)
    }
}
