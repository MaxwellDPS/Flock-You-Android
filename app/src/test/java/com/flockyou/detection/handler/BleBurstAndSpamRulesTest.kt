package com.flockyou.detection.handler

import android.content.Context
import android.util.Log
import com.flockyou.detection.handler.AxonSpikeEvidence.Level
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The evidence rule of the Axon advertising burst and the scoring of a spam window
 * ([analyzeBleSpam]), including the address-rotation indicator. Addresses are made up.
 */
class BleBurstAndSpamRulesTest {

    private lateinit var handler: BleDetectionHandler

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        handler = BleDetectionHandler(mockk<Context>(relaxed = true))
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun classify(
        name: String?,
        nordic: Boolean = false,
        apple: Boolean = false,
        pattern: Boolean = false,
        block: Boolean = false
    ) = AxonSpikeEvidence.classify(name, nordic, apple, pattern, block)

    // ---- Axon evidence ----

    @Test
    fun `without either company ID only identified Axon equipment is an activation`() {
        assertEquals(Level.NONE, classify(null))
        assertEquals(Level.NONE, classify("Signal 12"))
        assertEquals(Level.CONFIRMED, classify("Axon Body 3", pattern = true))
        assertEquals(Level.CONFIRMED, classify(null, block = true))
    }

    @Test
    fun `the Nordic company ID alone is unconfirmed`() {
        assertEquals(Level.UNCONFIRMED, classify(null, nordic = true))
        assertEquals(Level.UNCONFIRMED, classify("", nordic = true))
        assertEquals(Level.UNCONFIRMED, classify("X81234567", nordic = true))
        assertEquals(Level.UNCONFIRMED, classify("Signal 12", nordic = true))
    }

    @Test
    fun `an Axon name pattern or address block confirms`() {
        assertEquals(Level.CONFIRMED, classify("AB3 X81234567", nordic = true, pattern = true))
        assertEquals(Level.CONFIRMED, classify(null, nordic = true, block = true))
        assertEquals(Level.CONFIRMED, classify("My AXON unit", apple = true))
        // Positive identification wins over a consumer word in the name
        assertEquals(Level.CONFIRMED, classify("Axon Smart Dock", nordic = true))
    }

    @Test
    fun `consumer names are never an activation`() {
        for (name in listOf("Temp Sensor", "Tile Mate", "Galaxy Watch5", "Smart Bulb", "SEBA 12")) {
            assertEquals(name, Level.NONE, classify(name, nordic = true))
            assertEquals(name, Level.NONE, classify(name, apple = true))
        }
    }

    @Test
    fun `the Apple company ID needs a name Axon units use and stays unconfirmed`() {
        assertEquals(Level.NONE, classify(null, apple = true))
        assertEquals(Level.NONE, classify("Anna's iPhone", apple = true))
        assertEquals(Level.UNCONFIRMED, classify("Fleet 3 cam", apple = true))
        assertEquals(Level.UNCONFIRMED, classify("flex-2", apple = true))
        assertEquals(Level.UNCONFIRMED, classify("A1B2C3D4E5", apple = true))
    }

    // ---- spam window ----

    private fun events(count: Int, addresses: Int, spanMs: Long = 20_000L): List<BleSpamEvent> =
        (0 until count).map { i ->
            BleSpamEvent(
                timestamp = 1_000_000L + i * spanMs / count,
                macAddress = "5A:00:00:00:%02X:%02X".format((i % addresses) / 256, (i % addresses) % 256),
                deviceName = null,
                manufacturerData = "0719"
            )
        }

    @Test
    fun `a slow flood with a new address per advert is spam`() {
        // 35 adverts in 20 s (under 2 a second), each from its own address: 40 + 20 + 15
        val analysis = handler.analyzeBleSpam(events(35, addresses = 35), "Apple")
        assertEquals(75, analysis.threatScore)
        assertTrue(analysis.isLikelySpam)
        assertTrue(analysis.suspicionReasons.any { it.contains("heard only once") })
    }

    @Test
    fun `the same number of adverts from a few repeating devices is not spam`() {
        val few = handler.analyzeBleSpam(events(35, addresses = 5), "Apple")
        assertEquals(40, few.threatScore)
        assertFalse(few.isLikelySpam)
        // Twelve accessories heard three times each: many addresses, none of them single shot
        val steady = handler.analyzeBleSpam(events(36, addresses = 12), "Apple")
        assertEquals(60, steady.threatScore)
        assertFalse(steady.isLikelySpam)
    }

    @Test
    fun `a fast flood is spam with or without rotation`() {
        val oneSource = handler.analyzeBleSpam(events(200, addresses = 1), "Apple")
        assertTrue(oneSource.isLikelySpam)
        val rotating = handler.analyzeBleSpam(events(200, addresses = 200), "Apple")
        assertTrue(rotating.isLikelySpam)
        assertEquals(100, rotating.threatScore)
    }

    @Test
    fun `an empty window is nothing`() {
        val analysis = handler.analyzeBleSpam(emptyList(), "Apple")
        assertFalse(analysis.isLikelySpam)
        assertEquals(0, analysis.threatScore)
    }

    @Test
    fun `rotation rule`() {
        assertEquals(3, BleSpamRotation.singleShotAddresses(events(3, addresses = 3)))
        assertEquals(0, BleSpamRotation.singleShotAddresses(events(6, addresses = 3)))
        assertTrue(BleSpamRotation.isRotating(totalEvents = 10, uniqueAddresses = 10, singleShotAddresses = 10))
        // Too few single-shot addresses
        assertFalse(BleSpamRotation.isRotating(totalEvents = 9, uniqueAddresses = 9, singleShotAddresses = 9))
        // Under 70 % of the addresses
        assertFalse(BleSpamRotation.isRotating(totalEvents = 40, uniqueAddresses = 20, singleShotAddresses = 13))
        // Single shots are under half of the adverts: repeating accessories dominate
        assertFalse(BleSpamRotation.isRotating(totalEvents = 60, uniqueAddresses = 14, singleShotAddresses = 10))
    }
}
