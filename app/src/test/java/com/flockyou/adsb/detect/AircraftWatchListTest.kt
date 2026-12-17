package com.flockyou.adsb.detect

import com.flockyou.data.model.DeviceType
import com.flockyou.data.sigpack.PackEntry
import com.flockyou.data.sigpack.PackEntryType
import com.flockyou.data.sigpack.SignaturePack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AircraftWatchListTest {

    private fun pack(id: String, surveillance: Boolean, vararg icao: String, name: String? = null) = SignaturePack(
        id = id, name = "List $id", version = 1, author = "t", created = "2026-12-10", minAppVersion = 1, description = "",
        entries = icao.map { PackEntry(PackEntryType.ICAO_ADDRESS, it, name ?: it, DeviceType.SURVEILLANCE_AIRCRAFT, 0, "", null) } +
            PackEntry(PackEntryType.SSID_REGEX, "x", "radio", DeviceType.POLICE_VEHICLE, 50, "", null),
        surveillance = surveillance
    )

    @Test
    fun `address on a list is found, others are not`() {
        val list = AircraftWatchList(listOf(AircraftWatchList.Source(pack("a", true, "ABC123", name = "Example helicopter"), verified = true)))
        val hit = list.lookup(0xABC123)!!
        assertTrue(hit.surveillance)
        assertTrue(hit.verified)
        assertEquals("Example helicopter", hit.entryName)
        assertNull(list.lookup(0xABC124))
        assertEquals(1, list.size)
    }

    @Test
    fun `entry without a name of its own has no entry name`() {
        val list = AircraftWatchList(listOf(AircraftWatchList.Source(pack("a", false, "ABC123"), verified = true)))
        assertNull(list.lookup(0xABC123)!!.entryName)
    }

    @Test
    fun `strongest list wins when an address is on several`() {
        val list = AircraftWatchList(
            listOf(
                AircraftWatchList.Source(pack("other", false, "ABC123"), verified = true),
                AircraftWatchList.Source(pack("surv-unverified", true, "ABC123"), verified = false),
                AircraftWatchList.Source(pack("surv", true, "ABC123"), verified = true),
            )
        )
        val hit = list.lookup(0xABC123)!!
        assertEquals("surv", hit.listId)
    }

    @Test
    fun `empty list matches nothing`() {
        assertTrue(AircraftWatchList.EMPTY.isEmpty)
        assertNull(AircraftWatchList.EMPTY.lookup(0xABC123))
        assertFalse(AircraftWatchList(listOf(AircraftWatchList.Source(pack("a", true, "000001"), true))).isEmpty)
    }
}
