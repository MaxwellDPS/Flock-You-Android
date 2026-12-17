package com.flockyou.adsb.detect

import com.flockyou.adsb.live.AdsbLiveSnapshot
import com.flockyou.adsb.live.LiveAircraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LeAircraftRegistryTest {

    // Fixture lines in the generator's format (scripts/le_aircraft.py); made-up addresses
    private val fixture = """
        # Aircraft registered to US law-enforcement agencies, by registrant name.
        # source: https://registry.faa.gov/database/ReleasableAircraft.zip
        # downloaded: 2026-12-17
        # sha256: 0000000000000000000000000000000000000000000000000000000000000000
        # entries: 3
        # generator: scripts/le_aircraft.py (rules and exclusions are listed there)
        icao,n_number,registrant,make_model,aircraft_type,rule
        A00001,N1SP,NEW YORK STATE POLICE,BELL 407,Rotorcraft,STATE_POLICE
        a00002,N2AZ,STATE OF ARIZONA (ARIZONA DEPARTMENT OF PUBLIC SAFETY),CESSNA 182T,Fixed wing single engine,PUBLIC_SAFETY
        A00003,N3,EMPTY MODEL SHERIFFS OFFICE,,,SHERIFF
        not,a,valid,line
        ZZZZZZ,N4,BAD HEX,X,Y,POLICE
        A00005,N5,,X,Y,POLICE
    """.trimIndent()

    private fun registry() = LeAircraftRegistry.parse(fixture.reader().buffered())

    @Test
    fun `parses entries and the header`() {
        val r = registry()
        assertEquals(3, r.size)
        assertEquals("2026-12-17", r.info.downloaded)
        assertEquals("https://registry.faa.gov/database/ReleasableAircraft.zip", r.info.sourceUrl)
        assertEquals(64, r.info.sha256!!.length)
        assertEquals(3, r.info.entries)
        val hit = r.lookup(0xA00001)!!
        assertEquals("NEW YORK STATE POLICE", hit.entry.registrant)
        assertEquals("N1SP", hit.entry.registration)
        assertEquals("BELL 407", hit.entry.makeModel)
        assertEquals("STATE_POLICE", hit.entry.rule)
        assertEquals(
            "Registered to a law-enforcement agency: NEW YORK STATE POLICE (N1SP, FAA registry, 2026-12-17)",
            hit.text
        )
        // Lower-case hex in the file and in the lookup
        assertNotNull(r.lookup("a00002"))
        assertEquals("", r.lookup(0xA00003)!!.entry.makeModel)
        assertNull(r.lookup(0xA00004))
        assertNull(r.lookup("A00005"))
        assertNull(r.lookup("nothex"))
    }

    @Test
    fun `reads only the header for the settings page`() {
        val info = LeAircraftRegistry.readInfo(fixture.reader().buffered())
        assertEquals(3, info.entries)
        assertEquals("FAA registry, 2026-12-17", info.sourceText)
    }

    @Test
    fun `annotates the live snapshot for the map sheet`() {
        val snapshot = AdsbLiveSnapshot(aircraft = listOf(LiveAircraft("A00001"), LiveAircraft("ABCDEF")))
        val out = registry().annotate(snapshot).aircraft.associateBy { it.icaoHex }
        assertEquals("NEW YORK STATE POLICE", out.getValue("A00001").leRegistrant)
        assertEquals("N1SP", out.getValue("A00001").leRegistration)
        assertNull(out.getValue("ABCDEF").leRegistrant)
        assertEquals(snapshot, LeAircraftRegistry.EMPTY.annotate(snapshot))
    }

    /** The asset that ships: written by scripts/le_aircraft.py, so its header and rows must parse. */
    @Test
    fun `the bundled list parses and records its source`() {
        val asset = File("src/main/assets/${LeAircraftRegistry.ASSET}")
        assertTrue("missing ${asset.absolutePath}", asset.isFile)
        val r = asset.bufferedReader().use { LeAircraftRegistry.parse(it) }
        assertEquals("https://registry.faa.gov/database/ReleasableAircraft.zip", r.info.sourceUrl)
        assertTrue(r.info.downloaded!!.matches(Regex("\\d{4}-\\d{2}-\\d{2}")))
        assertTrue(r.info.sha256!!.matches(Regex("[0-9a-f]{64}")))
        assertEquals("every row parses", r.info.entries, r.size)
        assertTrue("only ${r.size} aircraft", r.size > 500)
        val rules = setOf(
            "STATE_POLICE", "HIGHWAY_PATROL", "PUBLIC_SAFETY", "DEPT_OF_SAFETY", "SHERIFF", "POLICE", "TROOPERS",
            "LAW_ENFORCEMENT", "CUSTOMS_BORDER", "HOMELAND_SECURITY", "US_MARSHALS", "CONSTABLE", "DEPT_OF_JUSTICE",
            "DRUG_ENFORCEMENT", "BUREAU_OF_INVESTIGATION", "SECRET_SERVICE", "IMMIGRATION_CUSTOMS", "AIR_SUPPORT",
            "PD_ABBREVIATION",
        )
        val lines = asset.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.drop(1)
        assertEquals(r.size, lines.size)
        for (line in lines) {
            val rule = line.substringAfterLast(',')
            assertTrue("unknown rule in: $line", rule in rules)
            assertTrue("registrant of a Louisiana parish council: $line", "POLICE JURY" !in line)
        }
    }
}
