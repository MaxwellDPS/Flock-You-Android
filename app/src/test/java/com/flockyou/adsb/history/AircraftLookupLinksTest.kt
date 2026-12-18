package com.flockyou.adsb.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AircraftLookupLinksTest {

    @Test
    fun `links by registration when it is known`() {
        val links = AircraftLookupLinks.of("ac2320", "N881SD").associate { it.site to it.url }
        assertEquals("https://app.airframes.io/airframes?search=N881SD", links["Airframes"])
        assertEquals("https://www.planespotters.net/hex/AC2320", links["Planespotters"])
        assertEquals("https://www.flightaware.com/live/flight/N881SD", links["FlightAware"])
    }

    @Test
    fun `links by address without a registration, and a hyphen is dropped for FlightAware`() {
        val byAddress = AircraftLookupLinks.of("3C0001", null).associate { it.site to it.url }
        assertEquals("https://app.airframes.io/airframes?search=3C0001", byAddress["Airframes"])
        assertEquals("https://www.flightaware.com/live/modes/3c0001/redirect", byAddress["FlightAware"])
        assertEquals(
            "https://www.flightaware.com/live/flight/DHVBA",
            AircraftLookupLinks.of("3C0001", "D-HVBA").first { it.site == "FlightAware" }.url
        )
    }

    @Test
    fun `nothing that is not an address or a mark reaches a link`() {
        assertTrue(AircraftLookupLinks.of("not hex", "N1").isEmpty())
        assertTrue(AircraftLookupLinks.of("AC23", null).isEmpty())
        // A mark with characters that do not belong in one is ignored: the address is used
        val links = AircraftLookupLinks.of("AC2320", "N1&x=<script>")
        assertTrue(links.all { "script" !in it.url && "&" !in it.url })
        assertEquals("https://app.airframes.io/airframes?search=AC2320", links.first().url)
    }
}
