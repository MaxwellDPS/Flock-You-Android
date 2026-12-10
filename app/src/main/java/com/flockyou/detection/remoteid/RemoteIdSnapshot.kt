package com.flockyou.detection.remoteid

import com.google.gson.Gson
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Latest known state of one drone, merged from every Remote ID message and transport.
 *
 * Stored in `Detection.rawData` as [RAW_DATA_PREFIX] + JSON, so it survives in the encrypted
 * database, crosses the process boundary to the UI with the detection itself, and needs no
 * Room schema change. Read it back with [fromRawData].
 *
 * Every text field was chosen by whoever configured the drone: treat as untrusted input.
 */
data class RemoteIdSnapshot(
    val uasId: String? = null,
    /** [RemoteIdIdType] name. */
    val idType: String? = null,
    /** [RemoteIdUaType] name. */
    val uaType: String? = null,
    /** [RemoteIdStatus] name. */
    val status: String? = null,

    val droneLatitude: Double? = null,
    val droneLongitude: Double? = null,
    val altitudeGeoM: Double? = null,
    val altitudeBaroM: Double? = null,
    val heightM: Double? = null,
    val heightIsAboveGround: Boolean? = null,
    val speedMps: Double? = null,
    val verticalSpeedMps: Double? = null,
    val directionDeg: Double? = null,
    /** When the drone position was last received (phone clock, ms). */
    val positionUpdatedAt: Long? = null,

    val operatorLatitude: Double? = null,
    val operatorLongitude: Double? = null,
    val operatorAltitudeGeoM: Double? = null,
    /** [RemoteIdOperatorLocationType] name. */
    val operatorLocationType: String? = null,
    val operatorId: String? = null,
    val selfId: String? = null,

    /** Distance from the phone when the position was received; null without a phone fix. */
    val distanceToDroneM: Double? = null,
    val distanceToOperatorM: Double? = null,

    /** [RemoteIdTransport] names this drone was heard on. */
    val transports: List<String> = emptyList(),
    /** Transmitter addresses (BLE address / WiFi BSSID) seen for this drone. */
    val addresses: List<String> = emptyList(),
    val ssid: String? = null,
    val protocolVersion: Int? = null,
    val firstSeenAt: Long = 0L,
    val updatedAt: Long = 0L,

    /**
     * Recent flight track of the drone ([RemoteIdTrackCodec] text; the drone's own positions
     * only, never the phone's). Read it with [trackPoints].
     */
    val track: String? = null,
    /** [DroneFlightAssessment.Status] name of the latest flight-pattern analysis; null when none was made. */
    val flightStatus: String? = null,
    /** [DroneFlightPattern] name of the pattern the drone is flying now, if any. */
    val flightPattern: String? = null,
    /** Numbers of [flightPattern] ("240 m, closing at 12 m/s"); null when distances are not stored. */
    val flightDetail: String? = null
) {
    val flightStatusEnum: DroneFlightAssessment.Status? get() = DroneFlightAssessment.Status.fromName(flightStatus)
    val flightPatternEnum: DroneFlightPattern? get() = DroneFlightPattern.fromName(flightPattern)

    /** The stored flight track, oldest point first; empty when there is none. */
    fun trackPoints(): List<RemoteIdTrackPoint> = RemoteIdTrackCodec.decode(track)

    /** One line on what the drone is doing relative to the phone, or null when never analysed. */
    val flightSummary: String?
        get() {
            val pattern = flightPatternEnum
            return when {
                pattern != null -> pattern.shortLabel + (flightDetail?.let { ": $it" } ?: "")
                else -> flightStatusEnum?.displayText
            }
        }

    val hasDronePosition: Boolean get() = droneLatitude != null && droneLongitude != null
    val hasOperatorPosition: Boolean get() = operatorLatitude != null && operatorLongitude != null

    val idTypeEnum: RemoteIdIdType? get() = idType?.let { n -> RemoteIdIdType.values().firstOrNull { it.name == n } }
    val uaTypeEnum: RemoteIdUaType? get() = uaType?.let { n -> RemoteIdUaType.values().firstOrNull { it.name == n } }
    val statusEnum: RemoteIdStatus? get() = status?.let { n -> RemoteIdStatus.values().firstOrNull { it.name == n } }
    val operatorLocationTypeEnum: RemoteIdOperatorLocationType?
        get() = operatorLocationType?.let { n -> RemoteIdOperatorLocationType.values().firstOrNull { it.name == n } }
    val transportEnums: List<RemoteIdTransport>
        get() = transports.mapNotNull { n -> RemoteIdTransport.values().firstOrNull { it.name == n } }

    fun toRawData(): String = RAW_DATA_PREFIX + gson.toJson(this)

    /**
     * Single-line facts for an LLM prompt or a text export. [clean] must strip prompt
     * control markers (the drone's operator chose the ID and description strings).
     */
    fun describeLines(clean: (String) -> String = { it }): List<String> = buildList {
        add("Source: broadcast drone Remote ID (ASTM F3411), decoded on-device")
        uasId?.let { add("UAS ID: ${clean(it)}" + (idTypeEnum?.let { t -> " (${t.displayName})" } ?: "")) }
        uaTypeEnum?.takeIf { it != RemoteIdUaType.NONE }?.let { add("Aircraft type: ${it.displayName}") }
        statusEnum?.let { add("Status: ${it.displayName}") }
        if (hasDronePosition) add("Drone position: ${formatCoordinate(droneLatitude!!)}, ${formatCoordinate(droneLongitude!!)}")
        distanceToDroneM?.let { add("Distance to drone: ${formatDistance(it)}") }
        heightM?.let { add("Height: ${it.toInt()} m above ${if (heightIsAboveGround == true) "ground" else "take-off point"}") }
        altitudeGeoM?.let { add("Altitude (geodetic): ${it.toInt()} m") }
        if (altitudeGeoM == null) altitudeBaroM?.let { add("Altitude (barometric): ${it.toInt()} m") }
        speedMps?.let { add("Ground speed: ${"%.1f".format(java.util.Locale.US, it)} m/s") }
        directionDeg?.let { add("Track: ${it.toInt()} deg") }
        if (hasOperatorPosition) {
            add(
                "Operator position: ${formatCoordinate(operatorLatitude!!)}, ${formatCoordinate(operatorLongitude!!)}" +
                    (operatorLocationTypeEnum?.let { " (${it.displayName})" } ?: "")
            )
        }
        distanceToOperatorM?.let { add("Distance to operator: ${formatDistance(it)}") }
        operatorId?.takeIf { it.isNotBlank() }?.let { add("Operator ID: ${clean(it)}") }
        selfId?.takeIf { it.isNotBlank() }?.let { add("Operator's description: ${clean(it)}") }
        if (transports.isNotEmpty()) add("Received via: ${transportEnums.joinToString { it.displayName }}")
        flightPatternEnum?.let { add("Flight pattern relative to the user: ${it.headline}" + (flightDetail?.let { d -> " ($d)" } ?: "")) }
    }

    companion object {
        const val RAW_DATA_PREFIX = "REMOTE_ID:"
        private val gson = Gson()

        fun isRemoteIdRawData(rawData: String?): Boolean = rawData?.startsWith(RAW_DATA_PREFIX) == true

        /** Null when [rawData] is not a Remote ID snapshot or cannot be read. */
        fun fromRawData(rawData: String?): RemoteIdSnapshot? {
            if (rawData == null || !rawData.startsWith(RAW_DATA_PREFIX)) return null
            return try {
                gson.fromJson(rawData.substring(RAW_DATA_PREFIX.length), RemoteIdSnapshot::class.java)
                    ?.let { it.copy(transports = nullToEmpty(it.transports), addresses = nullToEmpty(it.addresses)) }
            } catch (e: Exception) {
                null
            }
        }

        // Gson bypasses Kotlin defaults: a list missing from the JSON arrives as null.
        private fun nullToEmpty(list: List<String>?): List<String> = list ?: emptyList()

        fun formatCoordinate(value: Double): String = "%.5f".format(java.util.Locale.US, value)

        fun formatDistance(meters: Double): String =
            if (meters >= 1000) "%.1f km".format(java.util.Locale.US, meters / 1000.0) else "${meters.toInt()} m"

        /** Great-circle distance in metres (haversine). */
        fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6371000.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
            return 2 * r * atan2(sqrt(a), sqrt(1 - a))
        }
    }
}
