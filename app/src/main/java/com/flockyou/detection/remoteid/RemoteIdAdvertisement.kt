package com.flockyou.detection.remoteid

/**
 * Finds the Remote ID service data in the raw bytes of a Bluetooth advertisement, for frame
 * sources that deliver the advertising payload itself instead of an Android `ScanRecord`
 * (the platform scan path reads the same bytes with `ScanRecord.getServiceData`).
 *
 * Advertising payload layout (Bluetooth Core Specification, Vol 3 Part C section 11): a
 * sequence of AD structures, each one length byte (covering the type byte and the data),
 * one AD type byte, then the data. A zero length ends the significant part.
 */
object RemoteIdAdvertisement {

    /**
     * AD type "Service Data - 16-bit UUID": the data starts with the UUID, little endian.
     * Source: Bluetooth SIG Assigned Numbers, section 2.3 "Common Data Types" (0x16); the
     * same value the framing note in [RemoteIdParser] gives for the ASTM F3411 transport.
     */
    const val AD_TYPE_SERVICE_DATA_16 = 0x16

    /** A legacy advertisement carries at most 31 bytes; anything longer is extended advertising. */
    const val LEGACY_ADVERTISEMENT_MAX_BYTES = 31

    /**
     * Longer input is not an advertisement: the largest extended advertising data length a
     * controller can report is 0x0672 = 1650 bytes (Core Specification, HCI command
     * "LE Read Maximum Advertising Data Length").
     */
    private const val MAX_ADVERTISEMENT_BYTES = 1650

    /**
     * The service data of UUID 0xFFFA (the bytes after the UUID, the form
     * [RemoteIdParser.parseBleServiceData] takes), or null when the advertisement has none.
     * Never throws: a structure that runs past the end stops the walk.
     */
    fun serviceData(advertisement: ByteArray?): ByteArray? {
        if (advertisement == null || advertisement.size > MAX_ADVERTISEMENT_BYTES) return null
        var at = 0
        while (at < advertisement.size) {
            val length = advertisement[at].toInt() and 0xFF
            if (length == 0) return null
            val next = at + 1 + length
            if (next > advertisement.size) return null
            val type = advertisement[at + 1].toInt() and 0xFF
            if (type == AD_TYPE_SERVICE_DATA_16 && length >= 3) {
                val uuid = (advertisement[at + 2].toInt() and 0xFF) or ((advertisement[at + 3].toInt() and 0xFF) shl 8)
                if (uuid == RemoteIdParser.BLE_SERVICE_UUID_16) return advertisement.copyOfRange(at + 4, next)
            }
            at = next
        }
        return null
    }

    /** The Remote ID messages of a raw advertisement, or null when it is not a Remote ID broadcast. */
    fun parse(advertisement: ByteArray?): RemoteIdFrame? =
        RemoteIdParser.parseBleServiceData(serviceData(advertisement))
}
