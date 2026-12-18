package com.flockyou.adsb.airframe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AirframeTextTest {

    private val helicopter = FaaAirframe(
        icaoHex = "A00196", registration = "N1SD", registrant = "PINELLAS COUNTY SHERIFFS OFFICE", registrantType = 5,
        city = "CLEARWATER", state = "FL", country = "US", serialNumber = "8024", yearBuilt = 2015,
        manufacturer = "AIRBUS HELICOPTERS INC", model = "AS350B2", aircraftTypeCode = '6', engineTypeCode = 3,
        engineCount = 1, seats = 7, weightClass = 1, engineManufacturer = "TURBOMECA", engineModel = "ARRIEL 1D1",
        engineHorsepower = 712, airworthinessClass = 1, certificateIssued = "2016-07", statusCode = "V",
    )

    private fun rows(a: FaaAirframe) = AirframeText.rows(a).associate { it.label to (it.value to it.second) }

    @Test
    fun `every field of a full record gets a row`() {
        val rows = rows(helicopter)
        assertEquals("N1SD" to "Valid", rows["Registration"])
        assertEquals("AIRBUS HELICOPTERS INC AS350B2" to null, rows["Make and model"])
        assertEquals("Rotorcraft · turbo-shaft · 1 engine · 7 seats" to "Take-off weight up to 12,499 lb", rows["Kind"])
        assertEquals("TURBOMECA ARRIEL 1D1" to "712 hp", rows["Engine"])
        assertEquals("2015" to "Serial number 8024", rows["Built"])
        assertEquals("PINELLAS COUNTY SHERIFFS OFFICE" to "Government · CLEARWATER, FL", rows["Registered to"])
        assertEquals("2016-07" to null, rows["Certificate of registration issued"])
        assertEquals("Standard" to null, rows["Airworthiness"])
        assertNull(rows["Other names"])
        assertNull(rows["Typical cruise"])
    }

    @Test
    fun `a withheld name says so and missing fields get no row`() {
        val bare = FaaAirframe(icaoHex = "A00001", registration = "N1", registrant = null)
        val rows = rows(bare)
        assertEquals(setOf("Registration", "Registered to"), rows.keys)
        assertEquals(AirframeText.NAME_WITHHELD to null, rows["Registered to"])
        assertEquals("N1" to null, rows["Registration"])
    }

    @Test
    fun `other names, thrust, several engines, a foreign address and fractional ownership`() {
        val jet = helicopter.copy(
            otherNames = listOf("AIR UNIT", "SECOND OWNER"), engineCount = 2, engineHorsepower = null, engineThrustLb = 27000,
            country = "CA", state = null, city = "TORONTO", fractionalOwnership = true, yearBuilt = null, cruiseMph = 480,
            statusCode = "99", registrantType = 0,
        )
        val rows = rows(jet)
        assertEquals("AIR UNIT\nSECOND OWNER" to null, rows["Other names"])
        assertEquals("TURBOMECA ARRIEL 1D1" to "27,000 lb thrust each", rows["Engine"])
        assertEquals("TORONTO, CA · fractional ownership", rows["Registered to"]?.second)
        assertEquals("year not stated" to "Serial number 8024", rows["Built"])
        assertEquals("480 mph" to null, rows["Typical cruise"])
        assertEquals("FAA status code 99", rows["Registration"]?.second)
        assertTrue(rows["Kind"]!!.first.contains("2 engines"))
    }

    @Test
    fun `codes are the FAA's`() {
        assertEquals("Fixed wing multi engine", FaaCodes.aircraftType('5'))
        assertEquals("Hybrid Lift", FaaCodes.aircraftType('h'))
        assertNull(FaaCodes.aircraftType('?'))
        assertEquals("turbo-fan", FaaCodes.engineType(5))
        assertNull(FaaCodes.engineType(0))
        assertNull(FaaCodes.engineType(9))
        assertNull(FaaCodes.engineType(null))
        assertEquals("LLC", FaaCodes.registrantType(7))
        assertNull(FaaCodes.registrantType(6))
        assertEquals("Experimental", FaaCodes.airworthiness(4))
        assertEquals("Registration pending", FaaCodes.status("R"))
        assertEquals("Renewal notice sent", FaaCodes.status("25"))
        assertNull(FaaCodes.status(" "))
        assertEquals("unmanned, up to 55 lb", FaaCodes.weightClass(4))
    }

    @Test
    fun `the source line names the file and says nothing was looked up online`() {
        val text = AirframeText.source(FaaAirframeInfo(downloaded = "2026-12-18", entries = 1))
        assertEquals("FAA registry, 2026-12-18. Bundled with the app; nothing was looked up online.", text)
    }
}
