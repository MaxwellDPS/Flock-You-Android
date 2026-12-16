package com.flockyou.scanner.probes.passive

import com.flockyou.scanner.flipper.FlipperLoopMeasurement
import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.flipper.FlipperPassiveStatus
import com.flockyou.scanner.flipper.FlipperProtocol
import com.flockyou.scanner.flipper.PassiveStatusCode
import com.flockyou.scanner.flipper.SubGhzProbeType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PassiveProbeEngineTest {

    private class FakeLink(connected: Boolean = true) : PassiveProbeLink {
        override val messages = MutableSharedFlow<FlipperMessage>(extraBufferCapacity = 64)
        override val connected = MutableStateFlow(connected)
        val sent = mutableListOf<ByteArray>()
        var sendResult = true

        override fun send(frame: ByteArray): Boolean {
            if (sendResult) sent += frame
            return sendResult
        }
    }

    private class FakePhoneSource : PhoneDetectionHitSource {
        val status = MutableStateFlow<PhoneSourceStatus>(PhoneSourceStatus.ScannerOn)
        val hits = MutableStateFlow<List<PassiveProbeHit>>(emptyList())
        override fun status(probeId: String): Flow<PhoneSourceStatus> = status
        override fun hits(probeId: String): Flow<List<PassiveProbeHit>> = hits
    }

    /** Reports one hit for every loop measurement and counts its resets. */
    private class LoopAnalyzer(private val probeId: String) : PassiveProbeAnalyzer {
        var resets = 0
        override fun onMessage(message: FlipperMessage, timestampMs: Long): List<PassiveProbeHit> =
            if (message is FlipperMessage.LoopMeasurement) {
                listOf(PassiveProbeHit(probeId, timestampMs, "loop", "${message.measurement.frequencyHz}"))
            } else {
                emptyList()
            }

        override fun reset() {
            resets++
        }
    }

    private val created = mutableListOf<LoopAnalyzer>()

    private fun spec(id: String, backend: PassiveProbeBackend, type: Int? = null, unavailable: String? = null) =
        PassiveProbeSpec(
            probeId = id, backend = backend, subGhzProbeType = type, unavailableReason = unavailable,
            analyzerFactory = { LoopAnalyzer(id).also { created += it } }
        )

    private val specs = listOf(
        spec("tpms", PassiveProbeBackend.FLIPPER_SUBGHZ, SubGhzProbeType.TPMS),
        spec("p25", PassiveProbeBackend.FLIPPER_SUBGHZ, SubGhzProbeType.P25),
        spec("ir", PassiveProbeBackend.FLIPPER_IR),
        spec("nrf", PassiveProbeBackend.EXT_NRF24),
        spec("loop", PassiveProbeBackend.FLIPPER_GPIO),
        spec("nfc", PassiveProbeBackend.FLIPPER_NFC),
        spec("phone", PassiveProbeBackend.PHONE_DETECTIONS),
        spec("chirp", PassiveProbeBackend.NONE, SubGhzProbeType.LOJACK, unavailable = "out of band")
    )

    private class Rig(val engine: PassiveProbeEngine, val link: FakeLink, val phone: FakePhoneSource) {
        fun state(id: String) = engine.states.value[id]
        fun hits(id: String) = engine.hits.value[id].orEmpty()
    }

    private fun TestScope.rig(connected: Boolean = true, link: FakeLink = FakeLink(connected)): Rig {
        val phone = FakePhoneSource()
        val engine = PassiveProbeEngine(
            link = link,
            phoneSource = phone,
            scope = backgroundScope,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            clock = { testScheduler.currentTime },
            confirmTimeoutMs = 3_000,
            specs = specs
        )
        runCurrent()
        link.sent.clear() // the Sub-GHz stop sent on connect
        return Rig(engine, link, phone)
    }

    private fun status(config: Int, probeType: Int, code: PassiveStatusCode, raw: Int = code.ordinal) =
        FlipperMessage.PassiveStatus(FlipperPassiveStatus(config, probeType, code, raw))

    private fun loop(hz: Long) = FlipperMessage.LoopMeasurement(FlipperLoopMeasurement(hz, hz / 2, 500, true))

    private suspend fun TestScope.listen(rig: Rig, id: String, config: Int, probeType: Int = 0) {
        rig.engine.start(id)
        runCurrent()
        rig.link.messages.emit(status(config, probeType, PassiveStatusCode.LISTENING))
        runCurrent()
        assertEquals(PassiveProbeState.Listening, rig.state(id))
    }

    @Test
    fun `initial states are idle, or unavailable with the spec's reason`() = runTest {
        val rig = rig()
        assertEquals(PassiveProbeState.Idle, rig.state("tpms"))
        assertEquals(PassiveProbeState.Unavailable("out of band"), rig.state("chirp"))
    }

    @Test
    fun `start sends the config and listens once the flipper confirms`() = runTest {
        val rig = rig()
        rig.engine.start("p25")
        runCurrent()
        assertEquals(PassiveProbeState.Starting, rig.state("p25"))
        assertArrayEquals(FlipperProtocol.createSubGhzConfigRequest(SubGhzProbeType.P25), rig.link.sent.single())

        rig.link.messages.emit(status(0x20, SubGhzProbeType.P25, PassiveStatusCode.LISTENING))
        runCurrent()
        assertEquals(PassiveProbeState.Listening, rig.state("p25"))
    }

    @Test
    fun `each backend sends its own config message`() = runTest {
        val rig = rig()
        for (id in listOf("ir", "nrf", "loop", "nfc")) rig.engine.start(id)
        runCurrent()
        assertEquals(
            listOf(0x21, 0x22, 0x26, 0x27),
            rig.link.sent.map { it[1].toInt() }
        )
        assertTrue(rig.link.sent.all { it[4].toInt() == 1 })
    }

    @Test
    fun `no confirmation within the timeout is an error`() = runTest {
        val rig = rig()
        rig.engine.start("ir")
        advanceTimeBy(2_999)
        assertEquals(PassiveProbeState.Starting, rig.state("ir"))
        advanceTimeBy(2)
        assertEquals(PassiveProbeState.Error(PassiveProbeEngine.NO_CONFIRMATION), rig.state("ir"))
        // A confirmation that comes too late changes nothing
        rig.link.messages.emit(status(0x21, 0, PassiveStatusCode.LISTENING))
        runCurrent()
        assertEquals(PassiveProbeState.Error(PassiveProbeEngine.NO_CONFIRMATION), rig.state("ir"))
    }

    @Test
    fun `a confirmation for another config or probe type does not start this probe`() = runTest {
        val rig = rig()
        rig.engine.start("p25")
        runCurrent()
        rig.link.messages.emit(status(0x20, SubGhzProbeType.TPMS, PassiveStatusCode.LISTENING))
        rig.link.messages.emit(status(0x21, 0, PassiveStatusCode.LISTENING))
        runCurrent()
        assertEquals(PassiveProbeState.Starting, rig.state("p25"))
    }

    @Test
    fun `refusals map to unavailable or error`() = runTest {
        val cases = mapOf(
            PassiveStatusCode.FREQUENCY_NOT_SUPPORTED to
                PassiveProbeState.Unavailable(PassiveProbeEngine.FREQUENCY_NOT_SUPPORTED),
            PassiveStatusCode.NOT_IMPLEMENTED to
                PassiveProbeState.Unavailable(PassiveProbeEngine.FIRMWARE_NOT_IMPLEMENTED),
            PassiveStatusCode.BUSY to PassiveProbeState.Error(PassiveProbeEngine.FLIPPER_BUSY),
            PassiveStatusCode.INVALID_REQUEST to PassiveProbeState.Error(PassiveProbeEngine.INVALID_REQUEST)
        )
        for ((code, expected) in cases) {
            val rig = rig()
            rig.engine.start("loop")
            runCurrent()
            rig.link.messages.emit(status(0x26, 0, code))
            runCurrent()
            assertEquals(code.name, expected, rig.state("loop"))
        }
    }

    @Test
    fun `hardware missing and unknown codes`() = runTest {
        val rig = rig()
        rig.engine.start("nrf")
        rig.engine.start("loop")
        runCurrent()
        rig.link.messages.emit(status(0x22, 0, PassiveStatusCode.HARDWARE_MISSING))
        rig.link.messages.emit(status(0x26, 0, PassiveStatusCode.UNKNOWN, raw = 99))
        runCurrent()
        assertTrue((rig.state("nrf") as PassiveProbeState.Unavailable).reason.contains("nRF24"))
        assertTrue((rig.state("loop") as PassiveProbeState.Error).message.contains("99"))
    }

    @Test
    fun `starting without a flipper is an error and sends nothing`() = runTest {
        val rig = rig(connected = false)
        rig.engine.start("tpms")
        runCurrent()
        assertEquals(PassiveProbeState.Error(PassiveProbeEngine.NO_FLIPPER), rig.state("tpms"))
        assertTrue(rig.link.sent.isEmpty())
    }

    @Test
    fun `a failed write is an error`() = runTest {
        val rig = rig()
        rig.link.sendResult = false
        rig.engine.start("ir")
        runCurrent()
        assertEquals(PassiveProbeState.Error(PassiveProbeEngine.SEND_FAILED), rig.state("ir"))
    }

    @Test
    fun `an unavailable probe is never started`() = runTest {
        val rig = rig()
        rig.engine.start("chirp")
        rig.engine.stop("chirp")
        runCurrent()
        assertEquals(PassiveProbeState.Unavailable("out of band"), rig.state("chirp"))
        assertTrue(rig.link.sent.isEmpty())
    }

    @Test
    fun `only one sub-ghz probe listens at a time`() = runTest {
        val rig = rig()
        listen(rig, "tpms", 0x20, SubGhzProbeType.TPMS)
        listen(rig, "ir", 0x21)

        rig.engine.start("p25")
        runCurrent()
        assertEquals(PassiveProbeState.Idle, rig.state("tpms"))
        assertEquals(PassiveProbeState.Starting, rig.state("p25"))
        // The other radio's probe is untouched
        assertEquals(PassiveProbeState.Listening, rig.state("ir"))
        // No stop in between: the new profile replaces the old one on the Flipper
        assertEquals(SubGhzProbeType.P25, rig.link.sent.last()[4].toInt())
        assertTrue(rig.link.sent.none { it[1].toInt() == 0x20 && (it[4].toInt() and 0xFF) == 0xFF })
    }

    @Test
    fun `a superseded start is not revived by its late confirmation or timeout`() = runTest {
        val rig = rig()
        rig.engine.start("tpms")
        runCurrent()
        rig.engine.start("p25")
        runCurrent()
        rig.link.messages.emit(status(0x20, SubGhzProbeType.TPMS, PassiveStatusCode.LISTENING))
        rig.link.messages.emit(status(0x20, SubGhzProbeType.P25, PassiveStatusCode.LISTENING))
        advanceTimeBy(5_000)
        assertEquals(PassiveProbeState.Idle, rig.state("tpms"))
        assertEquals(PassiveProbeState.Listening, rig.state("p25"))
    }

    @Test
    fun `messages reach only listening probes and hits are newest first with the engine clock`() = runTest {
        val rig = rig()
        rig.link.messages.emit(loop(1))
        runCurrent()
        listen(rig, "loop", 0x26)
        advanceTimeBy(1_000)
        rig.link.messages.emit(loop(50_000))
        advanceTimeBy(1_000)
        rig.link.messages.emit(loop(60_000))
        runCurrent()

        assertEquals(listOf("60000", "50000"), rig.hits("loop").map { it.detail })
        assertEquals(listOf(2_000L, 1_000L), rig.hits("loop").map { it.timestampMs })
        assertTrue(rig.hits("ir").isEmpty())
        assertEquals(1, created.single { it.resets > 0 }.resets)
    }

    @Test
    fun `hits are a ring of 200 per probe`() = runTest {
        val rig = rig()
        listen(rig, "loop", 0x26)
        repeat(250) {
            rig.link.messages.emit(loop(it.toLong()))
            runCurrent()
        }
        val hits = rig.hits("loop")
        assertEquals(PassiveProbeEngine.MAX_HITS_PER_PROBE, hits.size)
        assertEquals("249", hits.first().detail)
        assertEquals("50", hits.last().detail)

        rig.engine.clearHits("loop")
        assertTrue(rig.hits("loop").isEmpty())
    }

    @Test
    fun `stop sends the stop config, goes idle and keeps the hits`() = runTest {
        val rig = rig()
        listen(rig, "loop", 0x26)
        rig.link.messages.emit(loop(7))
        runCurrent()
        rig.link.sent.clear()

        rig.engine.stop("loop")
        runCurrent()
        assertEquals(PassiveProbeState.Idle, rig.state("loop"))
        assertArrayEquals(FlipperProtocol.createGpioLoopMeasureRequest(false), rig.link.sent.single())
        assertEquals(1, rig.hits("loop").size)

        // Stopped: further messages are not analyzed
        rig.link.messages.emit(loop(8))
        runCurrent()
        assertEquals(1, rig.hits("loop").size)
    }

    @Test
    fun `stopping a sub-ghz probe sends probe type 0xFF`() = runTest {
        val rig = rig()
        listen(rig, "tpms", 0x20, SubGhzProbeType.TPMS)
        rig.engine.stop("tpms")
        runCurrent()
        assertArrayEquals(FlipperProtocol.createSubGhzConfigRequest(SubGhzProbeType.STOP), rig.link.sent.last())
    }

    @Test
    fun `the stopped reply to a stop does not fail a start that follows it`() = runTest {
        val rig = rig()
        listen(rig, "ir", 0x21)
        rig.engine.stop("ir")
        rig.engine.start("ir")
        runCurrent()
        rig.link.messages.emit(status(0x21, 0, PassiveStatusCode.STOPPED))
        runCurrent()
        assertEquals(PassiveProbeState.Starting, rig.state("ir"))
        rig.link.messages.emit(status(0x21, 0, PassiveStatusCode.LISTENING))
        runCurrent()
        assertEquals(PassiveProbeState.Listening, rig.state("ir"))
    }

    @Test
    fun `a stopped status from the flipper ends a listening probe`() = runTest {
        val rig = rig()
        listen(rig, "tpms", 0x20, SubGhzProbeType.TPMS)
        listen(rig, "ir", 0x21)
        rig.link.messages.emit(status(0x20, SubGhzProbeType.STOP, PassiveStatusCode.STOPPED))
        runCurrent()
        assertEquals(PassiveProbeState.Idle, rig.state("tpms"))
        assertEquals(PassiveProbeState.Listening, rig.state("ir"))
    }

    @Test
    fun `stop clears an error`() = runTest {
        val rig = rig(connected = false)
        rig.engine.start("ir")
        runCurrent()
        rig.engine.stop("ir")
        runCurrent()
        assertEquals(PassiveProbeState.Idle, rig.state("ir"))
        assertTrue(rig.link.sent.isEmpty())
    }

    @Test
    fun `on disconnect every flipper probe goes idle and phone probes stay`() = runTest {
        val rig = rig()
        listen(rig, "tpms", 0x20, SubGhzProbeType.TPMS)
        listen(rig, "ir", 0x21)
        rig.engine.start("nrf") // still starting
        rig.engine.start("phone")
        runCurrent()

        rig.link.connected.value = false
        runCurrent()
        assertEquals(PassiveProbeState.Idle, rig.state("tpms"))
        assertEquals(PassiveProbeState.Idle, rig.state("ir"))
        assertEquals(PassiveProbeState.Idle, rig.state("nrf"))
        assertEquals(PassiveProbeState.Listening, rig.state("phone"))
        assertEquals(PassiveProbeState.Unavailable("out of band"), rig.state("chirp"))

        // The abandoned start must not turn into a timeout error later
        advanceTimeBy(5_000)
        assertEquals(PassiveProbeState.Idle, rig.state("nrf"))
        // Nothing is analyzed after the disconnect
        rig.link.messages.emit(loop(1))
        runCurrent()
        assertTrue(rig.hits("tpms").isEmpty())
    }

    @Test
    fun `on connect a left-over sub-ghz profile is cleared`() = runTest {
        val link = FakeLink(connected = false)
        val rig = rig(link = link)
        assertTrue(link.sent.isEmpty())
        link.connected.value = true
        runCurrent()
        assertArrayEquals(FlipperProtocol.createSubGhzConfigRequest(SubGhzProbeType.STOP), link.sent.single())
        assertEquals(PassiveProbeState.Idle, rig.state("tpms"))
    }

    @Test
    fun `phone probe mirrors the scanner state and its detections, and sends nothing`() = runTest {
        val rig = rig(connected = false)
        rig.phone.hits.value = List(300) { PassiveProbeHit("phone", it.toLong(), "cam $it", "") }
        rig.engine.start("phone")
        runCurrent()
        assertEquals(PassiveProbeState.Listening, rig.state("phone"))
        assertEquals(PassiveProbeEngine.MAX_HITS_PER_PROBE, rig.hits("phone").size)
        assertEquals("cam 0", rig.hits("phone").first().title)

        rig.phone.status.value = PhoneSourceStatus.ScannerOff("Bluetooth scanning is off")
        runCurrent()
        // Switched off is its own state, not "unavailable": it comes back by itself
        assertEquals(PassiveProbeState.ScannerOff("Bluetooth scanning is off"), rig.state("phone"))
        rig.phone.status.value = PhoneSourceStatus.ScannerOn
        runCurrent()
        assertEquals(PassiveProbeState.Listening, rig.state("phone"))
        rig.phone.status.value = PhoneSourceStatus.Unavailable("no raw frames in this build")
        runCurrent()
        assertEquals(PassiveProbeState.Unavailable("no raw frames in this build"), rig.state("phone"))

        rig.engine.stop("phone")
        runCurrent()
        assertEquals(PassiveProbeState.Idle, rig.state("phone"))
        rig.phone.status.value = PhoneSourceStatus.ScannerOn
        runCurrent()
        assertEquals(PassiveProbeState.Idle, rig.state("phone"))
        assertTrue(rig.link.sent.isEmpty())
    }

    @Test
    fun `a throwing analyzer does not stop the others`() = runTest {
        val phone = FakePhoneSource()
        val link = FakeLink()
        val bad = object : PassiveProbeAnalyzer {
            override fun onMessage(message: FlipperMessage, timestampMs: Long): List<PassiveProbeHit> =
                throw IllegalStateException("bug")
            override fun reset() = Unit
        }
        val engine = PassiveProbeEngine(
            link, phone, backgroundScope, StandardTestDispatcher(testScheduler), { 0L }, 3_000,
            listOf(
                PassiveProbeSpec("bad", PassiveProbeBackend.FLIPPER_IR, analyzerFactory = { bad }),
                spec("loop", PassiveProbeBackend.FLIPPER_GPIO)
            )
        )
        val rig = Rig(engine, link, phone)
        runCurrent()
        listen(rig, "bad", 0x21)
        listen(rig, "loop", 0x26)
        rig.link.messages.emit(loop(1))
        rig.link.messages.emit(loop(2))
        runCurrent()
        assertEquals(2, rig.hits("loop").size)
        assertEquals(PassiveProbeState.Listening, rig.state("bad"))
    }

    @Test
    fun `unknown probe ids are ignored`() = runTest {
        val rig = rig()
        rig.engine.start("nope")
        rig.engine.stop("nope")
        runCurrent()
        assertNull(rig.state("nope"))
    }
}
