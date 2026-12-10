package com.flockyou.detection.handler

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.flockyou.data.model.DetectionProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Persistence of learned signatures (audit 133/134). */
class LearnedSignatureStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    @After
    fun tearDown() = scope.cancel()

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
}
