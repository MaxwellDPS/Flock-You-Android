package com.flockyou.service

import java.net.InetAddress

/**
 * IP / MAC helpers of the joined-network monitor. Pure JVM code; nothing here resolves a
 * name or opens a socket (only IP literals are ever handed to [InetAddress]).
 */
internal object JoinedNetworkAddresses {

    // Declared first: the resolver set below is normalised with them during initialisation.
    private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
    private val IPV6 = Regex("^[0-9a-fA-F:]*:[0-9a-fA-F:.]*$")

    /**
     * Public resolvers a user or router is commonly configured with. A DNS server from this
     * list being replaced by an unfamiliar one is reported; nothing is ever sent to them.
     * Addresses as published by the operators: Google Public DNS
     * (developers.google.com/speed/public-dns), Cloudflare 1.1.1.1 (one.one.one.one),
     * Quad9 (quad9.net), OpenDNS (opendns.com/setupguide).
     */
    val WELL_KNOWN_RESOLVERS: Set<String> = setOf(
        "8.8.8.8", "8.8.4.4", "2001:4860:4860::8888", "2001:4860:4860::8844",
        "1.1.1.1", "1.0.0.1", "2606:4700:4700::1111", "2606:4700:4700::1001",
        "9.9.9.9", "149.112.112.112", "2620:fe::fe", "2620:fe::9",
        "208.67.222.222", "208.67.220.220"
    ).mapNotNull { normalize(it) }.toSet()

    /** Address bytes of an IP literal (zone id ignored); null for anything else. */
    fun parse(ip: String?): ByteArray? {
        val s = ip?.trim()?.substringBefore('%') ?: return null
        // Only literals reach InetAddress: anything else would be treated as a host name
        // and resolved, which this monitor must never do.
        val isV4 = IPV4.matches(s) && s.split('.').all { it.toInt() <= 255 }
        if (!isV4 && !IPV6.matches(s)) return null
        return try {
            InetAddress.getByName(s).address
        } catch (e: Exception) {
            null
        }
    }

    /** Canonical textual form (no zone id, compressed lower-case IPv6); null if not an IP. */
    fun normalize(ip: String?): String? {
        val bytes = parse(ip) ?: return null
        return try {
            InetAddress.getByAddress(bytes).hostAddress?.substringBefore('%')?.let(::compressV6)
        } catch (e: Exception) {
            null
        }
    }

    /** Java prints IPv6 uncompressed (`fe80:0:0:0:0:0:0:1`); collapse the longest zero run. */
    private fun compressV6(s: String): String {
        if (!s.contains(':')) return s
        val groups = s.lowercase().split(':')
        var bestStart = -1
        var bestLen = 0
        var i = 0
        while (i < groups.size) {
            if (groups[i] == "0") {
                var j = i
                while (j < groups.size && groups[j] == "0") j++
                if (j - i > bestLen) { bestStart = i; bestLen = j - i }
                i = j
            } else i++
        }
        if (bestLen < 2) return groups.joinToString(":")
        val head = groups.subList(0, bestStart).joinToString(":")
        val tail = groups.subList(bestStart + bestLen, groups.size).joinToString(":")
        return "$head::$tail"
    }

    fun isV6(ip: String): Boolean = ip.contains(':')

    fun isLinkLocalV6(ip: String): Boolean {
        val b = parse(ip) ?: return false
        return b.size == 16 && (b[0].toInt() and 0xFF) == 0xFE && (b[1].toInt() and 0xC0) == 0x80
    }

    /** RFC 1918 / CGNAT / link-local IPv4, unique-local or link-local IPv6. */
    fun isPrivate(ip: String): Boolean {
        val b = parse(ip) ?: return false
        if (b.size == 4) {
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            return b0 == 10 || (b0 == 172 && b1 in 16..31) || (b0 == 192 && b1 == 168) ||
                (b0 == 100 && b1 in 64..127) || (b0 == 169 && b1 == 254) || b0 == 127
        }
        val b0 = b[0].toInt() and 0xFF
        return (b0 and 0xFE) == 0xFC || isLinkLocalV6(ip)
    }

    /** True when [ip] is inside one of the interface's own prefixes (`addr/len`). */
    fun isOnLink(ip: String, linkAddresses: List<String>): Boolean {
        val target = parse(ip) ?: return false
        if (isLinkLocalV6(ip)) return true
        for (la in linkAddresses) {
            val addr = parse(la.substringBefore('/')) ?: continue
            val prefix = la.substringAfter('/', "").toIntOrNull() ?: continue
            if (addr.size != target.size || prefix <= 0 || prefix > addr.size * 8) continue
            if (prefixMatches(addr, target, prefix)) return true
        }
        return false
    }

    private fun prefixMatches(a: ByteArray, b: ByteArray, prefix: Int): Boolean {
        val full = prefix / 8
        for (i in 0 until full) if (a[i] != b[i]) return false
        val rest = prefix % 8
        if (rest == 0) return true
        val mask = (0xFF shl (8 - rest)) and 0xFF
        return (a[full].toInt() and mask) == (b[full].toInt() and mask)
    }

    /** Lower 64 bits of an IPv6 address as hex, to recognise one router's several addresses. */
    fun interfaceId(ip: String): String? {
        val b = parse(ip) ?: return null
        if (b.size != 16) return null
        return b.copyOfRange(8, 16).joinToString("") { "%02x".format(it) }
    }

    /** Lower-case colon separated MAC, or null when malformed / all zero. */
    fun normalizeMac(mac: String?): String? {
        val m = mac?.trim()?.lowercase()?.replace('-', ':') ?: return null
        if (!Regex("^([0-9a-f]{2}:){5}[0-9a-f]{2}$").matches(m)) return null
        if (m == "00:00:00:00:00:00") return null
        return m
    }

    /**
     * Vendor prefix of a BSSID with the locally-administered bit cleared: access points derive
     * the BSSIDs of extra radios / virtual networks by setting that bit, which must not look
     * like a different vendor.
     */
    fun vendorPrefix(bssid: String?): String? {
        val m = normalizeMac(bssid) ?: return null
        val first = m.substring(0, 2).toInt(16) and 0xFD
        return "%02x".format(first) + m.substring(2, 8)
    }
}
