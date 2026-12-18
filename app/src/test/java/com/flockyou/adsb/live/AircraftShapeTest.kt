package com.flockyou.adsb.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AircraftShapeTest {

    @Test
    fun `the emitter category picks the symbol`() {
        assertEquals(AircraftShape.HELICOPTER, AircraftShape.of("A7"))
        assertEquals(AircraftShape.SMALL_PLANE, AircraftShape.of("A1"))
        assertEquals(AircraftShape.SMALL_PLANE, AircraftShape.of("a2"))
        assertEquals(AircraftShape.SMALL_PLANE, AircraftShape.of("B1"))
        assertEquals(AircraftShape.AIRLINER, AircraftShape.of("A3"))
        assertEquals(AircraftShape.AIRLINER, AircraftShape.of("A4"))
        assertEquals(AircraftShape.AIRLINER, AircraftShape.of("A5"))
    }

    @Test
    fun `an aircraft that says nothing keeps the plain symbol`() {
        assertEquals(AircraftShape.UNKNOWN, AircraftShape.of(null))
        // "No information" categories, and kinds that have no symbol of their own
        for (code in listOf("A0", "B0", "C0", "D0", "A6", "B2", "B6", "C1", "C3", "")) {
            assertEquals(code, AircraftShape.UNKNOWN, AircraftShape.of(code))
        }
    }

    @Test
    fun `the registry type is used only when no category was sent`() {
        assertEquals(AircraftShape.HELICOPTER, AircraftShape.of(null, "Rotorcraft"))
        assertEquals(AircraftShape.HELICOPTER, AircraftShape.of("A0", "Rotorcraft"))
        assertEquals(AircraftShape.SMALL_PLANE, AircraftShape.of(null, "Fixed wing single engine"))
        // A multi-engine fixed wing is a light twin or an airliner: not guessed
        assertEquals(AircraftShape.UNKNOWN, AircraftShape.of(null, "Fixed wing multi engine"))
        // What the aircraft says wins over the list
        assertEquals(AircraftShape.AIRLINER, AircraftShape.of("A5", "Rotorcraft"))
    }

    @Test
    fun `every symbol is a closed outline inside its radius and they differ`() {
        for (shape in AircraftShape.values()) {
            val outline = shape.outline
            assertTrue(shape.name, outline.size >= 6)
            assertEquals("${shape.name} starts on the centre line", 0f, outline.first()[0], 0f)
            assertEquals("${shape.name} ends on the centre line", 0f, outline.last()[0], 0f)
            assertTrue(shape.name, outline.all { it[0] in 0f..1f && it[1] in -1f..1f })
        }
        assertEquals(4, AircraftShape.values().map { it.outline.joinToString { p -> "${p[0]},${p[1]}" } }.toSet().size)
    }

    @Test
    fun `the spoken row names the kind`() {
        assertTrue(AdsbText.spoken(LiveAircraft(icaoHex = "AC2320", callsign = "N881SD", category = "A7")).startsWith("Helicopter N881SD"))
        assertTrue(AdsbText.spoken(LiveAircraft(icaoHex = "AC2320")).startsWith("Aircraft address AC2320"))
    }
}
