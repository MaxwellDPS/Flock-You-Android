package com.flockyou.locate

import com.flockyou.detection.framework.ManufacturerIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocateTargetFollowerTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    /** Find My (type 0x12, length 0x19) payload; everything after the length rotates with the address. */
    private fun findMy(keyByte: Int) = bytes(0x12, 0x19, 0x10, keyByte, 0x55, 0x66, 0x77, 0x88)

    private fun airTag(address: String, t: Long, rssi: Int = -60, key: Int = 0x01) = LocateAdvert(
        address = address,
        timestampMs = t,
        rssi = rssi,
        manufacturerId = ManufacturerIds.APPLE,
        manufacturerData = findMy(key)
    )

    private fun smartTag(address: String, t: Long, rssi: Int = -60) = LocateAdvert(
        address = address,
        timestampMs = t,
        rssi = rssi,
        serviceUuids = listOf(SMARTTAG_UUID),
        serviceDataUuids = listOf(SMARTTAG_UUID)
    )

    /** iPhone "Nearby Info" (Apple continuity type 0x10): not a tracker. */
    private fun iphone(address: String, t: Long, rssi: Int = -50) = LocateAdvert(
        address = address,
        timestampMs = t,
        rssi = rssi,
        manufacturerId = ManufacturerIds.APPLE,
        manufacturerData = bytes(0x10, 0x05, 0x01, 0x1C, 0x22, 0x33, 0x44)
    )

    /** Target advertising every 2 s from [from] to [to] inclusive. */
    private fun LocateTargetFollower.hearTarget(address: String, from: Long, to: Long, rssi: Int = -60) {
        var t = from
        while (t <= to) {
            assertEquals(FollowResult.TARGET, onAdvert(airTag(address, t, rssi)))
            t += 2_000
        }
    }

    @Test
    fun `adverts from the target address are the target`() {
        val follower = LocateTargetFollower(TARGET)
        assertFalse(follower.targetHeard)
        assertEquals(FollowResult.TARGET, follower.onAdvert(airTag(TARGET, 0)))
        assertTrue(follower.targetHeard)
        assertEquals(TARGET, follower.currentAddress)
        assertEquals(0, follower.rotationCount)
    }

    @Test
    fun `address comparison ignores case`() {
        val follower = LocateTargetFollower(TARGET.lowercase())
        assertEquals(FollowResult.TARGET, follower.onAdvert(airTag(TARGET, 0)))
    }

    @Test
    fun `a different kind of device is never the target`() {
        val follower = LocateTargetFollower(TARGET)
        follower.hearTarget(TARGET, 0, 4_000)
        // Target goes quiet, then a phone and a SmartTag show up at the same level
        repeat(3) { i ->
            assertEquals(FollowResult.OTHER, follower.onAdvert(iphone(OTHER_1, 12_000 + i * 1_000L, -60)))
            assertEquals(FollowResult.OTHER, follower.onAdvert(smartTag(OTHER_2, 12_000 + i * 1_000L, -60)))
        }
        assertEquals(TARGET, follower.currentAddress)
    }

    @Test
    fun `follows the tracker to a new address after a rotation`() {
        val follower = LocateTargetFollower(TARGET)
        follower.hearTarget(TARGET, 0, 10_000, rssi = -62)

        // Old address stops; a new one with the same payload signature (new key) appears at a similar level
        assertEquals(FollowResult.OTHER, follower.onAdvert(airTag(ROTATED, 16_000, -64, key = 0x7A)))
        assertEquals(FollowResult.TARGET_ROTATED, follower.onAdvert(airTag(ROTATED, 18_000, -63, key = 0x7A)))

        assertEquals(ROTATED, follower.currentAddress)
        assertEquals(1, follower.rotationCount)
        assertEquals(FollowResult.TARGET, follower.onAdvert(airTag(ROTATED, 20_000, -63, key = 0x7A)))
        // The old address is no longer the target
        assertEquals(FollowResult.OTHER, follower.onAdvert(airTag(TARGET, 21_000, -62)))
    }

    @Test
    fun `does not jump to a same-model tracker that was already advertising`() {
        val follower = LocateTargetFollower(TARGET)
        // A second AirTag is in the room the whole time
        for (t in 0..10_000L step 2_000) {
            assertEquals(FollowResult.TARGET, follower.onAdvert(airTag(TARGET, t, -60)))
            assertEquals(FollowResult.OTHER, follower.onAdvert(airTag(OTHER_1, t + 500, -61, key = 0x33)))
        }
        // Target goes quiet; the other one keeps going
        for (t in 12_500L..40_000L step 2_000) {
            assertEquals(FollowResult.OTHER, follower.onAdvert(airTag(OTHER_1, t, -61, key = 0x33)))
        }
        assertEquals(TARGET, follower.currentAddress)
        assertEquals(0, follower.rotationCount)
    }

    @Test
    fun `still follows a rotation while another same-model tracker is present`() {
        val follower = LocateTargetFollower(TARGET)
        for (t in 0..10_000L step 2_000) {
            follower.onAdvert(airTag(TARGET, t, -60))
            follower.onAdvert(airTag(OTHER_1, t + 500, -75, key = 0x33))
        }
        follower.onAdvert(airTag(OTHER_1, 14_500, -75, key = 0x33))
        assertEquals(FollowResult.OTHER, follower.onAdvert(airTag(ROTATED, 16_000, -61, key = 0x7A)))
        assertEquals(FollowResult.TARGET_ROTATED, follower.onAdvert(airTag(ROTATED, 18_000, -61, key = 0x7A)))
        assertEquals(ROTATED, follower.currentAddress)
    }

    @Test
    fun `a new address while the target is still advertising is another device`() {
        val follower = LocateTargetFollower(TARGET)
        follower.hearTarget(TARGET, 0, 10_000)
        // Appears 1 s after the target's last advert: inside the silence window
        assertEquals(FollowResult.OTHER, follower.onAdvert(airTag(OTHER_1, 11_000, -60, key = 0x44)))
        assertEquals(FollowResult.OTHER, follower.onAdvert(airTag(OTHER_1, 12_000, -60, key = 0x44)))
        // ...and the target is then heard again
        assertEquals(FollowResult.TARGET, follower.onAdvert(airTag(TARGET, 12_500)))
        // From now on OTHER_1 overlapped with the target and can never be taken for it
        for (t in 20_000L..30_000L step 2_000) {
            assertEquals(FollowResult.OTHER, follower.onAdvert(airTag(OTHER_1, t, -60, key = 0x44)))
        }
        assertEquals(TARGET, follower.currentAddress)
    }

    @Test
    fun `a new address at a very different level is not followed`() {
        val follower = LocateTargetFollower(TARGET)
        follower.hearTarget(TARGET, 0, 10_000, rssi = -50)
        repeat(4) { i ->
            assertEquals(FollowResult.OTHER, follower.onAdvert(airTag(OTHER_1, 16_000 + i * 2_000L, -92, key = 0x44)))
        }
        assertEquals(TARGET, follower.currentAddress)
        // It is still offered to the user as a candidate of the same kind
        val candidate = follower.candidates(22_500).single()
        assertEquals(OTHER_1, candidate.address)
        assertTrue(candidate.sameIdentityAsTarget)
    }

    @Test
    fun `a new address long after the target vanished is not followed`() {
        val follower = LocateTargetFollower(TARGET)
        follower.hearTarget(TARGET, 0, 10_000)
        val later = 10_000 + LocateTargetFollower.DEFAULT_ROTATION_MAX_GAP_MS + 1_000
        assertEquals(FollowResult.OTHER, follower.onAdvert(airTag(OTHER_1, later, -60, key = 0x44)))
        assertEquals(FollowResult.OTHER, follower.onAdvert(airTag(OTHER_1, later + 2_000, -60, key = 0x44)))
        assertEquals(TARGET, follower.currentAddress)
    }

    @Test
    fun `two possible successors are not guessed between`() {
        val follower = LocateTargetFollower(TARGET)
        follower.hearTarget(TARGET, 0, 10_000)
        // Two new same-model addresses appear after the target went quiet
        for (t in 16_000L..24_000L step 2_000) {
            assertEquals(FollowResult.OTHER, follower.onAdvert(airTag(OTHER_1, t, -61, key = 0x44)))
            assertEquals(FollowResult.OTHER, follower.onAdvert(airTag(OTHER_2, t + 300, -58, key = 0x45)))
        }
        assertEquals(TARGET, follower.currentAddress)
        val candidates = follower.candidates(24_500)
        assertEquals(listOf(OTHER_2, OTHER_1), candidates.map { it.address }) // strongest first
        assertTrue(candidates.all { it.sameIdentityAsTarget })
    }

    @Test
    fun `user can pick a candidate`() {
        val follower = LocateTargetFollower(TARGET)
        // Stored address never heard (rotated before the screen was opened)
        follower.onAdvert(airTag(OTHER_1, 1_000, -70, key = 0x44))
        follower.onAdvert(iphone(OTHER_2, 1_200))
        assertFalse(follower.targetHeard)

        val candidates = follower.candidates(2_000)
        assertEquals(listOf(OTHER_1), candidates.map { it.address }) // the phone is not a tracker
        assertEquals("Apple Find My tracker", candidates.single().label)

        follower.selectTarget(OTHER_1)
        assertEquals(OTHER_1, follower.currentAddress)
        assertTrue(follower.targetHeard)
        assertEquals(0, follower.rotationCount) // a manual pick is not a rotation
        assertEquals(FollowResult.TARGET, follower.onAdvert(airTag(OTHER_1, 3_000, -70, key = 0x44)))
        assertTrue(follower.candidates(3_500).isEmpty())
    }

    @Test
    fun `candidates drop devices not heard recently`() {
        val follower = LocateTargetFollower(TARGET)
        follower.onAdvert(smartTag(OTHER_1, 1_000))
        assertEquals(1, follower.candidates(5_000).size)
        assertTrue(follower.candidates(1_000 + LocateTargetFollower.CANDIDATE_MAX_AGE_MS + 1).isEmpty())
    }

    @Test
    fun `no initial address waits for a selection`() {
        val follower = LocateTargetFollower(null)
        assertNull(follower.currentAddress)
        assertEquals(FollowResult.OTHER, follower.onAdvert(airTag(OTHER_1, 0)))
        assertEquals(0, follower.rotationCount)
        follower.selectTarget(OTHER_1)
        assertEquals(0, follower.rotationCount)
        assertEquals(FollowResult.TARGET, follower.onAdvert(airTag(OTHER_1, 2_000)))
    }

    // ---- trackerLabel ----

    @Test
    fun `tracker labels`() {
        assertEquals("Apple Find My tracker", LocateTargetFollower.trackerLabel(airTag(TARGET, 0)))
        assertEquals("Samsung SmartTag", LocateTargetFollower.trackerLabel(smartTag(TARGET, 0)))
        assertEquals(
            "Location tracker (DULT)",
            LocateTargetFollower.trackerLabel(
                LocateAdvert(TARGET, 0, -60, serviceDataUuids = listOf(LocateTargetFollower.DULT_SERVICE_DATA_UUID))
            )
        )
        assertNotNull(
            LocateTargetFollower.trackerLabel(LocateAdvert(TARGET, 0, -60, manufacturerId = ManufacturerIds.TILE))
        )
        // Tile advertises its service without a company id
        assertEquals(
            "Tile Tracker",
            LocateTargetFollower.trackerLabel(
                LocateAdvert(TARGET, 0, -60, serviceUuids = listOf("0000FEED-0000-1000-8000-00805F9B34FB"))
            )
        )
    }

    @Test
    fun `phones and anonymous devices are not labelled as trackers`() {
        assertNull(LocateTargetFollower.trackerLabel(iphone(TARGET, 0)))
        assertNull(LocateTargetFollower.trackerLabel(LocateAdvert(TARGET, 0, -60)))
        assertNull(
            LocateTargetFollower.trackerLabel(
                LocateAdvert(TARGET, 0, -60, deviceName = "JBL Flip 6", serviceUuids = listOf("0000FE2C-0000-1000-8000-00805F9B34FB"))
            )
        )
    }

    private companion object {
        const val TARGET = "D4:11:22:33:44:55"
        const val ROTATED = "E7:AA:BB:CC:DD:01"
        const val OTHER_1 = "F1:00:00:00:00:01"
        const val OTHER_2 = "C9:00:00:00:00:02"
        const val SMARTTAG_UUID = "0000FD5A-0000-1000-8000-00805F9B34FB"
    }
}
