package com.flockyou.adsb.live

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdsbIpcTest {
    private val gson = Gson()
    private fun aircraft(n: Int, trail: Int) = (0 until n).map {
        LiveAircraft(
            icaoHex = String.format("%06X", it), callsign = "TEST$it", latitude = 1.0, longitude = 2.0, positionAgeS = 1,
            onGround = false, trail = List(trail * 2) { i -> i * 0.00001 },
        )
    }

    @Test
    fun `round trip keeps every field`() {
        val snapshot = AdsbLiveSnapshot(
            state = AdsbReceiverState.RECEIVING, source = AdsbSourceKind.DEMO, aircraft = aircraft(3, 5), heard = 3,
            withPosition = 3, heldBack = 2, messagesReceived = 99, messagesByKind = mapOf("velocity" to 4L), atWallMs = 5,
        )
        val json = AdsbIpc.json(snapshot, truncated = false, toJson = gson::toJson)
        assertEquals(snapshot, AdsbIpc.sanitised(gson.fromJson(json, AdsbLiveSnapshot::class.java)))
    }

    @Test
    fun `a large snapshot drops trails first, then aircraft, and keeps the counters`() {
        val snapshot = AdsbLiveSnapshot(state = AdsbReceiverState.RECEIVING, aircraft = aircraft(140, 20), heard = 140, withPosition = 140)
        assertTrue(gson.toJson(snapshot).length > AdsbIpc.MAX_JSON_CHARS)
        val json = AdsbIpc.json(snapshot, truncated = false, toJson = gson::toJson)
        assertTrue(json.length <= AdsbIpc.MAX_JSON_CHARS)
        val back = AdsbIpc.sanitised(gson.fromJson(json, AdsbLiveSnapshot::class.java))
        // Trails are shortened before any aircraft is dropped
        assertEquals(140, back.aircraft.size)
        assertTrue(back.aircraft.all { it.trail.size == AdsbIpc.SHORT_TRAIL_POINTS * 2 })
        assertEquals(snapshot.aircraft[0].trail.takeLast(AdsbIpc.SHORT_TRAIL_POINTS * 2), back.aircraft[0].trail)
        assertEquals(140, back.heard)
    }

    @Test
    fun `the truncated form is ten aircraft without trails`() {
        val snapshot = AdsbLiveSnapshot(state = AdsbReceiverState.RECEIVING, aircraft = aircraft(40, 20), heard = 40)
        val back = gson.fromJson(AdsbIpc.json(snapshot, truncated = true, toJson = gson::toJson), AdsbLiveSnapshot::class.java)
        assertEquals(AdsbIpc.TRUNCATED_AIRCRAFT, back.aircraft.size)
        assertTrue(back.aircraft.all { it.trail.isEmpty() })
        assertEquals(40, back.heard)
    }

    @Test
    fun `missing and null fields come back as defaults`() {
        assertEquals(AdsbLiveSnapshot(), AdsbIpc.sanitised(null))
        val back = AdsbIpc.sanitised(
            gson.fromJson("""{"state":null,"aircraft":[{"icaoHex":"000A01","trail":null},{"callsign":"X"},null],"messagesByKind":null}""",
                AdsbLiveSnapshot::class.java)
        )
        assertEquals(AdsbReceiverState.OFF, back.state)
        assertEquals(listOf("000A01"), back.aircraft.map { it.icaoHex })
        assertEquals(emptyList<Double>(), back.aircraft[0].trail)
        assertEquals(emptyMap<String, Long>(), back.messagesByKind)
    }
}
