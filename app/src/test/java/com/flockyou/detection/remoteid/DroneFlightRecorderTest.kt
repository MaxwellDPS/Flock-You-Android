package com.flockyou.detection.remoteid

import com.flockyou.data.repository.DroneFlightEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DroneFlightRecorderTest {

    private var ids = 0
    private fun recorder(maxPoints: Int = 2_000, maxDrones: Int = 200) = DroneFlightRecorder(
        gapMs = 300_000L, minIntervalMs = 1_000L, maxPoints = maxPoints,
        persistIntervalMs = 15_000L, minPointsToStore = 2, maxDrones = maxDrones,
        newId = { "flight-${++ids}" }, resumeMs = 2_700_000L
    )

    private fun snapshot(
        t: Long, lat: Double = 52.0, lon: Double = 13.0, uasId: String? = "DRONE1",
        status: RemoteIdStatus? = null, heightM: Double = 40.0, speedMps: Double? = null
    ) = RemoteIdSnapshot(
        uasId = uasId, droneLatitude = lat, droneLongitude = lon, heightM = heightM, speedMps = speedMps,
        status = status?.name, positionUpdatedAt = t
    )

    private fun point(t: Long, lat: Double = 52.0, lon: Double = 13.0, phone: Boolean = false) = RemoteIdTrackPoint(
        timeMs = t, latitude = lat, longitude = lon, heightM = 40.0,
        phoneLatitude = if (phone) 52.5 else null, phoneLongitude = if (phone) 13.5 else null
    )

    @Test
    fun `one position is not a flight, the second one is written as a first write`() {
        val r = recorder()
        assertNull(r.onUpdate("a", snapshot(1_000), now = 1_000))
        val write = r.onUpdate("a", snapshot(3_000, lat = 52.0001), now = 3_000)
        assertNotNull(write)
        assertTrue(write!!.firstWrite)
        assertEquals(2, write.record.points.size)
        assertEquals(1_000L, write.record.startedAt)
        assertEquals(3_000L, write.record.endedAt)
        assertEquals("DRONE1", write.record.uasId)
    }

    @Test
    fun `later writes are spaced and are not first writes`() {
        val r = recorder()
        r.onUpdate("a", snapshot(1_000), 1_000)
        r.onUpdate("a", snapshot(3_000), 3_000)
        assertNull("too soon", r.onUpdate("a", snapshot(6_000), 6_000))
        val write = r.onUpdate("a", snapshot(19_000), 19_000)
        assertNotNull(write)
        assertFalse(write!!.firstWrite)
        assertEquals(4, write.record.points.size)
        assertEquals("flight-1", write.record.id)
    }

    @Test
    fun `the same fix heard again adds nothing`() {
        val r = recorder()
        r.onUpdate("a", snapshot(1_000), 1_000)
        r.onUpdate("a", snapshot(3_000), 3_000)
        assertNull(r.onUpdate("a", snapshot(3_000), 30_000))
        assertTrue(r.unsaved(31_000).isEmpty())
    }

    @Test
    fun `the tracker's window is taken once and the phone position is dropped`() {
        val r = recorder()
        val window = (0..9).map { point(1_000L + it * 1_000L, lat = 52.0 + it * 1e-4, phone = true) }
        val first = r.onUpdate("a", snapshot(10_000), 10_000, window)!!
        assertEquals(10, first.record.points.size)
        assertTrue(first.record.points.none { it.hasPhonePosition })
        // The same window plus two newer points: only the two are added
        val more = window + point(11_000, lat = 52.002) + point(12_000, lat = 52.003)
        r.onUpdate("a", snapshot(12_000), 12_000, more)
        val flushed = r.unsaved(13_000).single()
        assertEquals(12, flushed.record.points.size)
        assertFalse(flushed.firstWrite)
    }

    @Test
    fun `a gap in reception starts a new flight for a drone without an ID`() {
        val r = recorder()
        r.onUpdate("a", snapshot(1_000, uasId = null), 1_000)
        val first = r.onUpdate("a", snapshot(3_000, uasId = null), 3_000)!!
        val t = 3_000L + 300_001L
        assertNull(r.onUpdate("a", snapshot(t, uasId = null), t))
        val second = r.onUpdate("a", snapshot(t + 2_000, uasId = null), t + 2_000)!!
        assertNotEquals(first.record.id, second.record.id)
        assertTrue(second.firstWrite)
        assertEquals(t, second.record.startedAt)
        assertEquals(2, second.record.points.size)
    }

    // ---------- one flight across a loss of reception ----------

    @Test
    fun `an identified drone lost in the air and received again continues its flight`() {
        val r = recorder()
        r.onUpdate("a", snapshot(1_000, status = RemoteIdStatus.AIRBORNE), 1_000)
        val first = r.onUpdate("a", snapshot(3_000, status = RemoteIdStatus.AIRBORNE), 3_000)!!
        // Not dropped while it can still come back
        r.dropEnded(3_000 + 300_001)
        assertEquals(1, r.size)

        // Twenty minutes later, from another transmitter address
        val t = 3_000L + 1_200_000L
        val back = r.onUpdate("b", snapshot(t, lat = 52.01, status = RemoteIdStatus.AIRBORNE), t)!!
        assertEquals(first.record.id, back.record.id)
        assertFalse("the stored row is updated, not a second one written", back.firstWrite)
        assertEquals(1_000L, back.record.startedAt)
        assertEquals(t, back.record.endedAt)
        assertEquals(3, back.record.points.size)
        // The replay shows the missing part as a gap
        val replay = DroneFlightReplay(back.record.points)
        assertTrue(replay.stateAt(600_000L)!!.inGap)
    }

    @Test
    fun `a drone that had landed starts a new flight when it is received again`() {
        val r = recorder()
        r.onUpdate("a", snapshot(1_000, status = RemoteIdStatus.AIRBORNE), 1_000)
        val first = r.onUpdate("a", snapshot(3_000, status = RemoteIdStatus.GROUND), 3_000)!!
        r.dropEnded(3_000 + 300_001)
        assertEquals("a landed flight is over after the gap time", 0, r.size)

        val t = 3_000L + 600_000L
        r.onUpdate("a", snapshot(t, status = RemoteIdStatus.AIRBORNE), t)
        val second = r.onUpdate("a", snapshot(t + 2_000, status = RemoteIdStatus.AIRBORNE), t + 2_000)!!
        assertNotEquals(first.record.id, second.record.id)
        assertEquals(t, second.record.startedAt)
    }

    @Test
    fun `a drone that never sets a status counts as landed at zero height and speed`() {
        val r = recorder()
        r.onUpdate("a", snapshot(1_000), 1_000)
        val first = r.onUpdate("a", snapshot(3_000, heightM = 0.5, speedMps = 0.0), 3_000)!!
        val t = 3_000L + 600_000L
        r.onUpdate("a", snapshot(t), t)
        val second = r.onUpdate("a", snapshot(t + 2_000), t + 2_000)!!
        assertNotEquals(first.record.id, second.record.id)

        // Low and slow but reported airborne (hovering at a window): not landed
        val r2 = recorder()
        r2.onUpdate("a", snapshot(1_000), 1_000)
        val hovering = r2.onUpdate(
            "a", snapshot(3_000, heightM = 1.0, speedMps = 0.0, status = RemoteIdStatus.AIRBORNE), 3_000
        )!!
        val back = r2.onUpdate("a", snapshot(t, lat = 52.01), t)!!
        assertEquals(hovering.record.id, back.record.id)
    }

    @Test
    fun `a drone gone for longer than the resume time starts a new flight`() {
        val r = recorder()
        r.onUpdate("a", snapshot(1_000), 1_000)
        val first = r.onUpdate("a", snapshot(3_000), 3_000)!!
        r.dropEnded(3_000 + 2_700_001)
        assertEquals(0, r.size)
        val t = 3_000L + 2_700_001L
        r.onUpdate("a", snapshot(t), t)
        val second = r.onUpdate("a", snapshot(t + 2_000), t + 2_000)!!
        assertNotEquals(first.record.id, second.record.id)

        // Still held (not dropped), but too long ago: also a new flight
        val r2 = recorder()
        r2.onUpdate("a", snapshot(1_000), 1_000)
        val held = r2.onUpdate("a", snapshot(3_000), 3_000)!!
        r2.onUpdate("a", snapshot(t), t)
        assertNotEquals(held.record.id, r2.onUpdate("a", snapshot(t + 2_000), t + 2_000)!!.record.id)
    }

    @Test
    fun `a long flight is thinned, keeps both ends and stays within the bound`() {
        val r = recorder(maxPoints = 100)
        var last: DroneFlightWrite? = null
        for (i in 0 until 1_000) {
            val t = 1_000L + i * 1_000L
            r.onUpdate("a", snapshot(t, lat = 52.0 + i * 1e-5), t)?.let { last = it }
        }
        val record = (r.unsaved(2_000_000).singleOrNull() ?: last!!).record
        assertTrue(record.points.size <= 100)
        assertTrue(record.points.size >= 50)
        assertEquals(1_000L, record.points.first().timeMs)
        assertEquals(1_000_000L, record.endedAt)
        assertEquals(record.points.map { it.timeMs }.sorted(), record.points.map { it.timeMs })
    }

    @Test
    fun `unsaved returns the end of a flight once, dropEnded removes finished flights`() {
        val r = recorder()
        r.onUpdate("a", snapshot(1_000, uasId = null), 1_000)
        r.onUpdate("a", snapshot(3_000, uasId = null), 3_000)
        r.onUpdate("a", snapshot(5_000, uasId = null), 5_000)
        assertEquals(3, r.unsaved(6_000).single().record.points.size)
        assertTrue(r.unsaved(7_000).isEmpty())
        r.dropEnded(100_000)
        assertEquals(1, r.size)
        r.dropEnded(5_000 + 300_001)
        assertEquals(0, r.size)
    }

    @Test
    fun `positions without coordinates or out of range are ignored`() {
        val r = recorder()
        assertNull(r.onUpdate("a", RemoteIdSnapshot(uasId = "X"), 1_000))
        assertNull(r.onUpdate("a", snapshot(1_000, lat = 91.0), 1_000))
        assertNull(r.onUpdate("a", snapshot(2_000, lon = 181.0), 2_000))
        assertEquals(0, r.size)
    }

    @Test
    fun `clear drops flights, the drone bound evicts the least recently used`() {
        val r = recorder(maxDrones = 2)
        r.onUpdate("a", snapshot(1_000, uasId = "A"), 1_000)
        r.onUpdate("b", snapshot(2_000, uasId = "B"), 2_000)
        r.onUpdate("c", snapshot(3_000, uasId = "C"), 3_000)
        assertEquals(2, r.size)
        // "a" was evicted: its next position starts over
        assertNull(r.onUpdate("a", snapshot(4_000, uasId = "A"), 4_000))
        r.clear(5_000)
        assertEquals(0, r.size)
    }

    @Test
    fun `after a wipe the tracker's older window is not recorded again`() {
        val r = recorder()
        val window = (0..9).map { point(1_000L + it * 1_000L, lat = 52.0 + it * 1e-4) }
        assertNotNull(r.onUpdate("a", snapshot(10_000, uasId = null), 10_000, window))
        r.clear(now = 10_500)
        // The tracker still repeats the pre-wipe positions, plus what came after
        val after = window + point(11_000, lat = 52.002) + point(12_000, lat = 52.003)
        val write = r.onUpdate("a", snapshot(12_000, uasId = null), 12_000, after)!!
        assertTrue(write.firstWrite)
        assertEquals(listOf(11_000L, 12_000L), write.record.points.map { it.timeMs })
        assertEquals(11_000L, write.record.startedAt)
    }

    @Test
    fun `a flight whose row was deleted is forgotten and not rebuilt from the window`() {
        val r = recorder()
        val window = (0..9).map { point(1_000L + it * 1_000L, lat = 52.0 + it * 1e-4) }
        val first = r.onUpdate("a", snapshot(10_000), 10_000, window)!!
        r.forget(first.record.id, now = 10_500)
        assertEquals(0, r.size)
        assertNull(r.onUpdate("a", snapshot(10_000), 10_600, window))
        val write = r.onUpdate("a", snapshot(12_000), 12_000, window + point(11_000) + point(12_000))!!
        assertNotEquals(first.record.id, write.record.id)
        assertEquals(2, write.record.points.size)
        // Another drone is not affected by that cutoff
        assertEquals(10, r.onUpdate("b", snapshot(10_000, uasId = "OTHER"), 12_000, window)!!.record.points.size)
    }

    @Test
    fun `a drone that returns after its flight was dropped does not repeat the earlier flight`() {
        val r = recorder()
        val before = (0..4).map { point(1_000L + it * 1_000L) }
        r.onUpdate("a", snapshot(5_000, uasId = null), 5_000, before)
        r.unsaved(6_000)
        r.dropEnded(5_000 + 300_001)
        assertEquals(0, r.size)
        // The tracker's window still holds the old positions when the drone is heard again
        val t = 5_000L + 400_000L
        val window = before + point(t) + point(t + 1_000) + point(t + 2_000)
        val write = r.onUpdate("a", snapshot(t + 2_000, uasId = null), t + 2_000, window)!!
        assertEquals(t, write.record.startedAt)
        assertEquals(3, write.record.points.size)
    }

    @Test
    fun `a row identity that changes does not split the flight of an identified drone`() {
        val r = recorder()
        r.onUpdate("addr1", snapshot(1_000, uasId = null), 1_000)
        val unidentified = r.onUpdate("addr1", snapshot(3_000, uasId = null), 3_000)!!
        // Identified, and the row of an earlier run is adopted: another address
        r.onUpdate("addr2", snapshot(5_000, uasId = "SERIAL9").copy(addresses = listOf("addr1")), 5_000)
        val write = r.unsaved(6_000).single()
        assertEquals(unidentified.record.id, write.record.id)
        assertEquals("addr2", write.record.droneKey)
        assertEquals("SERIAL9", write.record.uasId)
        assertEquals(3, write.record.points.size)
        assertEquals(1, r.size)
    }

    @Test
    fun `two drones with the same row identity but different IDs keep separate flights`() {
        val r = recorder()
        r.onUpdate("addr", snapshot(1_000, uasId = "ONE"), 1_000)
        r.onUpdate("addr", snapshot(1_500, uasId = "TWO"), 1_500)
        assertEquals(2, r.size)
    }

    @Test
    fun `a failed write is carried by the next one and a failed first write stays a first write`() {
        val r = recorder()
        r.onUpdate("a", snapshot(1_000), 1_000)
        val first = r.onUpdate("a", snapshot(3_000), 3_000)!!
        r.onWriteFailed(first)
        val again = r.unsaved(4_000).single()
        assertTrue(again.firstWrite)
        assertEquals(first.record.id, again.record.id)
        r.onUpdate("a", snapshot(5_000), 5_000)
        val later = r.unsaved(6_000).single()
        assertFalse(later.firstWrite)
        r.onWriteFailed(later)
        assertFalse(r.unsaved(7_000).single().firstWrite)
    }

    @Test
    fun `a flight without broadcast height stores altitude and says so`() {
        val r = recorder()
        fun alt(t: Long, a: Double) = RemoteIdSnapshot(
            uasId = "ALT1", droneLatitude = 52.0, droneLongitude = 13.0 + t * 1e-8, altitudeGeoM = a, positionUpdatedAt = t
        )
        r.onUpdate("a", alt(1_000, 1_600.0), 1_000)
        val record = r.onUpdate("a", alt(3_000, 1_640.0), 3_000)!!.record
        assertTrue(record.verticalIsAltitude)
        assertEquals(1_640.0, record.maxHeightM!!, 0.0)
        val entity = DroneFlightEntity.from(record)!!
        assertTrue(entity.verticalIsAltitude)
        val back = entity.toRecord()
        assertTrue(back.verticalIsAltitude)
        assertNull(back.points.first().heightM)
        assertEquals(1_600.0, back.points.first().altitudeM!!, 0.0)
    }

    @Test
    fun `height wins over altitude and the two are not mixed`() {
        val record = DroneFlightRecord(
            id = "f", droneKey = "a", uasId = null, startedAt = 0, endedAt = 2_000,
            points = listOf(
                RemoteIdTrackPoint(0, 52.0, 13.0, altitudeM = 1_600.0),
                RemoteIdTrackPoint(2_000, 52.0, 13.001, altitudeM = 1_610.0, heightM = 40.0)
            ),
            operatorLatitude = null, operatorLongitude = null
        )
        assertFalse(record.verticalIsAltitude)
        assertEquals(40.0, record.maxHeightM!!, 0.0)
        val back = DroneFlightEntity.from(record)!!.toRecord()
        assertNull(back.points.first().heightM)
        assertNull(back.points.first().altitudeM)
        assertEquals(40.0, back.points.last().heightM!!, 0.0)
    }

    @Test
    fun `a record survives the stored form`() {
        val r = recorder()
        r.onUpdate("a", snapshot(1_700_000_000_000), 1_700_000_000_000)
        val record = r.onUpdate("a", snapshot(1_700_000_002_000, lat = 52.001, lon = 13.002), 1_700_000_002_000)!!.record
        val entity = DroneFlightEntity.from(record)!!
        assertEquals(2, entity.pointCount)
        assertEquals(40.0, entity.maxHeightM!!, 0.0)
        assertTrue(entity.pathLengthM > 100.0)
        val back = entity.toRecord()
        assertEquals(record.id, back.id)
        assertEquals(2, back.points.size)
        assertEquals(52.001, back.points.last().latitude, 1e-6)
        assertEquals(13.002, back.points.last().longitude, 1e-6)
        assertEquals(record.endedAt, back.points.last().timeMs)
    }
}
