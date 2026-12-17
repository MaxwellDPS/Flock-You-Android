package com.flockyou.service

import com.flockyou.data.DetectionSettings
import com.flockyou.data.ProtectionPreset
import com.flockyou.data.RfPattern
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.ThreatLevel
import com.flockyou.scanner.flipper.FlipperDetectionAdapter
import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.flipper.FlipperProtocol
import com.flockyou.scanner.flipper.FlipperSubGhzClassifier
import com.flockyou.scanner.flipper.FlipperSubGhzDetection
import com.flockyou.scanner.flipper.SubGhzIdentity
import com.flockyou.scanner.flipper.SubGhzIdentityFields
import com.flockyou.scanner.flipper.SubGhzModulation
import com.flockyou.scanner.flipper.SubGhzProtocols
import com.flockyou.scanner.flipper.SubGhzSignalType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Identity of decoded sub-GHz transmitters and their recurrence: the wire tail, the row key
 * ([FlipperSubGhzClassifier]), and the ambient / following rules of the scanning service
 * ([SubGhzRecurrenceRule], [SubGhzIdentityLedger]).
 */
class SubGhzIdentityRecurrenceTest {

    private val adapter = FlipperDetectionAdapter()
    private val strong = SubGhzIdentity(0x1122334455667788L, SubGhzIdentity.FLAG_PRESENT or SubGhzIdentity.FLAG_SERIAL)
    private val other = SubGhzIdentity(-0x0123456789abcdefL, SubGhzIdentity.FLAG_PRESENT or SubGhzIdentity.FLAG_FIX or SubGhzIdentity.FLAG_ROLLING)
    private val weak = SubGhzIdentity(0x42L, SubGhzIdentity.FLAG_PRESENT or SubGhzIdentity.FLAG_SERIAL or SubGhzIdentity.FLAG_WEAK)

    private val minute = 60_000L
    private val hour = 60 * minute

    private fun record(
        identity: SubGhzIdentity?,
        protocolId: Int = SubGhzProtocols.PRINCETON,
        name: String = "Princeton",
        type: SubGhzSignalType = SubGhzSignalType.REMOTE
    ) = FlipperSubGhzDetection(433_920_000L, -70, SubGhzModulation.OOK, 0, 0L, protocolId, name, type, identity)

    /** As the scanning service sees it: converted in the main process, then given a position. */
    private fun sighting(
        identity: SubGhzIdentity?,
        at: Long,
        latitude: Double? = 52.0,
        longitude: Double? = 13.0,
        protocolId: Int = SubGhzProtocols.PRINCETON,
        name: String = "Princeton",
        type: SubGhzSignalType = SubGhzSignalType.REMOTE
    ): Detection = adapter.subGhzDetectionToDetection(record(identity, protocolId, name, type), at, latitude, longitude)

    // About 1.1 km per 0.01 degree of latitude: separate places for the 500 m rule
    private fun place(n: Int) = 52.0 + 0.02 * n

    // ---- Row key and raw data ----

    @Test
    fun `an identified transmitter has a row of its own, an unidentified one keeps the old key`() {
        val a = sighting(strong, 1L)
        val b = sighting(other, 1L)
        assertEquals("1122334455667788_subghz_id", a.macAddress)
        assertNotEquals(a.macAddress, b.macAddress)
        // The fallback matching looks at the first characters: no shared prefix
        assertNotEquals(a.macAddress!!.take(8), b.macAddress!!.take(8))
        assertEquals("subghz_433920000_2", sighting(null, 1L).macAddress)
        assertTrue(a.deviceName!!.startsWith("Princeton @ "))
        assertTrue(a.deviceName!!.contains("112233"))
        assertEquals(ThreatLevel.LOW, a.threatLevel)
        assertEquals(strong, SubGhzIdentityFields.identityOf(a.rawData))
        assertEquals(other, SubGhzIdentityFields.identityOf(b.rawData))
        assertEquals(433_920_000L, SubGhzIdentityFields.frequencyOf(a.rawData))
        assertEquals("Princeton", SubGhzIdentityFields.protocolNameOf(a.rawData))
        assertNull(SubGhzIdentityFields.identityOf(sighting(null, 1L).rawData))
        assertNull(SubGhzIdentityFields.identityOf("frequency:1,identity:xyz"))
        assertNull(SubGhzIdentityFields.identityOf(null))
    }

    @Test
    fun `a repeated code stays on the row of its transmitter`() {
        val signal = sighting(other, 1L, protocolId = SubGhzProtocols.KEELOQ, name = "KeeLoq")
        val replay = sighting(other, 2L, protocolId = SubGhzProtocols.KEELOQ, name = "KeeLoq", type = SubGhzSignalType.REPLAY)
        assertEquals(DetectionMethod.RF_SUBGHZ_REPLAY, replay.detectionMethod)
        assertEquals(signal.macAddress, replay.macAddress)
    }

    @Test
    fun `tyre sensors are left to the TPMS monitor`() {
        val tpms = sighting(strong, 1L, protocolId = SubGhzProtocols.TPMS, name = "TPMS-Ford", type = SubGhzSignalType.SENSOR)
        assertEquals("subghz_433920000_15", tpms.macAddress)
        assertNull(SubGhzIdentityFields.identityOf(tpms.rawData))
        assertNull(SubGhzRecurrenceRule.sightingOf(tpms))
    }

    @Test
    fun `only decoded sub-GHz records with an identity are sightings`() {
        assertNotNull(SubGhzRecurrenceRule.sightingOf(sighting(strong, 5L)))
        assertNull(SubGhzRecurrenceRule.sightingOf(sighting(null, 5L)))
        val jam = adapter.subGhzDetectionToDetection(
            FlipperSubGhzDetection(433_920_000L, -30, SubGhzModulation.UNKNOWN, 1200, 0L, 0, "JAMMING", SubGhzSignalType.JAMMING, strong),
            5L, 52.0, 13.0
        )
        assertNull(SubGhzRecurrenceRule.sightingOf(jam))
        val (identity, s) = SubGhzRecurrenceRule.sightingOf(sighting(strong, 5L, latitude = 1.5, longitude = 2.5))!!
        assertEquals(strong, identity)
        assertEquals(strong.hex, s.sensorId)
        assertEquals(1.5, s.latitude!!, 0.0)
        assertEquals(5L, s.timestamp)
    }

    // ---- Ambient ----

    private fun feed(ledger: SubGhzIdentityLedger, identity: SubGhzIdentity, at: Long, lat: Double? = 52.0): SubGhzRecurrence {
        val (id, s) = SubGhzRecurrenceRule.sightingOf(sighting(identity, at, latitude = lat, longitude = lat?.let { 13.0 }))!!
        return ledger.record(s, id.isWeak)
    }

    @Test
    fun `heard on three occasions at one place only is ambient`() {
        val ledger = SubGhzIdentityLedger()
        assertEquals(SubGhzRecurrenceKind.NONE, feed(ledger, strong, 0L).kind)
        // Frames of the same encounter do not add up
        assertEquals(SubGhzRecurrenceKind.NONE, feed(ledger, strong, 5 * minute).kind)
        assertEquals(SubGhzRecurrenceKind.NONE, feed(ledger, strong, 2 * hour).kind)
        val third = feed(ledger, strong, 4 * hour)
        assertEquals(SubGhzRecurrenceKind.AMBIENT, third.kind)
        assertEquals(1, third.places)
        assertEquals(3, third.episodes)
        assertTrue(third.reasons.single().startsWith("Ambient: received on 3 separate occasions"))
    }

    @Test
    fun `two days at one place is ambient, and a second place ends it`() {
        val ledger = SubGhzIdentityLedger()
        feed(ledger, strong, 0L)
        assertEquals(SubGhzRecurrenceKind.AMBIENT, feed(ledger, strong, 26 * hour).kind)
        // Heard somewhere else: no longer equipment of one place
        val elsewhere = feed(ledger, strong, 28 * hour, lat = place(1))
        assertEquals(SubGhzRecurrenceKind.NONE, elsewhere.kind)
        assertEquals(2, elsewhere.places)
    }

    @Test
    fun `without a position nothing is called ambient`() {
        val ledger = SubGhzIdentityLedger()
        var last = feed(ledger, strong, 0L, lat = null)
        for (i in 1..5) last = feed(ledger, strong, i * 2 * hour, lat = null)
        assertEquals(SubGhzRecurrenceKind.NONE, last.kind)
        assertEquals(0, last.places)
    }

    @Test
    fun `ambient lowers a plain decoded row to INFO with its reason, and nothing else`() {
        val ambient = SubGhzRecurrence(SubGhzRecurrenceKind.AMBIENT, 1, 3, 1, 9, ThreatLevel.INFO, 0, emptyList())
        val signal = sighting(strong, 1L)
        val lowered = SubGhzRecurrenceRule.asAmbient(signal, ambient)
        assertEquals(ThreatLevel.INFO, lowered.threatLevel)
        assertTrue(lowered.threatScore <= 29)
        assertTrue(lowered.matchedPatterns!!.contains("Decoded as Princeton"))
        assertTrue(lowered.matchedPatterns!!.contains("Ambient: received on 3 separate occasions"))
        assertEquals(signal.macAddress, lowered.macAddress)
        // Applying it again changes nothing (the level is no longer LOW)
        assertSame(lowered, SubGhzRecurrenceRule.asAmbient(lowered, ambient))

        // A repeated code keeps its level, and so does anything when the kind is not ambient
        val replay = sighting(other, 1L, protocolId = SubGhzProtocols.KEELOQ, name = "KeeLoq", type = SubGhzSignalType.REPLAY)
        assertEquals(ThreatLevel.MEDIUM, replay.threatLevel)
        assertSame(replay, SubGhzRecurrenceRule.asAmbient(replay, ambient))
        assertSame(signal, SubGhzRecurrenceRule.asAmbient(signal, ambient.copy(kind = SubGhzRecurrenceKind.NONE)))
        assertSame(signal, SubGhzRecurrenceRule.asAmbient(signal, ambient.copy(kind = SubGhzRecurrenceKind.FOLLOWING)))

        // A row raised back to LOW gets one ambient note, not two
        val again = SubGhzRecurrenceRule.asAmbient(lowered.copy(threatLevel = ThreatLevel.LOW), ambient.copy(episodes = 4))
        assertEquals(1, Regex("Ambient: ").findAll(again.matchedPatterns!!).count())
        assertTrue(again.matchedPatterns!!.contains("4 separate occasions"))
    }

    // ---- Following ----

    @Test
    fun `the same transmitter at three places is following, held at medium`() {
        val ledger = SubGhzIdentityLedger()
        assertEquals(SubGhzRecurrenceKind.NONE, feed(ledger, strong, 0L, lat = place(0)).kind)
        assertEquals(SubGhzRecurrenceKind.NONE, feed(ledger, strong, 20 * minute, lat = place(1)).kind)
        val third = feed(ledger, strong, 40 * minute, lat = place(2))
        assertEquals(SubGhzRecurrenceKind.FOLLOWING, third.kind)
        assertEquals(3, third.places)
        assertEquals(ThreatLevel.MEDIUM, third.followingLevel)
        assertTrue(third.followingScore in 50..69)
        assertTrue(third.reasons.any { it.contains("3 places") })
        assertTrue(third.reasons.last().contains("you carry yourself"))

        // More evidence never takes it above MEDIUM: own and foreign transmitters look alike
        var last = third
        for (i in 3..8) last = feed(ledger, strong, i * 2 * hour, lat = place(i))
        assertEquals(SubGhzRecurrenceKind.FOLLOWING, last.kind)
        assertEquals(ThreatLevel.MEDIUM, last.followingLevel)
        assertTrue(last.followingScore in 50..69)
    }

    @Test
    fun `places passed within minutes or close together are one place`() {
        val ledger = SubGhzIdentityLedger()
        feed(ledger, strong, 0L, lat = place(0))
        // A new place only counts five minutes after the last new one
        feed(ledger, strong, 1 * minute, lat = place(1))
        feed(ledger, strong, 2 * minute, lat = place(2))
        // 200 m away is the same place
        val near = feed(ledger, strong, 30 * minute, lat = 52.0 + 0.002)
        assertEquals(1, near.places)
        assertEquals(SubGhzRecurrenceKind.NONE, near.kind)
    }

    @Test
    fun `a weak identity is never following`() {
        val ledger = SubGhzIdentityLedger()
        var last = feed(ledger, weak, 0L, lat = place(0))
        for (i in 1..5) last = feed(ledger, weak, i * hour, lat = place(i))
        assertTrue(last.places >= 3)
        assertEquals(SubGhzRecurrenceKind.NONE, last.kind)
    }

    @Test
    fun `transmitters are counted apart`() {
        val ledger = SubGhzIdentityLedger()
        feed(ledger, strong, 0L, lat = place(0))
        feed(ledger, other, 20 * minute, lat = place(1))
        assertEquals(SubGhzRecurrenceKind.NONE, feed(ledger, strong, 40 * minute, lat = place(2)).kind)
        assertEquals(2, ledger.size())
    }

    @Test
    fun `the following detection is its own row under its own toggle`() {
        val ledger = SubGhzIdentityLedger()
        feed(ledger, strong, 0L, lat = place(0))
        feed(ledger, strong, 20 * minute, lat = place(1))
        val source = sighting(strong, 40 * minute, latitude = place(2), longitude = 13.0)
        val (identity, s) = SubGhzRecurrenceRule.sightingOf(source)!!
        val recurrence = ledger.record(s, identity.isWeak)
        val d = SubGhzRecurrenceRule.followingDetection(source, identity, recurrence)

        assertEquals(DetectionProtocol.RF, d.protocol)
        assertEquals(DetectionMethod.RF_SUBGHZ_FOLLOWING, d.detectionMethod)
        assertEquals(DetectionSource.FLIPPER_SUBGHZ, d.detectionSource)
        assertEquals("1122334455667788_subghz_follow", d.macAddress)
        assertNotEquals(source.macAddress, d.macAddress)
        assertEquals(ThreatLevel.MEDIUM, d.threatLevel)
        assertEquals("Princeton transmitter at 3 of your places", d.deviceName)
        assertEquals(place(2), d.latitude!!, 0.0)
        assertTrue(d.rawData!!.contains("places:3"))
        assertEquals(strong, SubGhzIdentityFields.identityOf(d.rawData))
        // Not fed back into the ledger as a sighting
        assertNull(SubGhzRecurrenceRule.sightingOf(d))

        assertEquals(RfPattern.SUBGHZ_FOLLOWING, DetectionSettingsGate.patternFor(d))
        val all = DetectionSettings().copy(enabledRfPatterns = RfPattern.values().toSet())
        assertTrue(DetectionSettingsGate.allows(d, all, null))
        assertFalse(
            DetectionSettingsGate.allows(d, all.copy(enabledRfPatterns = all.enabledRfPatterns - RfPattern.SUBGHZ_FOLLOWING), null)
        )
        // Independent of the decoded-signal toggle
        assertTrue(
            DetectionSettingsGate.allows(d, all.copy(enabledRfPatterns = all.enabledRfPatterns - RfPattern.SUBGHZ_SIGNAL), null)
        )
        assertTrue(RfPattern.SUBGHZ_FOLLOWING.defaultEnabled)
        assertTrue(RfPattern.SUBGHZ_FOLLOWING in ProtectionPreset.BALANCED.getEnabledRfPatterns())
        assertTrue(RfPattern.SUBGHZ_FOLLOWING in ProtectionPreset.PARANOID.getEnabledRfPatterns())
        assertFalse(RfPattern.SUBGHZ_FOLLOWING in ProtectionPreset.ESSENTIAL.getEnabledRfPatterns())
    }

    // ---- Wiping and limits ----

    @Test
    fun `clearing and retention forget the places`() {
        val ledger = SubGhzIdentityLedger()
        feed(ledger, strong, 0L, lat = place(0))
        feed(ledger, strong, 20 * minute, lat = place(1))
        feed(ledger, other, 3 * hour, lat = place(0))
        ledger.pruneOlderThan(1 * hour)
        assertEquals(1, ledger.size())
        // The pruned transmitter starts from nothing
        assertEquals(1, feed(ledger, strong, 4 * hour, lat = place(2)).places)

        ledger.clear()
        assertEquals(0, ledger.size())
        assertEquals(1, feed(ledger, other, 5 * hour, lat = place(3)).places)
    }

    @Test
    fun `the ledger is bounded and drops the transmitter not heard for longest`() {
        val ledger = SubGhzIdentityLedger(maxIdentities = 3)
        val ids = (1L..4L).map { SubGhzIdentity(it * 0x1000_0000_0000L, SubGhzIdentity.FLAG_PRESENT or SubGhzIdentity.FLAG_SERIAL) }
        feed(ledger, ids[0], 0L)
        feed(ledger, ids[1], 1 * minute)
        feed(ledger, ids[2], 2 * minute)
        feed(ledger, ids[0], 3 * minute) // heard again: ids[1] is now the oldest
        feed(ledger, ids[3], 4 * minute)
        assertEquals(3, ledger.size())
        assertEquals(1, feed(ledger, ids[1], 5 * minute).sightings) // was dropped
        assertEquals(3, feed(ledger, ids[0], 6 * minute).sightings) // was kept
    }

    // ---- Wire: identity tail of the scan result (flock_protocol.h) ----

    private fun scanResult(tail: ByteArray): ByteArray {
        val payload = ByteBuffer.allocate(13 + 29 + tail.size).order(ByteOrder.LITTLE_ENDIAN)
        payload.putInt(120).putInt(433_920_000).putInt(433_920_000).put(1)
        payload.putInt(433_920_000).put((-70).toByte()).put(5).putShort(0).putInt(0).put(2)
        payload.put("Princeton".toByteArray().copyOf(16))
        payload.put(tail)
        val header = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        header.put(FlipperProtocol.VERSION.toByte())
        header.put(FlipperProtocol.MSG_SUBGHZ_SCAN_RESULT.toByte())
        header.putShort(payload.capacity().toShort())
        return header.array() + payload.array()
    }

    private fun identityTail(version: Int, flags: Int, hash: Long): ByteArray =
        ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN).put(version.toByte()).put(flags.toByte()).putLong(hash).array()

    private fun parse(bytes: ByteArray) =
        (FlipperProtocol.parseMessage(bytes) as FlipperMessage.SubGhzScanResult).result.detections.single()

    @Test
    fun `identity tail is read after the type tail`() {
        val d = parse(scanResult(byteArrayOf(1) + identityTail(1, 0x23, 0x1122334455667788L)))
        assertEquals(SubGhzSignalType.REMOTE, d.signalType)
        assertEquals(SubGhzIdentity(0x1122334455667788L, 0x23), d.identity)
        assertTrue(d.identity!!.isRollingCode)
        assertFalse(d.identity!!.isWeak)
        assertEquals("1122334455667788", d.identity!!.hex)
    }

    @Test
    fun `no tail, an unknown version or an empty identity is no identity`() {
        assertNull(parse(scanResult(byteArrayOf(1))).identity)                                  // firmware before the tail
        assertNull(parse(scanResult(ByteArray(0))).identity)                                    // firmware before both tails
        assertNull(parse(scanResult(byteArrayOf(1) + identityTail(2, 0x03, 5L))).identity)      // newer layout
        assertNull(parse(scanResult(byteArrayOf(1) + identityTail(1, 0x02, 5L))).identity)      // present bit clear
        assertNull(parse(scanResult(byteArrayOf(1) + identityTail(1, 0x03, 0L))).identity)      // no hash
        assertNull(parse(scanResult(byteArrayOf(1) + identityTail(1, 0x03, 5L).copyOf(6))).identity) // cut short
        // The record itself is read either way
        assertEquals("Princeton", parse(scanResult(byteArrayOf(1) + identityTail(2, 0x03, 5L))).protocolName)
    }

    @Test
    fun `negative hashes survive the trip through the raw data`() {
        val d = sighting(other, 1L)
        assertEquals(16, other.hex.length)
        assertEquals(other, SubGhzIdentityFields.identityOf(d.rawData))
    }
}
