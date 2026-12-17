package com.flockyou.detection.remoteid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteIdIdentityAndConsistencyTest {

    // 2023-11-14T22:13:20Z: 13 min 20 s past the hour
    private val t0 = 1_700_000_000_000L

    @Test
    fun `a standard serial number splits into manufacturer code and serial`() {
        val sn = RemoteIdSerialNumber.parse(RemoteIdTestVectors.SERIAL)!!
        assertEquals("1581", sn.manufacturerCode)
        assertEquals("5FKD229N00A12BC", sn.serial)
        // The example of draft-wiethuechter-drip-uas-sn-dns: length A, ten characters
        val example = RemoteIdSerialNumber.parse("MFR0ADR1P1SC00L")!!
        assertEquals("MFR0", example.manufacturerCode)
        assertEquals("DR1P1SC00L", example.serial)
    }

    @Test
    fun `serial numbers that break the layout are not parsed`() {
        assertNull("length code says 15, 14 follow", RemoteIdSerialNumber.parse("1581F5FKD229N00A12B"))
        assertNull("letter O is not allowed", RemoteIdSerialNumber.parse("MFRO3ABC"))
        assertNull("letter I is not allowed", RemoteIdSerialNumber.parse("MFR13AIC"))
        assertNull("lower case", RemoteIdSerialNumber.parse("mfr03abc"))
        assertNull("length code G does not exist", RemoteIdSerialNumber.parse("MFR0GABCDEFGHJKLMNPQR"))
        assertNull(RemoteIdSerialNumber.parse("DRONE"))
        assertNull(RemoteIdSerialNumber.parse(null))
        assertNotNull(RemoteIdSerialNumber.parse("MFR03ABC"))
    }

    @Test
    fun `an EU operator number gives the registering state`() {
        val eu = EuOperatorId.parse("FIN87astrdge12k8")!!
        assertEquals("FIN", eu.countryCode)
        assertEquals("Finland", eu.countryName)
        assertFalse(eu.includesSecretDigits)

        assertTrue(EuOperatorId.parse("FIN87astrdge12k8-xyz")!!.includesSecretDigits)
        // Well formed, but not a country: shown by its code only
        assertNull(EuOperatorId.parse("XQZ87astrdge12k8")!!.countryName)
        assertNull("US-style registration", EuOperatorId.parse("FA3XYZ12345"))
        assertNull("upper case in the random part", EuOperatorId.parse("FIN87ASTRDGE12K8"))
        assertNull(EuOperatorId.parse(null))
    }

    @Test
    fun `a drone clock that agrees with the phone raises no note`() {
        // 13:20.0 past the hour, received at t0
        val s = RemoteIdSnapshot(droneTimestampTenths = 8000, positionUpdatedAt = t0, updatedAt = t0)
        assertEquals(0, RemoteIdConsistency.clockOffsetSeconds(s))
        assertTrue(RemoteIdConsistency.notes(s).isEmpty())
        // 20 s behind: inside the limit
        assertTrue(RemoteIdConsistency.notes(s.copy(droneTimestampTenths = 7800)).isEmpty())
    }

    @Test
    fun `a drone clock far from the phone clock is noted, across the hour boundary too`() {
        val behind = RemoteIdSnapshot(droneTimestampTenths = 8000 - 6000, positionUpdatedAt = t0, updatedAt = t0)
        assertEquals(-600, RemoteIdConsistency.clockOffsetSeconds(behind))
        assertTrue(RemoteIdConsistency.notes(behind).single().contains("10 minutes behind"))

        // Phone at 59:50, drone at 00:05 of the next hour: 15 s ahead, not 59 minutes behind
        val phone = t0 - (t0 % 3_600_000L) + 3_590_000L
        val wrap = RemoteIdSnapshot(droneTimestampTenths = 50, positionUpdatedAt = phone, updatedAt = phone)
        assertEquals(15, RemoteIdConsistency.clockOffsetSeconds(wrap))
        assertTrue(RemoteIdConsistency.notes(wrap).isEmpty())

        // No drone timestamp, or no position time: nothing to compare
        assertNull(RemoteIdConsistency.clockOffsetSeconds(RemoteIdSnapshot(positionUpdatedAt = t0)))
        assertNull(RemoteIdConsistency.clockOffsetSeconds(RemoteIdSnapshot(droneTimestampTenths = 100)))
    }

    @Test
    fun `a system date far from the phone date is noted`() {
        val now = RemoteIdSnapshot(systemTimestampEpochSeconds = t0 / 1000 + 120, updatedAt = t0)
        assertTrue(RemoteIdConsistency.notes(now).isEmpty())
        val old = RemoteIdSnapshot(systemTimestampEpochSeconds = t0 / 1000 - 3 * 86_400L, updatedAt = t0)
        assertTrue(RemoteIdConsistency.notes(old).single().contains("3 days behind"))
    }

    @Test
    fun `a position that moves faster than an aircraft is noted, a normal flight is not`() {
        fun track(vararg points: RemoteIdTrackPoint) = RemoteIdTrackCodec.encode(points.toList())
        // 0.001 degrees of latitude is about 111 m
        val flight = RemoteIdSnapshot(
            track = track(
                RemoteIdTrackPoint(t0, 52.5200, 13.4050),
                RemoteIdTrackPoint(t0 + 6_000, 52.5210, 13.4050),
                RemoteIdTrackPoint(t0 + 12_000, 52.5220, 13.4050)
            )
        )
        assertTrue(RemoteIdConsistency.notes(flight).isEmpty())

        val jump = RemoteIdSnapshot(
            track = track(
                RemoteIdTrackPoint(t0, 52.5200, 13.4050),
                RemoteIdTrackPoint(t0 + 6_000, 52.5700, 13.4050)
            )
        )
        val note = RemoteIdConsistency.notes(jump).single()
        assertTrue(note, note.contains("5.6 km in 6 s"))

        // A gap of minutes between receptions says nothing about speed
        val gap = RemoteIdSnapshot(
            track = track(
                RemoteIdTrackPoint(t0, 52.5200, 13.4050),
                RemoteIdTrackPoint(t0 + 120_000, 52.5700, 13.4050)
            )
        )
        assertTrue(RemoteIdConsistency.notes(gap).isEmpty())
    }

    @Test
    fun `a malformed serial number is noted only for the serial number ID type`() {
        val bad = RemoteIdSnapshot(uasId = "MYDRONE-01", idType = RemoteIdIdType.SERIAL_NUMBER.name)
        assertTrue(RemoteIdConsistency.notes(bad).single().contains("serial number is not laid out"))
        assertNull(bad.serialNumber)
        val registration = RemoteIdSnapshot(uasId = "MYDRONE-01", idType = RemoteIdIdType.CAA_REGISTRATION.name)
        assertTrue(RemoteIdConsistency.notes(registration).isEmpty())
        val good = RemoteIdSnapshot(uasId = RemoteIdTestVectors.SERIAL, idType = RemoteIdIdType.SERIAL_NUMBER.name)
        assertTrue(RemoteIdConsistency.notes(good).isEmpty())
        assertEquals("1581", good.serialNumber!!.manufacturerCode)
    }

    @Test
    fun `prompt lines carry the identity readings and the notes`() {
        val s = RemoteIdSnapshot(
            uasId = RemoteIdTestVectors.SERIAL, idType = RemoteIdIdType.SERIAL_NUMBER.name,
            operatorId = "FIN87astrdge12k8",
            systemTimestampEpochSeconds = t0 / 1000 - 3 * 86_400L, updatedAt = t0
        )
        val lines = s.describeLines()
        assertTrue(lines.contains("Manufacturer code in the serial number: 1581"))
        assertTrue(lines.contains("Operator number is in the EU format, registering state: Finland"))
        assertTrue(lines.any { it.startsWith("Consistency note: The drone's date and time are 3 days behind") })
    }
}
