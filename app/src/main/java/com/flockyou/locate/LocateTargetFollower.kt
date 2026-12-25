package com.flockyou.locate

import com.flockyou.detection.framework.BleAddressTracker
import com.flockyou.detection.framework.TrackerCategory
import com.flockyou.detection.framework.TrackerDatabase
import kotlin.math.abs

/** One BLE advertisement as seen by the locate scan. Plain data so the follower is unit tested. */
data class LocateAdvert(
    val address: String,
    val timestampMs: Long,
    val rssi: Int,
    val deviceName: String? = null,
    val manufacturerId: Int? = null,
    val manufacturerData: ByteArray? = null,
    /** Advertised service UUIDs, full 128-bit upper-case strings. */
    val serviceUuids: List<String> = emptyList(),
    /** UUIDs that carry service data, full 128-bit upper-case strings. */
    val serviceDataUuids: List<String> = emptyList()
) {
    override fun equals(other: Any?): Boolean = this === other
    override fun hashCode(): Int = System.identityHashCode(this)
}

/** A nearby device the user can pick as the locate target. */
data class LocateCandidate(
    val address: String,
    val label: String,
    val deviceName: String?,
    val rssi: Int,
    val lastSeenMs: Long,
    /** Same stable identity (advertising payload signature) as the current target. */
    val sameIdentityAsTarget: Boolean
)

enum class FollowResult {
    /** From the address currently being located. */
    TARGET,
    /** From a new address that was judged to be the target after an address rotation. */
    TARGET_ROTATED,
    OTHER
}

/**
 * Decides which advertisements belong to the tracker being located, and follows it when it
 * rotates its random address.
 *
 * Identity comes from the existing [BleAddressTracker]: it hashes the stable part of the
 * advertising payload (for Find My only the type and length, since the rest is the rotating
 * key) and links a new address to an already-tracked payload seen in the last few minutes. That
 * identity is shared by every tag of the same model, so on its own it would happily jump to a
 * different AirTag in the room. A new address is therefore only accepted as the target when:
 *
 *  - it has the target's payload identity,
 *  - it was first heard after the target's address went quiet (two addresses advertising at the
 *    same time are two devices),
 *  - the target has been quiet for at least [rotationSilenceMs] and at most [rotationMaxGapMs],
 *  - its level is within [rotationRssiToleranceDb] of the target's last level (it is in the same
 *    place),
 *  - it has been heard [minSightingsToFollow] times, and
 *  - it is the only address that qualifies. With two candidates the follower does not guess: it
 *    stays lost and both are offered to the user through [candidates].
 */
class LocateTargetFollower(
    initialAddress: String?,
    private val addressTracker: BleAddressTracker = BleAddressTracker(),
    private val rotationSilenceMs: Long = DEFAULT_ROTATION_SILENCE_MS,
    private val rotationMaxGapMs: Long = DEFAULT_ROTATION_MAX_GAP_MS,
    private val rotationRssiToleranceDb: Int = DEFAULT_ROTATION_RSSI_TOLERANCE_DB,
    private val minSightingsToFollow: Int = DEFAULT_MIN_SIGHTINGS_TO_FOLLOW
) {
    private class Peer(
        val address: String,
        var identity: String,
        val firstSeenMs: Long,
        var lastSeenMs: Long,
        var rssi: Int,
        var sightings: Int,
        var deviceName: String?,
        var label: String?
    )

    private val peers = HashMap<String, Peer>()

    /** Address currently treated as the target (upper case), null until one is chosen. */
    var currentAddress: String? = initialAddress?.uppercase()
        private set

    /** Number of address rotations followed automatically (a manual [selectTarget] is not one). */
    var rotationCount: Int = 0
        private set

    private var targetIdentity: String? = null
    private var targetLastSeenMs: Long? = null
    private var targetLastRssi: Int? = null

    /** True once the current address has been heard at least once. */
    val targetHeard: Boolean get() = targetLastSeenMs != null

    @Synchronized
    fun onAdvert(advert: LocateAdvert): FollowResult {
        val address = advert.address.uppercase()
        val identity = addressTracker.processAdvertisement(
            macAddress = address,
            deviceName = advert.deviceName,
            manufacturerId = advert.manufacturerId,
            manufacturerData = advert.manufacturerData,
            serviceUuids = advert.serviceUuids,
            rssi = advert.rssi,
            latitude = null,
            longitude = null
        ).payloadHash

        val peer = peers[address]?.also {
            it.identity = identity
            it.lastSeenMs = advert.timestampMs
            it.rssi = advert.rssi
            it.sightings++
            if (advert.deviceName != null) it.deviceName = advert.deviceName
            if (it.label == null) it.label = trackerLabel(advert)
        } ?: Peer(
            address = address,
            identity = identity,
            firstSeenMs = advert.timestampMs,
            lastSeenMs = advert.timestampMs,
            rssi = advert.rssi,
            sightings = 1,
            deviceName = advert.deviceName,
            label = trackerLabel(advert)
        ).also { peers[address] = it }
        prune(advert.timestampMs)

        if (address == currentAddress) {
            markTarget(peer)
            return FollowResult.TARGET
        }
        if (isRotationSuccessor(peer, advert.timestampMs) &&
            peers.values.none { it !== peer && it.address != currentAddress && couldBeSuccessor(it, advert.timestampMs) }
        ) {
            currentAddress = address
            rotationCount++
            markTarget(peer)
            return FollowResult.TARGET_ROTATED
        }
        return FollowResult.OTHER
    }

    /** Switch to a device the user picked from [candidates]. */
    @Synchronized
    fun selectTarget(address: String) {
        val upper = address.uppercase()
        if (upper == currentAddress) return
        currentAddress = upper
        val peer = peers[upper]
        targetIdentity = peer?.identity
        targetLastSeenMs = peer?.lastSeenMs
        targetLastRssi = peer?.rssi
    }

    /**
     * Devices heard in the last [maxAgeMs] that could be what the user is looking for: anything
     * with the target's payload identity, plus anything that advertises like a tracker.
     * Strongest first, same-identity devices ahead of the rest.
     */
    @Synchronized
    fun candidates(nowMs: Long, maxAgeMs: Long = CANDIDATE_MAX_AGE_MS): List<LocateCandidate> =
        peers.values
            .filter { it.address != currentAddress && nowMs - it.lastSeenMs <= maxAgeMs }
            .filter { it.label != null || (targetIdentity != null && it.identity == targetIdentity) }
            .map {
                LocateCandidate(
                    address = it.address,
                    label = it.label ?: "Similar device",
                    deviceName = it.deviceName,
                    rssi = it.rssi,
                    lastSeenMs = it.lastSeenMs,
                    sameIdentityAsTarget = targetIdentity != null && it.identity == targetIdentity
                )
            }
            .sortedWith(compareByDescending<LocateCandidate> { it.sameIdentityAsTarget }.thenByDescending { it.rssi })

    private fun markTarget(peer: Peer) {
        targetIdentity = peer.identity
        targetLastSeenMs = peer.lastSeenMs
        targetLastRssi = peer.rssi
    }

    /** Identity, timing and level all fit a rotation of the target (sighting count aside). */
    private fun couldBeSuccessor(peer: Peer, nowMs: Long): Boolean {
        val identity = targetIdentity ?: return false
        val lastSeen = targetLastSeenMs ?: return false
        val lastRssi = targetLastRssi ?: return false
        if (peer.identity != identity) return false
        if (peer.firstSeenMs <= lastSeen) return false
        val quietFor = nowMs - lastSeen
        if (quietFor < rotationSilenceMs || quietFor > rotationMaxGapMs) return false
        return abs(peer.rssi - lastRssi) <= rotationRssiToleranceDb
    }

    private fun isRotationSuccessor(peer: Peer, nowMs: Long): Boolean =
        peer.sightings >= minSightingsToFollow && couldBeSuccessor(peer, nowMs)

    private fun prune(nowMs: Long) {
        if (peers.size <= MAX_PEERS) return
        val cutoff = nowMs - PEER_MAX_AGE_MS
        peers.values.removeAll { it.address != currentAddress && it.lastSeenMs < cutoff }
    }

    companion object {
        /** Longer than the 4 s maximum advertising interval DULT allows, so a missed packet is not a rotation. */
        const val DEFAULT_ROTATION_SILENCE_MS = 5_000L

        /** Same continuity window [BleAddressTracker] uses to link a new address to a payload. */
        const val DEFAULT_ROTATION_MAX_GAP_MS = 5 * 60 * 1000L
        const val DEFAULT_ROTATION_RSSI_TOLERANCE_DB = 18
        const val DEFAULT_MIN_SIGHTINGS_TO_FOLLOW = 2

        const val CANDIDATE_MAX_AGE_MS = 12_000L
        private const val MAX_PEERS = 400
        private const val PEER_MAX_AGE_MS = 60_000L

        /** DULT location-enabled advertisement: service data under 0xFCB2 (draft-ietf-dult-accessory-protocol, section 3.6). */
        const val DULT_SERVICE_DATA_UUID = "0000FCB2-0000-1000-8000-00805F9B34FB"

        /** Chipolo's own network (ChipoloFrame). */
        private const val CHIPOLO_SERVICE_UUID = "0000FE33-0000-1000-8000-00805F9B34FB"

        /**
         * Human label when [advert] looks like a location tracker, else null. Uses the existing
         * [TrackerDatabase] rules (an Apple or Samsung company id alone is not enough).
         */
        fun trackerLabel(advert: LocateAdvert): String? {
            if (TrackerDatabase.isFindMyPayload(advert.manufacturerId, advert.manufacturerData)) {
                return "Apple Find My tracker"
            }
            val uuids = advert.serviceUuids + advert.serviceDataUuids
            if (TrackerDatabase.hasSmartTagService(uuids)) return "Samsung SmartTag"
            if (uuids.any { it.equals(CHIPOLO_SERVICE_UUID, ignoreCase = true) }) return "Chipolo tag"
            if (advert.serviceDataUuids.any { it.equals(DULT_SERVICE_DATA_UUID, ignoreCase = true) }) {
                return "Location tracker (DULT)"
            }
            if (TrackerDatabase.isTrackerAdvertisement(advert.manufacturerId, advert.manufacturerData, uuids)) {
                advert.manufacturerId?.let { id ->
                    TrackerDatabase.findByManufacturerId(id).firstOrNull()?.let { return it.name }
                    TrackerDatabase.getManufacturerInfo(id)?.let { return "${it.name} tracker" }
                }
                return "Bluetooth tracker"
            }
            // Trackers identified by a service UUID alone (e.g. Tile advertises no company id).
            uuids.asSequence()
                .flatMap { TrackerDatabase.findByServiceUuid(it) }
                .firstOrNull { it.category == TrackerCategory.PERSONAL_TRACKER }
                ?.let { return it.name }
            advert.deviceName?.let { name ->
                TrackerDatabase.findByDeviceName(name)
                    .firstOrNull { it.category == TrackerCategory.PERSONAL_TRACKER }
                    ?.let { return it.name }
            }
            return null
        }
    }
}
