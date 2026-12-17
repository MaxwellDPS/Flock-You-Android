package com.flockyou.detection.remoteid

/**
 * Plain wording for the coded fields of Remote ID messages. Values are those of the enums in
 * the reference implementation, opendroneid-core-c `libopendroneid/opendroneid.h`
 * (ODID_Horizontal_accuracy, ODID_Vertical_accuracy, ODID_Speed_accuracy,
 * ODID_Timestamp_accuracy, ODID_authtype, ODID_desctype, ODID_classification_type,
 * ODID_category_EU, ODID_class_EU), read 2026-12-17. A code the header marks as reserved or
 * unknown gives null, so the row is left out instead of showing a guess.
 *
 * Every figure is the drone's own claim about itself.
 */
object RemoteIdCodes {

    /** Horizontal position accuracy: "within 10 m". Codes 1-8 are nautical-mile classes. */
    fun horizontalAccuracy(code: Int?): String? = when (code) {
        1 -> "within 18.5 km"
        2 -> "within 7.4 km"
        3 -> "within 3.7 km"
        4 -> "within 1.85 km"
        5 -> "within 926 m"
        6 -> "within 556 m"
        7 -> "within 185 m"
        8 -> "within 93 m"
        9 -> "within 30 m"
        10 -> "within 10 m"
        11 -> "within 3 m"
        12 -> "within 1 m"
        else -> null
    }

    /** Vertical accuracy of the geodetic altitude, and of the barometric altitude (same scale). */
    fun verticalAccuracy(code: Int?): String? = when (code) {
        1 -> "within 150 m"
        2 -> "within 45 m"
        3 -> "within 25 m"
        4 -> "within 10 m"
        5 -> "within 3 m"
        6 -> "within 1 m"
        else -> null
    }

    fun speedAccuracy(code: Int?): String? = when (code) {
        1 -> "within 10 m/s"
        2 -> "within 3 m/s"
        3 -> "within 1 m/s"
        4 -> "within 0.3 m/s"
        else -> null
    }

    /** Timestamp accuracy is coded in tenths of a second, 1..15. */
    fun timestampAccuracy(tenths: Int?): String? =
        if (tenths != null && tenths in 1..15) "within ${tenths / 10}.${tenths % 10} s" else null

    /** "12:34.5 past the hour (UTC)" for tenths of a second since the last full UTC hour. */
    fun timeInHour(tenths: Int?): String? {
        if (tenths == null || tenths !in 0..36000) return null
        val seconds = tenths / 10
        return "%02d:%02d.%d past the hour (UTC)".format(java.util.Locale.US, seconds / 60, seconds % 60, tenths % 10)
    }

    const val CLASSIFICATION_EU = 1

    /** EU category of operation; null when undeclared or reserved. */
    fun euCategory(code: Int?): String? = when (code) {
        1 -> "Open"
        2 -> "Specific"
        3 -> "Certified"
        else -> null
    }

    /** EU aircraft class C0..C6; null when undeclared or reserved. */
    fun euClass(code: Int?): String? = if (code != null && code in 1..7) "C${code - 1}" else null

    /** What an Authentication message says it signs; null for "none" and reserved codes. */
    fun authType(code: Int?): String? = when (code) {
        1 -> "UAS ID signature"
        2 -> "Operator ID signature"
        3 -> "Message set signature"
        4 -> "Provided by Network Remote ID"
        5 -> "Specific authentication method"
        in 0xA..0xF -> "Private-use method ($code)"
        else -> null
    }

    const val DESCRIPTION_TEXT = 0

    /** What the Self ID text is; null for reserved codes. */
    fun descriptionType(code: Int?): String? = when (code) {
        0 -> "Free text"
        1 -> "Emergency description"
        2 -> "Extended status"
        in 201..255 -> "Private use ($code)"
        else -> null
    }
}
