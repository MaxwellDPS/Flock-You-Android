package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.scanner.flipper.SubGhzProbeType
import com.flockyou.scanner.probes.passive.PassiveProbeHit
import com.flockyou.scanner.probes.passive.analyzers.AnalyzerTestMessages.activity
import com.flockyou.scanner.probes.passive.analyzers.AnalyzerTestMessages.decoded
import com.flockyou.scanner.probes.passive.analyzers.AnalyzerTestMessages.scanResult
import com.flockyou.scanner.probes.passive.analyzers.AnalyzerTestMessages.unrelated
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** lorawan_map, esl_audit and crane_operator: bursts per channel. */
class BurstAnalyzersTest {

    // ---------------------------------------------------------------- lorawan_map

    private val uplink = 902_300_000L

    private fun lora(bursts: Int = 1, peak: Int = -90, duty: Int = 8, frequency: Long = uplink, type: Int = SubGhzProbeType.LORAWAN) =
        activity(type, frequency, duty = duty, bursts = bursts, rssiPeak = peak, burstMeanMs = 60)

    @Test
    fun `lorawan first burst on a channel is a hit with signal strength only`() {
        val hit = LorawanMapAnalyzer().onMessage(lora(), 7_000).single()
        assertEquals("lorawan_map", hit.probeId)
        assertEquals("Burst at 902.3 MHz", hit.title)
        assertEquals("902.3 MHz", hit.identifier)
        assertEquals(uplink, hit.frequencyHz)
        assertEquals(-90, hit.rssi)
        assertTrue(hit.detail, hit.detail.startsWith("1 burst in a 500 ms window, mean length 60 ms in the last window, peak RSSI -90 dBm"))
        assertTrue(hit.detail, hit.detail.contains("consistent with a LoRaWAN uplink or any other device"))
        assertFalse(hit.detail, hit.detail.contains("SNR"))
        assertFalse(hit.detail, hit.detail.contains("gateway", ignoreCase = true))
        assertFalse(hit.detail, hit.detail.contains("detected", ignoreCase = true))
    }

    @Test
    fun `lorawan bursts are summarised once per interval per channel`() {
        val analyzer = LorawanMapAnalyzer()
        val hits = ArrayList<PassiveProbeHit>()
        // one window with two bursts every 5 s for five minutes, same strength
        for (i in 0 until 60) hits += analyzer.onMessage(lora(bursts = 2), i * 5_000L)
        assertEquals(listOf(0L, 60_000L, 120_000L, 180_000L, 240_000L), hits.map { it.timestampMs })
        assertEquals("Bursts at 902.3 MHz", hits[1].title)
        assertTrue(hits[1].detail, hits[1].detail.startsWith("24 bursts in the last 1 min 00 s"))
        assertTrue(hits[1].detail, hits[1].detail.contains("26 in total on this channel this session"))
        // another channel is not held back by the first
        assertEquals(1, analyzer.onMessage(lora(frequency = 902_500_000L), 1).size)
    }

    @Test
    fun `lorawan a clearly stronger burst is reported early but not more often than every ten seconds`() {
        val analyzer = LorawanMapAnalyzer()
        val step = LorawanMapAnalyzer.RSSI_STEP_DB
        val wait = LorawanMapAnalyzer.STRONGER_INTERVAL_MS
        assertEquals(1, analyzer.onMessage(lora(peak = -90), 0).size)
        // stronger, but too soon
        assertTrue(analyzer.onMessage(lora(peak = -70), wait - 1).isEmpty())
        // one dB short of the step
        val short = LorawanMapAnalyzer()
        short.onMessage(lora(peak = -90), 0)
        assertTrue(short.onMessage(lora(peak = -90 + step - 1), wait).isEmpty())
        // the earlier strong burst is remembered: the next window after the wait reports it
        val hit = analyzer.onMessage(lora(peak = -95), wait).single()
        assertEquals("Stronger burst at 902.3 MHz", hit.title)
        assertEquals(-70, hit.rssi)
        assertTrue(hit.detail, hit.detail.contains("20 dB above the strongest reported here before"))
        // from now on -70 is the reference
        assertTrue(analyzer.onMessage(lora(peak = -70 + step - 1), 2 * wait).isEmpty())
        assertEquals(1, analyzer.onMessage(lora(peak = -70 + step), 3 * wait).size)
    }

    @Test
    fun `lorawan ignores windows without bursts continuous carriers other probes and unrelated messages`() {
        val analyzer = LorawanMapAnalyzer()
        assertTrue(analyzer.onMessage(lora(bursts = 0), 0).isEmpty())
        assertTrue(analyzer.onMessage(lora(duty = LorawanMapAnalyzer.CONTINUOUS_DUTY_PERCENT), 0).isEmpty())
        assertTrue(analyzer.onMessage(lora(type = SubGhzProbeType.ESL), 0).isEmpty())
        assertTrue(analyzer.onMessage(lora(type = SubGhzProbeType.CRANE), 0).isEmpty())
        assertTrue(analyzer.onMessage(activity(SubGhzProbeType.LORAWAN, uplink, bursts = 1, windowMs = 0), 0).isEmpty())
        assertTrue(analyzer.onMessage(decoded("X\nSn:1"), 0).isEmpty())
        assertTrue(analyzer.onMessage(scanResult("X"), 0).isEmpty())
        unrelated.forEach { assertTrue(analyzer.onMessage(it, 0).isEmpty()) }
        // none of the above made the channel known
        assertEquals("Burst at 902.3 MHz", analyzer.onMessage(lora(duty = LorawanMapAnalyzer.CONTINUOUS_DUTY_PERCENT - 1), 1).single().title)
        analyzer.reset()
        assertEquals("Burst at 902.3 MHz", analyzer.onMessage(lora(), 2).single().title)
    }

    // ---------------------------------------------------------------- esl_audit

    private val eslChannel = 868_300_000L

    private fun esl(bursts: Int = 1, peak: Int = -77, duty: Int = 4, frequency: Long = eslChannel, type: Int = SubGhzProbeType.ESL) =
        activity(type, frequency, duty = duty, bursts = bursts, rssiPeak = peak, burstMeanMs = 12)

    @Test
    fun `esl logs the time of a burst`() {
        val hit = EslAuditAnalyzer().onMessage(esl(bursts = 3), 1_700_000_000_000L).single()
        assertEquals("esl_audit", hit.probeId)
        assertEquals(1_700_000_000_000L, hit.timestampMs)
        assertEquals("3 bursts in a 500 ms window at 868.3 MHz", hit.title)
        assertEquals(eslChannel, hit.frequencyHz)
        assertEquals(-77, hit.rssi)
        assertTrue(hit.detail, hit.detail.startsWith("Mean length 12 ms in the last window, peak RSSI -77 dBm."))
        assertTrue(hit.detail, hit.detail.contains("may or may not be a shelf-label update"))
        assertFalse(hit.detail, hit.detail.contains("price"))
    }

    @Test
    fun `esl busy channel gets one entry per interval that adds up the bursts in between`() {
        val analyzer = EslAuditAnalyzer()
        val interval = EslAuditAnalyzer.LOG_INTERVAL_MS
        assertEquals(1, analyzer.onMessage(esl(), 0).size)
        assertTrue(analyzer.onMessage(esl(bursts = 2, peak = -50), 5_000).isEmpty())
        assertTrue(analyzer.onMessage(esl(bursts = 0), 6_000).isEmpty())
        assertTrue(analyzer.onMessage(esl(bursts = 1), interval - 1).isEmpty())
        val entry = analyzer.onMessage(esl(bursts = 4, peak = -80), interval).single()
        assertEquals("7 bursts over 10 s at 868.3 MHz", entry.title)
        assertEquals(-50, entry.rssi)
        // the count starts again after an entry
        val next = analyzer.onMessage(esl(bursts = 1), 2 * interval).single()
        assertEquals("1 burst in a 500 ms window at 868.3 MHz", next.title)
        assertEquals(-77, next.rssi)

        // a window per second for ten minutes: 40 entries, not 600
        val busy = EslAuditAnalyzer()
        val hits = (0 until 600).flatMap { busy.onMessage(esl(), it * 1_000L) }
        assertEquals(40, hits.size)
        // channels are independent
        assertEquals(1, busy.onMessage(esl(frequency = 433_920_000L), 600_000).size)
    }

    @Test
    fun `esl ignores continuous carriers other probes and unrelated messages and forgets on reset`() {
        val analyzer = EslAuditAnalyzer()
        assertTrue(analyzer.onMessage(esl(duty = EslAuditAnalyzer.CONTINUOUS_DUTY_PERCENT), 0).isEmpty())
        assertTrue(analyzer.onMessage(esl(type = SubGhzProbeType.LORAWAN), 0).isEmpty())
        assertTrue(analyzer.onMessage(esl(type = SubGhzProbeType.CRANE), 0).isEmpty())
        assertTrue(analyzer.onMessage(activity(SubGhzProbeType.ESL, 0, bursts = 1), 0).isEmpty())
        assertTrue(analyzer.onMessage(decoded("X\nSn:1"), 0).isEmpty())
        unrelated.forEach { assertTrue(analyzer.onMessage(it, 0).isEmpty()) }
        assertEquals(1, analyzer.onMessage(esl(), 0).size)
        assertTrue(analyzer.onMessage(esl(), 1).isEmpty())
        analyzer.reset()
        assertEquals(1, analyzer.onMessage(esl(), 2).size)
    }

    // ---------------------------------------------------------------- crane_operator

    private val craneChannel = 433_920_000L

    private fun crane(analyzer: CraneOperatorAnalyzer, periods: List<Int>, startMs: Long = 0, stepMs: Long = 1_000) =
        periods.mapIndexed { index, period ->
            analyzer.onMessage(
                activity(
                    SubGhzProbeType.CRANE, craneChannel, duty = 20, bursts = if (period > 0) 4 else 1,
                    periodMs = period, burstMeanMs = 25, rssiAvg = -68, rssiPeak = -59
                ),
                startMs + index * stepMs
            )
        }

    @Test
    fun `crane reports period and jitter after four windows with the same period`() {
        val hits = crane(CraneOperatorAnalyzer(), listOf(250, 256, 244, 250, 250))
        assertEquals(listOf(0, 0, 0, 1, 0), hits.map { it.size })
        val hit = hits[3].single()
        assertEquals("crane_operator", hit.probeId)
        assertEquals("Regular bursts at 433.92 MHz", hit.title)
        assertEquals(craneChannel, hit.frequencyHz)
        assertEquals(-68, hit.rssi)
        assertTrue(
            hit.detail,
            hit.detail.startsWith(
                "one burst every 250 ms, jitter ±6 ms over the last 4 windows (4 in a row), " +
                    "mean burst length 25 ms, RSSI avg -68 dBm, peak -59 dBm."
            )
        )
        assertTrue(hit.detail, hit.detail.contains("consistent with the keep-alive of an industrial remote control"))
        assertTrue(hit.detail, hit.detail.contains("not decoded"))
        assertFalse(hit.title, hit.title.contains("crane", ignoreCase = true))
        assertFalse(hit.detail, hit.detail.contains("detected", ignoreCase = true))
    }

    @Test
    fun `crane windows without a period are no heartbeat and three windows are not enough`() {
        assertTrue(crane(CraneOperatorAnalyzer(), List(20) { 0 }).flatten().isEmpty())
        assertTrue(crane(CraneOperatorAnalyzer(), listOf(250, 250, 250)).flatten().isEmpty())
    }

    @Test
    fun `crane tolerance edge and a changed period starts over`() {
        // 100 ms reference, 15 %: 115 agrees, 116 does not
        assertEquals(1, crane(CraneOperatorAnalyzer(), listOf(100, 100, 100, 115)).flatten().size)
        assertTrue(crane(CraneOperatorAnalyzer(), listOf(100, 100, 100, 116)).flatten().isEmpty())
        // the new period needs its own four windows
        val hits = crane(CraneOperatorAnalyzer(), listOf(100, 100, 100, 400, 400, 400, 400))
        assertEquals(listOf(0, 0, 0, 0, 0, 0, 1), hits.map { it.size })
        assertTrue(hits[6].single().detail.startsWith("one burst every 400 ms, jitter ±0 ms"))
    }

    @Test
    fun `crane one missed window is tolerated and two in a row end the heartbeat`() {
        val oneMiss = crane(CraneOperatorAnalyzer(), listOf(250, 250, 0, 250, 250))
        assertEquals(listOf(0, 0, 0, 0, 1), oneMiss.map { it.size })
        // two separate single misses are tolerated as well
        assertEquals(1, crane(CraneOperatorAnalyzer(), listOf(250, 0, 250, 0, 250, 250)).flatten().size)
        val twoMisses = crane(CraneOperatorAnalyzer(), listOf(250, 250, 250, 0, 0, 250, 250, 250))
        assertTrue(twoMisses.flatten().isEmpty())
    }

    @Test
    fun `crane persistent heartbeat is updated once per interval`() {
        val analyzer = CraneOperatorAnalyzer()
        val hits = crane(analyzer, List(290) { if (it % 2 == 0) 248 else 252 }).flatten()
        assertEquals(listOf(3_000L, 63_000L, 123_000L, 183_000L, 243_000L), hits.map { it.timestampMs })
        assertEquals("Regular bursts at 433.92 MHz", hits[0].title)
        assertTrue(hits.drop(1).all { it.title == "Bursts still regular at 433.92 MHz" })
        assertTrue(hits[1].detail, hits[1].detail.contains("jitter ±2 ms over the last 4 windows (64 in a row)"))
        assertTrue(hits[1].detail, hits[1].detail.contains("Still regular after 1 min 03 s"))

        // lost and found again within the interval: no extra hit
        val flapping = crane(analyzer, listOf(0, 0, 250, 250, 250, 250), startMs = 290_000)
        assertTrue(flapping.flatten().isEmpty())
        // once the interval has passed the new run is reported as new
        val back = crane(analyzer, List(8) { 250 }, startMs = 296_000).flatten().single()
        assertEquals(243_000L + CraneOperatorAnalyzer.UPDATE_INTERVAL_MS, back.timestampMs)
        assertEquals("Regular bursts at 433.92 MHz", back.title)
    }

    @Test
    fun `crane windows far apart are not in a row`() {
        val gap = CraneOperatorAnalyzer.STALE_GAP_MS + 1
        assertTrue(crane(CraneOperatorAnalyzer(), listOf(250, 250, 250, 250, 250), stepMs = gap).flatten().isEmpty())
        assertEquals(1, crane(CraneOperatorAnalyzer(), listOf(250, 250, 250, 250), stepMs = gap - 1).flatten().size)
    }

    @Test
    fun `crane ignores other probes and unrelated messages and forgets on reset`() {
        val analyzer = CraneOperatorAnalyzer()
        for (i in 0 until 6) {
            val other = activity(SubGhzProbeType.ESL, craneChannel, bursts = 4, periodMs = 250)
            assertTrue(analyzer.onMessage(other, i * 1_000L).isEmpty())
            assertTrue(
                analyzer.onMessage(activity(SubGhzProbeType.CRANE, craneChannel, bursts = 4, periodMs = 250, windowMs = 0), i * 1_000L).isEmpty()
            )
        }
        assertTrue(analyzer.onMessage(decoded("X\nSn:1"), 0).isEmpty())
        assertTrue(analyzer.onMessage(scanResult("X"), 0).isEmpty())
        unrelated.forEach { assertTrue(analyzer.onMessage(it, 0).isEmpty()) }

        crane(analyzer, listOf(250, 250, 250))
        analyzer.reset()
        assertEquals(listOf(0, 0, 0, 1), crane(analyzer, listOf(250, 250, 250, 250), startMs = 3_000).map { it.size })
        // channels are independent
        val elsewhere = activity(SubGhzProbeType.CRANE, 868_300_000L, bursts = 4, periodMs = 250)
        assertTrue(analyzer.onMessage(elsewhere, 7_000).isEmpty())
    }
}
