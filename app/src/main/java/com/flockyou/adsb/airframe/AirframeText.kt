package com.flockyou.adsb.airframe

/**
 * The FAA's codes in words. Every table is from the FAA's description of the registry files,
 * "Aircraft Registration Master File" (https://registry.faa.gov/database/ardata.pdf, edition of
 * 5/8/2025): Type Registrant, Type Aircraft, Type Engine, Airworthiness Classification Code,
 * Status Code and, for the model, Aircraft Weight.
 */
object FaaCodes {

    fun aircraftType(code: Char): String? = when (code.uppercaseChar()) {
        '1' -> "Glider"
        '2' -> "Balloon"
        '3' -> "Blimp/Dirigible"
        '4' -> "Fixed wing single engine"
        '5' -> "Fixed wing multi engine"
        '6' -> "Rotorcraft"
        '7' -> "Weight-shift-control"
        '8' -> "Powered Parachute"
        '9' -> "Gyroplane"
        'H' -> "Hybrid Lift"
        'O' -> "Other"
        else -> null
    }

    /** Null for "none" and "unknown" as well: neither is worth a word on the sheet. */
    fun engineType(code: Int?): String? = when (code) {
        1 -> "reciprocating"
        2 -> "turbo-prop"
        3 -> "turbo-shaft"
        4 -> "turbo-jet"
        5 -> "turbo-fan"
        6 -> "ramjet"
        7 -> "2 cycle"
        8 -> "4 cycle"
        10 -> "electric"
        11 -> "rotary"
        else -> null
    }

    fun registrantType(code: Int): String? = when (code) {
        1 -> "Individual"
        2 -> "Partnership"
        3 -> "Corporation"
        4 -> "Co-owned"
        5 -> "Government"
        7 -> "LLC"
        8 -> "Non-citizen corporation"
        9 -> "Non-citizen co-owned"
        else -> null
    }

    fun airworthiness(code: Int): String? = when (code) {
        1 -> "Standard"
        2 -> "Limited"
        3 -> "Restricted"
        4 -> "Experimental"
        5 -> "Provisional"
        6 -> "Multiple"
        7 -> "Primary"
        8 -> "Special flight permit"
        9 -> "Light sport"
        else -> null
    }

    /** Maximum gross take-off weight class of the model. */
    fun weightClass(code: Int?): String? = when (code) {
        1 -> "up to 12,499 lb"
        2 -> "12,500 to 19,999 lb"
        3 -> "20,000 lb and over"
        4 -> "unmanned, up to 55 lb"
        else -> null
    }

    /** The registration's status. A code without a short wording is shown as the code. */
    fun status(code: String): String? = when (code.trim().uppercase()) {
        "" -> null
        "V" -> "Valid"
        "M" -> "Valid, held under the manufacturer's dealer certificate"
        "T" -> "Valid, from a trainee"
        "R" -> "Registration pending"
        "2", "3", "4" -> "N-number assigned, not yet registered"
        "7" -> "Sale reported"
        "9" -> "Certificate of registration revoked"
        "13", "27" -> "Registration expired"
        "14", "15", "24", "25", "26", "28" -> "Renewal notice sent"
        "16", "29" -> "Registration expired, pending cancellation"
        "17" -> "Sale reported, pending cancellation"
        "19" -> "Registration pending, pending cancellation"
        "21" -> "Revoked, pending cancellation"
        else -> "FAA status code ${code.trim()}"
    }
}

/** One row of the airframe card: [value] with an optional second line. */
data class AirframeRow(val label: String, val value: String, val second: String? = null)

/** The airframe card's wording. Pure, so every row is tested. */
object AirframeText {

    const val TITLE = "Airframe"
    const val NAME_WITHHELD = "Name withheld from the public registry"

    /** Why there is no card content for an address that is not in the file. */
    const val NOT_LISTED = "Not in the US registry file. An aircraft registered in another country, a military " +
        "aircraft, or a US registration newer than the file."

    const val CAVEAT = "The address an aircraft broadcasts is not authenticated: this is the airframe the " +
        "address belongs to."

    /** "FAA registry, 2026-12-18. Bundled with the app; nothing was looked up online." */
    fun source(info: FaaAirframeInfo): String = "${info.sourceText}. Bundled with the app; nothing was looked up online."

    /** "Rotorcraft · turbo-shaft · 1 engine · 7 seats". */
    fun kind(a: FaaAirframe): String? = listOfNotNull(
        a.aircraftType,
        FaaCodes.engineType(a.engineTypeCode),
        a.engineCount?.let { if (it == 1) "1 engine" else "$it engines" },
        a.seats?.let { if (it == 1) "1 seat" else "$it seats" },
    ).joinToString(" · ").takeIf { it.isNotEmpty() }

    /** "TURBOMECA ARRIEL 1D1", with "712 hp" or "27,000 lb thrust" on the second line. */
    private fun engine(a: FaaAirframe): AirframeRow? {
        val name = listOfNotNull(a.engineManufacturer, a.engineModel).joinToString(" ").takeIf { it.isNotBlank() } ?: return null
        val power = a.engineHorsepower?.let { "${grouped(it)} hp" } ?: a.engineThrustLb?.let { "${grouped(it)} lb thrust" }
        return AirframeRow("Engine", name, power?.let { if ((a.engineCount ?: 1) > 1) "$it each" else it })
    }

    /** "Government · CLEARWATER, FL"; the country only when it is not the US. */
    fun registrantNote(a: FaaAirframe): String? = listOfNotNull(
        FaaCodes.registrantType(a.registrantType),
        listOfNotNull(a.city, a.state, a.country?.takeIf { !it.equals("US", ignoreCase = true) })
            .joinToString(", ").takeIf { it.isNotEmpty() },
        if (a.fractionalOwnership) "fractional ownership" else null,
    ).joinToString(" · ").takeIf { it.isNotEmpty() }

    fun rows(a: FaaAirframe): List<AirframeRow> = listOfNotNull(
        AirframeRow("Registration", a.registration, FaaCodes.status(a.statusCode)),
        a.makeModel?.let { AirframeRow("Make and model", it) },
        kind(a)?.let { AirframeRow("Kind", it, FaaCodes.weightClass(a.weightClass)?.let { w -> "Take-off weight $w" }) },
        engine(a),
        (a.yearBuilt?.toString() ?: a.serialNumber?.let { "year not stated" })?.let {
            AirframeRow("Built", it, a.serialNumber?.let { serial -> "Serial number $serial" })
        },
        AirframeRow("Registered to", a.registrant ?: NAME_WITHHELD, registrantNote(a)),
        a.otherNames.takeIf { it.isNotEmpty() }?.let { AirframeRow("Other names", it.joinToString("\n")) },
        a.certificateIssued?.let { AirframeRow("Certificate of registration issued", it) },
        FaaCodes.airworthiness(a.airworthinessClass)?.let { AirframeRow("Airworthiness", it) },
        a.cruiseMph?.let { AirframeRow("Typical cruise", "$it mph") },
    )

    private fun grouped(value: Int): String = "%,d".format(java.util.Locale.US, value)
}
