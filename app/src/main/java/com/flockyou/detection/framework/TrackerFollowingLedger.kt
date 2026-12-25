package com.flockyou.detection.framework

import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Per-device sighting history of consumer trackers: the one source of "seen at N distinct
 * locations" for both the tracker row (BleTrackerAnalysis) and the Following Pattern card
 * (CrossDomainAnalyzer).
 *
 * ## Device identity across address rotation
 * A tracker is first known by its address. A new address is linked to an existing device only
 * on evidence of a hand-over, and only when exactly one device fits:
 *  - same device type and same advert format family ([record] `family`, e.g. the Find My
 *    message type + length octets; format, not identity);
 *  - no overlap: the old address was last heard before the new address was first heard, at
 *    most [handoverMaxGapMs] earlier, and has stayed silent since for at least
 *    [confirmSilenceMs] (sightings are recorded about every 30 s per address, so a shorter
 *    silence does not show that the old address is gone). The link is therefore made on a
 *    later sighting of the new address, not on its first one;
 *  - consistent signal: the new address's first RSSI within [handoverMaxRssiDeltaDb] of the
 *    old address's last RSSI.
 * Kept apart (no link, or an existing link undone):
 *  - two or more devices fit the hand-over (ambiguous);
 *  - another new address of the same family appeared in the same hand-over window with a
 *    fitting RSSI: it is not known which of the two is the successor;
 *  - the old address is heard again after the link: both were present at the same time, so
 *    they are two devices; the link and everything after it is split off.
 *
 * Second chance, for a device that travels with the user ([tryLinkTravellingPredecessor]): in
 * traffic there is nearly always a passing stranger that fits the same hand-over, and a single
 * RSSI reading in a moving car swings by more than the limit. On a 2026-12-21 drive one laptop
 * in the car was split at about half of its rotations, so an address started again at one place
 * and was rated MEDIUM while the device had been following for hours. Once the new address has itself been
 * heard at two places, only devices that also travelled are considered, on both sides, and
 * typical signal levels are compared instead of single readings. Two that fit are still kept
 * apart, and an old address that is heard again still splits the link.
 *
 * When it is not known, addresses stay separate devices. A following count built on merged
 * strangers would be false; a single unlinked device still reaches its own count once that
 * device itself is seen across places.
 *
 * ## Distinct locations
 * [DistinctPlaces]: a sighting counts as a new place when it is more than [placeRadiusMeters]
 * from every place already counted and at least [placeMinIntervalMs] after the last counted
 * place (the rule BleTrackerAnalysis has always used).
 *
 * Thread-safe; bounded per device and by age.
 */
@Singleton
class TrackerFollowingLedger(
    private val handoverMaxGapMs: Long,
    private val handoverMaxRssiDeltaDb: Int,
    private val confirmSilenceMs: Long,
    private val placeRadiusMeters: Double,
    private val placeMinIntervalMs: Long,
    private val maxAgeMs: Long,
    private val presenceGapMs: Long,
    private val maxSightingsPerDevice: Int,
    private val linkProbationMs: Long = DEFAULT_LINK_PROBATION_MS
) {
    @Inject
    constructor() : this(
        handoverMaxGapMs = DEFAULT_HANDOVER_MAX_GAP_MS,
        handoverMaxRssiDeltaDb = DEFAULT_HANDOVER_MAX_RSSI_DELTA_DB,
        confirmSilenceMs = DEFAULT_CONFIRM_SILENCE_MS,
        placeRadiusMeters = DistinctPlaces.DEFAULT_RADIUS_METERS,
        placeMinIntervalMs = DistinctPlaces.DEFAULT_MIN_INTERVAL_MS,
        maxAgeMs = DEFAULT_MAX_AGE_MS,
        presenceGapMs = DEFAULT_PRESENCE_GAP_MS,
        maxSightingsPerDevice = DEFAULT_MAX_SIGHTINGS
    )

    data class Sighting(
        val mac: String,
        val timestamp: Long,
        val latitude: Double?,
        val longitude: Double?,
        val rssi: Int,
        /** Horizontal accuracy of the position fix in metres; null when not known. */
        val accuracyMeters: Float? = null,
        /** Last motion known at the time of the sighting, as [MotionStamp] writes it. */
        val lastMotionAt: Long? = null
    )

    /** What is known about the device behind one address. */
    data class Summary(
        /** Stable for the device while its addresses stay linked. */
        val deviceKey: String,
        /** Addresses of the device, oldest first. */
        val addresses: List<String>,
        /** All retained sightings of the device, oldest first. */
        val sightings: List<Sighting>,
        /** The sightings that count as distinct places ([DistinctPlaces]). */
        val places: List<Sighting>,
        /** Start of the current continuous presence (restarts after [presenceGapMs] silence). */
        val presenceStart: Long,
        val firstSeen: Long,
        val lastSeen: Long,
        /**
         * Identity for the stored detection row ([TrackerDeviceKey]): the key of the device's
         * first address, inherited by every address linked to it. A split-off device gets the
         * key of its own first address, so a broken link never shares a key.
         */
        val stableKey: String? = null
    ) {
        val distinctPlaces: Int get() = places.size
    }

    /**
     * How the detection row of one sighting is to be identified ([rowIdentity]).
     *
     * @property deviceKey [TrackerDeviceKey] of the device (see [Summary.stableKey])
     * @property awaitingHandover the address is new and may turn out to be the successor of a
     *   device that went silent just before it appeared; whether it is, is known at the latest
     *   [confirmSilenceMs] after that silence began. A row stored before that would be a row
     *   of its own, which the next sightings (matched by address first) would keep using.
     */
    data class RowIdentity(val deviceKey: String, val awaitingHandover: Boolean)

    private class Segment(val mac: String, val firstSeen: Long, var lastSeen: Long, var lastRssi: Int)

    private class Device(val key: String, val type: String, val family: String, val rootAddress: String) {
        val chain = ArrayList<Segment>()
        val sightings = ArrayList<Sighting>()
        /** Time the newest segment was linked by hand-over; null when it was not linked. */
        var lastLinkAt: Long? = null
        val newest: Segment get() = chain.last()
    }

    private val lock = Any()
    private val byMac = HashMap<String, Device>()
    private var nextKey = 0L

    /**
     * Record one sighting of a tracker at [mac]. [type] is the device type name, [family] the
     * advert format family (see class doc). Returns the device key.
     */
    fun record(
        mac: String,
        type: String,
        family: String,
        rssi: Int,
        latitude: Double?,
        longitude: Double?,
        now: Long,
        accuracyMeters: Float? = null,
        lastMotionAt: Long? = null
    ): String = synchronized(lock) {
        val address = mac.trim().uppercase()
        val known = byMac[address]
        val device: Device
        if (known != null) {
            device = known
            val index = device.chain.indexOfFirst { it.mac == address }
            if (index < device.chain.size - 1) {
                // An older address is heard again after a successor was linked: the two were
                // present together, so they are different devices. Split the link off.
                splitAfter(device, index)
            }
        } else {
            device = Device(newKey(), type, family, address)
            device.chain.add(Segment(address, now, now, rssi))
            byMac[address] = device
            // A new address that could equally have been the successor in a recent link
            // makes that link unknown: undo it.
            undoAmbiguousLinks(device, rssi, now)
        }
        val segment = device.chain.first { it.mac == address }
        segment.lastSeen = maxOf(segment.lastSeen, now)
        segment.lastRssi = rssi
        device.sightings.add(Sighting(address, now, latitude, longitude, rssi, accuracyMeters, lastMotionAt))
        prune(device, now)
        // An unlinked single address may now be confirmed as the successor of a silent one
        val owner = if (device.chain.size == 1) {
            tryLinkToPredecessor(device, now) ?: tryLinkTravellingPredecessor(device, now) ?: device
        } else device
        owner.key
    }

    /** Summary of the device behind [mac], or null when the address was never recorded. */
    fun summary(mac: String): Summary? = synchronized(lock) {
        val device = byMac[mac.trim().uppercase()] ?: return null
        summarize(device)
    }

    /** Summaries of every device in the ledger (diagnostics). */
    fun summaries(): List<Summary> = synchronized(lock) { byMac.values.toSet().map { summarize(it) } }

    /**
     * Identity of the detection row for a sighting of [mac] just recorded at [now], or null when
     * the address was never recorded. The key is [Summary.stableKey]: the same for every address
     * of a linked device (also while a fresh link is on probation, so the rotated address is
     * stored in the device's row and not in a row of its own), different after a split.
     */
    fun rowIdentity(mac: String, now: Long): RowIdentity? = synchronized(lock) {
        val device = byMac[mac.trim().uppercase()] ?: return null
        RowIdentity(TrackerDeviceKey.of(device.rootAddress), awaitingHandover(device, now))
    }

    /** Times of the sightings of [mac] itself (not of linked addresses), oldest first. */
    fun sightingTimesOf(mac: String): List<Long> = synchronized(lock) {
        val address = mac.trim().uppercase()
        byMac[address]?.sightings?.filter { it.mac == address }?.map { it.timestamp }?.sorted().orEmpty()
    }

    /** Device key for [mac], or null when unknown. */
    fun deviceKeyFor(mac: String): String? = synchronized(lock) { byMac[mac.trim().uppercase()]?.key }

    /** Drop sightings older than the age limit and devices left without any. */
    fun prune(now: Long) = synchronized(lock) {
        byMac.values.toSet().forEach { prune(it, now) }
        val dead = byMac.values.filter { it.sightings.isEmpty() }.toSet()
        byMac.entries.removeIf { it.value in dead }
    }

    /**
     * The user's retention period: drop every sighting before [cutoff], including the newest
     * counted place that [prune] keeps past the age limit, and every address last heard before
     * it. Devices left without a sighting are forgotten. Unlike the age limit this keeps
     * nothing older than the cutoff: what the retention period promises is gone.
     */
    fun pruneOlderThan(cutoff: Long) = synchronized(lock) {
        byMac.values.toSet().forEach { device ->
            device.sightings.removeAll { it.timestamp < cutoff }
            // Older addresses of the device that were last heard before the cutoff; the
            // newest stays while the device has sightings (it is the one being heard)
            val stale = device.chain.dropLast(1).filter { it.lastSeen < cutoff }
            if (stale.isNotEmpty()) {
                device.chain.removeAll(stale)
                stale.forEach { byMac.remove(it.mac) }
            }
        }
        byMac.entries.removeIf { it.value.sightings.isEmpty() }
    }

    fun clear() = synchronized(lock) { byMac.clear() }

    /**
     * One [record] call, as it has to be given again to rebuild the ledger: what is stored for
     * a sighting so the history survives a restart of the scanning process.
     */
    data class SightingRecord(
        val mac: String,
        val type: String,
        val family: String,
        val rssi: Int,
        val latitude: Double?,
        val longitude: Double?,
        val timestamp: Long,
        val accuracyMeters: Float? = null,
        val lastMotionAt: Long? = null
    )

    /** Every retained sighting as the [SightingRecord] that produced it, oldest first. */
    fun records(): List<SightingRecord> = synchronized(lock) {
        byMac.values.toSet().flatMap { device ->
            device.sightings.map {
                SightingRecord(it.mac, device.type, device.family, it.rssi, it.latitude, it.longitude,
                    it.timestamp, it.accuracyMeters, it.lastMotionAt)
            }
        }.sortedBy { it.timestamp }
    }

    /**
     * Rebuild the ledger from [stored] records (plus whatever it already holds). The ledger's
     * state is a function of its [record] calls in time order: hand-over links, splits and
     * place counts are derived again by replaying them, so no device key or link has to be
     * stored. Records older than the age limit at [now] are ignored.
     *
     * @return the number of sightings replayed
     */
    fun restore(stored: List<SightingRecord>, now: Long): Int = synchronized(lock) {
        val cutoff = now - maxAgeMs
        val merged = (records() + stored.map { it.copy(mac = it.mac.trim().uppercase()) })
            .filter { it.timestamp >= cutoff }
            .distinctBy { Triple(it.mac, it.timestamp, it.rssi) }
            .sortedBy { it.timestamp }
        byMac.clear()
        merged.forEach {
            record(it.mac, it.type, it.family, it.rssi, it.latitude, it.longitude, it.timestamp,
                it.accuracyMeters, it.lastMotionAt)
        }
        merged.size
    }

    // ---------------------------------------------------------------- internals

    private fun newKey(): String = "tracker-${nextKey++}"

    /** [old] could be the address that [successor] (first heard at [firstSeen]) replaced. */
    private fun fitsHandover(old: Segment, firstSeen: Long, firstRssi: Int): Boolean {
        val gap = firstSeen - old.lastSeen
        return gap > 0 && gap <= handoverMaxGapMs && abs(firstRssi - old.lastRssi) <= handoverMaxRssiDeltaDb
    }

    private fun sameKind(a: Device, b: Device) = a.type == b.type && a.family == b.family

    /**
     * Link the single-address [device] to the one device whose newest address it replaced, if
     * that is shown (see class doc). Returns the device it now belongs to, or null.
     */
    private fun tryLinkToPredecessor(device: Device, now: Long): Device? {
        val segment = device.chain.single()
        val firstRssi = device.sightings.firstOrNull { it.mac == segment.mac }?.rssi ?: segment.lastRssi
        val devices = byMac.values.toSet()
        val candidates = devices.filter { other ->
            other !== device && sameKind(other, device) &&
                fitsHandover(other.newest, segment.firstSeen, firstRssi) &&
                now - other.newest.lastSeen >= confirmSilenceMs
        }
        if (candidates.size != 1) return null
        val predecessor = candidates.single()
        val old = predecessor.newest
        // Another new address that appeared after the old one went silent and fits as well
        val rival = devices.any { other ->
            other !== device && other !== predecessor && sameKind(other, device) &&
                other.chain.size == 1 && fitsHandover(old, other.chain[0].firstSeen,
                    other.sightings.firstOrNull()?.rssi ?: other.chain[0].lastRssi)
        }
        if (rival) return null
        return link(predecessor, device, now)
    }

    /**
     * The hand-over of a device that moves with the user, judged once the new address [device]
     * has itself been heard at [TRAVEL_MIN_PLACES] places (see class doc). Strangers passed on
     * the road are heard at one place, so they count neither as predecessor nor as rival.
     */
    private fun tryLinkTravellingPredecessor(device: Device, now: Long): Device? {
        val segment = device.chain.single()
        // Cheap test first: this runs for every sighting of every unlinked address
        val candidates = byMac.values.toSet().filter { other ->
            other !== device && sameKind(other, device) &&
                fitsGap(other.newest, segment.firstSeen) &&
                now - other.newest.lastSeen >= confirmSilenceMs
        }
        if (candidates.isEmpty() || !travelled(device)) return null
        val signal = typicalRssi(device.sightings.take(TYPICAL_RSSI_SAMPLES))
        val predecessor = candidates.filter { travelled(it) && fitsTypicalSignal(it, signal) }
            .singleOrNull() ?: return null
        val old = predecessor.newest
        val oldSignal = typicalRssi(lastSightingsOf(predecessor, old))
        val rival = byMac.values.toSet().any { other ->
            other !== device && other !== predecessor && sameKind(other, device) &&
                other.chain.size == 1 && fitsGap(old, other.chain[0].firstSeen) &&
                abs(typicalRssi(other.sightings.take(TYPICAL_RSSI_SAMPLES)) - oldSignal) <= handoverMaxRssiDeltaDb &&
                travelled(other)
        }
        if (rival) return null
        return link(predecessor, device, now)
    }

    private fun fitsGap(old: Segment, firstSeen: Long): Boolean =
        firstSeen - old.lastSeen in 1..handoverMaxGapMs

    private fun fitsTypicalSignal(old: Device, signal: Int): Boolean =
        abs(typicalRssi(lastSightingsOf(old, old.newest)) - signal) <= handoverMaxRssiDeltaDb

    private fun lastSightingsOf(device: Device, segment: Segment): List<Sighting> =
        device.sightings.filter { it.mac == segment.mac }.takeLast(TYPICAL_RSSI_SAMPLES)

    private fun typicalRssi(sightings: List<Sighting>): Int =
        sightings.map { it.rssi }.sorted().let { it[it.size / 2] }

    private fun travelled(device: Device): Boolean =
        DistinctPlaces.anchors(device.sightings, placeRadiusMeters, placeMinIntervalMs).size >= TRAVEL_MIN_PLACES

    /** Append the single address of [device] to [predecessor]. */
    private fun link(predecessor: Device, device: Device, now: Long): Device {
        val segment = device.chain.single()
        predecessor.chain.add(segment)
        predecessor.sightings.addAll(device.sightings)
        predecessor.sightings.sortBy { it.timestamp }
        predecessor.lastLinkAt = now
        byMac[segment.mac] = predecessor
        return predecessor
    }

    /**
     * [created] is a new address. If some device recently linked a successor and [created]
     * would have fitted that same hand-over, which of the two is the successor is not known:
     * undo the link.
     */
    private fun undoAmbiguousLinks(created: Device, rssi: Int, now: Long) {
        byMac.values.toSet().forEach { device ->
            if (device === created || device.chain.size < 2 || !sameKind(device, created)) return@forEach
            val predecessor = device.chain[device.chain.size - 2]
            if (fitsHandover(predecessor, now, rssi)) splitAfter(device, device.chain.size - 2)
        }
    }

    /** Move segments after [index] (and their sightings) of [device] into a new device. */
    private fun splitAfter(device: Device, index: Int) {
        val moved = device.chain.subList(index + 1, device.chain.size).toList()
        if (moved.isEmpty()) return
        val movedMacs = moved.mapTo(HashSet()) { it.mac }
        val split = Device(newKey(), device.type, device.family, moved.first().mac)
        split.chain.addAll(moved)
        split.lastLinkAt = null
        device.sightings.filter { it.mac in movedMacs }.let { split.sightings.addAll(it) }
        device.sightings.removeAll { it.mac in movedMacs }
        repeat(moved.size) { device.chain.removeAt(device.chain.size - 1) }
        device.lastLinkAt = null
        movedMacs.forEach { byMac[it] = split }
    }

    private fun prune(device: Device, now: Long) {
        val cutoff = now - maxAgeMs
        if (device.sightings.none { it.timestamp < cutoff } && device.sightings.size <= maxSightingsPerDevice) return
        // Keep the newest counted place, so the same place revisited later is not "new" again
        val anchors = DistinctPlaces.anchors(device.sightings, placeRadiusMeters, placeMinIntervalMs)
        val keep = anchors.lastOrNull()
        device.sightings.removeAll { it.timestamp < cutoff && it !== keep }
        while (device.sightings.size > maxSightingsPerDevice) {
            val victim = device.sightings.firstOrNull { it !== keep } ?: break
            device.sightings.remove(victim)
        }
    }

    private fun summarize(device: Device): Summary {
        val all = device.sightings.sortedBy { it.timestamp }
        // A fresh link is on probation ([DEFAULT_LINK_PROBATION_MS]): until then the new
        // address answers for its own sightings only
        val linkAt = device.lastLinkAt
        val onProbation = linkAt != null && device.chain.size > 1 &&
            (all.lastOrNull()?.timestamp ?: 0L) - linkAt < linkProbationMs
        val sightings = if (onProbation) all.filter { it.mac == device.newest.mac } else all
        var presenceStart = sightings.firstOrNull()?.timestamp ?: 0L
        for (i in 1 until sightings.size) {
            if (sightings[i].timestamp - sightings[i - 1].timestamp > presenceGapMs) {
                presenceStart = sightings[i].timestamp
            }
        }
        return Summary(
            deviceKey = device.key,
            addresses = device.chain.map { it.mac },
            sightings = sightings,
            places = DistinctPlaces.anchors(sightings, placeRadiusMeters, placeMinIntervalMs),
            presenceStart = presenceStart,
            firstSeen = sightings.firstOrNull()?.timestamp ?: 0L,
            lastSeen = sightings.lastOrNull()?.timestamp ?: 0L,
            stableKey = TrackerDeviceKey.of(device.rootAddress)
        )
    }

    /**
     * [Device] whose newest address [device] (a single, unlinked address) may still be linked
     * to: the silence of its newest address is not yet confirmed and this address fits the
     * hand-over. While one exists, [tryLinkToPredecessor] may still link the two.
     */
    private fun awaitingHandover(device: Device, now: Long): Boolean {
        if (device.chain.size != 1) return false
        val segment = device.chain.single()
        val firstRssi = device.sightings.firstOrNull { it.mac == segment.mac }?.rssi ?: segment.lastRssi
        return byMac.values.toSet().any { other ->
            other !== device && sameKind(other, device) &&
                fitsHandover(other.newest, segment.firstSeen, firstRssi) &&
                now - other.newest.lastSeen < confirmSilenceMs
        }
    }

    companion object {
        /** Longest silence between an old address's last and a new address's first sighting. */
        const val DEFAULT_HANDOVER_MAX_GAP_MS = 2 * 60 * 1000L
        /** Silence of the old address that confirms it is gone (several recording intervals). */
        const val DEFAULT_CONFIRM_SILENCE_MS = 90 * 1000L
        /** Largest RSSI jump across a hand-over (same tag, same place, seconds apart). */
        const val DEFAULT_HANDOVER_MAX_RSSI_DELTA_DB = 12
        /** Places a device must have been heard at to count as travelling with the user. */
        const val TRAVEL_MIN_PLACES = 2
        /** Readings behind a typical (median) signal level; about 2.5 minutes of sightings. */
        const val TYPICAL_RSSI_SAMPLES = 5
        const val DEFAULT_MAX_AGE_MS = 24 * 60 * 60 * 1000L
        /**
         * How long a hand-over link has to hold before the new address inherits the history
         * of the old one (places, presence, readings). Counted on the device's own sightings:
         * from the link to its newest sighting.
         *
         * Detection-lowering change, justification: the link is an inference from 90 s of
         * silence, and a tracker the user carries is not heard for 90 s now and then (bag,
         * trunk, a busy scan). On a drive (2026-12-17, Pixel 9 Pro XL) a stranger's Tile heard
         * once in traffic was linked to the user's own Tile in such a gap and was stored as
         * "Following, HIGH 75, present for 628 minutes, 2 places": the history of the user's
         * Tile. The user's Tile was heard again and the link was split, as designed, but the
         * row had been written. During the probation an old address that is still there shows
         * up and splits the link before anything was inherited. A tracker that really rotated
         * keeps being heard under the new address and has its whole history again when the
         * probation ends; the row of its old address keeps what it had reached. Five minutes
         * is one "place" interval ([DistinctPlaces.DEFAULT_MIN_INTERVAL_MS]), chosen from that,
         * not from a measurement series.
         */
        const val DEFAULT_LINK_PROBATION_MS = 5 * 60 * 1000L
        /** Silence after which a tracker's "continuous presence" starts again. */
        const val DEFAULT_PRESENCE_GAP_MS = 20 * 60 * 1000L
        const val DEFAULT_MAX_SIGHTINGS = 2_000
    }
}

/**
 * The single "distinct location" rule for following detection: a located sighting is a new
 * place when it lies more than [radiusMeters] from every place counted so far and comes at
 * least [minIntervalMs] after the last counted place. The time spacing keeps one drive past a
 * device from counting a new "place" every 50 m.
 *
 * The distance must also exceed what the two position fixes could be wrong by: their reported
 * horizontal accuracies are added to the radius (each capped at
 * [MAX_ACCURACY_ALLOWANCE_METERS]). Without that, a phone lying indoors next to a tracker
 * counted new "places" from position drift alone. Seen on a Pixel 9 Pro XL on a charger,
 * 2026-12-12: GPS fix with 46 m accuracy, an AirTag in the room raised to
 * CRITICAL / TRACKER_FOLLOWING. A fix without accuracy is treated as exact, as before.
 *
 * A stationary phone is not being followed: when the significant-motion sensor
 * ([DeviceMotionMonitor]) has not fired since the last counted place, a sighting is a new
 * place only beyond [STATIONARY_OVERRIDE_METERS]. Without the sensor this part does not apply.
 */
object DistinctPlaces {
    /** Same as BleDetectionHandler.SAME_LOCATION_RADIUS_METERS. */
    const val DEFAULT_RADIUS_METERS = 50.0
    /** Least time between two counted places (5 min). */
    const val DEFAULT_MIN_INTERVAL_MS = 5 * 60 * 1000L

    private const val EARTH_RADIUS_METERS = 6371000.0

    /**
     * Most that the uncertainty of one fix adds to the distance a new place needs. Capped so a
     * single very coarse fix (a cell-tower position, kilometres wide) cannot swallow real
     * places around it: two fixes at the cap need [DEFAULT_RADIUS_METERS] + 200 m.
     */
    const val MAX_ACCURACY_ALLOWANCE_METERS = 100.0

    /**
     * A fix with a reported accuracy worse than this is a coarse one (a cell-tower position).
     * It becomes a new place only when it lies further from every counted place than its own
     * full, uncapped accuracy: inside that distance the phone can be exactly where it was.
     * The cap above only limits how much a counted place's error keeps later sightings out;
     * it used to apply to the new sighting as well, so on a Pixel 8 lying at home
     * (2026-12-18) a network fix with 1,509 m accuracy, 767 m from the satellite fix held
     * before, counted as a second place and five trackers in the room were raised to
     * CRITICAL / TRACKER_FOLLOWING.
     *
     * The other way round, a counted coarse fix is replaced by the first precise fix that lies
     * inside its error circle; the precise fix is not a place of its own. Pixel 9 Pro XL
     * indoors at the end of a ride, 2026-12-18: a first fix with 19,593 m accuracy, then a
     * satellite fix 195 m away, gave five trackers of the people in the room two "places".
     * Detection-lowering: a cell-tower fix followed by precise fixes at two different places
     * inside its circle now counts 2 places, not 3; both real places still count. Not masked: a tracker heard at a coarse fix further away
     * than that fix's accuracy, and every place with a satellite or WiFi-based fix.
     */
    const val COARSE_FIX_METERS = MAX_ACCURACY_ALLOWANCE_METERS

    /**
     * While the motion sensor reports no movement since the last counted place, a sighting is
     * a new place only beyond this distance. Indoor position drift stays far below it; a real
     * journey the sensor somehow missed is well past it within the five-minute spacing, so
     * following is not masked by a sensor that failed to fire.
     */
    const val STATIONARY_OVERRIDE_METERS = 500.0

    /** [accuracyMeters]: horizontal accuracy of the fix; 0 when not known (the rule as it was). */
    data class Point(
        val timestamp: Long,
        val latitude: Double,
        val longitude: Double,
        val accuracyMeters: Double = 0.0,
        /**
         * When the phone last really moved, as known at this fix
         * ([DeviceMotionMonitor.lastMotionAtOrNull]); null when there is no motion sensor.
         */
        val lastMotionAt: Long? = null
    ) {
        internal val allowance: Double get() = accuracyMeters.coerceIn(0.0, MAX_ACCURACY_ALLOWANCE_METERS)
    }

    /** The sightings of [sightings] (any order) that count as places, oldest first. */
    fun anchors(
        sightings: List<TrackerFollowingLedger.Sighting>,
        radiusMeters: Double = DEFAULT_RADIUS_METERS,
        minIntervalMs: Long = DEFAULT_MIN_INTERVAL_MS
    ): List<TrackerFollowingLedger.Sighting> {
        val located = sightings.filter { it.latitude != null && it.longitude != null }.sortedBy { it.timestamp }
        val chosen = anchorIndices(
            located.map { Point(it.timestamp, it.latitude!!, it.longitude!!, it.accuracyMeters?.toDouble() ?: 0.0, it.lastMotionAt) },
            radiusMeters, minIntervalMs
        )
        return chosen.map { located[it] }
    }

    /** Count of places among [points] (any order). */
    fun count(
        points: List<Point>,
        radiusMeters: Double = DEFAULT_RADIUS_METERS,
        minIntervalMs: Long = DEFAULT_MIN_INTERVAL_MS
    ): Int = anchorIndices(points.sortedBy { it.timestamp }, radiusMeters, minIntervalMs).size

    /** Indices into [sorted] (by time) of the points that count as places. */
    fun anchorIndices(sorted: List<Point>, radiusMeters: Double, minIntervalMs: Long): List<Int> {
        val anchors = ArrayList<Int>()
        for ((i, p) in sorted.withIndex()) {
            if (anchors.isEmpty()) { anchors.add(i); continue }
            // A precise fix inside the error circle of a counted coarse fix is that same place,
            // now known better: it takes the coarse fix's place instead of adding one
            // (see COARSE_FIX_METERS)
            if (p.accuracyMeters <= COARSE_FIX_METERS) {
                val coarse = anchors.indexOfFirst { a ->
                    sorted[a].accuracyMeters > COARSE_FIX_METERS &&
                        haversineMeters(sorted[a].latitude, sorted[a].longitude, p.latitude, p.longitude) <=
                        sorted[a].accuracyMeters
                }
                if (coarse >= 0) { anchors[coarse] = i; continue }
            }
            val last = sorted[anchors.last()]
            if (p.timestamp - last.timestamp < minIntervalMs) continue
            // A phone that has not moved since the last counted place is still at that place.
            // Beyond STATIONARY_OVERRIDE_METERS the position is believed over the sensor.
            val stationary = p.lastMotionAt != null && p.lastMotionAt <= last.timestamp
            val needed = if (stationary) STATIONARY_OVERRIDE_METERS else radiusMeters
            // A coarse fix (cell tower) must also lie further away than its own full error,
            // see COARSE_FIX_METERS
            val ownError = if (p.accuracyMeters > COARSE_FIX_METERS) p.accuracyMeters else 0.0
            val farFromAll = anchors.all { a ->
                val distance = haversineMeters(sorted[a].latitude, sorted[a].longitude, p.latitude, p.longitude)
                distance > maxOf(needed, radiusMeters) + sorted[a].allowance + p.allowance && distance > ownError
            }
            if (farFromAll) anchors.add(i)
        }
        return anchors
    }

    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
        return EARTH_RADIUS_METERS * 2 * atan2(sqrt(a), sqrt(1 - a))
    }
}
