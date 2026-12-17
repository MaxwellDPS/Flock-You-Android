package com.flockyou.scanner.flipper

import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Jamming from the sub-GHz noise floor: the production rule ([SubGhzFloorJammingDetector]),
 * its detection ([SubGhzFloorJamming]) and the floor tail of the scan status message.
 */
class SubGhzFloorJammingTest {

    // The firmware's hop list (detection_scheduler.h): one visit per second
    private val hopList = listOf(
        315_000_000L, 433_920_000L, 868_350_000L, 915_000_000L, 300_000_000L,
        390_000_000L, 418_000_000L, 426_000_000L, 445_000_000L, 925_000_000L
    )

    private class Feed(val detector: SubGhzFloorJammingDetector, private val hopList: List<Long>) {
        var now = 1_000_000L
        val verdicts = mutableListOf<SubGhzFloorVerdict>()
        private var rotation = 0

        /** One rotation of the hop list; [floors] gives the floor of the listed frequencies. */
        fun rotate(quiet: Int = -98, decodesOn: Set<Long> = emptySet(), floors: Map<Long, Int> = emptyMap()) {
            val preset = rotation % 4
            for (frequency in hopList) {
                now += 1_000L
                val reading = SubGhzFloorReading(
                    frequency, floors[frequency] ?: quiet, samples = 19,
                    decodes = if (frequency in decodesOn) 2 else 0, preset = preset
                )
                detector.onReading(reading, now)?.let { verdicts += it }
            }
            rotation++
        }
    }

    private fun feed() = Feed(SubGhzFloorJammingDetector(), hopList)

    private fun raisedOn(vararg frequencies: Long, floor: Int = -60) = frequencies.associateWith { floor }

    @Test
    fun `quiet bands never report`() {
        val f = feed()
        repeat(60) { f.rotate(quiet = -98 + it % 3) }
        assertTrue(f.verdicts.isEmpty())
    }

    @Test
    fun `floor raised on several frequencies is suspected then confirmed`() {
        val f = feed()
        repeat(16) { f.rotate() } // every channel (frequency and preset) has a baseline
        val jammed = raisedOn(315_000_000L, 433_920_000L, 418_000_000L, 445_000_000L)
        repeat(12) { f.rotate(floors = jammed) }

        assertEquals(
            listOf(SubGhzFloorVerdict.Step.SUSPECTED, SubGhzFloorVerdict.Step.CONFIRMED),
            f.verdicts.map { it.step }
        )
        val confirmed = f.verdicts.last()
        assertEquals(jammed.keys.sorted(), confirmed.raised.map { it.frequency })
        assertTrue(confirmed.sustainedMs >= SubGhzFloorConfig().confirmAfterMs)
        assertTrue(confirmed.raised.all { it.baselineDbm != null && it.floorDbm - it.baselineDbm!! >= 10 })
        assertEquals(10, confirmed.observedFrequencies)
    }

    @Test
    fun `one strong transmitter on one frequency never reports`() {
        val f = feed()
        repeat(16) { f.rotate() }
        repeat(60) { f.rotate(floors = raisedOn(433_920_000L, floor = -35)) }
        assertTrue(f.verdicts.isEmpty())
    }

    @Test
    fun `two raised frequencies are not enough`() {
        val f = feed()
        repeat(16) { f.rotate() }
        repeat(30) { f.rotate(floors = raisedOn(433_920_000L, 868_350_000L)) }
        assertTrue(f.verdicts.isEmpty())
    }

    @Test
    fun `frequencies with decoded frames do not count as blocked`() {
        val f = feed()
        repeat(16) { f.rotate() }
        val busy = raisedOn(315_000_000L, 433_920_000L, 868_350_000L)
        repeat(30) { f.rotate(floors = busy, decodesOn = setOf(315_000_000L)) }
        assertTrue(f.verdicts.isEmpty())
    }

    @Test
    fun `a short burst of raised floors is not reported`() {
        val f = feed()
        repeat(16) { f.rotate() }
        val jammed = raisedOn(315_000_000L, 433_920_000L, 868_350_000L)
        f.rotate(floors = jammed) // raised for well under the 20 s it takes to suspect
        repeat(20) { f.rotate() }
        assertTrue(f.verdicts.isEmpty())
    }

    @Test
    fun `a run reports each step once and a new run reports again`() {
        val f = feed()
        repeat(16) { f.rotate() }
        val jammed = raisedOn(300_000_000L, 390_000_000L, 925_000_000L)
        repeat(30) { f.rotate(floors = jammed) }
        assertEquals(2, f.verdicts.size)
        repeat(10) { f.rotate() } // gone
        repeat(12) { f.rotate(floors = jammed) }
        assertEquals(4, f.verdicts.size)
    }

    @Test
    fun `without a baseline only a floor above the fixed level counts`() {
        // Started inside the interference: no quiet reading exists
        val strong = feed()
        repeat(12) { strong.rotate(floors = raisedOn(315_000_000L, 433_920_000L, 868_350_000L, floor = -55)) }
        assertEquals(SubGhzFloorVerdict.Step.CONFIRMED, strong.verdicts.last().step)
        assertTrue(strong.verdicts.first().raised.all { it.baselineDbm == null })

        // A merely noisy start (-80 dBm everywhere) is taken as the baseline instead
        val noisy = feed()
        repeat(30) { noisy.rotate(quiet = -80) }
        assertTrue(noisy.verdicts.isEmpty())
    }

    @Test
    fun `a raised floor that stays becomes the baseline`() {
        val f = feed()
        repeat(16) { f.rotate() }
        val raised = raisedOn(315_000_000L, 433_920_000L, 868_350_000L)
        repeat(400) { f.rotate(floors = raised) } // over an hour
        assertEquals(2, f.verdicts.size)
        // Still there, no longer raised against the baseline: a further rise is needed
        val before = f.verdicts.size
        repeat(30) { f.rotate(floors = raised) }
        assertEquals(before, f.verdicts.size)
    }

    @Test
    fun `visits cut short and a gap in the readings are not evidence`() {
        val detector = SubGhzFloorJammingDetector()
        var now = 5_000L
        // Too few samples: ignored entirely
        repeat(200) { i ->
            now += 1_000L
            assertNull(detector.onReading(SubGhzFloorReading(hopList[i % 10], -40, samples = 2, decodes = 0, preset = 0), now))
        }
        // A run interrupted by a long gap starts over
        val f = Feed(SubGhzFloorJammingDetector(), hopList)
        repeat(16) { f.rotate() }
        val jammed = raisedOn(315_000_000L, 433_920_000L, 868_350_000L)
        repeat(3) { f.rotate(floors = jammed) }
        assertEquals(listOf(SubGhzFloorVerdict.Step.SUSPECTED), f.verdicts.map { it.step })
        f.now += 10 * 60_000L
        repeat(3) { f.rotate(floors = jammed) }
        assertEquals(
            listOf(SubGhzFloorVerdict.Step.SUSPECTED, SubGhzFloorVerdict.Step.SUSPECTED),
            f.verdicts.map { it.step }
        )
    }

    @Test
    fun `the detection is a jammer row of its own and says what was measured`() {
        val verdict = SubGhzFloorVerdict(
            SubGhzFloorVerdict.Step.SUSPECTED,
            listOf(RaisedFloor(315_000_000L, -62, -97), RaisedFloor(433_920_000L, -58, -99), RaisedFloor(868_350_000L, -64, -98)),
            observedFrequencies = 10, sustainedMs = 21_000L
        )
        val d = SubGhzFloorJamming.toDetection(verdict, 42L)
        assertEquals(DetectionProtocol.RF, d.protocol)
        assertEquals(DetectionMethod.RF_JAMMER, d.detectionMethod)
        assertEquals(DeviceType.RF_JAMMER, d.deviceType)
        assertEquals(DetectionSource.FLIPPER_SUBGHZ, d.detectionSource)
        assertEquals(ThreatLevel.MEDIUM, d.threatLevel)
        assertEquals(SubGhzFloorJamming.ROW_KEY, d.macAddress)
        assertEquals(-58, d.rssi)
        assertTrue(d.matchedPatterns!!.contains("3 of 10"))
        assertTrue(d.matchedPatterns!!.contains("21 s"))
        assertTrue(d.rawData!!.contains("frequencies:315000000|433920000|868350000"))

        val confirmed = SubGhzFloorJamming.toDetection(verdict.copy(step = SubGhzFloorVerdict.Step.CONFIRMED), 42L)
        assertEquals(ThreatLevel.HIGH, confirmed.threatLevel)
        assertEquals(d.macAddress, confirmed.macAddress) // the same row is raised
    }

    // ---- Wire: floor tail of the scan status (flock_protocol.h) ----

    private fun status(tail: ByteArray?): ByteArray {
        val payload = 28 + (tail?.size ?: 0)
        val b = ByteBuffer.allocate(4 + payload).order(ByteOrder.LITTLE_ENDIAN)
        b.put(1).put(FlipperProtocol.MSG_SUBGHZ_SCAN_STATUS.toByte()).putShort(payload.toShort())
        b.putInt(77).putInt(433_920_000)
        b.put(1).put(1).put(10).put(1).put(0).put(0).put((-91).toByte()).put(0)
        b.putInt(12).putInt(3).putInt(1000)
        tail?.let { b.put(it) }
        return b.array()
    }

    private fun floorTail(version: Int = 1): ByteArray =
        ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN)
            .put(version.toByte()).putInt(315_000_000).put((-97).toByte()).put(19).put(2).put(3).array()

    private fun parse(bytes: ByteArray) =
        (FlipperProtocol.parseMessage(bytes) as FlipperMessage.SubGhzScanStatus).status

    @Test
    fun `floor tail is read after the status`() {
        val s = parse(status(floorTail()))
        assertEquals(433_920_000L, s.currentFrequency)
        assertEquals(-91, s.currentRssi)
        assertEquals(1000L, s.dwellTimeMs)
        assertEquals(SubGhzFloorReading(315_000_000L, -97, samples = 19, decodes = 2, preset = 3), s.floor)
    }

    @Test
    fun `status without the tail or with an unknown tail has no floor`() {
        assertNotNull(parse(status(null)))
        assertNull(parse(status(null)).floor)
        assertNull(parse(status(floorTail(version = 2))).floor)
        assertNull(parse(status(floorTail().copyOf(5))).floor)
        assertEquals(12L, parse(status(floorTail(version = 2))).hopCount)
    }
}
