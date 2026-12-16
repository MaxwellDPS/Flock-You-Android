package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.scanner.flipper.SubGhzProbeType
import com.flockyou.scanner.probes.passive.PassiveProbeAnalyzer
import com.flockyou.scanner.probes.passive.PassiveProbeHit
import com.flockyou.scanner.probes.passive.analyzers.AnalyzerTestMessages.activity
import com.flockyou.scanner.probes.passive.analyzers.AnalyzerTestMessages.decoded
import com.flockyou.scanner.probes.passive.analyzers.AnalyzerTestMessages.scanResult
import com.flockyou.scanner.probes.passive.analyzers.AnalyzerTestMessages.unrelated
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** p25_roar and mic_check: a carrier that stays up on a channel. */
class CarrierAnalyzersTest {

    private val p25Channel = 854_200_000L
    private val micChannel = 915_000_000L

    /** Feeds one window per second and returns the hits of each window. */
    private fun feed(
        analyzer: PassiveProbeAnalyzer,
        type: Int,
        frequency: Long,
        duties: List<Int>,
        startMs: Long = 0,
        stepMs: Long = 1_000
    ): List<List<PassiveProbeHit>> = duties.mapIndexed { index, duty ->
        analyzer.onMessage(
            activity(type, frequency, duty = duty, bursts = 1, rssiAvg = -61, rssiPeak = -57),
            startMs + index * stepMs
        )
    }

    private fun p25(analyzer: P25RoarAnalyzer, duties: List<Int>, startMs: Long = 0, frequency: Long = p25Channel) =
        feed(analyzer, SubGhzProbeType.P25, frequency, duties, startMs)

    // ---------------------------------------------------------------- p25_roar

    @Test
    fun `p25 reports a channel once after three high-duty windows in a row`() {
        val analyzer = P25RoarAnalyzer()
        val hits = p25(analyzer, listOf(97, 97, 97, 97, 97, 97))
        assertEquals(listOf(0, 0, 1, 0, 0, 0), hits.map { it.size })
        val hit = hits[2].single()
        assertEquals("p25_roar", hit.probeId)
        assertEquals("Continuous carrier around 854.2 MHz", hit.title)
        assertEquals("854.2 MHz", hit.identifier)
        assertEquals(p25Channel, hit.frequencyHz)
        assertEquals(-61, hit.rssi)
        assertEquals(2_000L, hit.timestampMs)
        assertTrue(
            hit.detail,
            hit.detail.startsWith("duty 97 % in the last 500 ms window, 3 windows in a row, RSSI avg -61 dBm, peak -57 dBm.")
        )
    }

    @Test
    fun `p25 wording states the measurement and never claims a detection`() {
        val analyzer = P25RoarAnalyzer()
        val (first, update) = p25(analyzer, List(63) { 100 }).flatten()
        assertEquals("Carrier still around 854.2 MHz", update.title)
        for (hit in listOf(first, update)) {
            assertFalse(hit.title, hit.title.contains("P25"))
            assertFalse(hit.title, hit.title.contains("detected", ignoreCase = true))
            assertFalse(hit.detail, hit.detail.contains("detected", ignoreCase = true))
        }
        assertTrue(first.detail, first.detail.contains("consistent with a trunked radio control channel"))
        assertTrue(first.detail, first.detail.contains("not decoded"))
    }

    @Test
    fun `p25 duty threshold edge and a broken run`() {
        val edge = P25RoarAnalyzer.ONSET_DUTY_PERCENT
        assertEquals(1, p25(P25RoarAnalyzer(), listOf(edge, edge, edge)).flatten().size)
        assertTrue(p25(P25RoarAnalyzer(), listOf(edge - 1, edge - 1, edge - 1, edge - 1)).flatten().isEmpty())
        // a low window before the onset starts the count again
        val broken = p25(P25RoarAnalyzer(), listOf(97, 97, 50, 97, 97, 97))
        assertEquals(listOf(0, 0, 0, 0, 0, 1), broken.map { it.size })
        assertTrue(broken[5].single().detail.contains("3 windows in a row"))
    }

    @Test
    fun `p25 steady carrier is updated once per interval and does not flood`() {
        val analyzer = P25RoarAnalyzer()
        // ten minutes, one window per second
        val hits = p25(analyzer, List(600) { 98 }).flatten()
        assertEquals(10, hits.size)
        assertEquals("Continuous carrier around 854.2 MHz", hits[0].title)
        assertTrue(hits.drop(1).all { it.title == "Carrier still around 854.2 MHz" })
        assertEquals(2_000L + P25RoarAnalyzer.UPDATE_INTERVAL_MS, hits[1].timestampMs)
        assertTrue(hits[1].detail, hits[1].detail.contains("Still up after 1 min 02 s"))
        assertTrue(hits[1].detail, hits[1].detail.contains("63 windows in a row"))
    }

    @Test
    fun `p25 hysteresis keeps the carrier through one fade and through the band between the levels`() {
        val analyzer = P25RoarAnalyzer()
        val release = P25RoarAnalyzer.RELEASE_DUTY_PERCENT
        // onset, then: between the levels, one deep fade, high again
        val hits = p25(analyzer, listOf(97, 97, 97, release, 80, 10, 97, release - 1, 97))
        assertEquals(1, hits.flatten().size)
        // still the same run: the next update is an update, not a new first report
        val later = p25(analyzer, List(60) { 97 }, startMs = 9_000).flatten().single()
        assertEquals(2_000L + P25RoarAnalyzer.UPDATE_INTERVAL_MS, later.timestampMs)
        assertEquals("Carrier still around 854.2 MHz", later.title)
    }

    @Test
    fun `p25 carrier ends after two low windows and a return is rate limited`() {
        val analyzer = P25RoarAnalyzer()
        assertEquals(1, p25(analyzer, listOf(97, 97, 97)).flatten().size)
        // gone, back, gone, back ... within the interval: no further hit
        val flapping = p25(analyzer, listOf(10, 10, 97, 97, 97, 97, 10, 10, 97, 97, 97, 97), startMs = 3_000)
        assertTrue(flapping.flatten().isEmpty())
        // gone again, then back after the interval: reported as a new appearance
        p25(analyzer, listOf(10, 10), startMs = 15_000)
        val back = p25(analyzer, listOf(97, 97, 97), startMs = 100_000)
        assertEquals(listOf(0, 0, 1), back.map { it.size })
        assertEquals("Continuous carrier around 854.2 MHz", back[2].single().title)
        assertTrue(back[2].single().detail.contains("3 windows in a row"))
    }

    @Test
    fun `p25 windows far apart are not in a row`() {
        val analyzer = P25RoarAnalyzer()
        val gap = P25RoarAnalyzer.STALE_GAP_MS + 1
        val hits = feed(analyzer, SubGhzProbeType.P25, p25Channel, listOf(97, 97, 97, 97), stepMs = gap)
        assertTrue(hits.flatten().isEmpty())
        // exactly at the limit they still are
        val close = feed(P25RoarAnalyzer(), SubGhzProbeType.P25, p25Channel, listOf(97, 97, 97), stepMs = gap - 1)
        assertEquals(1, close.flatten().size)
    }

    @Test
    fun `p25 channels are independent`() {
        val analyzer = P25RoarAnalyzer()
        val other = 857_000_000L
        val hits = ArrayList<PassiveProbeHit>()
        for (i in 0 until 3) {
            hits += analyzer.onMessage(activity(SubGhzProbeType.P25, p25Channel, duty = 99), i * 1_000L)
            hits += analyzer.onMessage(activity(SubGhzProbeType.P25, other, duty = if (i == 1) 20 else 99), i * 1_000L + 500)
        }
        assertEquals(listOf(p25Channel), hits.map { it.frequencyHz })
    }

    @Test
    fun `p25 ignores other probe types empty windows and unrelated messages and forgets on reset`() {
        val analyzer = P25RoarAnalyzer()
        for (type in listOf(SubGhzProbeType.MIC_CHECK, SubGhzProbeType.LORAWAN, SubGhzProbeType.TPMS)) {
            assertTrue(feed(analyzer, type, p25Channel, listOf(100, 100, 100, 100)).flatten().isEmpty())
        }
        repeat(4) {
            assertTrue(
                analyzer.onMessage(activity(SubGhzProbeType.P25, p25Channel, duty = 100, windowMs = 0), it * 1_000L).isEmpty()
            )
            assertTrue(analyzer.onMessage(activity(SubGhzProbeType.P25, 0, duty = 100), it * 1_000L).isEmpty())
        }
        assertTrue(analyzer.onMessage(decoded("POCSAG\nRIC:1"), 0).isEmpty())
        assertTrue(analyzer.onMessage(scanResult("Princeton"), 0).isEmpty())
        unrelated.forEach { assertTrue(analyzer.onMessage(it, 0).isEmpty()) }

        p25(analyzer, listOf(97, 97))
        analyzer.reset()
        // the two windows before the reset do not count
        assertEquals(listOf(0, 0, 1), p25(analyzer, listOf(97, 97, 97), startMs = 2_000).map { it.size })
    }

    // ---------------------------------------------------------------- mic_check

    private fun mic(analyzer: MicCheckAnalyzer, duties: List<Int>, startMs: Long = 0) =
        feed(analyzer, SubGhzProbeType.MIC_CHECK, micChannel, duties, startMs)

    @Test
    fun `mic check reports a carrier after five windows at 95 percent`() {
        val edge = MicCheckAnalyzer.ONSET_DUTY_PERCENT
        val hits = mic(MicCheckAnalyzer(), List(8) { edge })
        assertEquals(listOf(0, 0, 0, 0, 1, 0, 0, 0), hits.map { it.size })
        val hit = hits[4].single()
        assertEquals("mic_check", hit.probeId)
        assertEquals("Continuous carrier around 915.0 MHz", hit.title)
        assertEquals(micChannel, hit.frequencyHz)
        assertTrue(hit.detail, hit.detail.startsWith("duty 95 % in the last 500 ms window, 5 windows in a row"))
        assertTrue(hit.detail, hit.detail.contains("consistent with an analogue wireless microphone"))
        assertTrue(hit.detail, hit.detail.contains("no audio was demodulated"))
        assertFalse(hit.title, hit.title.contains("microphone", ignoreCase = true))

        // one point under the level never qualifies; four windows are not enough
        assertTrue(mic(MicCheckAnalyzer(), List(20) { edge - 1 }).flatten().isEmpty())
        assertTrue(mic(MicCheckAnalyzer(), listOf(99, 99, 99, 99, 40, 99, 99, 99, 99)).flatten().isEmpty())
    }

    @Test
    fun `mic check steady carrier is rate limited and survives one fade`() {
        val analyzer = MicCheckAnalyzer()
        val duties = List(300) { if (it == 100) 0 else 100 }
        val hits = mic(analyzer, duties).flatten()
        // first at 4 s, then every 60 s: 64, 124, 184, 244
        assertEquals(listOf(4_000L, 64_000L, 124_000L, 184_000L, 244_000L), hits.map { it.timestampMs })
        assertEquals(1, hits.count { it.title.startsWith("Continuous carrier") })
        assertTrue(hits.last().detail, hits.last().detail.contains("Still up after 4 min 04 s"))
    }

    @Test
    fun `mic check ignores p25 windows and unrelated messages and forgets on reset`() {
        val analyzer = MicCheckAnalyzer()
        assertTrue(feed(analyzer, SubGhzProbeType.P25, micChannel, List(10) { 100 }).flatten().isEmpty())
        assertTrue(analyzer.onMessage(decoded("X\nSn:1"), 0).isEmpty())
        unrelated.forEach { assertTrue(analyzer.onMessage(it, 0).isEmpty()) }
        mic(analyzer, List(4) { 100 })
        analyzer.reset()
        assertEquals(listOf(0, 0, 0, 0, 1), mic(analyzer, List(5) { 100 }, startMs = 4_000).map { it.size })
    }

    @Test
    fun `thresholds can be set in code`() {
        val analyzer = P25RoarAnalyzer(onsetDutyPercent = 50, onsetWindows = 1, releaseDutyPercent = 40, updateIntervalMs = 5_000)
        val hits = p25(analyzer, List(11) { 60 })
        assertEquals(listOf(0L, 5_000L, 10_000L), hits.flatten().map { it.timestampMs })
    }
}
