package com.flockyou.detection.remoteid

import com.flockyou.data.model.Detection
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.config.DetectionConstants.RemoteIdFlight
import java.util.Locale

/**
 * One drone on the live drone map: plain, immutable state made from a drone's detection row
 * and the Remote ID snapshot stored with it. This is how live data reaches the UI process: the
 * scanning service rewrites the snapshot (position, track, flight pattern) on every update, and
 * the UI reads the rows; nothing else crosses the process boundary.
 */
data class LiveDrone(
    val detectionId: String,
    /** Broadcast UAS ID, or null when the drone has not been identified. Untrusted text. */
    val uasId: String?,
    val latitude: Double?,
    val longitude: Double?,
    /** Recent flight track, oldest first (drone positions only). */
    val track: List<RemoteIdTrackPoint>,
    val operatorLatitude: Double?,
    val operatorLongitude: Double?,
    /** "Take-off point", "Live operator position"... */
    val operatorLabel: String?,
    /** The phone's position when the drone was last heard; null when not stored or unknown. */
    val phoneLatitude: Double?,
    val phoneLongitude: Double?,
    val heightM: Double?,
    val heightIsAboveGround: Boolean?,
    val altitudeM: Double?,
    val speedMps: Double?,
    val directionDeg: Double?,
    val distanceM: Double?,
    /** Seconds since the last position fix was received; null when no position was ever received. */
    val fixAgeS: Long?,
    /** Seconds since the drone was last heard at all. */
    val heardAgeS: Long,
    /** Not heard for a while: drawn dimmed, about to be removed. */
    val stale: Boolean,
    val flightPattern: DroneFlightPattern?,
    /** "Approaching you: 240 m, closing at 12 m/s", "Flight pattern: cannot be judged..." or null. */
    val flightSummary: String?,
    val threatLevel: ThreatLevel,
    /** Declared aircraft type ("Helicopter / multirotor"), or null when not declared. Untrusted. */
    val aircraftType: String? = null,
    /** What kind of ID [uasId] is ("Serial number (ANSI/CTA-2063-A)"). */
    val idKind: String? = null,
    /** Declared flight status ("Airborne", "On the ground", "Emergency"). */
    val flightStatus: String? = null,
    /** Operator ID as broadcast. Untrusted text. */
    val operatorId: String? = null,
    /** Free-text description the operator set. Untrusted text. */
    val selfId: String? = null,
    /** Climb (positive) or descent rate, m/s. */
    val verticalSpeedMps: Double? = null,
    /** Distance from the phone to the operator / take-off position. */
    val operatorDistanceM: Double? = null,
    /** How it is being received ("Bluetooth 5 extended / long range", "Wi-Fi beacon"). */
    val transports: List<String> = emptyList(),
    /** Signal strength of the last frame, dBm. */
    val rssi: Int? = null,
    /** When this drone was first heard, phone clock ms. */
    val firstSeenAt: Long = 0L
) {
    val hasPosition: Boolean get() = latitude != null && longitude != null
    val hasOperatorPosition: Boolean get() = operatorLatitude != null && operatorLongitude != null
    val hasPhonePosition: Boolean get() = phoneLatitude != null && phoneLongitude != null

    /** ID for display: the UAS ID or "Unidentified". */
    val title: String get() = uasId?.takeIf { it.isNotBlank() } ?: UNIDENTIFIED

    /** Short form of [title] for the map label (long serial numbers keep their distinguishing end). */
    val shortTitle: String
        get() = title.let { if (it.length <= MAX_LABEL_ID) it else "…" + it.takeLast(MAX_LABEL_ID - 1) }

    /** "60 m above ground · 12 m/s · 240 m away · 5 s ago"; parts that are unknown are left out. */
    val statusLine: String
        get() = listOfNotNull(
            heightM?.let { "${it.toInt()} m above ${if (heightIsAboveGround == true) "ground" else "take-off"}" }
                ?: altitudeM?.let { "altitude ${it.toInt()} m" },
            speedMps?.let { "%.0f m/s".format(Locale.US, it) },
            distanceM?.let { "${RemoteIdSnapshot.formatDistance(it)} away" },
            when {
                !hasPosition -> "position not received"
                fixAgeS != null -> "${formatAge(fixAgeS)} ago"
                else -> null
            },
            if (stale) "not heard for ${formatAge(heardAgeS)}" else null
        ).joinToString(" · ")

    /** Everything about the drone in one sentence, for screen readers. */
    val accessibilityText: String
        get() = listOfNotNull("Drone $title", statusLine.takeIf { it.isNotEmpty() }, flightSummary).joinToString(". ")

    companion object {
        const val UNIDENTIFIED = "Unidentified"
        private const val MAX_LABEL_ID = 14

        fun formatAge(seconds: Long): String = if (seconds >= 120) "${seconds / 60} min" else "${seconds.coerceAtLeast(0)} s"
    }
}

/** Builds the live drone list from detection rows. Pure; unit tested. */
object LiveDrones {

    /**
     * Every Remote ID drone in [detections] heard within [removeAfterMs] of [now], most
     * pressing first (a flight pattern, then the nearest). A drone not heard for [staleAfterMs]
     * is marked stale; one not heard for [removeAfterMs] is left out.
     *
     * A drone whose flight pattern was found but which has since gone stale keeps its track on
     * the map but no longer claims the pattern: nothing is known about what it does now.
     */
    fun from(
        detections: List<Detection>,
        now: Long,
        staleAfterMs: Long = RemoteIdFlight.MAP_STALE_AFTER_MS,
        removeAfterMs: Long = RemoteIdFlight.MAP_REMOVE_AFTER_MS
    ): List<LiveDrone> = detections.mapNotNull { detection ->
        if (!DroneFlightPattern.isRemoteIdMethod(detection.detectionMethod)) return@mapNotNull null
        val snapshot = RemoteIdSnapshot.fromRawData(detection.rawData) ?: return@mapNotNull null
        // A clock set back must not hide a drone that is being heard right now
        val heardAge = (now - snapshot.updatedAt).coerceAtLeast(0)
        if (snapshot.updatedAt <= 0 || heardAge > removeAfterMs) return@mapNotNull null
        val stale = heardAge > staleAfterMs
        val phoneKnown = detection.latitude != null && detection.longitude != null
        val distance = snapshot.distanceToDroneM ?: if (phoneKnown && snapshot.hasDronePosition) {
            RemoteIdSnapshot.distanceMeters(
                detection.latitude!!, detection.longitude!!, snapshot.droneLatitude!!, snapshot.droneLongitude!!
            )
        } else null
        LiveDrone(
            detectionId = detection.id,
            uasId = snapshot.uasId,
            latitude = snapshot.droneLatitude,
            longitude = snapshot.droneLongitude,
            track = snapshot.trackPoints(),
            operatorLatitude = snapshot.operatorLatitude,
            operatorLongitude = snapshot.operatorLongitude,
            operatorLabel = snapshot.operatorLocationTypeEnum?.displayName,
            phoneLatitude = detection.latitude.takeIf { phoneKnown },
            phoneLongitude = detection.longitude.takeIf { phoneKnown },
            heightM = snapshot.heightM,
            heightIsAboveGround = snapshot.heightIsAboveGround,
            altitudeM = snapshot.altitudeGeoM ?: snapshot.altitudeBaroM,
            speedMps = snapshot.speedMps,
            directionDeg = snapshot.directionDeg,
            distanceM = distance,
            fixAgeS = snapshot.positionUpdatedAt?.let { ((now - it).coerceAtLeast(0)) / 1000 },
            heardAgeS = heardAge / 1000,
            stale = stale,
            flightPattern = snapshot.flightPatternEnum.takeUnless { stale },
            flightSummary = if (stale) null else snapshot.flightSummary,
            threatLevel = detection.threatLevel,
            aircraftType = snapshot.uaTypeEnum?.takeIf { it != RemoteIdUaType.NONE }?.displayName,
            idKind = snapshot.idTypeEnum?.takeIf { it != RemoteIdIdType.NONE }?.displayName,
            flightStatus = snapshot.statusEnum?.takeIf { it != RemoteIdStatus.UNDECLARED }?.displayName,
            operatorId = snapshot.operatorId?.takeIf { it.isNotBlank() },
            selfId = snapshot.selfId?.takeIf { it.isNotBlank() },
            verticalSpeedMps = snapshot.verticalSpeedMps,
            operatorDistanceM = snapshot.distanceToOperatorM ?: if (phoneKnown && snapshot.hasOperatorPosition) {
                RemoteIdSnapshot.distanceMeters(
                    detection.latitude!!, detection.longitude!!, snapshot.operatorLatitude!!, snapshot.operatorLongitude!!
                )
            } else null,
            transports = snapshot.transportEnums.map { it.displayName },
            rssi = detection.rssi.takeIf { it < 0 },
            firstSeenAt = snapshot.firstSeenAt
        )
    }.sortedWith(
        compareBy<LiveDrone> { it.stale }
            .thenByDescending { it.flightPattern?.score ?: 0 }
            .thenBy { it.distanceM ?: Double.MAX_VALUE }
            .thenBy { it.detectionId }
    )

    /** The phone's position for the map: the one stored with the most recently heard drone. */
    fun phonePosition(drones: List<LiveDrone>): Pair<Double, Double>? =
        drones.filter { it.hasPhonePosition }.minByOrNull { it.heardAgeS }?.let { it.phoneLatitude!! to it.phoneLongitude!! }
}
