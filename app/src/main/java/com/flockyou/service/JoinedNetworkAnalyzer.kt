package com.flockyou.service

import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.JoinedNetworkAddresses as Addr
import com.flockyou.service.LinkIndicatorType as T

/**
 * Network-layer man-in-the-middle analysis of the WiFi network the phone is joined to.
 *
 * Fed with [LinkSnapshot]s in time order, it compares each one with the previous snapshot of
 * the same connection (mid-session changes), with the last snapshot of the previous
 * connection to the same SSID (reconnect to a weaker access point) and, once per connection,
 * with the remembered [NetworkFingerprint] of the network (first sight is never an alert, a
 * later difference is). The fingerprint is per network name and access point vendor; when
 * the name is known but this vendor's access point is not, the name-wide fingerprint
 * (security levels, captive portal) is used instead, so a copy of a known network on other
 * hardware is not treated as a first sight.
 *
 * Scoring is conservative: every indicator type counts once, the score is the sum of the
 * types active inside [correlationWindowMs], and a single category of evidence cannot reach
 * CRITICAL. A lone DNS change on a DHCP renewal is LOW; a gateway hardware-address change
 * together with a DNS change and a security downgrade is CRITICAL.
 *
 * Not thread safe: call from one thread. No Android types, no I/O.
 */
class JoinedNetworkAnalyzer(
    /** Changes this soon after connecting are link setup (DHCP, then RA, then validation). */
    private val settleMs: Long = 20_000L,
    private val correlationWindowMs: Long = 10 * 60_000L,
    /** Quiet, validated time before a session is folded into the network's fingerprint. */
    private val learnAfterStableMs: Long = 5 * 60_000L,
    /** A reconnect to the same SSID within this time is compared with the old connection. */
    private val reconnectWindowMs: Long = 5 * 60_000L
) {
    data class Result(
        /** Non-null when new indicators fired and the score reaches at least LOW. */
        val assessment: LinkAssessment? = null,
        /** Non-null when the caller should store this as the network's fingerprint. */
        val learn: NetworkFingerprint? = null,
        /** The snapshot [learn] was made from, for the name-wide fingerprint. */
        val learnedFrom: LinkSnapshot? = null
    )

    private class Session(val handle: Long, val ssid: String?, val startMs: Long, var last: LinkSnapshot) {
        var everValidated = last.validated
        var comparedWithKnown = false
        /** Last snapshot of the previous connection to the same SSID, if recent. */
        var prior: LinkSnapshot? = null
        val indicators = mutableListOf<LinkIndicator>()
        val firedKeys = HashSet<String>()
        var tampered = false
        var quietSinceMs = startMs
        var learned = false
    }

    private var session: Session? = null

    /** WiFi went away. The session is kept so that a quick reconnect can be compared with it. */
    fun onDisconnected() {
        // Nothing to do: a new network handle starts a new session in onSnapshot().
    }

    /** Forget everything (data purge). */
    fun reset() {
        session = null
    }

    /**
     * @param keyOf fingerprint key of a snapshot, null when the network cannot be identified
     *   (SSID unreadable); learning is skipped then.
     */
    fun onSnapshot(
        cur: LinkSnapshot,
        known: NetworkFingerprint?,
        keyOf: (LinkSnapshot) -> String? = { null },
        /** Fingerprint of the network name across all access point vendors, if any. */
        knownForName: NetworkFingerprint? = null
    ): Result {
        var s = session
        if (s == null || s.handle != cur.networkHandle || (s.ssid != null && cur.ssid != null && s.ssid != cur.ssid)) {
            val old = s
            s = Session(cur.networkHandle, cur.ssid, cur.timestampMs, cur)
            if (old != null && old.ssid != null && old.ssid == cur.ssid &&
                cur.timestampMs - old.last.timestampMs in 0..reconnectWindowMs
            ) {
                s.prior = old.last
                // Evidence from the connection that was just torn down still correlates
                s.indicators += old.indicators
                s.tampered = old.tampered
            }
            session = s
            return Result()
        }

        if (cur.validated) s.everValidated = true

        // Link setup: addresses, IPv6 routers, DNS and validation arrive one after the other
        if (cur.timestampMs - s.startMs < settleMs) {
            s.last = cur
            return Result()
        }

        val found = mutableListOf<LinkIndicator>()
        if (!s.comparedWithKnown) {
            s.comparedWithKnown = true
            s.prior?.let { prior ->
                accessPointChecks(prior, cur, found)
                gatewayMacChecks(prior, cur, found)
                newVendorCheck(prior, cur, known, found)
            }
            if (known != null) {
                compareWithKnown(cur, known, found)
            } else if (knownForName != null) {
                compareWithKnownName(cur, knownForName, found)
            }
        } else {
            diff(s.last, cur, s.everValidated, found)
            newVendorCheck(s.last, cur, known, found)
        }
        duplicateGatewayMac(cur, found)

        val fresh = found.filter { s.firedKeys.add(it.type.name + "|" + it.detail) }
        s.last = cur

        var assessment: LinkAssessment? = null
        if (fresh.isNotEmpty()) {
            s.indicators += fresh
            // Weak, everyday changes (validation flap, VPN switched off) do not stop learning
            if (fresh.any { it.type.midSession && it.type.weight >= SCORE_LOW }) s.tampered = true
            s.quietSinceMs = cur.timestampMs
            assessment = assess(s, cur, fresh)
        }

        var learn: NetworkFingerprint? = null
        if (!s.learned && !s.tampered && cur.validated && !cur.captivePortal && !cur.partialConnectivity &&
            cur.timestampMs - maxOf(s.quietSinceMs, s.startMs + settleMs) >= learnAfterStableMs
        ) {
            val key = keyOf(cur)
            if (key != null) {
                s.learned = true
                learn = (known ?: NetworkFingerprint(key = key)).mergedWith(cur)
            }
        }
        return Result(assessment, learn, cur.takeIf { learn != null })
    }

    // ==================== Scoring ====================

    private fun assess(s: Session, cur: LinkSnapshot, fresh: List<LinkIndicator>): LinkAssessment? {
        s.indicators.removeAll { cur.timestampMs - it.timestampMs > correlationWindowMs }
        // The scan-based evil-twin finding only counts as support for something seen here
        if (cur.evilTwinReportedForSsid && s.indicators.none { it.type == T.EVIL_TWIN_CORROBORATION }) {
            s.indicators += LinkIndicator(T.EVIL_TWIN_CORROBORATION, cur.timestampMs, cur.ssid.orEmpty())
        }
        val active = s.indicators.toList()
        val score = scoreOf(active)
        val level = levelFor(score, active)
        if (level.severity < ThreatLevel.LOW.severity) return null
        return LinkAssessment(score, level, active, fresh, cur)
    }

    // ==================== Mid-session comparison ====================

    private fun diff(prev: LinkSnapshot, cur: LinkSnapshot, everValidated: Boolean, out: MutableList<LinkIndicator>) {
        val now = cur.timestampMs
        val roamed = prev.bssid != null && cur.bssid != null && !prev.bssid.equals(cur.bssid, ignoreCase = true)

        // --- Gateway IP ---
        for (v6 in listOf(false, true)) {
            val before = prev.gateways.filter { Addr.isV6(it) == v6 }.toSet()
            val after = cur.gateways.filter { Addr.isV6(it) == v6 }.toSet()
            val added = after - before
            val removed = before - after
            if (added.isEmpty()) continue
            if (removed.isNotEmpty()) {
                val type = if (roamed) T.GATEWAY_IP_CHANGED_ON_ROAM else T.GATEWAY_IP_CHANGED
                out += LinkIndicator(type, now, "${removed.joinToString()} -> ${added.joinToString()}")
            } else if (v6) {
                // An extra default router after link setup is what a rogue router advertisement does
                out += LinkIndicator(T.IPV6_ROUTER_APPEARED, now, added.joinToString())
            } else if (before.isNotEmpty()) {
                out += LinkIndicator(T.GATEWAY_IP_CHANGED, now, "added ${added.joinToString()}")
            }
        }

        gatewayMacChecks(prev, cur, out)
        dnsChecks(prev, cur, out)

        // --- Private DNS (DNS-over-TLS) ---
        if (prev.privateDnsActive == true && cur.privateDnsActive == false) {
            if (prev.privateDnsServerName != null && cur.privateDnsServerName == null) {
                out += LinkIndicator(T.PRIVATE_DNS_TURNED_OFF, now, prev.privateDnsServerName)
            } else if (prev.privateDnsServerName == null) {
                out += LinkIndicator(T.PRIVATE_DNS_DOWNGRADED, now, "DNS queries on this network are sent in clear text again")
            }
        }

        // --- Validation state (the OS's own probes) ---
        if (prev.validated && !cur.validated) {
            out += LinkIndicator(T.VALIDATION_LOST, now, "")
            if (cur.privateDnsServerName != null && !cur.captivePortal) {
                out += LinkIndicator(T.PRIVATE_DNS_STRICT_FAILING, now, cur.privateDnsServerName)
            }
        }
        if (!prev.captivePortal && cur.captivePortal && everValidated) {
            out += LinkIndicator(T.CAPTIVE_PORTAL_AFTER_VALIDATION, now, "")
        }
        if (!prev.partialConnectivity && cur.partialConnectivity) {
            out += LinkIndicator(T.PARTIAL_CONNECTIVITY, now, "")
        }

        accessPointChecks(prev, cur, out)

        // --- Proxy / VPN ---
        if (cur.httpProxy != null && cur.httpProxy != prev.httpProxy) {
            out += LinkIndicator(T.PROXY_APPEARED, now, "${prev.httpProxy ?: "none"} -> ${cur.httpProxy}")
        }
        if (prev.vpnActive && !cur.vpnActive) {
            out += LinkIndicator(T.VPN_DROPPED, now, "")
        }
    }

    /** Same gateway IP, different hardware address: what ARP / NDP spoofing looks like. */
    private fun gatewayMacChecks(prev: LinkSnapshot, cur: LinkSnapshot, out: MutableList<LinkIndicator>) {
        for (gw in cur.gateways) {
            if (gw !in prev.gateways) continue
            val before = prev.gatewayMac(gw) ?: continue
            val after = cur.gatewayMac(gw) ?: continue
            if (before != after) {
                out += LinkIndicator(T.GATEWAY_MAC_CHANGED, cur.timestampMs, "$gw: $before -> $after")
            }
        }
    }

    /**
     * The IPv4 gateway and another IPv4 host answering with one hardware address: an ARP
     * poisoner claims the gateway's IP in addition to its own. IPv6 entries are ignored (a
     * router legitimately has several IPv6 addresses on one interface).
     */
    private fun duplicateGatewayMac(cur: LinkSnapshot, out: MutableList<LinkIndicator>) {
        for (gw in cur.gateways) {
            if (Addr.isV6(gw)) continue
            val mac = cur.gatewayMac(gw) ?: continue
            val twin = cur.neighbors.entries.firstOrNull { (ip, m) ->
                m == mac && ip != gw && !Addr.isV6(ip) && ip !in cur.gateways
            } ?: continue
            out += LinkIndicator(T.GATEWAY_MAC_DUPLICATE, cur.timestampMs, "$gw and ${twin.key} both at $mac")
        }
    }

    private fun dnsChecks(prev: LinkSnapshot, cur: LinkSnapshot, out: MutableList<LinkIndicator>) {
        val before = prev.dnsServers.toSet()
        val after = cur.dnsServers.toSet()
        val added = after - before
        if (added.isEmpty()) return
        val removed = before - after
        val now = cur.timestampMs
        var replaced = false

        for (server in added) {
            val v6 = Addr.isV6(server)
            val removedSameFamily = removed.filter { Addr.isV6(it) == v6 }
            val isReplacement = removedSameFamily.isNotEmpty()
            when {
                isGatewayAddress(server, cur) -> if (isReplacement) replaced = true
                // IPv6 additions are handled below: routers often announce a global address
                // of their own as resolver, which is on-link but not the (link-local) gateway
                Addr.isOnLink(server, cur.linkAddresses) && (!v6 || isReplacement) -> {
                    out += LinkIndicator(T.DNS_ONLINK_HOST, now, describeDnsChange(removedSameFamily, server))
                    if (isReplacement) replaced = true
                }
                isReplacement -> {
                    replaced = true
                    val wasTrusted = removedSameFamily.all { it in Addr.WELL_KNOWN_RESOLVERS || isGatewayAddress(it, prev) }
                    if (wasTrusted && !Addr.isPrivate(server) && server !in Addr.WELL_KNOWN_RESOLVERS) {
                        out += LinkIndicator(T.DNS_UNKNOWN_RESOLVER, now, describeDnsChange(removedSameFamily, server))
                    }
                }
                v6 -> out += LinkIndicator(T.DNS_V6_APPEARED, now, server)
                else -> replaced = true // extra IPv4 resolver pushed after link setup
            }
        }
        if (replaced) {
            out += LinkIndicator(T.DNS_CHANGED, now, "${before.joinToString().ifEmpty { "none" }} -> ${after.joinToString()}")
        }
    }

    private fun describeDnsChange(removed: List<String>, added: String): String =
        if (removed.isEmpty()) "added $added" else "${removed.joinToString()} -> $added"

    /** [ip] is a default gateway, or demonstrably another address of the gateway machine. */
    private fun isGatewayAddress(ip: String, s: LinkSnapshot): Boolean {
        if (ip in s.gateways) return true
        val mac = s.neighbors[ip]
        if (mac != null && s.gateways.any { s.gatewayMac(it) == mac }) return true
        if (Addr.isV6(ip)) {
            val iid = Addr.interfaceId(ip)
            if (iid != null && s.gateways.any { Addr.isV6(it) && Addr.interfaceId(it) == iid }) return true
        }
        return false
    }

    /** Weaker security on the same network name, after a roam or a reconnect. */
    private fun accessPointChecks(prev: LinkSnapshot, cur: LinkSnapshot, out: MutableList<LinkIndicator>) {
        val before = prev.security
        val after = cur.security
        if (before == WifiSecurity.UNKNOWN || after == WifiSecurity.UNKNOWN || after.rank >= before.rank) return
        val now = cur.timestampMs
        val detail = "${before.label} -> ${after.label}" +
            if (cur.bssid != null && !cur.bssid.equals(prev.bssid, ignoreCase = true)) " (access point ${prev.bssid ?: "?"} -> ${cur.bssid})" else ""
        out += LinkIndicator(if (after.isInsecure) T.SECURITY_DOWNGRADE else T.SECURITY_WEAKENED, now, detail)
        val oldVendor = Addr.vendorPrefix(prev.bssid)
        val newVendor = Addr.vendorPrefix(cur.bssid)
        if (oldVendor != null && newVendor != null && oldVendor != newVendor) {
            out += LinkIndicator(T.ROAM_DIFFERENT_VENDOR, now, "$oldVendor -> $newVendor")
        }
    }

    /**
     * The phone moved (roam or quick reconnect) to an access point whose vendor prefix is
     * another one and for which nothing is remembered: the hardware behind the name changed.
     * Not raised next to [T.ROAM_DIFFERENT_VENDOR], which says the same about a weaker one.
     *
     * @param known fingerprint of the current access point's name + vendor, null when none
     */
    private fun newVendorCheck(prev: LinkSnapshot, cur: LinkSnapshot, known: NetworkFingerprint?, out: MutableList<LinkIndicator>) {
        if (known != null) return
        if (out.any { it.type == T.ROAM_DIFFERENT_VENDOR || it.type == T.KNOWN_NAME_NEW_VENDOR }) return
        val oldVendor = Addr.vendorPrefix(prev.bssid) ?: return
        val newVendor = Addr.vendorPrefix(cur.bssid) ?: return
        if (oldVendor == newVendor) return
        out += LinkIndicator(T.ROAM_TO_NEW_VENDOR, cur.timestampMs, "$oldVendor -> $newVendor (${prev.bssid} -> ${cur.bssid})")
    }

    // ==================== Comparison with the remembered fingerprint ====================

    /**
     * The network name is known, this access point's vendor is not. Compared with what holds
     * for the name everywhere: its security and whether it shows a captive portal.
     */
    private fun compareWithKnownName(cur: LinkSnapshot, name: NetworkFingerprint, out: MutableList<LinkIndicator>) {
        val now = cur.timestampMs
        val weakestKnown = name.securities
            .mapNotNull { n -> WifiSecurity.entries.firstOrNull { it.name == n } }
            .minByOrNull { it.rank }
        if (weakestKnown != null && cur.security != WifiSecurity.UNKNOWN && cur.security.rank < weakestKnown.rank) {
            out += LinkIndicator(
                if (cur.security.isInsecure) T.SECURITY_DOWNGRADE else T.SECURITY_WEAKENED,
                now, "${weakestKnown.label} -> ${cur.security.label} (access point of another vendor: ${cur.bssid ?: "?"})"
            )
        }
        if (cur.captivePortal && !name.captivePortalSeen) {
            out += LinkIndicator(T.CAPTIVE_PORTAL_ON_KNOWN, now, "")
        }
        if (out.none { it.type == T.ROAM_TO_NEW_VENDOR || it.type == T.ROAM_DIFFERENT_VENDOR }) {
            out += LinkIndicator(T.KNOWN_NAME_NEW_VENDOR, now, Addr.vendorPrefix(cur.bssid).orEmpty())
        }
    }

    private fun compareWithKnown(cur: LinkSnapshot, known: NetworkFingerprint, out: MutableList<LinkIndicator>) {
        val now = cur.timestampMs

        val gw4 = cur.gateways.filterNot(Addr::isV6)
        val known4 = known.gateways.filterNot(Addr::isV6)
        if (gw4.isNotEmpty() && known4.isNotEmpty() && gw4.none { it in known4 }) {
            out += LinkIndicator(T.KNOWN_GATEWAY_DIFFERS, now, "${known4.joinToString()} -> ${gw4.joinToString()}")
        }
        for (gw in cur.gateways) {
            val mac = cur.gatewayMac(gw) ?: continue
            val knownMacs = known.gatewayMacs[gw].orEmpty()
            if (knownMacs.isNotEmpty() && mac !in knownMacs) {
                out += LinkIndicator(T.KNOWN_GATEWAY_MAC_DIFFERS, now, "$gw: ${knownMacs.joinToString()} -> $mac")
            }
        }

        val dns4 = cur.dnsServers.filterNot(Addr::isV6)
        val knownDns4 = known.dnsServers.filterNot(Addr::isV6)
        if (dns4.isNotEmpty() && knownDns4.isNotEmpty() && dns4.none { it in knownDns4 }) {
            out += LinkIndicator(T.KNOWN_DNS_DIFFERS, now, "${knownDns4.joinToString()} -> ${dns4.joinToString()}")
        }
        if (known.dnsServers.isNotEmpty()) {
            dns4.filter { it !in known.dnsServers && !isGatewayAddress(it, cur) && Addr.isOnLink(it, cur.linkAddresses) }
                .forEach { out += LinkIndicator(T.DNS_ONLINK_HOST, now, "new resolver $it") }
        }

        // Compared with the weakest security ever learned, so a network legitimately seen
        // as both WPA2 and WPA3 does not alert on WPA2
        val weakestKnown = known.securities
            .mapNotNull { name -> WifiSecurity.entries.firstOrNull { it.name == name } }
            .minByOrNull { it.rank }
        if (weakestKnown != null && cur.security != WifiSecurity.UNKNOWN && cur.security.rank < weakestKnown.rank) {
            out += LinkIndicator(
                if (cur.security.isInsecure) T.SECURITY_DOWNGRADE else T.SECURITY_WEAKENED,
                now, "${weakestKnown.label} -> ${cur.security.label}"
            )
        }

        if (cur.httpProxy != null && cur.httpProxy !in known.proxies) {
            out += LinkIndicator(T.PROXY_APPEARED, now, "${known.proxies.lastOrNull() ?: "none"} -> ${cur.httpProxy}")
        }
        if (cur.captivePortal && !known.captivePortalSeen) {
            out += LinkIndicator(T.CAPTIVE_PORTAL_ON_KNOWN, now, "")
        }
        if (known.privateDnsWorked && cur.privateDnsActive == false) {
            out += LinkIndicator(T.PRIVATE_DNS_DOWNGRADED, now, "encrypted DNS worked on this network before")
        }
    }

    companion object {
        const val SCORE_LOW = 10
        const val SCORE_MEDIUM = 40
        const val SCORE_HIGH = 70
        const val SCORE_CRITICAL = 100

        /** Each indicator type counts once, so a flapping link cannot add up to an alert. */
        fun scoreOf(indicators: List<LinkIndicator>): Int =
            indicators.map { it.type }.distinct().sumOf { it.weight }

        /**
         * Score bands, limited by how independent the evidence is: one indicator alone is at
         * most MEDIUM, one category of evidence at most HIGH; CRITICAL needs two categories.
         * Indicators that the user or a flaky uplink cause every day (weight below
         * [SCORE_LOW]: validation flap, VPN switched off, private DNS host removed) only ever
         * add to something else; together they are still nothing to report.
         */
        fun levelFor(score: Int, indicators: List<LinkIndicator>): ThreatLevel {
            val types = indicators.map { it.type }.distinct()
            if (types.none { it.weight >= SCORE_LOW }) return ThreatLevel.INFO
            val categories = types.map { it.category }.distinct().size
            val byScore = when {
                score >= SCORE_CRITICAL -> ThreatLevel.CRITICAL
                score >= SCORE_HIGH -> ThreatLevel.HIGH
                score >= SCORE_MEDIUM -> ThreatLevel.MEDIUM
                score >= SCORE_LOW -> ThreatLevel.LOW
                else -> ThreatLevel.INFO
            }
            val cap = when {
                types.size <= 1 -> ThreatLevel.MEDIUM
                categories <= 1 -> ThreatLevel.HIGH
                else -> ThreatLevel.CRITICAL
            }
            return if (byScore.severity > cap.severity) cap else byScore
        }

        /** Map the analyzer score into the app-wide 0-100 threat score band of [level]. */
        fun threatScore(level: ThreatLevel, score: Int): Int {
            val (floor, from, to) = when (level) {
                ThreatLevel.CRITICAL -> Triple(90, SCORE_CRITICAL, SCORE_CRITICAL + 50)
                ThreatLevel.HIGH -> Triple(70, SCORE_HIGH, SCORE_CRITICAL)
                ThreatLevel.MEDIUM -> Triple(50, SCORE_MEDIUM, SCORE_HIGH)
                ThreatLevel.LOW -> Triple(30, SCORE_LOW, SCORE_MEDIUM)
                ThreatLevel.INFO -> Triple(0, 0, SCORE_LOW)
            }
            val width = if (level == ThreatLevel.CRITICAL) 10 else if (level == ThreatLevel.INFO) 29 else 19
            val fraction = ((score - from).coerceIn(0, to - from)).toDouble() / (to - from)
            return floor + (fraction * width).toInt()
        }
    }
}
