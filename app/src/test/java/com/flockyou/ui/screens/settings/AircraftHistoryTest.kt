package com.flockyou.ui.screens.settings

import com.flockyou.adsb.history.AircraftSightingRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AircraftHistoryTest {

    private fun record(
        id: String, icao: String, basis: String? = null, category: String? = null, type: String? = null,
        detectionId: String? = null, first: Long = 0L, last: Long = 240_000L, low: Int? = null, high: Int? = null,
        callsign: String? = null, registration: String? = null, registrant: String? = null,
    ) = AircraftSightingRecord(
        id = id, icaoHex = icao, basis = basis, category = category, aircraftType = type, detectionId = detectionId,
        firstSeenAt = first, lastSeenAt = last, messageCount = 10, minAltitudeFt = low, maxAltitudeFt = high,
        callsign = callsign, registration = registration, registrant = registrant,
    )

    private val police = record("1", "AC2320", basis = "SAME_ADDRESS", type = "Rotorcraft", registration = "N881SD", registrant = "CITY OF SAN DIEGO")
    private val front = record("2", "A00014", basis = "COMMUNITY", detectionId = "d1")
    private val state = record("3", "A00012", basis = "GOVERNMENT", type = "Fixed wing single engine")
    private val airliner = record("4", "A12345", category = "A3", callsign = "UAL123")
    private val all = listOf(police, front, state, airliner, police.copy(id = "5"))

    @Test
    fun `filters`() {
        fun ids(f: AircraftHistoryFilter) = all.filter { AircraftHistory.matches(it, f) }.map { it.id }
        assertEquals(5, ids(AircraftHistoryFilter.ALL).size)
        // A merely government-owned aircraft is not law enforcement
        assertEquals(listOf("1", "2", "5"), ids(AircraftHistoryFilter.LAW_ENFORCEMENT))
        assertEquals(listOf("3"), ids(AircraftHistoryFilter.GOVERNMENT))
        assertEquals(listOf("2"), ids(AircraftHistoryFilter.FLAGGED))
        assertEquals(listOf("1", "5"), ids(AircraftHistoryFilter.HELICOPTERS))
    }

    @Test
    fun `occasions, titles and lines`() {
        assertEquals(2, AircraftHistory.occasions(all)["AC2320"])
        assertEquals("N881SD", police.title)
        assertEquals("AC2320 · CITY OF SAN DIEGO", AircraftHistory.subtitle(police))
        assertEquals("UAL123", airliner.title)
        assertEquals("A12345", AircraftHistory.subtitle(airliner))
        assertEquals("", AircraftHistory.subtitle(front))
        assertEquals("for 4 min", AircraftHistory.heardFor(police).replace("minutes", "min").replace(" 0 s", ""))
        assertEquals("for under a minute", AircraftHistory.heardFor(police.copy(lastSeenAt = 30_000)))
    }

    @Test
    fun `altitude range`() {
        assertNull(AircraftHistory.altitudeRange(police))
        assertEquals("800 ft", AircraftHistory.altitudeRange(police.copy(minAltitudeFt = 800, maxAltitudeFt = 800)))
        assertEquals("800 to 1,200 ft", AircraftHistory.altitudeRange(police.copy(minAltitudeFt = 800, maxAltitudeFt = 1200)))
    }

    @Test
    fun `the page says no position is kept`() {
        assertTrue(AircraftHistory.EXPLANATION.contains("No position is kept"))
        assertFalse(AircraftHistory.EXPLANATION.contains("cloud", ignoreCase = true))
    }
}
