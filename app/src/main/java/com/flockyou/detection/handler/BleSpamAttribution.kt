package com.flockyou.detection.handler

/**
 * Pure helpers that decide which advertisements count towards BLE spam detection and which
 * source (if any) a confirmed spam detection is attributed to.
 *
 * Background (issue #21): the aggregate spam counters include every Apple accessory / Fast Pair
 * advertisement in range, so the user's own earbuds were both inflating the event count and,
 * being the most frequent MAC, getting blamed as the "Flipper". A spammer and a genuine
 * accessory differ in two observable ways:
 *
 *  - a genuine accessory keeps one address for far longer than the detection window and keeps
 *    advertising the same model / name;
 *  - a spammer either rotates a random address on every packet (so each address is brand new)
 *    or keeps one address while cycling through many different payloads / names.
 *
 * Only the first kind is excluded. A fixed-address spammer that cycles payloads or names is
 * still counted, so this does not hide real attacks.
 */
internal object BleSpamAttribution {

    /**
     * A long-lived address may show this many distinct payload signatures inside one window and
     * still be treated as a genuine accessory (e.g. AirPods switching between in-case / in-ear
     * status frames). Spam tools cycle through dozens.
     */
    const val MAX_STABLE_PAYLOAD_SIGNATURES = 3

    /** Hex characters of manufacturer data that identify the frame type and device model. */
    private const val PAYLOAD_SIGNATURE_HEX_CHARS = 10

    /** Who a confirmed spam detection should be attributed to. */
    data class Attribution(
        /** Source address, or null when the spam comes from several (randomised) addresses. */
        val macAddress: String?,
        /** Advertised name of the single source, null for multi-source spam. */
        val deviceName: String?,
        /** Median RSSI of the spam events, null when no event carried an RSSI. */
        val rssi: Int?,
        /** Number of distinct source addresses among the spam events. */
        val sourceCount: Int
    ) {
        val isMultiSource: Boolean get() = sourceCount > 1
    }

    /** Frame type + model portion of the payload; stable for a genuine accessory. */
    fun payloadSignature(manufacturerData: String): String =
        manufacturerData.take(PAYLOAD_SIGNATURE_HEX_CHARS).uppercase()

    /**
     * True when [events] (all from one address, inside the window) look like a genuine
     * accessory: the address has been present for longer than [windowMs] and its adverts are
     * consistent (few payload signatures, at most one name).
     *
     * @param firstSeen when this address started its current uninterrupted presence
     */
    fun isSteadyAccessory(
        events: List<BleSpamEvent>,
        firstSeen: Long?,
        now: Long,
        windowMs: Long
    ): Boolean {
        if (firstSeen == null || now - firstSeen <= windowMs) return false
        val signatures = events.mapTo(HashSet()) { payloadSignature(it.manufacturerData) }
        // No payload to compare (e.g. Fast Pair without captured service data): consistency
        // cannot be shown, so never exclude the address as a steady accessory.
        if (signatures.all { it.isEmpty() }) return false
        if (signatures.size > MAX_STABLE_PAYLOAD_SIGNATURES) return false
        val names = events.mapNotNullTo(HashSet()) { it.deviceName }
        return names.size <= 1
    }

    /**
     * Drop events that should not count as spam: adverts from the user's own bonded devices and
     * from steady, long-lived accessories (see [isSteadyAccessory]).
     *
     * @param firstSeenByMac start of each address's current uninterrupted presence
     * @param bondedMacs addresses of devices paired with this phone (upper-case)
     */
    fun spamCandidates(
        events: List<BleSpamEvent>,
        firstSeenByMac: Map<String, Long>,
        now: Long,
        windowMs: Long,
        bondedMacs: Set<String> = emptySet()
    ): List<BleSpamEvent> {
        if (events.isEmpty()) return events
        val excluded = events.groupBy { it.macAddress }
            .filter { (mac, macEvents) ->
                mac.uppercase() in bondedMacs ||
                    isSteadyAccessory(macEvents, firstSeenByMac[mac], now, windowMs)
            }
            .keys
        return if (excluded.isEmpty()) events else events.filter { it.macAddress !in excluded }
    }

    /**
     * Attribute confirmed spam. One source address: that address, its latest name and its
     * median RSSI. Several addresses: no single address (the spammer is rotating random
     * addresses, so naming one of them would be arbitrary) and the median RSSI of all events.
     */
    fun attribute(events: List<BleSpamEvent>): Attribution {
        val sources = events.mapTo(LinkedHashSet()) { it.macAddress }
        val rssi = medianRssi(events)
        return if (sources.size == 1) {
            Attribution(
                macAddress = sources.first(),
                deviceName = events.lastOrNull { it.deviceName != null }?.deviceName,
                rssi = rssi,
                sourceCount = 1
            )
        } else {
            Attribution(macAddress = null, deviceName = null, rssi = rssi, sourceCount = sources.size)
        }
    }

    /** Median of the RSSI values present on [events] (lower median for an even count). */
    fun medianRssi(events: List<BleSpamEvent>): Int? {
        val values = events.mapNotNull { it.rssi }.sorted()
        if (values.isEmpty()) return null
        return values[(values.size - 1) / 2]
    }
}

/**
 * Remembers how long each advertising address has been continuously present, so
 * [BleSpamAttribution.spamCandidates] can tell a long-lived accessory from a fresh random
 * address. Presence restarts after a gap longer than [windowMs].
 */
internal class BleSpamSourceTracker(private val windowMs: Long) {

    private class Presence(@Volatile var firstSeen: Long, @Volatile var lastSeen: Long)

    private val presence = java.util.concurrent.ConcurrentHashMap<String, Presence>()

    fun noteSeen(macAddress: String, now: Long) {
        val entry = presence.getOrPut(macAddress) { Presence(now, now) }
        if (now - entry.lastSeen > windowMs) entry.firstSeen = now
        entry.lastSeen = now
    }

    /** Start of the current uninterrupted presence of every address still being seen. */
    fun firstSeenSnapshot(now: Long): Map<String, Long> {
        val result = HashMap<String, Long>()
        for ((mac, entry) in presence) {
            if (now - entry.lastSeen <= windowMs) result[mac] = entry.firstSeen
        }
        return result
    }

    /** Forget addresses that have not advertised for longer than the window. */
    fun prune(now: Long) {
        presence.entries.removeIf { now - it.value.lastSeen > windowMs }
    }

    fun clear() = presence.clear()

    val size: Int get() = presence.size
}
