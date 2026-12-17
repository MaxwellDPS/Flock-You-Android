package com.flockyou.detection.remoteid

/**
 * Pure-Kotlin parser for broadcast drone Remote ID (ASTM F3411-22a / "OpenDroneID").
 *
 * Message layout (all multi-byte fields little endian), as in the packed structs of the
 * reference implementation opendroneid-core-c (libopendroneid/opendroneid.h):
 *
 * ```
 * every message: 25 bytes, byte 0 = (message type << 4) | protocol version
 *
 * Basic ID (0)     1: (ID type << 4) | UA type      2..21: UAS ID      22..24: reserved
 * Location (1)     1: status<<4 | heightType<<2 | eastWest<<1 | speedMult
 *                  2: direction   3: horizontal speed   4: vertical speed (int8)
 *                  5..8: latitude (int32, 1e-7 deg)     9..12: longitude
 *                  13..14: baro altitude   15..16: geodetic altitude   17..18: height
 *                  19: vertAcc<<4 | horizAcc   20: baroAcc<<4 | speedAcc
 *                  21..22: timestamp (0.1 s since the hour)   23: timestamp accuracy
 * Authentication (2)  1: (auth type << 4) | page number
 *                  page 0 only: 2: last page index   3: data length
 *                  4..7: timestamp (seconds since 2019-01-01T00:00:00Z)   8..24: data
 *                  other pages: 2..24: data   (the data itself is not interpreted)
 * Self ID (3)      1: description type   2..24: text (23 bytes)
 * System (4)       1: classificationType<<2 | operatorLocationType
 *                  2..5: operator latitude   6..9: operator longitude
 *                  10..11: area count   12: area radius (x10 m)
 *                  13..14: area ceiling   15..16: area floor
 *                  17: categoryEU<<4 | classEU   18..19: operator geodetic altitude
 *                  20..23: timestamp (seconds since 2019-01-01T00:00:00Z)
 * Operator ID (5)  1: operator ID type   2..21: operator ID
 * Message pack (F) 1: single message size (25)   2: message count (1..9)   3..: messages
 * ```
 *
 * Scaling: altitudes = raw * 0.5 - 1000 m (raw 0 = unknown); horizontal speed = raw * 0.25
 * m/s, or raw * 0.75 + 63.75 when the multiplier bit is set (255 m/s = unknown); vertical
 * speed = raw * 0.5 m/s (63 m/s = unknown); direction = raw (+180 when the east/west bit is
 * set; 361 = unknown).
 *
 * Transport framing (ASTM F3411, as implemented by opendroneid-core-c wifi.c and the
 * OpenDroneID Android receiver):
 *  - Bluetooth: Service Data AD (0x16) for 16-bit UUID 0xFFFA, then application code 0x0D,
 *    a one-byte message counter, then one message (BT4 legacy) or a message pack (BT5).
 *  - WiFi beacon: vendor-specific element (ID 221), CID FA-0B-BC, vendor type 0x0D, a
 *    one-byte message counter, then a message pack.
 *  - WiFi NAN: service "org.opendroneid.remoteid"; service info = one-byte message counter,
 *    then a message pack.
 */
object RemoteIdParser {

    const val MESSAGE_SIZE = 25
    const val MAX_MESSAGES_IN_PACK = 9

    /**
     * 16-bit UUID 0xFFFA, "ASTM Remote ID".
     * Source: Bluetooth SIG Assigned Numbers, uuids/sdo_uuids.yaml (SDO UUIDs).
     */
    const val BLE_SERVICE_UUID_16 = 0xFFFA
    const val BLE_SERVICE_UUID = "0000fffa-0000-1000-8000-00805f9b34fb"

    /** Application code that follows the UUID in the service data (ASTM F3411 / OpenDroneID). */
    const val APP_CODE = 0x0D

    /**
     * IEEE Company ID (CID) FA-0B-BC, assigned to ASD-STAN, used in the Remote ID beacon
     * vendor element. Source: opendroneid-core-c wifi.c (`asd_stan_oui`) and the OpenDroneID
     * Android receiver (`DRI_CID`). It is a CID, not an OUI, so it is not in assets/oui.csv.
     */
    val WIFI_VENDOR_CID = intArrayOf(0xFA, 0x0B, 0xBC)
    const val WIFI_VENDOR_TYPE = 0x0D
    const val WIFI_VENDOR_ELEMENT_ID = 221

    /** NAN service name (opendroneid-core-c wifi.c, OpenDroneID Android receiver). */
    const val NAN_SERVICE_NAME = "org.opendroneid.remoteid"

    private const val TYPE_BASIC_ID = 0x0
    private const val TYPE_LOCATION = 0x1
    private const val TYPE_AUTH = 0x2
    private const val TYPE_SELF_ID = 0x3
    private const val TYPE_SYSTEM = 0x4
    private const val TYPE_OPERATOR_ID = 0x5
    private const val TYPE_PACK = 0xF

    private const val ID_SIZE = 20
    private const val STR_SIZE = 23
    private const val MAX_AUTH_PAGES = 16
    private const val AUTH_PAGE_ZERO_DATA = 17
    private const val AUTH_PAGE_NONZERO_DATA = 23

    /** 2019-01-01T00:00:00Z as Unix seconds: epoch of the System message timestamp. */
    private const val SYSTEM_TIMESTAMP_EPOCH = 1546300800L

    // ==================== Transport framing ====================

    /**
     * Service data of UUID 0xFFFA as returned by `ScanRecord.getServiceData()` (the bytes
     * after the UUID): application code, counter, then a message or a message pack.
     */
    fun parseBleServiceData(serviceData: ByteArray?): RemoteIdFrame? {
        if (serviceData == null || serviceData.size < 2 + MESSAGE_SIZE) return null
        if (u8(serviceData, 0) != APP_CODE) return null
        return frame(u8(serviceData, 1), parseMessages(serviceData, 2))
    }

    /**
     * Body of a vendor-specific information element (the bytes after element ID and length,
     * as returned by `ScanResult.InformationElement.getBytes()`).
     */
    fun parseWifiVendorElement(body: ByteArray?): RemoteIdFrame? {
        if (body == null || body.size < 5 + 3 + MESSAGE_SIZE) return null
        if (u8(body, 0) != WIFI_VENDOR_CID[0] || u8(body, 1) != WIFI_VENDOR_CID[1] ||
            u8(body, 2) != WIFI_VENDOR_CID[2] || u8(body, 3) != WIFI_VENDOR_TYPE
        ) return null
        return frame(u8(body, 4), parseMessages(body, 5))
    }

    /** Service specific info of a discovered NAN service: counter, then a message pack. */
    fun parseNanServiceInfo(info: ByteArray?): RemoteIdFrame? {
        if (info == null || info.size < 1 + 3 + MESSAGE_SIZE) return null
        return frame(u8(info, 0), parseMessages(info, 1))
    }

    private fun frame(counter: Int, messages: List<RemoteIdMessage>): RemoteIdFrame? =
        if (messages.isEmpty()) null else RemoteIdFrame(counter, messages)

    // ==================== Messages ====================

    /**
     * Decode the message that starts at [offset]. A message pack is expanded into its
     * messages; anything malformed yields an empty list (never throws).
     */
    fun parseMessages(data: ByteArray, offset: Int = 0): List<RemoteIdMessage> {
        if (offset < 0 || data.size < offset + 3) return emptyList()
        val type = u8(data, offset) shr 4
        if (type != TYPE_PACK) return listOfNotNull(parseSingle(data, offset))

        val messageSize = u8(data, offset + 1)
        val count = u8(data, offset + 2)
        if (messageSize != MESSAGE_SIZE || count < 1 || count > MAX_MESSAGES_IN_PACK) return emptyList()
        if (data.size < offset + 3 + count * MESSAGE_SIZE) return emptyList()
        val out = ArrayList<RemoteIdMessage>(count)
        for (i in 0 until count) {
            val at = offset + 3 + i * MESSAGE_SIZE
            // A pack inside a pack is not allowed
            if (u8(data, at) shr 4 == TYPE_PACK) continue
            parseSingle(data, at)?.let { out.add(it) }
        }
        return out
    }

    /** Decode one 25-byte non-pack message at [offset], or null when it is not valid. */
    fun parseSingle(data: ByteArray, offset: Int = 0): RemoteIdMessage? {
        if (offset < 0 || data.size < offset + MESSAGE_SIZE) return null
        val header = u8(data, offset)
        val version = header and 0x0F
        return when (header shr 4) {
            TYPE_BASIC_ID -> parseBasicId(data, offset, version)
            TYPE_LOCATION -> parseLocation(data, offset, version)
            TYPE_AUTH -> parseAuthentication(data, offset, version)
            TYPE_SELF_ID -> RemoteIdMessage.SelfId(
                version, descriptionType = u8(data, offset + 1), description = ascii(data, offset + 2, STR_SIZE)
            )
            TYPE_SYSTEM -> parseSystem(data, offset, version)
            TYPE_OPERATOR_ID -> RemoteIdMessage.OperatorId(
                version, operatorIdType = u8(data, offset + 1), operatorId = ascii(data, offset + 2, ID_SIZE)
            )
            else -> null
        }
    }

    private fun parseAuthentication(d: ByteArray, o: Int, version: Int): RemoteIdMessage.Authentication {
        val authType = u8(d, o + 1) shr 4
        val page = u8(d, o + 1) and 0x0F
        if (page != 0) return RemoteIdMessage.Authentication(version, authType, page)
        val lastPage = u8(d, o + 2)
        val length = u8(d, o + 3)
        val rawTimestamp = i32(d, o + 4).toLong() and 0xFFFFFFFFL
        // ODID_AUTH_MAX_PAGES = 16; 17 bytes on page 0 and 23 on each further page
        val valid = lastPage < MAX_AUTH_PAGES && length <= AUTH_PAGE_ZERO_DATA + AUTH_PAGE_NONZERO_DATA * lastPage
        return RemoteIdMessage.Authentication(
            protocolVersion = version,
            authType = authType,
            pageNumber = 0,
            lastPageIndex = lastPage.takeIf { valid },
            lengthBytes = length.takeIf { valid },
            timestampEpochSeconds = if (rawTimestamp == 0L) null else SYSTEM_TIMESTAMP_EPOCH + rawTimestamp
        )
    }

    private fun parseBasicId(d: ByteArray, o: Int, version: Int): RemoteIdMessage.BasicId {
        val b = u8(d, o + 1)
        val idType = RemoteIdIdType.fromCode(b shr 4)
        val uasId = when (idType) {
            // 16-byte binary UUID
            RemoteIdIdType.UTM_UUID -> hex(d, o + 2, 16)
            // First byte = session ID type, then opaque bytes: trailing zero padding dropped
            RemoteIdIdType.SPECIFIC_SESSION -> hexTrimmed(d, o + 2, ID_SIZE)
            else -> ascii(d, o + 2, ID_SIZE)
        }
        return RemoteIdMessage.BasicId(version, idType, RemoteIdUaType.fromCode(b and 0x0F), uasId)
    }

    private fun parseLocation(d: ByteArray, o: Int, version: Int): RemoteIdMessage.Location {
        val flags = u8(d, o + 1)
        val eastWest = (flags shr 1) and 0x01
        val speedMult = flags and 0x01

        val direction = (u8(d, o + 2) + if (eastWest == 1) 180 else 0).toDouble()
        val rawSpeed = u8(d, o + 3)
        val speed = if (speedMult == 0) rawSpeed * 0.25 else rawSpeed * 0.75 + 255 * 0.25
        val verticalSpeed = d[o + 4].toInt() * 0.5

        val (lat, lon) = position(i32(d, o + 5), i32(d, o + 9))
        val timestamp = u16(d, o + 21)
        return RemoteIdMessage.Location(
            protocolVersion = version,
            status = RemoteIdStatus.fromCode(flags shr 4),
            heightIsAboveGround = (flags shr 2) and 0x01 == 1,
            directionDeg = direction.takeIf { it <= 360.0 },
            speedHorizontalMps = speed.takeIf { it < 255.0 },
            speedVerticalMps = verticalSpeed.takeIf { it > -63.0 && it < 63.0 },
            latitude = lat,
            longitude = lon,
            altitudeBaroM = altitude(u16(d, o + 13)),
            altitudeGeoM = altitude(u16(d, o + 15)),
            heightM = altitude(u16(d, o + 17)),
            horizontalAccuracyCode = u8(d, o + 19) and 0x0F,
            verticalAccuracyCode = u8(d, o + 19) shr 4,
            baroAccuracyCode = u8(d, o + 20) shr 4,
            speedAccuracyCode = u8(d, o + 20) and 0x0F,
            timestampAccuracyTenths = (u8(d, o + 23) and 0x0F).takeIf { it != 0 },
            timestampTenths = timestamp.takeIf { it != 0xFFFF && it <= 36000 }
        )
    }

    private fun parseSystem(d: ByteArray, o: Int, version: Int): RemoteIdMessage.System {
        val flags = u8(d, o + 1)
        val (lat, lon) = position(i32(d, o + 2), i32(d, o + 6))
        val rawTimestamp = i32(d, o + 20).toLong() and 0xFFFFFFFFL
        return RemoteIdMessage.System(
            protocolVersion = version,
            operatorLocationType = RemoteIdOperatorLocationType.fromCode(flags and 0x03),
            classificationType = (flags shr 2) and 0x07,
            operatorLatitude = lat,
            operatorLongitude = lon,
            areaCount = u16(d, o + 10),
            areaRadiusM = u8(d, o + 12) * 10,
            areaCeilingM = altitude(u16(d, o + 13)),
            areaFloorM = altitude(u16(d, o + 15)),
            categoryEu = u8(d, o + 17) shr 4,
            classEu = u8(d, o + 17) and 0x0F,
            operatorAltitudeGeoM = altitude(u16(d, o + 18)),
            timestampEpochSeconds = if (rawTimestamp == 0L) null else SYSTEM_TIMESTAMP_EPOCH + rawTimestamp
        )
    }

    // ==================== Field helpers ====================

    /** 1e-7 degree integers to degrees. (0, 0) and out-of-range values mean "unknown". */
    private fun position(rawLat: Int, rawLon: Int): Pair<Double?, Double?> {
        if (rawLat == 0 && rawLon == 0) return null to null
        val lat = rawLat * 1e-7
        val lon = rawLon * 1e-7
        if (lat < -90.0 || lat > 90.0 || lon < -180.0 || lon > 180.0) return null to null
        return lat to lon
    }

    /** raw * 0.5 - 1000 m; raw 0 (-1000 m) is the "unknown" marker. */
    private fun altitude(raw: Int): Double? = if (raw == 0) null else raw * 0.5 - 1000.0

    private fun u8(d: ByteArray, i: Int): Int = d[i].toInt() and 0xFF

    private fun u16(d: ByteArray, i: Int): Int = u8(d, i) or (u8(d, i + 1) shl 8)

    private fun i32(d: ByteArray, i: Int): Int =
        u8(d, i) or (u8(d, i + 1) shl 8) or (u8(d, i + 2) shl 16) or (u8(d, i + 3) shl 24)

    /** Printable ASCII up to the first NUL; anything else is dropped (attacker-chosen text). */
    private fun ascii(d: ByteArray, start: Int, length: Int): String {
        val sb = StringBuilder(length)
        for (i in start until start + length) {
            val c = u8(d, i)
            if (c == 0) break
            if (c in 0x20..0x7E) sb.append(c.toChar())
        }
        return sb.toString().trim()
    }

    private fun hex(d: ByteArray, start: Int, length: Int): String =
        buildString(length * 2) { for (i in start until start + length) append("%02X".format(u8(d, i))) }

    private fun hexTrimmed(d: ByteArray, start: Int, length: Int): String {
        var end = start + length
        while (end > start + 1 && d[end - 1].toInt() == 0) end--
        return hex(d, start, end - start)
    }
}
