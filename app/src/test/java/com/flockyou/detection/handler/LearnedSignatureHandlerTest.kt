package com.flockyou.detection.handler

import android.util.Log
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.util.UUID

/** Matching and removal of learned signatures, as learned from a stored detection (no company IDs). */
class LearnedSignatureHandlerTest {

    private val tileUuid = "0000feed-0000-1000-8000-00805f9b34fb"
    private val handler = LearnedSignatureHandler(null, CoroutineScope(Dispatchers.Unconfined))

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
    }

    @After
    fun tearDown() = unmockkStatic(Log::class)

    private fun ble(mac: String, name: String? = null, vararg uuids: String) = LearnedSignatureContext.Ble(
        macAddress = mac, deviceName = name, rssi = -60,
        serviceUuids = uuids.map(UUID::fromString), manufacturerIds = emptyList()
    )

    @Test
    fun `the learned device itself is found again`() {
        handler.learnBleSignature("C4:11:22:33:44:55", null, listOf(tileUuid), emptyList())
        assertNotNull(handler.checkBleDevice(ble("C4:11:22:33:44:55")))
    }

    @Test
    fun `another device of the same product or maker is not a match`() {
        handler.learnBleSignature("C4:11:22:33:44:55", null, listOf(tileUuid), emptyList())
        handler.learnBleSignature("00:11:22:33:44:55", null, emptyList(), emptyList())
        assertNull(handler.checkBleDevice(ble("D0:AA:BB:CC:DD:EE", null, tileUuid)))
        assertNull(handler.checkBleDevice(ble("00:11:22:AA:BB:CC")))
    }

    @Test
    fun `a named device is recognised after its address changed`() {
        handler.learnBleSignature("C4:11:22:33:44:55", "Odd tag", listOf(tileUuid), emptyList())
        assertNotNull(handler.checkBleDevice(ble("D0:AA:BB:CC:DD:EE", "Odd tag", tileUuid)))
    }

    @Test
    fun `removing one signature keeps the others`() {
        handler.learnBleSignature("00:11:22:33:44:55", "A", emptyList(), emptyList())
        handler.learnWifiSignature("00:11:22:33:44:66", "VAN")
        handler.removeSignature("00:11:22:33:44:55")
        assertEquals(listOf("00:11:22:33:44:66"), handler.learnedSignatures.value.map { it.id })
        assertNull(handler.checkBleDevice(ble("00:11:22:33:44:55", "A")))
        assertNotNull(handler.checkWifiNetwork(LearnedSignatureContext.Wifi("00:11:22:33:44:66", "VAN", -50)))
        handler.clearSignatures()
        assertFalse(handler.hasSignatures())
    }
}
