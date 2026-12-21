package com.flockyou.detection.handler

/**
 * Proximity beacon (iBeacon / Eddystone) bookkeeping of [BleDetectionHandler.checkBeaconFrames].
 *
 * Background: a 500 km drive stored 2,132 INFO beacon rows in one day, 28 % of all rows. About
 * 80 % were cars passing on the freeway (their phone-key adverts carry an iBeacon frame), and
 * nearly every one was a single advert burst from one address, heard once and never again. A
 * beacon receives nothing and follows nobody by itself, so such a one-off row tells the user
 * nothing. Two rules, both in [BeaconSightingGate]:
 *
 *  - **held until it recurs:** a beacon identity is stored once it has been heard for
 *    [BeaconSightingGate.PRESENCE_MS] (2 min), or heard again after a silence of at least
 *    [BeaconSightingGate.SIGHTING_GAP_MS] (a second sighting). A beacon placed on the user or
 *    in their car is heard continuously and is stored after 2 min; one at a place the user
 *    returns to, or on a vehicle seen again later, is stored at its second sighting. Only a
 *    beacon heard briefly once is not stored.
 *  - **one row per beacon and place:** a beacon that rotates its address keeps its identity
 *    (proximity UUID, major, minor, name). Re-sightings of a stored identity at the same place
 *    (within [BeaconSightingGate.SAME_PLACE_M] and [BeaconSightingGate.EPISODE_GAP_MS]) are
 *    reported under the address its row was stored with, so the stored row's MAC match merges
 *    them instead of adding a row per address. Major/minor alone are not an identity: different
 *    cars shared a 16-bit minor in the field data, which is why the name is part of the key and
 *    why rows are only joined at the same place. A beacon seen at a new place gets a new row,
 *    so a beacon that travels with the user still shows up at every place.
 */
internal class BeaconSightingGate(
    private val maxEntries: Int = MAX_ENTRIES
) {
    private class Entry(
        val firstHeard: Long,
        var lastHeard: Long,
        var reported: Boolean,
        var rowAddress: String,
        var latitude: Double?,
        var longitude: Double?
    )

    private val entries = LinkedHashMap<String, Entry>()

    /**
     * The address to report this advert of [identity] under, or null to hold it back (first
     * sighting, not yet heard for [PRESENCE_MS]).
     */
    @Synchronized
    fun rowAddressFor(
        identity: String,
        address: String,
        now: Long,
        latitude: Double?,
        longitude: Double?
    ): String? {
        val entry = entries[identity]
        if (entry == null) {
            if (entries.size >= maxEntries) evictOldest()
            entries[identity] = Entry(now, now, false, address, latitude, longitude)
            return null
        }
        val gap = now - entry.lastHeard
        val qualifies = entry.reported || gap >= SIGHTING_GAP_MS || now - entry.firstHeard >= PRESENCE_MS
        val joinRow = entry.reported && gap <= EPISODE_GAP_MS &&
            samePlace(entry.latitude, entry.longitude, latitude, longitude)
        val row = if (joinRow) entry.rowAddress else address
        entry.lastHeard = now
        entry.latitude = latitude
        entry.longitude = longitude
        if (!qualifies) return null
        entry.reported = true
        entry.rowAddress = row
        return row
    }

    /** Forget identities not heard for [RETAIN_MS]. */
    @Synchronized
    fun prune(now: Long) {
        entries.entries.removeIf { now - it.value.lastHeard > RETAIN_MS }
    }

    @Synchronized
    fun clear() = entries.clear()

    val size: Int
        @Synchronized get() = entries.size

    private fun evictOldest() {
        val oldest = entries.entries.minByOrNull { it.value.lastHeard } ?: return
        entries.remove(oldest.key)
    }

    companion object {
        /** Heard for this long in one stretch: stored (a beacon on the user or in their car). */
        const val PRESENCE_MS = 2 * 60_000L

        /** Heard again after at least this much silence: a second sighting, stored. */
        const val SIGHTING_GAP_MS = 60_000L

        /** Re-sightings within this gap at the same place join the stored row. */
        const val EPISODE_GAP_MS = 10 * 60_000L

        /** "Same place" for joining rows; with no position on either side rows are not joined. */
        const val SAME_PLACE_M = 250.0

        /** Kept a day, so a vehicle or beacon seen again hours later counts as a second sighting. */
        const val RETAIN_MS = 24 * 60 * 60_000L

        /** Upper bound of remembered identities (a busy day of driving is a few thousand). */
        const val MAX_ENTRIES = 20_000

        /** What stays the same across address rotations of one beacon. */
        fun identityOf(frame: BeaconFrame, deviceName: String?, address: String): String = when (frame) {
            is BeaconFrame.IBeacon ->
                "ib|${frame.proximityUuid}|${frame.major}|${frame.minor}|${deviceName?.trim()?.lowercase().orEmpty()}"
            // Only the frame type is parsed, so the address is the identity
            is BeaconFrame.Eddystone -> "ed|${frame.kind}|${address.uppercase()}"
        }

        internal fun samePlace(lat1: Double?, lon1: Double?, lat2: Double?, lon2: Double?): Boolean {
            if (lat1 == null || lon1 == null || lat2 == null || lon2 == null) return false
            val r = 6_371_000.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
                Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) *
                Math.sin(dLon / 2) * Math.sin(dLon / 2)
            return 2 * r * Math.asin(Math.sqrt(a)) <= SAME_PLACE_M
        }
    }
}

/**
 * Vehicle phone-key adverts that carry an iBeacon frame. They were stored as "retail beacons";
 * they mark a car, not a shop. Still INFO beacon rows (a car parked or driving near the user),
 * labelled for what they are.
 */
internal object VehicleKeyBeacons {

    data class Match(val maker: String, val description: String)

    /**
     * Tesla BLE local name: "S" + the first 8 bytes of SHA-1(VIN) as 16 lower-case hex + "C".
     * Source: github.com/teslamotors/vehicle-command, pkg/connector/ble/ble.go,
     * `VehicleLocalName` (format "S%02xC" over digest[:8]), read 2026-12-20.
     */
    private val TESLA_LOCAL_NAME = Regex("^S[0-9a-f]{16}C$")

    /**
     * iBeacon proximity UUID that every advert with a Tesla local name carried in a field
     * capture (1,094 of 1,094, each a different car), also seen on unnamed adverts of the same
     * kind. Field-observed, not from a published registry: used only for the label.
     */
    const val TESLA_PHONE_KEY_PROXIMITY_UUID = "74278BDA-B644-4520-8F0C-720EAF059935"

    /** Rivian vehicles name their phone-key advert this way (self-describing). */
    private val RIVIAN_PHONE_KEY_NAME = Regex("(?i)^rivian phone key$")

    fun match(deviceName: String?, frame: BeaconFrame): Match? {
        val name = deviceName?.trim().orEmpty()
        return when {
            TESLA_LOCAL_NAME.matches(name) ||
                (frame is BeaconFrame.IBeacon && frame.proximityUuid.equals(TESLA_PHONE_KEY_PROXIMITY_UUID, ignoreCase = true)) ->
                Match("Tesla (vehicle phone key)", "Tesla vehicle phone-key advert - a car nearby, not a shop beacon")
            RIVIAN_PHONE_KEY_NAME.matches(name) ->
                Match("Rivian (vehicle phone key)", "Rivian vehicle phone-key advert - a car nearby, not a shop beacon")
            else -> null
        }
    }
}
