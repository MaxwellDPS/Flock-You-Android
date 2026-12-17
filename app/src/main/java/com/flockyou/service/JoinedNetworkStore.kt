package com.flockyou.service

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.security.MessageDigest

/**
 * Per-network memory of the "known good" gateway / DNS / security fingerprint, so that the
 * first time a network is seen is not an alert but a later change is.
 *
 * An app-private JSON file (no Room table, read and written by the `:scanning` process only).
 * Entries are keyed by a SHA-256 of SSID + BSSID vendor prefix; the SSID is not stored. Two
 * more kinds of entry share the file and its rules: one per network name across vendors
 * ([nameKeyFor]: security levels and captive portal only) and one per access point the phone
 * has been connected to ([bssidKeyFor]: nothing but the hashed address and times; it lets the
 * following-network detection leave the user's own networks alone across restarts). The
 * file lives in `filesDir`, which the nuke wipes; [clear] is called by the data purges.
 *
 * With [persist] false (ephemeral mode) nothing is read from or written to disk.
 */
class JoinedNetworkStore(private val file: File?, persist: Boolean = true) {

    @Volatile
    var persist: Boolean = persist
        private set

    /**
     * Nothing is written while set, and nothing is deleted: the stored privacy settings are
     * not known yet. The first save after it is cleared writes everything.
     */
    @Volatile
    var holdWrites: Boolean = false

    /**
     * Switch between disk and memory-only operation.
     *
     * To memory only (ephemeral mode on): the file is deleted, nothing stays on disk. Back to
     * disk (ephemeral mode off): the networks remembered meanwhile are forgotten, so that what
     * was observed in ephemeral mode is not written by the next save.
     */
    @Synchronized
    fun setPersist(value: Boolean) {
        if (value == persist) return
        persist = value
        if (value) {
            entries.clear()
            loaded = false
        } else {
            ensureLoadedFromMemory()
            try {
                file?.delete()
                file?.let { File(it.parentFile, it.name + ".tmp").delete() }
            } catch (e: Exception) {
                // Nothing else to do
            }
        }
    }

    /** Nothing more is read from the file once it is being deleted. */
    private fun ensureLoadedFromMemory() {
        loaded = true
    }

    private val gson = Gson()
    private val entries = LinkedHashMap<String, NetworkFingerprint>()
    private var loaded = false

    @Synchronized
    fun get(key: String): NetworkFingerprint? {
        ensureLoaded()
        return entries[key]
    }

    @Synchronized
    fun put(fingerprint: NetworkFingerprint) {
        ensureLoaded()
        entries[fingerprint.key] = fingerprint
        if (entries.size > MAX_NETWORKS) {
            entries.values.sortedBy { it.lastSeenMs }.take(entries.size - MAX_NETWORKS)
                .forEach { entries.remove(it.key) }
        }
        save()
    }

    /**
     * Remember that the phone was connected to [bssid]. Kept as an entry of its own under a
     * hash of the address ([bssidKeyFor]); the address itself is not stored. Rewritten at most
     * once per [JOINED_TOUCH_MS] while the phone stays on the access point.
     */
    @Synchronized
    fun noteJoinedBssid(bssid: String?, nowMs: Long) {
        val key = bssidKeyFor(bssid) ?: return
        ensureLoaded()
        val old = entries[key]
        if (old != null && nowMs - old.lastSeenMs in 0 until JOINED_TOUCH_MS) return
        put(
            (old ?: NetworkFingerprint(key = key, firstSeenMs = nowMs)).copy(
                lastSeenMs = nowMs, sessions = (old?.sessions ?: 0) + 1
            )
        )
    }

    /** True when [bssid] was noted as joined ([noteJoinedBssid]) before [beforeMs]. */
    @Synchronized
    fun wasJoinedBefore(bssid: String?, beforeMs: Long): Boolean {
        val key = bssidKeyFor(bssid) ?: return false
        ensureLoaded()
        return entries[key]?.let { it.firstSeenMs < beforeMs } ?: false
    }

    @Synchronized
    fun size(): Int {
        ensureLoaded()
        return entries.size
    }

    /** Forget every network, in memory and on disk. */
    @Synchronized
    fun clear() {
        entries.clear()
        loaded = true
        try {
            file?.delete()
        } catch (e: Exception) {
            // Nothing else to do: the next save overwrites it
        }
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val f = file?.takeIf { persist && it.exists() } ?: return
        try {
            val type = object : TypeToken<List<NetworkFingerprint>>() {}.type
            val list: List<NetworkFingerprint?>? = gson.fromJson(f.readText(), type)
            list.orEmpty().filterNotNull().forEach { raw ->
                // Gson bypasses the constructor: a field missing from the file is null here
                // whatever the Kotlin type says
                sanitize(raw)?.let { entries[it.key] = it }
            }
        } catch (e: Exception) {
            // Corrupt file: start again; networks are simply learned anew
            entries.clear()
        }
    }

    @Suppress("SENSELESS_COMPARISON", "USELESS_ELVIS")
    private fun sanitize(f: NetworkFingerprint): NetworkFingerprint? {
        if (f.key == null) return null
        return NetworkFingerprint(
            key = f.key,
            gateways = f.gateways ?: emptyList(),
            gatewayMacs = (f.gatewayMacs ?: emptyMap()).filterValues { it != null },
            dnsServers = f.dnsServers ?: emptyList(),
            securities = f.securities ?: emptyList(),
            proxies = f.proxies ?: emptyList(),
            captivePortalSeen = f.captivePortalSeen,
            privateDnsWorked = f.privateDnsWorked,
            firstSeenMs = f.firstSeenMs,
            lastSeenMs = f.lastSeenMs,
            sessions = f.sessions
        )
    }

    private fun save() {
        val f = file?.takeIf { persist && !holdWrites } ?: return
        try {
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(gson.toJson(entries.values.toList()))
            if (!tmp.renameTo(f)) {
                f.writeText(tmp.readText())
                tmp.delete()
            }
        } catch (e: Exception) {
            // Memory copy stays valid for this process lifetime
        }
    }

    companion object {
        const val FILE_NAME = "joined_network_fingerprints.json"
        /** All three kinds of entry together (network + vendor, network name, joined access point). */
        const val MAX_NETWORKS = 400
        const val JOINED_TOUCH_MS = 24 * 60 * 60_000L

        /** Key of a network name across access point vendors; null when the SSID is not readable. */
        fun nameKeyFor(ssid: String?): String? {
            if (ssid.isNullOrEmpty()) return null
            val digest = MessageDigest.getInstance("SHA-256").digest("name|$ssid".toByteArray(Charsets.UTF_8))
            return "n" + digest.joinToString("") { "%02x".format(it) }
        }

        /** Key of one joined access point; null when the BSSID is not readable. */
        fun bssidKeyFor(bssid: String?): String? {
            val mac = JoinedNetworkAddresses.normalizeMac(bssid) ?: return null
            val digest = MessageDigest.getInstance("SHA-256").digest("ap|$mac".toByteArray(Charsets.UTF_8))
            return "b" + digest.joinToString("") { "%02x".format(it) }
        }

        /**
         * Key of a network: hash of SSID + BSSID vendor prefix. Null when the SSID or BSSID is
         * not readable (no location permission), in which case nothing is remembered.
         */
        fun keyFor(ssid: String?, bssid: String?): String? {
            if (ssid.isNullOrEmpty()) return null
            val vendor = JoinedNetworkAddresses.vendorPrefix(bssid) ?: return null
            val digest = MessageDigest.getInstance("SHA-256").digest("$ssid|$vendor".toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}
