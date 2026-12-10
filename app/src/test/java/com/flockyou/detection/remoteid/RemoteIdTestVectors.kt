package com.flockyou.detection.remoteid

/**
 * Remote ID byte vectors built by hand from the ASTM F3411 / opendroneid.h field layout,
 * independently of [RemoteIdParser] (no shared constants or helpers).
 */
internal object RemoteIdTestVectors {

    const val VERSION = 2

    private fun message(type: Int, version: Int = VERSION): ByteArray =
        ByteArray(25).also { it[0] = ((type shl 4) or version).toByte() }

    private fun ByteArray.putLe16(at: Int, value: Int) {
        this[at] = (value and 0xFF).toByte()
        this[at + 1] = ((value shr 8) and 0xFF).toByte()
    }

    private fun ByteArray.putLe32(at: Int, value: Long) {
        for (i in 0..3) this[at + i] = ((value shr (8 * i)) and 0xFF).toByte()
    }

    private fun ByteArray.putAscii(at: Int, text: String) {
        text.toByteArray(Charsets.US_ASCII).copyInto(this, at)
    }

    /** Degrees to the 1e-7 degree integer, as a raw 32-bit pattern. */
    fun deg(value: Double): Long = Math.round(value * 1e7) and 0xFFFFFFFFL

    /** Metres to the altitude encoding (0.5 m steps, -1000 m offset). */
    fun alt(meters: Double): Int = ((meters + 1000.0) * 2).toInt()

    /** Basic ID: byte 1 = idType<<4 | uaType, bytes 2..21 = ID. */
    fun basicId(idType: Int, uaType: Int, id: String): ByteArray = message(0).also {
        it[1] = ((idType shl 4) or uaType).toByte()
        it.putAscii(2, id)
    }

    fun basicIdBinary(idType: Int, uaType: Int, id: ByteArray): ByteArray = message(0).also {
        it[1] = ((idType shl 4) or uaType).toByte()
        id.copyInto(it, 2)
    }

    /**
     * Location. byte 1 = status<<4 | heightType<<2 | eastWest<<1 | speedMult.
     * @param rawDirection 0..179 (+180 when [eastWest] is 1)
     */
    fun location(
        status: Int,
        heightType: Int,
        eastWest: Int,
        speedMult: Int,
        rawDirection: Int,
        rawSpeed: Int,
        rawVerticalSpeed: Int,
        latitude: Long,
        longitude: Long,
        rawAltBaro: Int,
        rawAltGeo: Int,
        rawHeight: Int,
        timestampTenths: Int = 0x1234
    ): ByteArray = message(1).also {
        it[1] = ((status shl 4) or (heightType shl 2) or (eastWest shl 1) or speedMult).toByte()
        it[2] = rawDirection.toByte()
        it[3] = rawSpeed.toByte()
        it[4] = rawVerticalSpeed.toByte()
        it.putLe32(5, latitude)
        it.putLe32(9, longitude)
        it.putLe16(13, rawAltBaro)
        it.putLe16(15, rawAltGeo)
        it.putLe16(17, rawHeight)
        it[19] = ((4 shl 4) or 10).toByte() // vertical accuracy 4, horizontal accuracy 10
        it[20] = ((3 shl 4) or 2).toByte()
        it.putLe16(21, timestampTenths)
        it[23] = 1
    }

    /** Self ID: byte 1 = description type, bytes 2..24 = text. */
    fun selfId(text: String): ByteArray = message(3).also { it.putAscii(2, text) }

    /** System: byte 1 = classification<<2 | operatorLocationType. */
    fun system(
        operatorLocationType: Int,
        classificationType: Int,
        operatorLatitude: Long,
        operatorLongitude: Long,
        areaCount: Int,
        rawAreaRadius: Int,
        rawOperatorAlt: Int,
        rawTimestamp: Long
    ): ByteArray = message(4).also {
        it[1] = ((classificationType shl 2) or operatorLocationType).toByte()
        it.putLe32(2, operatorLatitude)
        it.putLe32(6, operatorLongitude)
        it.putLe16(10, areaCount)
        it[12] = rawAreaRadius.toByte()
        it.putLe16(13, alt(120.0))
        it.putLe16(15, alt(0.0))
        it[17] = ((2 shl 4) or 5).toByte() // EU category 2, class 5
        it.putLe16(18, rawOperatorAlt)
        it.putLe32(20, rawTimestamp)
    }

    /** Operator ID: byte 1 = type, bytes 2..21 = ID. */
    fun operatorId(id: String): ByteArray = message(5).also { it.putAscii(2, id) }

    fun auth(): ByteArray = message(2).also { it[1] = ((1 shl 4) or 0).toByte() }

    /** Message pack: 0xF header, message size, count, messages. */
    fun pack(vararg messages: ByteArray, declaredSize: Int = 25, declaredCount: Int = messages.size): ByteArray {
        val out = ByteArray(3 + messages.size * 25)
        out[0] = ((0xF shl 4) or VERSION).toByte()
        out[1] = declaredSize.toByte()
        out[2] = declaredCount.toByte()
        messages.forEachIndexed { i, m -> m.copyInto(out, 3 + i * 25) }
        return out
    }

    /** Bluetooth service data of UUID 0xFFFA: app code 0x0D, counter, payload. */
    fun bleServiceData(counter: Int, payload: ByteArray, appCode: Int = 0x0D): ByteArray =
        byteArrayOf(appCode.toByte(), counter.toByte()) + payload

    /** Body of the WiFi vendor element: CID FA-0B-BC, type 0x0D, counter, pack. */
    fun wifiVendorElement(counter: Int, pack: ByteArray, cid: IntArray = intArrayOf(0xFA, 0x0B, 0xBC), type: Int = 0x0D): ByteArray =
        byteArrayOf(cid[0].toByte(), cid[1].toByte(), cid[2].toByte(), type.toByte(), counter.toByte()) + pack

    // A drone over central Berlin, operator ~300 m away
    const val SERIAL = "1581F5FKD229N00A12BC"
    const val DRONE_LAT = 52.5200066
    const val DRONE_LON = 13.4049540
    const val OPERATOR_LAT = 52.5180000
    const val OPERATOR_LON = 13.4020000

    fun sampleBasicId(): ByteArray = basicId(idType = 1, uaType = 2, id = SERIAL)

    /** Airborne, AGL height 60 m, track 270 deg, 12.5 m/s, climbing 1.5 m/s. */
    fun sampleLocation(): ByteArray = location(
        status = 2, heightType = 1, eastWest = 1, speedMult = 0,
        rawDirection = 90, rawSpeed = 50, rawVerticalSpeed = 3,
        latitude = deg(DRONE_LAT), longitude = deg(DRONE_LON),
        rawAltBaro = alt(95.5), rawAltGeo = alt(140.0), rawHeight = alt(60.0)
    )

    fun sampleSystem(): ByteArray = system(
        operatorLocationType = 1, classificationType = 1,
        operatorLatitude = deg(OPERATOR_LAT), operatorLongitude = deg(OPERATOR_LON),
        areaCount = 1, rawAreaRadius = 5, rawOperatorAlt = alt(80.0),
        rawTimestamp = 200_000_000L
    )
}
