package com.flockyou.detection.remoteid

import java.util.Locale

/**
 * What can be read out of the two identity strings of a Remote ID broadcast without any
 * lookup table: the serial number's manufacturer code and the registering state of an EU
 * operator number. Both strings were typed in or programmed by the drone's maker or
 * operator; a well-formed one is not a genuine one.
 */

/**
 * A serial number in the ANSI/CTA-2063-A layout: a 4-character manufacturer code, one
 * length character, then the manufacturer's own serial number of that length.
 *
 * Sources: 14 CFR 89.505 requires this standard for Remote ID serial numbers; the layout and
 * character set are as quoted from the standard in draft-wiethuechter-drip-uas-sn-dns
 * ("any combination of digits and uppercase letters, except the letters O and I", "the first
 * 4 characters ... is known as the Manufacturer Code", "assigned to the manufacturer by
 * ICAO"). The length character (1-9, then A-F for 10-15) is the standard's own rule; the
 * draft only shows it by example ("MFR0ADR1P1SC00L": length A, ten characters), and the
 * standard itself was not read for this code.
 *
 * ICAO publishes no list of the codes it has assigned (its Manufacturers Codes page gives
 * only a contact address, checked 2026-12-17), so the code is shown as it is, without a
 * manufacturer name. [RemoteIdModelNames] adds a name for the few prefixes known from FAA filings.
 */
data class RemoteIdSerialNumber(val manufacturerCode: String, val serial: String) {

    companion object {
        private const val MANUFACTURER_CODE_LENGTH = 4
        private const val LENGTH_CODES = "123456789ABCDEF"

        private fun allowed(c: Char): Boolean = (c in '0'..'9') || (c in 'A'..'Z' && c != 'O' && c != 'I')

        /** Null when [id] is not laid out as the standard requires. */
        fun parse(id: String?): RemoteIdSerialNumber? {
            if (id == null || id.length < MANUFACTURER_CODE_LENGTH + 2) return null
            if (!id.all { allowed(it) }) return null
            val length = LENGTH_CODES.indexOf(id[MANUFACTURER_CODE_LENGTH]) + 1
            val serial = id.substring(MANUFACTURER_CODE_LENGTH + 1)
            if (length == 0 || serial.length != length) return null
            return RemoteIdSerialNumber(id.substring(0, MANUFACTURER_CODE_LENGTH), serial)
        }
    }
}

/**
 * An EU UAS operator registration number as broadcast in the Operator ID field.
 *
 * Layout (AMC1 Article 14(6) of Regulation (EU) 2019/947 and its GM1, EASA Easy Access
 * Rules for Unmanned Aircraft Systems; example there "FIN87astrdge12k8-xyz"): the ISO 3166
 * alpha-3 code of the registering state in upper case, twelve lower-case letters or digits,
 * one checksum character; then, after a hyphen, three "secret digits" that the operator
 * loads into the drone but "should not share with anybody". The checksum covers the secret
 * digits, so it cannot be checked from a broadcast that leaves them out, and it is not
 * checked here.
 */
data class EuOperatorId(
    /** ISO 3166 alpha-3 code, e.g. "FIN". */
    val countryCode: String,
    /** English name of that country, or null when the code is not an ISO country. */
    val countryName: String?,
    /** The broadcast also carries the three characters the operator is meant to keep private. */
    val includesSecretDigits: Boolean
) {
    companion object {
        private val PATTERN = Regex("^([A-Z]{3})[a-z0-9]{13}(-[a-z0-9]{3})?$")

        /** ISO 3166 alpha-3 code to English country name, from the platform's own locale data. */
        private val COUNTRIES: Map<String, String> by lazy {
            Locale.getISOCountries().mapNotNull { alpha2 ->
                val locale = Locale("", alpha2)
                try {
                    locale.isO3Country.takeIf { it.length == 3 }?.let { it to locale.getDisplayCountry(Locale.ENGLISH) }
                } catch (e: java.util.MissingResourceException) {
                    null
                }
            }.toMap()
        }

        /** Null when [id] is not laid out as an EU operator registration number. */
        fun parse(id: String?): EuOperatorId? {
            val match = PATTERN.matchEntire(id?.trim() ?: return null) ?: return null
            val code = match.groupValues[1]
            return EuOperatorId(code, COUNTRIES[code], includesSecretDigits = match.groupValues[2].isNotEmpty())
        }
    }
}
