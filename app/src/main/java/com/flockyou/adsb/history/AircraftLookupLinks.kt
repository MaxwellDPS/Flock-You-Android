package com.flockyou.adsb.history

/** A web page about one aircraft. Opened only when the user taps it; the app itself fetches nothing. */
data class AircraftLookupLink(val site: String, val url: String, val note: String)

/**
 * Links to public aircraft pages for an address or a registration. Built on the phone;
 * following one opens the user's browser, and that site then learns which aircraft was
 * looked up, from the user's network address.
 */
object AircraftLookupLinks {

    private val HEX = Regex("[0-9A-F]{6}")
    private val REGISTRATION = Regex("[A-Z0-9][A-Z0-9-]{1,9}")

    /**
     * @param icaoHex the 24-bit address; a value that is not six hex digits gives no links
     * @param registration mark from the built-in list ("N881SD", "D-HVBA"), when known
     */
    fun of(icaoHex: String, registration: String?): List<AircraftLookupLink> {
        val hex = icaoHex.trim().uppercase().takeIf { HEX.matches(it) } ?: return emptyList()
        val mark = registration?.trim()?.uppercase()?.takeIf { REGISTRATION.matches(it) }
        return listOf(
            // The site's ACARS / VDL aircraft pages; its search takes a registration or an address
            AircraftLookupLink("Airframes", "https://app.airframes.io/airframes?search=${mark ?: hex}", "messages and airframe data"),
            AircraftLookupLink("Planespotters", "https://www.planespotters.net/hex/$hex", "photos and airframe history"),
            if (mark != null) {
                // FlightAware addresses an aircraft by its mark without the hyphen
                AircraftLookupLink("FlightAware", "https://www.flightaware.com/live/flight/${mark.replace("-", "")}", "flight tracking and history")
            } else {
                AircraftLookupLink("FlightAware", "https://www.flightaware.com/live/modes/${hex.lowercase()}/redirect", "flight tracking, by address")
            },
        )
    }

    const val NOTE = "Opens in your browser. The site sees which aircraft you looked up."
}
