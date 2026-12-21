package com.flockyou.detection.handler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BleSpamAttributionTest {

    private val windowMs = 20_000L
    private val now = 1_000_000L

    private fun event(
        mac: String,
        ageMs: Long = 0,
        payload: String = "0719010E20",
        name: String? = null,
        rssi: Int? = -60
    ) = BleSpamEvent(
        timestamp = now - ageMs,
        macAddress = mac,
        deviceName = name,
        manufacturerData = payload,
        rssi = rssi
    )

    // ---- spamCandidates ----

    @Test
    fun `steady long-lived accessory is not a spam source`() {
        // The user's own earbuds: one address, same model payload, present for minutes
        val earbuds = (0 until 40).map { event("AA:AA:AA:AA:AA:AA", ageMs = it * 400L, name = "AirPods") }
        val firstSeen = mapOf("AA:AA:AA:AA:AA:AA" to now - 10 * 60_000L)

        val candidates = BleSpamAttribution.spamCandidates(earbuds, firstSeen, now, windowMs)

        assertTrue(candidates.isEmpty())
    }

    @Test
    fun `fixed address with no payload is never excluded as steady accessory`() {
        // Fast Pair spammer whose model id was not captured: nothing proves consistency
        val noPayload = (0 until 40).map { event("DD:DD:DD:DD:DD:DD", ageMs = it * 300L, payload = "") }
        val firstSeen = mapOf("DD:DD:DD:DD:DD:DD" to now - 10 * 60_000L)

        val candidates = BleSpamAttribution.spamCandidates(noPayload, firstSeen, now, windowMs)

        assertEquals(40, candidates.size)
    }

    @Test
    fun `fixed address cycling Fast Pair model ids is still a spam source`() {
        // FE2C service data carries a 3-byte model id; the spammer cycles it
        val cycling = (0 until 30).map {
            event("EE:EE:EE:EE:EE:EE", ageMs = it * 300L, payload = "%06X".format(0x0A0000 + it * 7))
        }
        val firstSeen = mapOf("EE:EE:EE:EE:EE:EE" to now - 5 * 60_000L)

        assertEquals(30, BleSpamAttribution.spamCandidates(cycling, firstSeen, now, windowMs).size)
    }

    @Test
    fun `address first seen inside the window still counts`() {
        val fresh = (0 until 40).map { event("BB:BB:BB:BB:BB:BB", ageMs = it * 100L) }
        val firstSeen = mapOf("BB:BB:BB:BB:BB:BB" to now - 5_000L)

        val candidates = BleSpamAttribution.spamCandidates(fresh, firstSeen, now, windowMs)

        assertEquals(40, candidates.size)
    }

    @Test
    fun `long-lived address cycling payloads is still a spam source`() {
        // A spammer that keeps one address but impersonates many device models
        val cycling = (0 until 30).map {
            event("CC:CC:CC:CC:CC:CC", ageMs = it * 300L, payload = "071901%02X20".format(it))
        }
        val firstSeen = mapOf("CC:CC:CC:CC:CC:CC" to now - 5 * 60_000L)

        val candidates = BleSpamAttribution.spamCandidates(cycling, firstSeen, now, windowMs)

        assertEquals(30, candidates.size)
    }

    @Test
    fun `long-lived address cycling names is still a spam source`() {
        val cycling = (0 until 10).map {
            event("CC:CC:CC:CC:CC:CC", ageMs = it * 300L, name = "Device $it")
        }
        val firstSeen = mapOf("CC:CC:CC:CC:CC:CC" to now - 5 * 60_000L)

        assertEquals(10, BleSpamAttribution.spamCandidates(cycling, firstSeen, now, windowMs).size)
    }

    @Test
    fun `bonded device is excluded even when newly seen`() {
        val own = (0 until 30).map { event("DD:DD:DD:DD:DD:DD", ageMs = it * 100L) }

        val candidates = BleSpamAttribution.spamCandidates(
            own, emptyMap(), now, windowMs, bondedMacs = setOf("DD:DD:DD:DD:DD:DD")
        )

        assertTrue(candidates.isEmpty())
    }

    @Test
    fun `earbuds are removed while rotating spam addresses are kept`() {
        val earbuds = (0 until 35).map { event("AA:AA:AA:AA:AA:AA", ageMs = it * 500L, name = "AirPods") }
        val spam = (0 until 40).map {
            event("5F:00:00:00:00:%02X".format(it), ageMs = it * 50L, payload = "071901%02X20".format(it))
        }
        val firstSeen = mapOf("AA:AA:AA:AA:AA:AA" to now - 30 * 60_000L) +
            spam.associate { it.macAddress to it.timestamp }

        val candidates = BleSpamAttribution.spamCandidates(earbuds + spam, firstSeen, now, windowMs)

        assertEquals(40, candidates.size)
        assertTrue(candidates.none { it.macAddress == "AA:AA:AA:AA:AA:AA" })
    }

    @Test
    fun `consistent adverts are judged without regard to age`() {
        val earbuds = (0 until 30).map { event("AA:AA:AA:AA:AA:AA", ageMs = it * 200L, name = "AirPods") }
        assertTrue(BleSpamAttribution.hasConsistentAdverts(earbuds))
        val cycling = (0 until 30).map { event("CC:CC:CC:CC:CC:CC", payload = "071901%02X20".format(it)) }
        assertFalse(BleSpamAttribution.hasConsistentAdverts(cycling))
        val names = (0 until 5).map { event("CC:CC:CC:CC:CC:CC", name = "Device $it") }
        assertFalse(BleSpamAttribution.hasConsistentAdverts(names))
        assertFalse(BleSpamAttribution.hasConsistentAdverts(listOf(event("DD:DD:DD:DD:DD:DD", payload = ""))))
        assertFalse(BleSpamAttribution.hasConsistentAdverts(emptyList()))
    }

    @Test
    fun `unknown first-seen time never excludes a source`() {
        val events = (0 until 5).map { event("EE:EE:EE:EE:EE:EE") }
        assertEquals(5, BleSpamAttribution.spamCandidates(events, emptyMap(), now, windowMs).size)
    }

    // ---- attribute ----

    @Test
    fun `multiple sources are attributed to no single MAC with median RSSI`() {
        val events = listOf(
            event("11:11:11:11:11:11", rssi = -40),
            event("22:22:22:22:22:22", rssi = -70),
            event("33:33:33:33:33:33", rssi = -55),
            // Most frequent address must not win the attribution
            event("11:11:11:11:11:11", rssi = -41),
            event("11:11:11:11:11:11", rssi = -90)
        )

        val attribution = BleSpamAttribution.attribute(events)

        assertNull(attribution.macAddress)
        assertNull(attribution.deviceName)
        assertEquals(3, attribution.sourceCount)
        assertTrue(attribution.isMultiSource)
        assertEquals(-55, attribution.rssi)
    }

    @Test
    fun `single source is attributed to that MAC and its latest name`() {
        val events = listOf(
            event("44:44:44:44:44:44", ageMs = 300, name = "First", rssi = -62),
            event("44:44:44:44:44:44", ageMs = 200, name = "Second", rssi = -58),
            event("44:44:44:44:44:44", ageMs = 100, name = null, rssi = -60)
        )

        val attribution = BleSpamAttribution.attribute(events)

        assertEquals("44:44:44:44:44:44", attribution.macAddress)
        assertEquals("Second", attribution.deviceName)
        assertEquals(1, attribution.sourceCount)
        assertFalse(attribution.isMultiSource)
        assertEquals(-60, attribution.rssi)
    }

    @Test
    fun `median RSSI is null when no event carries one`() {
        val events = listOf(event("55:55:55:55:55:55", rssi = null), event("66:66:66:66:66:66", rssi = null))
        assertNull(BleSpamAttribution.attribute(events).rssi)
    }

    // ---- BleSpamSourceTracker ----

    @Test
    fun `tracker keeps first-seen across continuous sightings and restarts after a gap`() {
        val tracker = BleSpamSourceTracker(windowMs)
        val mac = "77:77:77:77:77:77"

        tracker.noteSeen(mac, 1_000L)
        tracker.noteSeen(mac, 15_000L)
        tracker.noteSeen(mac, 30_000L)
        assertEquals(1_000L, tracker.firstSeenSnapshot(30_000L)[mac])

        // Silent for longer than the window: presence starts again
        tracker.noteSeen(mac, 60_000L)
        assertEquals(60_000L, tracker.firstSeenSnapshot(60_000L)[mac])
    }

    @Test
    fun `tracker prunes addresses that stopped advertising`() {
        val tracker = BleSpamSourceTracker(windowMs)
        tracker.noteSeen("88:88:88:88:88:88", 1_000L)
        tracker.noteSeen("99:99:99:99:99:99", 40_000L)

        tracker.prune(45_000L)

        assertEquals(1, tracker.size)
        assertTrue(tracker.firstSeenSnapshot(45_000L).containsKey("99:99:99:99:99:99"))
    }
}
