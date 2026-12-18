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

    // The three kinds of the FAA file next to a community file (scripts/le_aircraft_community.py)
    private val tiers = """
        # source: https://registry.faa.gov/database/ReleasableAircraft.zip
        # downloaded: 2026-12-17
        # entries: 4
        # law_enforcement: 2
        icao,n_number,registrant,make_model,aircraft_type,rule
        A00010,N883SD,CITY OF SAN DIEGO (POLICE AIR SUPPORT UNIT),AIRBUS AS350B3,Rotorcraft,POLICE
        A00011,N881SD,CITY OF SAN DIEGO,AIRBUS AS350B3,Rotorcraft,SAME_ADDRESS
        A00012,N12,STATE OF OHIO DEPARTMENT OF TRANSPORTATION,CESSNA 182T,Fixed wing single engine,GOVERNMENT
        A00013,N13,CITY OF HOUSTON,MD 500E,Rotorcraft,GOVERNMENT
    """.trimIndent()
    private val community = """
        # source: https://raw.githubusercontent.com/sdr-enthusiasts/plane-alert-db/main/plane-alert-db.csv
        # downloaded: 2026-12-16
        # entries: 4
        # license: Open Database License (ODbL) 1.0, https://opendatacommons.org/licenses/odbl/1-0/
        icao,registration,operator,make_model,aircraft_type,rule
        A00010,N883SD,San Diego Police Dept,Eurocopter AS350,Rotorcraft,COMMUNITY_POLICE
        A00013,,Houston Police Department,,,COMMUNITY_POLICE
        A00014,N14,Obr Leasing (DOJ),Cessna 182,Fixed wing single engine,COMMUNITY_FEDERAL
        3C0001,D-HVBA,German Federal Police,Eurocopter EC135,Rotorcraft,COMMUNITY_POLICE
    """.trimIndent()

    private fun merged() = LeAircraftRegistry.parse(tiers.reader().buffered())
        .plus(LeAircraftRegistry.parse(community.reader().buffered()))

    @Test
    fun `an aircraft at the address of a police aircraft counts, another government aircraft is only shown`() {
        val r = LeAircraftRegistry.parse(tiers.reader().buffered())
        assertEquals(2, r.info.lawEnforcement)
        assertEquals(2, r.lawEnforcementSize)
        val sibling = r.lookup("A00011")!!
        assertEquals(LeBasis.SAME_ADDRESS, sibling.entry.basis)
        assertEquals(
            "Registered to a government body at the address of its law-enforcement aircraft: CITY OF SAN DIEGO " +
                "(N881SD, FAA registry, 2026-12-17)",
            sibling.text
        )
        assertNull("a transport department is not a detection", r.lookup("A00012"))
        assertEquals(LeBasis.GOVERNMENT, r.lookupAny("A00012")!!.entry.basis)
    }

    @Test
    fun `the community list adds aircraft and the stronger basis wins`() {
        val r = merged()
        assertEquals(6, r.size)
        // Named a police agency by the FAA: the registry entry stays
        assertEquals("CITY OF SAN DIEGO (POLICE AIR SUPPORT UNIT)", r.lookup("A00010")!!.entry.registrant)
        // Only a government body to the FAA, police to the community list: now law enforcement,
        // with the registry's mark and model kept
        val houston = r.lookup("A00013")!!
        assertEquals(LeBasis.COMMUNITY, houston.entry.basis)
        assertEquals("N13", houston.entry.registration)
        assertEquals("Rotorcraft", houston.entry.aircraftType)
        assertEquals("Listed as a law-enforcement aircraft: Houston Police Department (N13, plane-alert-db, 2026-12-16)", houston.text)
        assertEquals(LeBasis.COMMUNITY, r.lookup("A00014")!!.entry.basis)
        assertEquals("German Federal Police", r.lookup("3C0001")!!.entry.registrant)
        assertEquals("plane-alert-db", r.communityInfo!!.sourceName)
        // Without the community file the registry part works alone
        assertEquals(4, LeAircraftRegistry.parse(tiers.reader().buffered()).plus(LeAircraftRegistry.EMPTY).size)
    }

    @Test
    fun `the map sheet gets the basis, the source and the type`() {
        val snapshot = AdsbLiveSnapshot(aircraft = listOf(LiveAircraft(icaoHex = "A00012"), LiveAircraft(icaoHex = "3C0001")), atWallMs = 0)
        val out = merged().annotate(snapshot).aircraft
        assertEquals("GOVERNMENT", out[0].leBasis)
        assertEquals("Fixed wing single engine", out[0].leAircraftType)
        assertEquals("COMMUNITY", out[1].leBasis)
        assertEquals("plane-alert-db, 2026-12-16", out[1].leSource)
    }

    @Test
    fun `the bundled community list parses, names its license and has no stray rule`() {
        val asset = File("src/main/assets/${LeAircraftRegistry.COMMUNITY_ASSET}")
        assertTrue("missing ${asset.absolutePath}", asset.isFile)
        val r = asset.bufferedReader().use { LeAircraftRegistry.parse(it) }
        assertEquals("plane-alert-db", r.info.sourceName)
        assertEquals("every row parses", r.info.entries, r.size)
        assertTrue(asset.readLines().any { it.startsWith("# license: Open Database License") })
        assertTrue(asset.readLines().filter { !it.startsWith("#") }.drop(1).all { it.substringAfterLast(',').startsWith("COMMUNITY_") })
        // The aircraft this was built for: registered as plain "CITY OF SAN DIEGO"
        val faa = File("src/main/assets/${LeAircraftRegistry.ASSET}").bufferedReader().use { LeAircraftRegistry.parse(it) }
        assertEquals(LeBasis.SAME_ADDRESS, faa.plus(r).lookup("AC2320")!!.entry.basis)
    }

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
        assertEquals(r.info.lawEnforcement, r.lawEnforcementSize)
        assertTrue("only ${r.lawEnforcementSize} law-enforcement aircraft", r.lawEnforcementSize > 500)
        val rules = setOf(
            "SAME_ADDRESS", "GOVERNMENT",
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
            // A parish council is a government registrant, never a law-enforcement one
            assertTrue("registrant of a Louisiana parish council: $line", "POLICE JURY" !in line || rule == "GOVERNMENT")
        }
    }
}
