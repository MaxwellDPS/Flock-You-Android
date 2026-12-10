package com.flockyou.capture

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.DetectionUpsertPolicy
import com.google.gson.JsonParser
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class CaptureReplayTest {

    private class RecordingSink : CaptureReplaySink {
        val seen = ArrayList<String>()
        val rates = ArrayList<Float>()
        var progress = ArrayList<Pair<Int, Int>>()
        var clock: () -> Long = { 0L }

        override suspend fun onBle(event: CaptureEvent.Ble, advertisingRate: Float) {
            seen.add("ble@${clock()}"); rates.add(advertisingRate)
        }
        override suspend fun onWifi(event: CaptureEvent.Wifi) { seen.add("wifi@${clock()}") }
        override suspend fun onCell(event: CaptureEvent.Cell) { seen.add("cell@${clock()}") }
        override suspend fun onLocation(event: CaptureEvent.Location) { seen.add("loc@${clock()}") }
        override suspend fun onProgress(done: Int, total: Int) { progress.add(done to total) }
    }

    private fun ble(t: Long, address: String = "AA:BB:CC:DD:EE:FF") = CaptureEvent.Ble(t, address, -60)

    private val session = listOf(
        CaptureEvent.Location(0, 1.0, 2.0),
        ble(1_000),
        CaptureEvent.Gnss(1_500, 10, 5),
        CaptureEvent.Wifi(3_000, emptyList()),
        CaptureEvent.Ultrasonic(3_500),
        CaptureEvent.Cell(5_000, signalDbm = -90, networkType = 13)
    )

    // ==================== Timing ====================

    @Test
    fun `real-time replay keeps the recorded intervals`() = runTest {
        val sink = RecordingSink().also { it.clock = { currentTime } }

        val result = CaptureReplayer.replay(session, sink, speed = 1f)

        assertEquals(listOf("loc@0", "ble@1000", "wifi@3000", "cell@5000"), sink.seen)
        assertEquals(CaptureReplayer.Result(replayed = 4, skipped = 2), result)
        assertEquals(5_000L, currentTime)
        assertEquals((1..6).map { it to 6 }, sink.progress)
    }

    @Test
    fun `accelerated replay divides the intervals`() = runTest {
        val sink = RecordingSink().also { it.clock = { currentTime } }

        CaptureReplayer.replay(session, sink, speed = 5f)

        assertEquals(listOf("loc@0", "ble@200", "wifi@600", "cell@1000"), sink.seen)
    }

    @Test
    fun `maximum speed does not wait at all`() = runTest {
        val sink = RecordingSink().also { it.clock = { currentTime } }

        CaptureReplayer.replay(session, sink, speed = CaptureReplayer.SPEED_MAX)

        assertEquals(0L, currentTime)
        assertEquals(4, sink.seen.size)
    }

    @Test
    fun `replay starts at the first event and long gaps are capped`() = runTest {
        val sink = RecordingSink().also { it.clock = { currentTime } }

        // First event one hour in (e.g. an imported capture with an offset), then a 10 minute gap
        CaptureReplayer.replay(listOf(ble(3_600_000), ble(4_200_000)), sink, speed = 1f)

        assertEquals(listOf("ble@0", "ble@${CaptureReplayer.MAX_WAIT_MS}"), sink.seen)
    }

    @Test
    fun `wait computation`() {
        assertEquals(1_000L, CaptureReplayer.waitMs(1_000, 1f))
        assertEquals(50L, CaptureReplayer.waitMs(1_000, 20f))
        assertEquals(0L, CaptureReplayer.waitMs(1_000, 0f))
        assertEquals(0L, CaptureReplayer.waitMs(1_000, -3f))
        assertEquals(0L, CaptureReplayer.waitMs(-5, 1f))
        assertEquals(CaptureReplayer.MAX_WAIT_MS, CaptureReplayer.waitMs(10_000_000, 1f))
        assertEquals(2_000L, CaptureReplayer.waitMs(1_000, 0.5f))
    }

    @Test
    fun `cancelling stops the replay between events`() = runTest {
        val sink = RecordingSink().also { it.clock = { currentTime } }
        val job = launch { CaptureReplayer.replay(session, sink, speed = 1f) }

        advanceTimeBy(1_500)
        job.cancelAndJoin()

        assertEquals(listOf("loc@0", "ble@1000"), sink.seen)
    }

    @Test
    fun `empty capture replays nothing`() = runTest {
        val sink = RecordingSink()
        assertEquals(CaptureReplayer.Result(0, 0), CaptureReplayer.replay(emptyList(), sink))
        assertTrue(sink.seen.isEmpty())
    }

    // ==================== Advertising rate ====================

    @Test
    fun `advertising rate comes from capture time not replay speed`() = runTest {
        // 30 packets per second from one device for 5 seconds, a slow device alongside
        val events = ArrayList<CaptureEvent>()
        for (i in 0 until 150) events.add(ble(i * 1000L / 30))
        val sinkFast = RecordingSink()
        val sinkSlow = RecordingSink()

        CaptureReplayer.replay(events, sinkFast, speed = CaptureReplayer.SPEED_MAX)
        CaptureReplayer.replay(events, sinkSlow, speed = 1f)

        assertEquals(sinkSlow.rates, sinkFast.rates)
        assertEquals(30f, sinkFast.rates.last(), 0.5f)
        assertEquals("a single packet has no rate", 0f, sinkFast.rates.first(), 0f)
    }

    @Test
    fun `rate tracker uses a five second window per address`() {
        val tracker = CaptureRateTracker()
        assertEquals(0f, tracker.track("A", 0), 0f)
        assertEquals(2 / 5f, tracker.track("A", 1_000), 1e-6f)
        assertEquals(3 / 5f, tracker.track("A", 2_000), 1e-6f)
        assertEquals("other address is independent", 0f, tracker.track("B", 2_000), 0f)
        // at t=6500 the packets at 0 and 1000 have left the window
        assertEquals(2 / 5f, tracker.track("A", 6_500), 1e-6f)
        // long silence: back to a single packet
        assertEquals(0f, tracker.track("A", 60_000), 0f)
    }

    // ==================== Replay marker ====================

    private fun detection(patterns: String?) = Detection(
        id = UUID.randomUUID().toString(),
        timestamp = 1L,
        protocol = DetectionProtocol.WIFI,
        detectionMethod = DetectionMethod.SSID_PATTERN,
        deviceType = DeviceType.FLOCK_SAFETY_CAMERA,
        deviceName = "Flock-1",
        macAddress = "00:11:22:33:44:55",
        rssi = -60,
        signalStrength = SignalStrength.UNKNOWN,
        threatLevel = ThreatLevel.HIGH,
        threatScore = 80,
        matchedPatterns = patterns
    )

    @Test
    fun `marked detection is test data for the repositories and keeps its patterns`() {
        val original = detection("[\"Flock Safety ALPR\",\"say \\\"hi\\\"\"]")
        assertFalse(DetectionUpsertPolicy.isTestMode(original))

        val marked = ReplayMarker.mark(original)

        assertTrue(DetectionUpsertPolicy.isTestMode(marked))
        assertTrue(ReplayMarker.isMarked(marked))
        assertTrue(marked.matchedPatterns!!.contains(DetectionUpsertPolicy.TEST_MODE_MARKER))
        // still a JSON array of strings, tag first, originals intact
        val array = JsonParser.parseString(marked.matchedPatterns).asJsonArray.map { it.asString }
        assertEquals(listOf(ReplayMarker.TAG, "Flock Safety ALPR", "say \"hi\""), array)
        assertEquals(original.copy(matchedPatterns = marked.matchedPatterns), marked)
    }

    @Test
    fun `marking is idempotent`() {
        val once = ReplayMarker.mark(detection("[\"x\"]"))
        assertEquals(once, ReplayMarker.mark(once))
    }

    @Test
    fun `missing empty and free-form patterns are marked as valid JSON`() {
        for ((input, expected) in listOf(
            null to listOf(ReplayMarker.TAG),
            "" to listOf(ReplayMarker.TAG),
            "[]" to listOf(ReplayMarker.TAG),
            "Signal spike, New tower \"X\"" to listOf(ReplayMarker.TAG, "Signal spike, New tower \"X\""),
            "[TEST_MODE]" to listOf(ReplayMarker.TAG, "[TEST_MODE]")
        )) {
            val marked = ReplayMarker.markPatterns(input)
            assertEquals(expected, JsonParser.parseString(marked).asJsonArray.map { it.asString })
            assertTrue(marked.contains(DetectionUpsertPolicy.TEST_MODE_MARKER))
        }
    }

    // ==================== Context conversion ====================

    @Test
    fun `BLE event converts to the handler context`() {
        val event = CaptureEvent.Ble(
            t = 5, address = "AA:BB:CC:DD:EE:FF", rssi = -55, name = "Flipper X",
            serviceUuids = listOf("0000fd5a-0000-1000-8000-00805f9b34fb", "not-a-uuid"),
            manufacturerData = mapOf(0x004C to "1219"), fastPairServiceData = "A1B2C3"
        )

        val context = CaptureContexts.bleContext(event, 12.5f, 1.5, 2.5, timestamp = 99L)

        assertEquals("AA:BB:CC:DD:EE:FF", context.macAddress)
        assertEquals("Flipper X", context.deviceName)
        assertEquals(-55, context.rssi)
        assertEquals(listOf(UUID.fromString("0000fd5a-0000-1000-8000-00805f9b34fb")), context.serviceUuids)
        assertEquals(mapOf(0x004C to "1219"), context.manufacturerData)
        assertEquals(12.5f, context.advertisingRate, 0f)
        assertEquals(99L, context.timestamp)
        assertEquals(1.5, context.latitude!!, 0.0)
        assertEquals("A1B2C3", context.fastPairServiceData)
    }

    @Test
    fun `WiFi access point converts to the handler context`() {
        val visible = CaptureContexts.wifiContext(CaptureWifiAp("Flock-1", "00:11:22:33:44:55", 2437, -60, "[ESS]", false), null, null, 7L)
        assertEquals("Flock-1", visible.ssid)
        assertEquals(6, visible.channel)
        assertFalse(visible.isHidden)
        assertNull(visible.latitude)

        val hidden = CaptureContexts.wifiContext(CaptureWifiAp("", "00:11:22:33:44:56", 5180, -70, "", false), 1.0, 2.0, 7L)
        assertTrue("an empty SSID is hidden whatever the flag says", hidden.isHidden)
        assertEquals(36, hidden.channel)
    }

    @Test
    fun `channel numbers for the three bands`() {
        assertEquals(1, CaptureContexts.frequencyToChannel(2412))
        assertEquals(11, CaptureContexts.frequencyToChannel(2462))
        assertEquals(14, CaptureContexts.frequencyToChannel(2484))
        assertEquals(149, CaptureContexts.frequencyToChannel(5745))
        assertEquals(1, CaptureContexts.frequencyToChannel(5955))
        assertEquals(0, CaptureContexts.frequencyToChannel(900))
    }

    // ==================== Diagnostic summaries ====================

    @Test
    fun `GNSS summary`() {
        val event = CaptureSummaries.gnss(
            7, listOf("GPS" to 40f, "GPS" to 30f, "GALILEO" to 20f, "GLONASS" to 0f), usedInFix = 3
        )
        assertEquals(4, event.satellites)
        assertEquals(3, event.usedInFix)
        assertEquals(30.0, event.cn0Mean!!, 1e-9) // untracked (0 dB-Hz) satellite excluded
        assertEquals(20.0, event.cn0Min!!, 1e-9)
        assertEquals(40.0, event.cn0Max!!, 1e-9)
        assertEquals(66.67, event.cn0Variance!!, 1e-9)
        assertEquals(mapOf("GPS" to 2, "GALILEO" to 1, "GLONASS" to 1), event.byConstellation)

        val empty = CaptureSummaries.gnss(8, emptyList(), 0)
        assertNull(empty.cn0Mean)
        assertNull(empty.cn0Variance)
    }

    @Test
    fun `ultrasonic summary keeps the strongest peaks`() {
        val peaks = (0 until 20).map { (18_000 + it * 100) to (-80.0 + it) } + (25_000 to Double.NaN)
        val event = CaptureSummaries.ultrasonic(9, -71.234, peaks)

        assertEquals(-71.23, event.medianDb!!, 1e-9)
        assertEquals(ScanCaptureRecorder.MAX_ULTRASONIC_PEAKS, event.peaks.size)
        assertEquals(CaptureUltrasonicPeak(19_900, -61.0), event.peaks.first())
        assertTrue(event.peaks.none { it.amplitudeDb.isNaN() })
        assertNull(CaptureSummaries.ultrasonic(9, Double.NEGATIVE_INFINITY, emptyList()).medianDb)
    }
}
