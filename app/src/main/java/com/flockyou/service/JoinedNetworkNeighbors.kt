package com.flockyou.service

import android.os.Build
import android.util.Log
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Reads the kernel neighbour (ARP / NDP) table to learn the gateway's hardware address.
 *
 * Availability by privilege mode:
 * - Sideload, Android 8/9: `/proc/net/arp` is readable.
 * - Sideload, Android 10+: `/proc/net` is closed to apps and (targetSdk 30+, Android 11+)
 *   the netlink neighbour dump behind `ip neigh` is refused. Nothing is attempted; the
 *   gateway-MAC checks are simply absent and the IP / DNS / validation checks carry on.
 * - System / OEM: both sources are tried. Whether they work depends on the SELinux domain
 *   the build runs the app in; after [MAX_FAILURES] refused reads the reader stops trying.
 *
 * Purely local: no packet is sent, the table holds whatever the kernel already resolved.
 */
internal class JoinedNetworkNeighbors(
    private val privileged: Boolean,
    private val sdkInt: Int = Build.VERSION.SDK_INT
) {
    private var failures = 0

    /** False once reading was found to be impossible on this device / install. */
    val available: Boolean
        get() = failures < MAX_FAILURES && (privileged || sdkInt < Build.VERSION_CODES.Q)

    /** IP to MAC for [iface]; empty when the table cannot be read. */
    fun read(iface: String?): Map<String, String> {
        if (!available) return emptyMap()
        val proc = readProcArp(iface)
        val table = when {
            !proc.isNullOrEmpty() -> proc
            privileged -> readIpNeigh(iface) ?: proc
            else -> proc
        }
        // Only a refused read counts against availability; an empty table is a valid answer
        if (table == null) failures++ else failures = 0
        return table.orEmpty()
    }

    /** Null when the file cannot be opened (the normal case for an app on Android 10+). */
    private fun readProcArp(iface: String?): Map<String, String>? = try {
        parseProcNetArp(File("/proc/net/arp").readText(), iface)
    } catch (e: Exception) {
        null
    }

    /** Null when the command is missing, refused or hangs. */
    private fun readIpNeigh(iface: String?): Map<String, String>? {
        var process: Process? = null
        return try {
            val cmd = if (iface != null) arrayOf("ip", "neigh", "show", "dev", iface) else arrayOf("ip", "neigh", "show")
            process = ProcessBuilder(*cmd).redirectErrorStream(true).start()
            val text = process.inputStream.bufferedReader().use { it.readText() }
            if (!process.waitFor(2, TimeUnit.SECONDS) || process.exitValue() != 0) return null
            parseIpNeigh(text)
        } catch (e: Exception) {
            Log.d(TAG, "ip neigh not available: ${e.message}")
            null
        } finally {
            process?.destroy()
        }
    }

    companion object {
        private const val TAG = "JoinedNetworkNeighbors"
        const val MAX_FAILURES = 3

        /**
         * `/proc/net/arp`:
         * ```
         * IP address       HW type     Flags       HW address            Mask     Device
         * 192.168.1.1      0x1         0x2         aa:bb:cc:dd:ee:ff     *        wlan0
         * ```
         * Only complete entries (flag 0x2) of [iface] are returned.
         */
        fun parseProcNetArp(text: String, iface: String?): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            for (line in text.lineSequence().drop(1)) {
                val cols = line.trim().split(Regex("\\s+"))
                if (cols.size < 6) continue
                val flags = cols[2].removePrefix("0x").toIntOrNull(16) ?: continue
                if (flags and 0x2 == 0) continue
                if (iface != null && cols[5] != iface) continue
                val ip = JoinedNetworkAddresses.normalize(cols[0]) ?: continue
                val mac = JoinedNetworkAddresses.normalizeMac(cols[3]) ?: continue
                out[ip] = mac
            }
            return out
        }

        /**
         * `ip neigh show`: `192.168.1.1 dev wlan0 lladdr aa:bb:cc:dd:ee:ff REACHABLE`.
         * Entries without a resolved address (FAILED, INCOMPLETE) are skipped.
         */
        fun parseIpNeigh(text: String): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            for (line in text.lineSequence()) {
                val cols = line.trim().split(Regex("\\s+"))
                val at = cols.indexOf("lladdr")
                if (at < 1 || at + 1 >= cols.size) continue
                val state = cols.last()
                if (state == "FAILED" || state == "INCOMPLETE") continue
                val ip = JoinedNetworkAddresses.normalize(cols[0]) ?: continue
                val mac = JoinedNetworkAddresses.normalizeMac(cols[at + 1]) ?: continue
                out[ip] = mac
            }
            return out
        }
    }
}
