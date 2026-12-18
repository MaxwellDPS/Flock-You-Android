package com.flockyou.adsb.airframe

import com.flockyou.adsb.detect.LeAircraftRegistry
import com.flockyou.adsb.history.AircraftSightingRecord
import com.flockyou.adsb.live.AdsbLiveSnapshot
import com.flockyou.adsb.live.AdsbSourceKind
import com.flockyou.adsb.live.LiveAircraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

/** The bundled US registry, read from the asset as the app reads it. */
class FaaAirframeDbTest {

    private val bytes: ByteArray by lazy { File("src/main/assets/${FaaAirframeDb.ASSET}").readBytes() }
    private val db: FaaAirframeDb by lazy { FaaAirframeDb.of(ByteBuffer.wrap(bytes)) }

    @Test
    fun `the asset is a complete registry with its source in the header`() {
        assertTrue("only ${db.size} aircraft", db.size > 200_000)
        assertEquals(db.size, db.info.entries)
        assertEquals("https://registry.faa.gov/database/ReleasableAircraft.zip", db.info.sourceUrl)
        assertTrue(db.info.downloaded.orEmpty().matches(Regex("\\d{4}-\\d{2}-\\d{2}")))
        assertEquals(64, db.info.sha256?.length)
        assertTrue(db.info.sourceText.startsWith("FAA registry, 20"))
    }

    @Test
    fun `an aircraft is found by the address it broadcasts`() {
        // N883SD, the San Diego police helicopter this list was first checked against
        val airframe = db.lookup("ac2a8e")
        assertNotNull(airframe)
        airframe!!
        assertEquals("AC2A8E", airframe.icaoHex)
        assertEquals("N883SD", airframe.registration)
        assertEquals("Rotorcraft", airframe.aircraftType)
        assertEquals(5, airframe.registrantType)
        assertNotNull(airframe.registrant)
        assertNotNull(airframe.makeModel)
        assertNotNull(airframe.serialNumber)
        assertEquals("US", airframe.country)
        assertEquals(airframe, db.lookup(0xAC2A8E))
    }

    @Test
    fun `an address outside the registry is not found`() {
        assertNull(db.lookup("3C6444")) // a German address
        assertNull(db.lookup("000000"))
        assertNull(db.lookup("FFFFFF"))
        assertNull(db.lookup("not hex"))
        assertNull(db.lookup(""))
    }

    @Test
    fun `the first block of addresses reads back in order with a registration each`() {
        var previous = -1
        var checked = 0
        for (address in 0xA00001..0xA00400) {
            val airframe = db.lookup(address) ?: continue
            assertEquals(address, airframe.icaoHex.toInt(16))
            assertTrue(address > previous)
            assertTrue(airframe.registration.matches(Regex("N[0-9A-Z]{1,5}")))
            previous = address
            checked++
        }
        assertTrue("only $checked aircraft in the first block", checked > 100)
    }

    @Test
    fun `the law-enforcement list and the registry agree on registrations`() {
        val lines = File("src/main/assets/${LeAircraftRegistry.ASSET}").readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") && !it.startsWith("icao,") }
        var found = 0
        var agree = 0
        for (line in lines) {
            val fields = line.split(',')
            val airframe = db.lookup(fields[0]) ?: continue
            found++
            if (airframe.registration == fields[1]) agree++
        }
        // The two assets can be a download apart: a few aircraft change hands in between
        assertTrue("$found of ${lines.size} found", found > lines.size * 0.97)
        assertTrue("$agree of $found agree", agree > found * 0.99)
    }

    @Test
    fun `a damaged or foreign file is an empty registry and never throws`() {
        assertTrue(FaaAirframeDb.of(ByteBuffer.wrap(ByteArray(0))).isEmpty)
        assertTrue(FaaAirframeDb.of(ByteBuffer.wrap(ByteArray(48))).isEmpty)
        assertTrue(FaaAirframeDb.of(ByteBuffer.wrap(bytes.copyOf(bytes.size / 2))).isEmpty)
        assertTrue(FaaAirframeDb.of(ByteBuffer.wrap(bytes.copyOf().also { it[0] = 'X'.code.toByte() })).isEmpty)
        assertTrue(FaaAirframeDb.of(ByteBuffer.wrap(bytes.copyOf().also { it[5] = 9 })).isEmpty)
        assertNull(FaaAirframeDb.EMPTY.lookup("AC2A8E"))

        // Section offsets pointing outside the file
        val broken = bytes.copyOf()
        for (i in 16 until 36) broken[i] = 0x7F
        val damaged = FaaAirframeDb.of(ByteBuffer.wrap(broken))
        assertTrue(damaged.isEmpty)
        assertNull(damaged.lookup("AC2A8E"))
    }

    @Test
    fun `the live snapshot gets registration and type where the law-enforcement list has none`() {
        val listed = LiveAircraft(icaoHex = "AC2A8E", leRegistration = "LISTED", leAircraftType = "Listed type")
        val snapshot = AdsbLiveSnapshot(aircraft = listOf(LiveAircraft("A00196"), LiveAircraft("3C6444"), listed))
        val annotated = db.annotate(snapshot).aircraft

        assertEquals("N1SD", annotated[0].leRegistration)
        assertNotNull(annotated[0].leAircraftType)
        // Never the registrant: on a live aircraft that field means "on the law-enforcement list"
        assertNull(annotated[0].leRegistrant)
        assertNull(annotated[0].leBasis)
        assertEquals(LiveAircraft("3C6444"), annotated[1])
        assertEquals(listed, annotated[2])
    }

    @Test
    fun `demo traffic is not looked up`() {
        val demo = AdsbLiveSnapshot(aircraft = listOf(LiveAircraft("A00196")), source = AdsbSourceKind.DEMO)
        assertSame(demo, db.annotate(demo))
    }

    @Test
    fun `a sighting gets the owner from the registry unless it has one already`() {
        val plain = AircraftSightingRecord(id = "1", icaoHex = "A00196", firstSeenAt = 1, lastSeenAt = 2, messageCount = 3)
        val filled = db.fill(plain)
        assertEquals("N1SD", filled.registration)
        assertNotNull(filled.registrant)
        assertEquals(db.info.sourceText, filled.registrantSource)
        assertNull(filled.basis)

        val listed = plain.copy(registrant = "SOME AGENCY", basis = "AGENCY", registrantSource = "list")
        assertSame(listed, db.fill(listed))
        val foreign = plain.copy(icaoHex = "3C6444")
        assertSame(foreign, db.fill(foreign))
    }
}
