package com.flockyou.service

import com.flockyou.scanner.monitor.MonitorActionClient
import com.flockyou.scanner.monitor.MonitorActionResult
import com.flockyou.scanner.monitor.MonitorDaemonInfo
import com.flockyou.scanner.monitor.PublicActionFrames
import com.flockyou.scanner.monitor.UnicastMac
import com.flockyou.scanner.probes.ActiveConfirmGate
import com.flockyou.scanner.probes.ActiveConfirmGate.Decision
import com.flockyou.scanner.probes.ActiveConfirmGate.Refusal
import com.flockyou.scanner.probes.ActiveConfirmOutcome
import com.flockyou.scanner.probes.ActiveConfirmPacing
import com.flockyou.scanner.probes.ActiveConfirmRateLimiter
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ActiveConfirmEngineTest {

    private val mac = UnicastMac.parse("aa:bb:cc:00:00:01")!!
    private val found = ActiveConfirmTargetResolution.Found(ActiveConfirmTarget(mac, 2437, lastHeardAgeMs = 5_000))

    /** Stands in for the daemon connection: counts what would have been transmitted. */
    private class FakeClient(
        private val canAction: Boolean = true,
        private val reply: () -> MonitorActionResult = { MonitorActionResult.Sent(acked = true) }
    ) : MonitorActionClient() {
        var connections = 0
        var framesRequested = 0
        var lastBody: ByteArray? = null
        var lastFrequency = 0

        override fun probe(): MonitorDaemonInfo? = error("not used")

        override fun send(
            frequencyMhz: Int,
            destination: UnicastMac,
            body: ByteArray,
            authorize: (MonitorDaemonInfo) -> Boolean
        ): MonitorActionResult {
            connections++
            val info = MonitorDaemonInfo(1, "wlan0", setOf("2g", "5g"), canInject = false, canAction = canAction)
            if (!authorize(info)) return MonitorActionResult.NotAuthorized(info)
            framesRequested++
            lastBody = body
            lastFrequency = frequencyMhz
            return reply()
        }
    }

    private class Harness(
        val client: FakeClient = FakeClient(),
        var settingsOpen: Boolean = true,
        var wifiOn: Boolean = true,
        var capturing: Boolean = false
    ) {
        var nowMs = 1_000_000L
        var holds = 0
        var releases = 0
        var gateCalls = 0
        var failPersist = false
        var stored: ActiveConfirmPacing? = null
        val events = mutableListOf<String>()

        val engine = ActiveConfirmEngine(
            client = client,
            limiter = ActiveConfirmRateLimiter(),
            gate = { daemon ->
                gateCalls++
                when {
                    !settingsOpen -> Decision.Refused(Refusal.PROBES_OFF)
                    daemon == null -> Decision.Refused(Refusal.DAEMON_UNKNOWN)
                    !daemon -> Decision.Refused(Refusal.DAEMON_NO_ACTION)
                    else -> Decision.Open
                }
            },
            holdCapture = { holds++; events += "hold"; capturing },
            releaseCapture = { releases++; events += "release" },
            awaitWifi = { events += "wifi"; wifiOn },
            persistPacing = { pacing ->
                if (failPersist) throw java.io.IOException("disk full")
                events += "persist"
                stored = pacing
            },
            now = { nowMs }
        )

        fun run(resolution: ActiveConfirmTargetResolution) = runBlocking { engine.run(resolution) }
    }

    @After
    fun tearDown() {
        WifiMonitorGate.heldForActionUntilMs = 0L
    }

    @Test
    fun `an acknowledged frame is one request with the presence-check body`() {
        val h = Harness()
        val result = h.run(found)
        assertEquals(ActiveConfirmOutcome.ACKNOWLEDGED, result.outcome)
        assertTrue(result.frameRequested)
        assertEquals(1, h.client.framesRequested)
        assertEquals(2437, h.client.lastFrequency)
        assertArrayEquals(PublicActionFrames.presenceCheckBody(), h.client.lastBody)
    }

    @Test
    fun `with the gate shut nothing is requested and capture is not touched`() {
        val h = Harness(settingsOpen = false, capturing = true)
        val result = h.run(found)
        assertEquals(ActiveConfirmOutcome.COULD_NOT_SEND, result.outcome)
        assertEquals(Refusal.PROBES_OFF.text, result.detail)
        assertFalse(result.frameRequested)
        assertEquals(0, h.client.connections)
        assertEquals(0, h.holds)
    }

    @Test
    fun `the gate is asked again after the handshake, with what the daemon offers`() {
        val h = Harness(client = FakeClient(canAction = false))
        val result = h.run(found)
        assertEquals(ActiveConfirmOutcome.COULD_NOT_SEND, result.outcome)
        assertEquals(Refusal.DAEMON_NO_ACTION.text, result.detail)
        assertFalse(result.frameRequested)
        assertEquals(1, h.client.connections)
        assertEquals(0, h.client.framesRequested)
        assertEquals(1, h.releases)
    }

    @Test
    fun `authorization withdrawn while capture was being stopped means no frame`() {
        val h = Harness()
        // Open at the first check, shut by the time the daemon has answered HELLO
        var calls = 0
        val engine = ActiveConfirmEngine(
            client = h.client,
            limiter = ActiveConfirmRateLimiter(),
            gate = { if (calls++ == 0) Decision.Open else Decision.Refused(Refusal.AUTHORIZATION_EXPIRED) },
            holdCapture = { true },
            releaseCapture = { h.releases++ },
            awaitWifi = { true },
            now = { h.nowMs }
        )
        val result = runBlocking { engine.run(found) }
        assertEquals(Refusal.AUTHORIZATION_EXPIRED.text, result.detail)
        assertEquals(0, h.client.framesRequested)
        assertEquals(1, h.releases)
    }

    @Test
    fun `no target means nothing is sent`() {
        val h = Harness()
        val result = h.run(ActiveConfirmTargetResolution.None("Only WiFi detections can be checked"))
        assertEquals("Only WiFi detections can be checked", result.detail)
        assertEquals(0, h.client.connections)
        assertEquals(0, h.holds)
    }

    @Test
    fun `channels the daemon does not tune are refused`() {
        val h = Harness()
        // Unknown, 2467-2484 MHz, the DFS channels 5260-5720 MHz, 6 GHz
        for (mhz in listOf(0, 900, 2467, 2472, 2484, 5260, 5500, 5720, 5975)) {
            val result = h.run(ActiveConfirmTargetResolution.Found(ActiveConfirmTarget(mac, mhz, lastHeardAgeMs = 5_000)))
            assertEquals(ActiveConfirmOutcome.COULD_NOT_SEND, result.outcome)
            assertEquals("This device is on a channel where the phone does not transmit", result.detail)
            assertFalse(result.frameRequested)
        }
        assertEquals(0, h.holds)
        assertEquals(0, h.client.connections)
    }

    @Test
    fun `not acknowledged is a result and is never followed by a second frame`() {
        val h = Harness(client = FakeClient(reply = { MonitorActionResult.Sent(acked = false) }))
        val result = h.run(found)
        assertEquals(ActiveConfirmOutcome.NOT_ACKNOWLEDGED, result.outcome)
        // Says what was (not) heard, and that it is not proof of absence
        val detail = result.detail!!.lowercase()
        assertTrue("no acknowledgement was heard" in detail)
        assertTrue("out of range" in detail && "asleep" in detail && "another channel" in detail)
        assertTrue("chip may not have sent" in detail)
        assertTrue("does not show that the device is absent" in detail)
        assertEquals(1, h.client.framesRequested)
        assertEquals(1, h.client.connections)
    }

    @Test
    fun `daemon errors and a lost connection are not retried`() {
        val replies = listOf(
            MonitorActionResult.Refused("internal", "no tx status", requested = true),
            MonitorActionResult.Refused("ratelimit", "", requested = true),
            MonitorActionResult.Refused("unavailable", "", requested = true),
            MonitorActionResult.Failed("timeout", requested = true)
        )
        for (reply in replies) {
            val h = Harness(client = FakeClient(reply = { reply }))
            val result = h.run(found)
            assertEquals(ActiveConfirmOutcome.COULD_NOT_SEND, result.outcome)
            assertTrue(result.frameRequested)
            assertEquals(1, h.client.framesRequested)
            assertEquals(1, h.client.connections)
            assertEquals(1, h.releases)
        }
    }

    @Test
    fun `an error still uses the device's cooldown`() {
        val h = Harness(client = FakeClient(reply = { MonitorActionResult.Refused("internal", "no tx status", true) }))
        h.run(found)
        h.nowMs += 10_000
        val second = h.run(found)
        assertFalse(second.frameRequested)
        assertTrue(second.detail!!.startsWith("Wait 50 seconds"))
        assertEquals(1, h.client.framesRequested)
    }

    @Test
    fun `a second device has to wait for the overall interval`() {
        val h = Harness()
        h.run(found)
        val other = ActiveConfirmTargetResolution.Found(ActiveConfirmTarget(UnicastMac.parse("aa:bb:cc:00:00:02")!!, 2412, lastHeardAgeMs = 5_000))
        h.nowMs += 1_000
        assertFalse(h.run(other).frameRequested)
        h.nowMs += 4_000
        assertTrue(h.run(other).frameRequested)
        assertEquals(2, h.client.framesRequested)
    }

    @Test
    fun `capture is stopped first and always released`() {
        val h = Harness(capturing = true)
        h.run(found)
        assertEquals(listOf("hold", "wifi", "persist", "release"), h.events)
    }

    @Test
    fun `capture is released when WiFi does not come back, and nothing is sent`() {
        val h = Harness(capturing = true, wifiOn = false)
        val result = h.run(found)
        assertEquals(ActiveConfirmOutcome.COULD_NOT_SEND, result.outcome)
        assertFalse(result.frameRequested)
        assertEquals(0, h.client.connections)
        assertEquals(1, h.releases)
    }

    @Test
    fun `capture is released when the client throws`() {
        val h = Harness(client = FakeClient(reply = { throw IllegalStateException("boom") }), capturing = true)
        try {
            h.run(found)
            fail("expected the exception to propagate")
        } catch (e: IllegalStateException) {
            // The controller reports it; what matters here is the release
        }
        assertEquals(1, h.holds)
        assertEquals(1, h.releases)
    }

    @Test
    fun `a hold on capture ends by itself`() {
        val now = 1_000_000L
        WifiMonitorGate.heldForActionUntilMs = now + WifiMonitorGate.ACTION_HOLD_MAX_MS
        assertTrue(WifiMonitorGate.isHeldForAction(now))
        assertTrue(WifiMonitorGate.isHeldForAction(now + WifiMonitorGate.ACTION_HOLD_MAX_MS - 1))
        assertFalse(WifiMonitorGate.isHeldForAction(now + WifiMonitorGate.ACTION_HOLD_MAX_MS))
        // A deadline far in the future (clock change) is not honoured
        WifiMonitorGate.heldForActionUntilMs = now + 24 * 60 * 60_000L
        assertFalse(WifiMonitorGate.isHeldForAction(now))
        WifiMonitorGate.heldForActionUntilMs = 0L
        assertFalse(WifiMonitorGate.isHeldForAction(now))
    }

    @Test
    fun `channel memory keeps the last frequency per address`() {
        WifiChannelMemory.clear()
        WifiChannelMemory.note("AA:BB:CC:00:00:01", 2412, nowMonotonicMs = 1_000)
        WifiChannelMemory.note("aa:bb:cc:00:00:01", 5180, nowMonotonicMs = 9_000)
        WifiChannelMemory.note(null, 2412)
        WifiChannelMemory.note("aa:bb:cc:00:00:02", 0)
        // The newest sighting, with its time
        assertEquals(WifiSighting(5180, 9_000), WifiChannelMemory.lastSighting("AA:BB:CC:00:00:01"))
        assertEquals(null, WifiChannelMemory.lastSighting("aa:bb:cc:00:00:02"))
        WifiChannelMemory.clear()
    }

    @Test
    fun `the phone transmits only on 2412 to 2462, 5180 to 5240 and 5745 to 5825 MHz`() {
        for (mhz in listOf(2412, 2437, 2462, 5180, 5240, 5745, 5825)) {
            assertTrue("$mhz", ActiveConfirmEngine.isSupportedFrequency(mhz))
        }
        // 2467-2484 MHz and everything in 5250-5730 MHz, like the daemon; no 6 GHz
        for (mhz in listOf(2407, 2467, 2472, 2484, 5250, 5260, 5320, 5500, 5720, 5730, 5845, 5955)) {
            assertFalse("$mhz", ActiveConfirmEngine.isSupportedFrequency(mhz))
        }
    }

    // ---- how recently the device was heard ----

    private fun heard(ageMs: Long, mhz: Int = 2437) =
        ActiveConfirmTargetResolution.Found(ActiveConfirmTarget(mac, mhz, lastHeardAgeMs = ageMs))

    @Test
    fun `a device heard within two minutes is checked on that channel`() {
        val h = Harness()
        assertTrue(h.run(heard(0)).frameRequested)
        h.nowMs += 120_000
        assertTrue(h.run(heard(ActiveConfirmEngine.MAX_SIGHTING_AGE_MS, mhz = 5180)).frameRequested)
        assertEquals(5180, h.client.lastFrequency)
    }

    @Test
    fun `a device not heard for two minutes is not transmitted to`() {
        val h = Harness(capturing = true)
        for (age in listOf(ActiveConfirmEngine.MAX_SIGHTING_AGE_MS + 1, 3_600_000L, -1L)) {
            val result = h.run(heard(age))
            assertEquals(ActiveConfirmOutcome.COULD_NOT_SEND, result.outcome)
            assertEquals("The device has not been seen in the last 2 minutes; its channel is not known", result.detail)
            assertFalse(result.frameRequested)
        }
        assertEquals(0, h.client.connections)
        assertEquals(0, h.holds)
    }

    // ---- limits that survive the process ----

    @Test
    fun `the send time is stored before the frame is requested, without the address`() {
        val h = Harness()
        h.run(found)
        val stored = h.stored!!
        assertEquals(h.nowMs, stored.lastSentAtMs)
        assertEquals(listOf(ActiveConfirmRateLimiter.targetKey(mac.text) to h.nowMs), stored.targets)
        assertFalse(stored.targets.single().first.contains(":"))
        assertFalse(mac.text.replace(":", "") in stored.targets.single().first)
    }

    @Test
    fun `nothing is requested when the send time cannot be stored`() {
        val h = Harness()
        h.failPersist = true
        val result = h.run(found)
        assertEquals(ActiveConfirmOutcome.COULD_NOT_SEND, result.outcome)
        assertFalse(result.frameRequested)
        assertEquals(0, h.client.framesRequested)
        assertEquals(1, h.releases)
    }

    @Test
    fun `a new process starts with the stored limits`() {
        val first = Harness()
        first.run(found)
        val stored = first.stored!!

        // Same wall clock, fresh limiter as after a kill of the scanning process
        fun freshEngine(client: FakeClient, now: Long): ActiveConfirmEngine {
            val limiter = ActiveConfirmRateLimiter().also { it.restore(stored) }
            return ActiveConfirmEngine(
                client = client, limiter = limiter, gate = { Decision.Open },
                holdCapture = { false }, releaseCapture = {}, awaitWifi = { true }, now = { now }
            )
        }
        val other = ActiveConfirmTargetResolution.Found(
            ActiveConfirmTarget(UnicastMac.parse("aa:bb:cc:00:00:02")!!, 2412, lastHeardAgeMs = 1_000)
        )
        val client = FakeClient()
        // 2 s later: the overall 5 s still holds for another device
        assertFalse(runBlocking { freshEngine(client, first.nowMs + 2_000).run(other) }.frameRequested)
        // 10 s later: another device may be asked, the same one not for a minute
        assertFalse(runBlocking { freshEngine(client, first.nowMs + 10_000).run(found) }.frameRequested)
        assertTrue(runBlocking { freshEngine(client, first.nowMs + 10_000).run(other) }.frameRequested)
        assertTrue(runBlocking { freshEngine(client, first.nowMs + 60_000).run(found) }.frameRequested)
        // Clock set back to before the stored send: stays shut for every device
        assertFalse(runBlocking { freshEngine(client, first.nowMs - 3_600_000).run(other) }.frameRequested)
        assertFalse(runBlocking { freshEngine(client, first.nowMs - 3_600_000).run(found) }.frameRequested)
        assertEquals(2, client.framesRequested)
    }

    @Test
    fun `a factory address refusal from the daemon has its own message`() {
        val reply = MonitorActionResult.Refused("unavailable", "station address is not randomized", requested = true)
        val h = Harness(client = FakeClient(reply = { reply }))
        val result = h.run(found)
        assertEquals(ActiveConfirmOutcome.COULD_NOT_SEND, result.outcome)
        assertEquals("The phone's WiFi address is not randomized, so nothing was sent", result.detail)
        assertEquals(1, h.client.framesRequested)
        // The plain "unavailable" keeps its own text
        assertTrue("WiFi off or capture running" in ActiveConfirmEngine.refusalText("unavailable", ""))
    }
}
