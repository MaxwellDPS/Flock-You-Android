package com.flockyou.adsb.history

import com.flockyou.adsb.live.AdsbLiveSnapshot
import com.flockyou.adsb.live.AdsbSourceKind
import com.flockyou.adsb.live.LiveAircraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AircraftSightingRecorderTest {

    private var ids = 0
    private fun recorder() = AircraftSightingRecorder(
        gapMs = 900_000L, persistIntervalMs = 30_000L, minMessages = 3, maxAircraft = 3, newId = { "s${++ids}" }
    )

    private fun snapshot(at: Long, vararg aircraft: LiveAircraft, source: AdsbSourceKind = AdsbSourceKind.USB) =
        AdsbLiveSnapshot(aircraft = aircraft.toList(), atWallMs = at, source = source)

    private fun heli(messages: Int, firstSeen: Long = 1_000L, altitudeFt: Int? = 800) = LiveAircraft(
        icaoHex = "ac2320", category = "A7", altitudeFt = altitudeFt, onGround = false, messageCount = messages,
        firstSeenWallMs = firstSeen, latitude = 32.8, longitude = -117.1,
        leRegistrant = "CITY OF SAN DIEGO", leRegistration = "N881SD", leBasis = "SAME_ADDRESS",
        leSource = "FAA registry, 2026-12-17", leAircraftType = "Rotorcraft"
    )

    @Test
    fun `an aircraft is stored once it was heard a few times, with what it said and what the list knows`() {
        val r = recorder()
        assertTrue("two messages may be one damaged frame", r.onSnapshot(snapshot(2_000, heli(2)), 2_000).isEmpty())
        val write = r.onSnapshot(snapshot(3_000, heli(3)), 3_000).single()
        assertTrue(write.firstWrite)
        val record = write.record
        assertEquals("AC2320", record.icaoHex)
        assertEquals("N881SD", record.registration)
        assertEquals("CITY OF SAN DIEGO", record.registrant)
        assertEquals("SAME_ADDRESS", record.basis)
        assertEquals("Rotorcraft", record.aircraftType)
        assertEquals(1_000L, record.firstSeenAt)
        assertEquals(3_000L, record.lastSeenAt)
        assertTrue(record.hadPosition)
        assertEquals("N881SD", record.title)
    }

    @Test
    fun `later writes are spaced, keep the id and follow altitude and time`() {
        val r = recorder()
        r.onSnapshot(snapshot(3_000, heli(3)), 3_000)
        assertTrue(r.onSnapshot(snapshot(10_000, heli(10, altitudeFt = 1_200)), 10_000).isEmpty())
        val write = r.onSnapshot(snapshot(40_000, heli(40, altitudeFt = 600)), 40_000).single()
        assertFalse(write.firstWrite)
        assertEquals("s1", write.record.id)
        assertEquals(600, write.record.minAltitudeFt)
        assertEquals(1_200, write.record.maxAltitudeFt)
        assertEquals(40, write.record.messageCount)
        assertEquals(39_000L, write.record.durationMs)
    }

    @Test
    fun `the end of a sighting is written when the aircraft is gone, and only once`() {
        val r = recorder()
        r.onSnapshot(snapshot(3_000, heli(3)), 3_000)
        r.onSnapshot(snapshot(5_000, heli(5)), 5_000)
        // The aircraft left the snapshot: the next snapshot past the interval carries its end
        assertEquals(5, r.onSnapshot(snapshot(40_000), 40_000).single().record.messageCount)
        assertTrue(r.onSnapshot(snapshot(80_000), 80_000).isEmpty())
        assertTrue(r.unsaved(90_000).isEmpty())
    }

    @Test
    fun `heard again within the gap continues the sighting, after it starts a new one`() {
        val r = recorder()
        r.onSnapshot(snapshot(3_000, heli(3)), 3_000)
        // Dropped by the tracker and picked up again five minutes later: the count goes on
        val again = r.onSnapshot(snapshot(303_000, heli(4, firstSeen = 300_000)), 303_000).single()
        assertEquals("s1", again.record.id)
        assertEquals(7, again.record.messageCount)
        assertEquals(1_000L, again.record.firstSeenAt)

        val t = 303_000L + 900_001L
        val later = r.onSnapshot(snapshot(t, heli(3, firstSeen = t - 2_000)), t).single()
        assertNotEquals("s1", later.record.id)
        assertTrue(later.firstWrite)
        assertEquals(t - 2_000, later.record.firstSeenAt)
    }

    @Test
    fun `demo traffic is never stored`() {
        val r = recorder()
        assertTrue(r.onSnapshot(snapshot(3_000, heli(50), source = AdsbSourceKind.DEMO), 3_000).isEmpty())
        assertEquals(0, r.size)
    }

    @Test
    fun `a wipe forgets everything and what was heard before it does not come back`() {
        val r = recorder()
        r.onSnapshot(snapshot(3_000, heli(3)), 3_000)
        r.clear(10_000)
        assertEquals(0, r.size)
        // The tracker still lists the aircraft with its last message from before the wipe
        assertTrue(r.onSnapshot(snapshot(12_000, heli(3).copy(heardAgeS = 5)), 12_000).isEmpty())
        // Heard again after the wipe: a new sighting
        assertEquals("s2", r.onSnapshot(snapshot(20_000, heli(9)), 20_000).single().record.id)
    }

    @Test
    fun `a failed write is carried by the next one and a deleted row is not written back`() {
        val r = recorder()
        val first = r.onSnapshot(snapshot(3_000, heli(3)), 3_000).single()
        r.onWriteFailed(first)
        assertTrue(r.onSnapshot(snapshot(4_000, heli(4)), 4_000).single().firstWrite)
        r.forget("s1", 5_000)
        assertEquals(0, r.size)
        assertTrue(r.unsaved(6_000).isEmpty())
    }

    @Test
    fun `the number of aircraft held is bounded and altitude on the ground is not a flight altitude`() {
        val r = recorder()
        for (i in 1..5) {
            r.onSnapshot(snapshot(i * 1_000L, LiveAircraft(icaoHex = "A0000$i", messageCount = 3, firstSeenWallMs = i * 1_000L)), i * 1_000L)
        }
        assertEquals(3, r.size)
        val ground = r.onSnapshot(
            snapshot(9_000, LiveAircraft(icaoHex = "A00009", messageCount = 3, firstSeenWallMs = 8_000, altitudeFt = 0, onGround = true)), 9_000
        ).first { it.record.icaoHex == "A00009" }
        assertNull(ground.record.minAltitudeFt)
        assertFalse(ground.record.hadPosition)
    }
}
