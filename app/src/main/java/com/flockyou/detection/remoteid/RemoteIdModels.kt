package com.flockyou.detection.remoteid

/**
 * Data model of broadcast drone Remote ID (ASTM F3411 / ASD-STAN prEN 4709-002, "OpenDroneID").
 *
 * Field layouts, enum values and "unknown" markers follow the encoded structs of the
 * reference implementation (opendroneid-core-c, libopendroneid/opendroneid.h); see
 * [RemoteIdParser] for the byte layout.
 */

/** How a Remote ID frame reached the phone. */
enum class RemoteIdTransport(val displayName: String, val isWifi: Boolean) {
    /** Bluetooth 4 legacy advertising: one 25-byte message per advertisement. */
    BLUETOOTH_LEGACY("Bluetooth 4 legacy advertising", false),
    /** Bluetooth 5 extended advertising (incl. long range / coded PHY): a message pack. */
    BLUETOOTH_EXTENDED("Bluetooth 5 extended / long range", false),
    /** WiFi beacon with the ASD-STAN vendor-specific information element. */
    WIFI_BEACON("WiFi beacon", true),
    /** WiFi Neighbour Awareness Networking (WiFi Aware) service discovery frame. */
    WIFI_NAN("WiFi Aware (NAN)", true)
}

/** ODID_idtype. */
enum class RemoteIdIdType(val code: Int, val displayName: String) {
    NONE(0, "None"),
    SERIAL_NUMBER(1, "Serial number (ANSI/CTA-2063-A)"),
    CAA_REGISTRATION(2, "Aviation authority registration"),
    UTM_UUID(3, "UTM assigned UUID"),
    SPECIFIC_SESSION(4, "Session ID");

    /** Higher = better identity for telling drones apart over time. */
    val identityRank: Int
        get() = when (this) {
            SERIAL_NUMBER -> 4
            CAA_REGISTRATION -> 3
            UTM_UUID -> 2
            SPECIFIC_SESSION -> 1
            NONE -> 0
        }

    companion object {
        fun fromCode(code: Int): RemoteIdIdType = values().firstOrNull { it.code == code } ?: NONE
    }
}

/** ODID_uatype. */
enum class RemoteIdUaType(val code: Int, val displayName: String) {
    NONE(0, "Not declared"),
    AEROPLANE(1, "Aeroplane (fixed wing)"),
    HELICOPTER_OR_MULTIROTOR(2, "Helicopter / multirotor"),
    GYROPLANE(3, "Gyroplane"),
    HYBRID_LIFT(4, "Hybrid lift (VTOL fixed wing)"),
    ORNITHOPTER(5, "Ornithopter"),
    GLIDER(6, "Glider"),
    KITE(7, "Kite"),
    FREE_BALLOON(8, "Free balloon"),
    CAPTIVE_BALLOON(9, "Captive balloon"),
    AIRSHIP(10, "Airship"),
    FREE_FALL_PARACHUTE(11, "Free fall / parachute"),
    ROCKET(12, "Rocket"),
    TETHERED_POWERED_AIRCRAFT(13, "Tethered powered aircraft"),
    GROUND_OBSTACLE(14, "Ground obstacle"),
    OTHER(15, "Other");

    companion object {
        fun fromCode(code: Int): RemoteIdUaType = values().firstOrNull { it.code == code } ?: NONE
    }
}

/** ODID_status. */
enum class RemoteIdStatus(val code: Int, val displayName: String) {
    UNDECLARED(0, "Undeclared"),
    GROUND(1, "On the ground"),
    AIRBORNE(2, "Airborne"),
    EMERGENCY(3, "Emergency"),
    SYSTEM_FAILURE(4, "Remote ID system failure");

    companion object {
        fun fromCode(code: Int): RemoteIdStatus = values().firstOrNull { it.code == code } ?: UNDECLARED
    }
}

/** ODID_operator_location_type. */
enum class RemoteIdOperatorLocationType(val code: Int, val displayName: String) {
    TAKEOFF(0, "Take-off point"),
    LIVE_GNSS(1, "Live operator position"),
    FIXED(2, "Fixed position");

    companion object {
        fun fromCode(code: Int): RemoteIdOperatorLocationType =
            values().firstOrNull { it.code == code } ?: TAKEOFF
    }
}

/** One decoded 25-byte Remote ID message. Unknown/invalid values are null. */
sealed class RemoteIdMessage {
    abstract val protocolVersion: Int

    data class BasicId(
        override val protocolVersion: Int,
        val idType: RemoteIdIdType,
        val uaType: RemoteIdUaType,
        /** Printable ID: ASCII for serial/registration, hex for UUID and session IDs. */
        val uasId: String
    ) : RemoteIdMessage()

    data class Location(
        override val protocolVersion: Int,
        val status: RemoteIdStatus,
        /** True: [heightM] is above ground level. False: above the take-off point. */
        val heightIsAboveGround: Boolean,
        /** Track direction in degrees clockwise from true north, 0..360. */
        val directionDeg: Double?,
        val speedHorizontalMps: Double?,
        /** Positive = climbing. */
        val speedVerticalMps: Double?,
        val latitude: Double?,
        val longitude: Double?,
        val altitudeBaroM: Double?,
        /** Geodetic (WGS-84 height above ellipsoid) altitude. */
        val altitudeGeoM: Double?,
        val heightM: Double?,
        val horizontalAccuracyCode: Int,
        val verticalAccuracyCode: Int,
        /** ODID_Vertical_accuracy code of the barometric altitude. */
        val baroAccuracyCode: Int = 0,
        /** ODID_Speed_accuracy code. */
        val speedAccuracyCode: Int = 0,
        /** Accuracy of [timestampTenths] in tenths of a second (1..15), or null when unknown. */
        val timestampAccuracyTenths: Int? = null,
        /** Tenths of a second since the last full UTC hour. */
        val timestampTenths: Int?
    ) : RemoteIdMessage() {
        val hasPosition: Boolean get() = latitude != null && longitude != null
    }

    data class SelfId(
        override val protocolVersion: Int,
        val descriptionType: Int,
        val description: String
    ) : RemoteIdMessage()

    data class System(
        override val protocolVersion: Int,
        val operatorLocationType: RemoteIdOperatorLocationType,
        val classificationType: Int,
        val operatorLatitude: Double?,
        val operatorLongitude: Double?,
        val areaCount: Int,
        val areaRadiusM: Int,
        val areaCeilingM: Double?,
        val areaFloorM: Double?,
        val categoryEu: Int,
        val classEu: Int,
        val operatorAltitudeGeoM: Double?,
        /** Unix time in seconds, or null when the drone sent no timestamp. */
        val timestampEpochSeconds: Long?
    ) : RemoteIdMessage() {
        val hasOperatorPosition: Boolean get() = operatorLatitude != null && operatorLongitude != null
    }

    data class OperatorId(
        override val protocolVersion: Int,
        val operatorIdType: Int,
        val operatorId: String
    ) : RemoteIdMessage()

    /**
     * One page of authentication data. The header of page 0 is read; the signature bytes are
     * not kept and nothing is verified (the app holds no keys to check them against).
     */
    data class Authentication(
        override val protocolVersion: Int,
        val authType: Int,
        val pageNumber: Int,
        /** Page 0 only: index of the last page, 0..15. */
        val lastPageIndex: Int? = null,
        /** Page 0 only: total length of the authentication data in bytes. */
        val lengthBytes: Int? = null,
        /** Page 0 only: Unix seconds the data was signed at, or null when not sent. */
        val timestampEpochSeconds: Long? = null
    ) : RemoteIdMessage()
}

/** The messages of one received advertisement / beacon element / NAN frame. */
data class RemoteIdFrame(
    /** Sender's rolling message counter (one byte). */
    val counter: Int,
    val messages: List<RemoteIdMessage>
)
