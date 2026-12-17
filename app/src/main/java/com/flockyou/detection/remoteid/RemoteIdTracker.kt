package com.flockyou.detection.remoteid

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Assembles Remote ID messages into one record per drone and decides when a detection
 * update is due.
 *
 * Why this exists:
 *  - Bluetooth 4 legacy advertising carries one message per advertisement, so a drone's
 *    identity, position and operator position arrive in separate packets.
 *  - The same drone may be heard on several transports (BT4, BT5 long range, WiFi beacon,
 *    WiFi NAN), each with its own transmitter address. Records are merged as soon as they
 *    report the same UAS ID, so one drone gives one detection.
 *  - Drones broadcast at 1 Hz or faster; updates are rate limited to [EMIT_INTERVAL_MS].
 *
 * Sideload builds get WiFi results only every ~30 s (Android scan throttling) and BLE in
 * duty cycles, so a record is kept for [STALE_AFTER_MS] without any reception.
 *
 * Pure Kotlin (no Android types) so it is unit testable; thread safe.
 */
@Singleton
class RemoteIdTracker @Inject constructor() {

    companion object {
        /** Minimum time between two updates for one drone (above the 5 s upsert throttle). */
        const val EMIT_INTERVAL_MS = 6_000L
        /**
         * How long to wait for a Basic ID before reporting a drone by its transmitter
         * address alone. Basic ID is mandatory and sent at least every 3 s.
         */
        const val UNIDENTIFIED_GRACE_MS = 4_000L
        const val STALE_AFTER_MS = 10 * 60_000L
        private const val MAX_DRONES = 200
    }

    /** What the caller should store: the merged state and the row identity to use. */
    data class Update(
        val snapshot: RemoteIdSnapshot,
        /**
         * Transmitter address that identifies this drone's detection row. Stays the same
         * for the life of the record, whichever transport delivers later frames.
         */
        val canonicalAddress: String,
        /** Transport the drone was first heard on. */
        val firstTransport: RemoteIdTransport,
        /** Last measured signal strength, null when no transport reported one (NAN only). */
        val rssi: Int?,
        /** True for the first update of this record. */
        val isFirst: Boolean,
        /**
         * The drone's flight track, oldest point first, with the phone's own position at each
         * point where it was known. In memory only: the stored form is `snapshot.track`.
         */
        val track: List<RemoteIdTrackPoint> = emptyList(),
        /** Flight-pattern analysis of [track]; null when no pattern was asked for. */
        val flight: DroneFlightAssessment? = null,
        /** Patterns whose alert is due now: at most one per pattern episode ([DroneFlightEpisodes]). */
        val flightAlerts: List<DroneFlightFinding> = emptyList(),
        /**
         * True on the first update that carries a UAS ID: the caller should look for a row
         * already stored for that ID and call [adoptCanonicalAddress] with its address.
         */
        val checkStoredRow: Boolean
    )

    private class Drone(var canonicalAddress: String, val firstTransport: RemoteIdTransport, val firstSeenAt: Long) {
        var uasId: String? = null
        var idType: RemoteIdIdType = RemoteIdIdType.NONE
        val knownIds = LinkedHashSet<String>()
        /** ID to its type, in the order first heard. */
        val idTypes = LinkedHashMap<String, RemoteIdIdType>()
        var operatorIdType: Int? = null
        var selfIdType: Int? = null
        var auth: RemoteIdMessage.Authentication? = null
        var uaType: RemoteIdUaType? = null
        var location: RemoteIdMessage.Location? = null
        var lastPosition: RemoteIdMessage.Location? = null
        var positionUpdatedAt: Long? = null
        var distanceToDroneM: Double? = null
        var system: RemoteIdMessage.System? = null
        var lastOperatorSystem: RemoteIdMessage.System? = null
        var distanceToOperatorM: Double? = null
        var operatorId: String? = null
        var selfId: String? = null
        var ssid: String? = null
        var protocolVersion: Int? = null
        val transports = LinkedHashSet<RemoteIdTransport>()
        val addressKeys = LinkedHashSet<String>()
        val addresses = LinkedHashSet<String>()
        var lastSeenAt: Long = firstSeenAt
        var lastEmitAt: Long = 0L
        var emitted = false
        var storedRowChecked = false
        var rssi: Int? = null
        /** Position history; lives on the record so it survives a merge of two addresses. */
        val track = RemoteIdTrack()
        val episodes = DroneFlightEpisodes()
        var flight: DroneFlightAssessment? = null
    }

    private val lock = Any()
    private val byAddress = HashMap<String, Drone>()
    private val byUasId = HashMap<String, Drone>()

    /** Number of drones currently tracked. */
    val droneCount: Int get() = synchronized(lock) { byAddress.values.toSet().size }

    /**
     * Feed one received frame.
     *
     * @param address transmitter address (BLE address, WiFi BSSID, or a NAN peer token)
     * @param phoneLatitude / [phoneLongitude] the phone's own fix, for distances; may be null
     * @param flightPatterns flight patterns to look for in the drone's track (the user's
     *   toggles for this transport); empty = no flight-pattern analysis
     * @return an update when one is due, else null
     */
    fun onFrame(
        transport: RemoteIdTransport,
        address: String,
        rssi: Int?,
        messages: List<RemoteIdMessage>,
        now: Long = System.currentTimeMillis(),
        phoneLatitude: Double? = null,
        phoneLongitude: Double? = null,
        ssid: String? = null,
        flightPatterns: Set<DroneFlightPattern> = emptySet()
    ): Update? = synchronized(lock) {
        if (messages.isEmpty() || address.isBlank()) return null
        prune(now)

        // WiFi and Bluetooth address spaces are separate: key by radio family
        val key = (if (transport.isWifi) "W:" else "B:") + address.uppercase()
        var drone = byAddress[key] ?: Drone(address.uppercase(), transport, now).also { byAddress[key] = it }
        drone.addressKeys.add(key)
        drone.addresses.add(address.uppercase())
        drone.transports.add(transport)
        drone.lastSeenAt = now
        if (rssi != null) drone.rssi = rssi
        if (!ssid.isNullOrBlank()) drone.ssid = ssid

        for (message in messages) apply(drone, message, now, phoneLatitude, phoneLongitude)

        // Same UAS ID already known under another address / transport: one drone
        for (id in drone.knownIds.toList()) {
            val other = byUasId[id]
            if (other != null && other !== drone) drone = merge(into = other, from = drone)
        }
        for (id in drone.knownIds) byUasId[id] = drone

        val identified = drone.uasId != null
        if (!identified && now - drone.firstSeenAt < UNIDENTIFIED_GRACE_MS) return null
        if (drone.emitted && now - drone.lastEmitAt < EMIT_INTERVAL_MS) return null

        val isFirst = !drone.emitted
        drone.emitted = true
        drone.lastEmitAt = now
        val checkStoredRow = identified && !drone.storedRowChecked
        if (identified) drone.storedRowChecked = true

        // Flight pattern relative to the phone, judged at the update rate (every few seconds)
        drone.track.prune(now)
        val track = drone.track.points()
        val flight = if (flightPatterns.isEmpty()) null else DroneFlightPatternAnalyzer.assess(
            points = track,
            now = now,
            enabled = flightPatterns,
            airborne = drone.location?.status != RemoteIdStatus.GROUND
        )
        drone.flight = flight
        val flightAlerts = flight?.let { drone.episodes.onAssessment(it, now) } ?: emptyList()

        Update(
            snapshot(drone, now), drone.canonicalAddress, drone.firstTransport, drone.rssi,
            isFirst = isFirst, checkStoredRow = checkStoredRow,
            track = track, flight = flight, flightAlerts = flightAlerts
        )
    }

    /**
     * Point a drone at the row an earlier run of the service already stored for the same
     * UAS ID, so a restart (or a rotated transmitter address) does not create a second row.
     */
    fun adoptCanonicalAddress(uasId: String, address: String) = synchronized(lock) {
        byUasId[uasId]?.canonicalAddress = address
    }

    fun clear() = synchronized(lock) {
        byAddress.clear()
        byUasId.clear()
    }

    private fun apply(d: Drone, m: RemoteIdMessage, now: Long, phoneLat: Double?, phoneLon: Double?) {
        d.protocolVersion = m.protocolVersion
        when (m) {
            is RemoteIdMessage.BasicId -> {
                if (m.uasId.isBlank() || m.idType == RemoteIdIdType.NONE) return
                d.knownIds.add(m.uasId)
                d.idTypes[m.uasId] = m.idType
                // A drone may send two Basic IDs (e.g. serial number + session ID): keep
                // the most durable one as the displayed identity
                if (d.uasId == null || m.idType.identityRank > d.idType.identityRank) {
                    d.uasId = m.uasId
                    d.idType = m.idType
                }
                if (m.uaType != RemoteIdUaType.NONE || d.uaType == null) d.uaType = m.uaType
            }
            is RemoteIdMessage.Location -> {
                d.location = m
                if (m.hasPosition) {
                    d.lastPosition = m
                    d.positionUpdatedAt = now
                    d.distanceToDroneM = distance(phoneLat, phoneLon, m.latitude, m.longitude) ?: d.distanceToDroneM
                    d.track.add(
                        RemoteIdTrackPoint(
                            timeMs = now,
                            latitude = m.latitude!!,
                            longitude = m.longitude!!,
                            altitudeM = m.altitudeGeoM ?: m.altitudeBaroM,
                            heightM = m.heightM,
                            speedMps = m.speedHorizontalMps,
                            directionDeg = m.directionDeg,
                            phoneLatitude = phoneLat.takeIf { phoneLon != null },
                            phoneLongitude = phoneLon.takeIf { phoneLat != null }
                        )
                    )
                }
            }
            is RemoteIdMessage.System -> {
                d.system = m
                if (m.hasOperatorPosition) {
                    d.lastOperatorSystem = m
                    d.distanceToOperatorM =
                        distance(phoneLat, phoneLon, m.operatorLatitude, m.operatorLongitude) ?: d.distanceToOperatorM
                }
            }
            is RemoteIdMessage.OperatorId -> if (m.operatorId.isNotBlank()) {
                d.operatorId = m.operatorId
                d.operatorIdType = m.operatorIdType
            }
            is RemoteIdMessage.SelfId -> if (m.description.isNotBlank()) {
                d.selfId = m.description
                d.selfIdType = m.descriptionType
            }
            // Page 0 carries the header (pages, length, time); later pages only data
            is RemoteIdMessage.Authentication -> if (m.pageNumber == 0 || d.auth == null) d.auth = m
        }
    }

    private fun distance(lat1: Double?, lon1: Double?, lat2: Double?, lon2: Double?): Double? =
        if (lat1 == null || lon1 == null || lat2 == null || lon2 == null) null
        else RemoteIdSnapshot.distanceMeters(lat1, lon1, lat2, lon2)

    /** Fold [from] into [into] (the record that was known first) and re-point its keys. */
    private fun merge(into: Drone, from: Drone): Drone {
        if (from.idType.identityRank > into.idType.identityRank) {
            into.uasId = from.uasId
            into.idType = from.idType
        }
        into.knownIds.addAll(from.knownIds)
        for ((id, type) in from.idTypes) into.idTypes.putIfAbsent(id, type)
        from.operatorIdType?.let { into.operatorIdType = it }
        from.selfIdType?.let { into.selfIdType = it }
        from.auth?.let { into.auth = it }
        if (into.uaType == null || into.uaType == RemoteIdUaType.NONE) into.uaType = from.uaType
        // The frame that triggered the merge is the newest data: prefer it where present
        from.location?.let { into.location = it }
        from.lastPosition?.let {
            into.lastPosition = it
            into.positionUpdatedAt = from.positionUpdatedAt
            into.distanceToDroneM = from.distanceToDroneM ?: into.distanceToDroneM
        }
        from.system?.let { into.system = it }
        from.lastOperatorSystem?.let {
            into.lastOperatorSystem = it
            into.distanceToOperatorM = from.distanceToOperatorM ?: into.distanceToOperatorM
        }
        from.operatorId?.let { into.operatorId = it }
        from.selfId?.let { into.selfId = it }
        from.ssid?.let { into.ssid = it }
        from.protocolVersion?.let { into.protocolVersion = it }
        into.transports.addAll(from.transports)
        into.addresses.addAll(from.addresses)
        into.addressKeys.addAll(from.addressKeys)
        into.lastSeenAt = maxOf(into.lastSeenAt, from.lastSeenAt)
        from.rssi?.let { into.rssi = it }
        into.storedRowChecked = into.storedRowChecked || from.storedRowChecked
        // One drone, one track and one alert history, whichever address each part was heard on
        into.track.mergeFrom(from.track)
        into.episodes.mergeFrom(from.episodes)
        // An already reported record keeps its row; otherwise keep the earlier one's
        if (!into.emitted && from.emitted) {
            into.canonicalAddress = from.canonicalAddress
            into.emitted = true
            into.lastEmitAt = from.lastEmitAt
        }
        for (key in from.addressKeys) byAddress[key] = into
        return into
    }

    private fun snapshot(d: Drone, now: Long): RemoteIdSnapshot {
        val position = d.lastPosition
        val latest = d.location
        val operator = d.lastOperatorSystem
        return RemoteIdSnapshot(
            uasId = d.uasId,
            idType = d.idType.takeIf { d.uasId != null }?.name,
            uaType = d.uaType?.name,
            status = latest?.status?.name,
            droneLatitude = position?.latitude,
            droneLongitude = position?.longitude,
            altitudeGeoM = (latest?.altitudeGeoM ?: position?.altitudeGeoM),
            altitudeBaroM = (latest?.altitudeBaroM ?: position?.altitudeBaroM),
            heightM = (latest?.heightM ?: position?.heightM),
            heightIsAboveGround = (latest ?: position)?.heightIsAboveGround,
            speedMps = latest?.speedHorizontalMps,
            verticalSpeedMps = latest?.speedVerticalMps,
            directionDeg = latest?.directionDeg,
            positionUpdatedAt = d.positionUpdatedAt,
            operatorLatitude = operator?.operatorLatitude,
            operatorLongitude = operator?.operatorLongitude,
            operatorAltitudeGeoM = operator?.operatorAltitudeGeoM,
            operatorLocationType = operator?.operatorLocationType?.name,
            operatorId = d.operatorId,
            selfId = d.selfId,
            distanceToDroneM = d.distanceToDroneM,
            distanceToOperatorM = d.distanceToOperatorM,
            transports = d.transports.map { it.name },
            addresses = d.addresses.toList(),
            ssid = d.ssid,
            protocolVersion = d.protocolVersion,
            firstSeenAt = d.firstSeenAt,
            updatedAt = now,
            track = RemoteIdTrackCodec.encode(d.track.points()),
            allIds = d.idTypes.map { (id, type) -> "${type.name}:$id" },
            horizontalAccuracyCode = (position ?: latest)?.horizontalAccuracyCode,
            verticalAccuracyCode = (latest ?: position)?.verticalAccuracyCode,
            baroAccuracyCode = (latest ?: position)?.baroAccuracyCode,
            speedAccuracyCode = latest?.speedAccuracyCode,
            droneTimestampTenths = (position ?: latest)?.timestampTenths,
            droneTimestampAccuracyTenths = (position ?: latest)?.timestampAccuracyTenths,
            systemTimestampEpochSeconds = d.system?.timestampEpochSeconds,
            classificationType = d.system?.classificationType,
            categoryEu = d.system?.categoryEu,
            classEu = d.system?.classEu,
            areaCount = d.system?.areaCount,
            areaRadiusM = d.system?.areaRadiusM,
            areaCeilingM = d.system?.areaCeilingM,
            areaFloorM = d.system?.areaFloorM,
            operatorIdType = d.operatorIdType.takeIf { d.operatorId != null },
            selfIdType = d.selfIdType.takeIf { d.selfId != null },
            authType = d.auth?.authType,
            authPageCount = d.auth?.lastPageIndex?.let { it + 1 },
            authLengthBytes = d.auth?.lengthBytes,
            authTimestampEpochSeconds = d.auth?.timestampEpochSeconds,
            flightStatus = d.flight?.status?.name,
            flightPattern = d.flight?.primary?.pattern?.name,
            flightDetail = d.flight?.primary?.detail
        )
    }

    private fun prune(now: Long) {
        if (byAddress.isEmpty()) return
        val stale = byAddress.values.filter { now - it.lastSeenAt > STALE_AFTER_MS }.toSet()
        var remove = stale
        val live = byAddress.values.toSet() - stale
        if (live.size > MAX_DRONES) {
            remove = remove + live.sortedBy { it.lastSeenAt }.take(live.size - MAX_DRONES)
        }
        if (remove.isEmpty()) return
        byAddress.values.removeAll(remove)
        byUasId.values.removeAll(remove)
    }
}
