package com.flockyou.detection.handler

import android.util.Log
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.flockyou.data.model.DetectionProtocol
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Persistence of learned signatures (audit 133/134). */
class LearnedSignatureStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
    }

    @After
    fun tearDown() {
        // Joined, so no write of a handler is still running when Log is real again
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        unmockkStatic(Log::class)
    }

    private fun store(name: String = "learned") = LearnedSignatureStore(
        PreferenceDataStoreFactory.create(scope = scope) { tmp.root.resolve("$name.preferences_pb") }
    )

    private val ble = LearnedSignature(
        id = "C4:11:22:33:44:55", name = "Tracker", protocol = DetectionProtocol.BLUETOOTH_LE,
        macPrefix = "C4:11:22", serviceUuids = listOf("0000feed-0000-1000-8000-00805f9b34fb"),
        manufacturerIds = listOf(0x067C), learnedAt = 1234L, notes = "car", macIsRandomized = true
    )
    private val wifi = LearnedSignature(
        id = "00:11:22:33:44:55", name = null, protocol = DetectionProtocol.WIFI,
        macPrefix = "00:11:22", ssid = "VAN-WIFI", learnedAt = 5678L
    )

    @Test
    fun `round trip keeps every field`() = runBlocking {
        val s = store()
        s.save(listOf(ble, wifi))
        assertEquals(listOf(ble, wifi), s.load())
    }

    @Test
    fun `saving an empty list clears the store`() = runBlocking {
        val s = store()
        s.save(listOf(ble))
        s.save(emptyList())
        assertTrue(s.load().isEmpty())
    }

    @Test
    fun `codec skips malformed entries and tolerates missing fields`() {
        val json = """[{"id":"AA:BB:CC:DD:EE:FF","protocol":"WIFI","macPrefix":"AA:BB:CC"},
            {"id":"x","protocol":"NOT_A_PROTOCOL","macPrefix":"x"},{"name":"no id"}]"""
        val decoded = LearnedSignatureCodec.decode(json)
        assertEquals(1, decoded.size)
        assertEquals(DetectionProtocol.WIFI, decoded[0].protocol)
        assertFalse(decoded[0].macIsRandomized)
        assertTrue(LearnedSignatureCodec.decode("not json").isEmpty())
        assertTrue(LearnedSignatureCodec.decode(null).isEmpty())
    }

    @Test
    fun `locally administered detection`() {
        assertTrue(isLocallyAdministeredMac("DA:A1:19:00:00:01"))
        assertFalse(isLocallyAdministeredMac("00:11:22:33:44:55"))
        assertTrue(isPossiblyRandomBleAddress("C4:11:22:33:44:55")) // static random
        assertFalse(isPossiblyRandomBleAddress("00:11:22:33:44:55"))
    }

    // ---- Ephemeral mode ----

    /** The handler loads and saves in the background. */
    private suspend fun eventually(check: suspend () -> Boolean) {
        repeat(100) { if (check()) return; kotlinx.coroutines.delay(20) }
        org.junit.Assert.fail("condition not reached")
    }

    private fun match(h: LearnedSignatureHandler) = h.checkWifiNetwork(
        LearnedSignatureContext.Wifi(bssid = "00:11:22:33:44:55", ssid = "VAN-WIFI", rssi = -60)
    )

    @Test
    fun `switching ephemeral mode on deletes the saved devices`() = runBlocking {
        val s = store()
        s.save(listOf(ble, wifi))
        val h = LearnedSignatureHandler(s, scope)
        eventually { h.hasSignatures() }
        assertTrue(h.setEphemeralMode(true))
        assertFalse(h.hasSignatures())
        eventually { s.load().isEmpty() }
    }

    @Test
    fun `a device learned in the mode works for the session, is never saved and is dropped after it`() = runBlocking {
        val s = store()
        val h = LearnedSignatureHandler(s, scope)
        h.setEphemeralMode(true)
        h.learnWifiSignature("00:11:22:33:44:55", "VAN-WIFI")
        assertEquals(1, h.sessionSignatures().size)
        assertTrue(match(h) != null)
        // The mode is reported again with every settings change: the session's devices stay
        assertFalse(h.setEphemeralMode(true))
        assertEquals(1, h.sessionSignatures().size)
        kotlinx.coroutines.delay(300)
        assertTrue(s.load().isEmpty())

        assertTrue(h.setEphemeralMode(false))
        assertFalse(h.hasSignatures())
        assertTrue(match(h) == null)
        h.learnBleSignature("00:11:22:33:44:66", "Tag", emptyList(), emptyList())
        eventually { s.load().size == 1 }
        assertEquals("00:11:22:33:44:66", s.load().single().id)
        assertTrue(h.sessionSignatures().isEmpty())
    }
}
