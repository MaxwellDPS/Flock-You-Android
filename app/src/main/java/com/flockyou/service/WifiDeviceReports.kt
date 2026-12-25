package com.flockyou.service

/** Which access points are one device, for reports that should come once per device. */
internal object WifiSameDevice {

    /**
     * The two BSSIDs carry the same network name and an address of the same maker
     * ([BssidSiblings.vendorKey]) or of one radio: the bands of one router or base station, or
     * the nodes of one mesh. Without a name only the address itself tells them apart, because
     * two devices bought together can have neighbouring addresses.
     */
    fun sameNetworkAndMaker(ssidA: String, bssidA: String, ssidB: String, bssidB: String): Boolean =
        bssidA.equals(bssidB, ignoreCase = true) || (
            ssidA.isNotEmpty() && ssidA == ssidB &&
                (BssidSiblings.vendorKey(bssidA) == BssidSiblings.vendorKey(bssidB) ||
                    BssidSiblings.looksLikeSameRadio(bssidA, bssidB))
            )

    /** Stricter: same name and addresses derived from one base address ([BssidSiblings.looksLikeSameRadio]). */
    fun sameRadio(ssidA: String, bssidA: String, ssidB: String, bssidB: String): Boolean =
        bssidA.equals(bssidB, ignoreCase = true) ||
            (ssidA == ssidB && BssidSiblings.looksLikeSameRadio(bssidA, bssidB))
}

/**
 * Cooldown per device instead of per BSSID. A device reported within [cooldownMs] is reported
 * again only with a higher rating: a second band, a mesh node or a second kind of evidence of
 * the same strength is the same finding, a stronger one is not held back.
 */
internal class WifiDeviceReports(
    private val cooldownMs: Long,
    private val maxDevices: Int = 512,
    private val sameDevice: (ssidA: String, bssidA: String, ssidB: String, bssidB: String) -> Boolean
) {
    private class Entry(val ssid: String, val bssid: String, val rating: Int, val timeMs: Long)

    private val entries = ArrayList<Entry>()

    /** True (and the cooldown starts) if this device may be reported with [rating] at [nowMs]. */
    @Synchronized
    fun tryReport(ssid: String, bssid: String, rating: Int, nowMs: Long): Boolean {
        // An entry from the future (clock set back) does not hold a device forever
        entries.removeAll { nowMs < it.timeMs || nowMs - it.timeMs >= cooldownMs }
        val index = entries.indexOfFirst { sameDevice(it.ssid, it.bssid, ssid, bssid) }
        if (index >= 0) {
            if (entries[index].rating >= rating) return false
            entries.removeAt(index)
        }
        entries.add(Entry(ssid, bssid, rating, nowMs))
        if (entries.size > maxDevices) entries.removeAt(0)
        return true
    }

    @Synchronized
    fun clear() = entries.clear()
}
