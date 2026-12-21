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

    @Test
    fun `axon inside another word does not confirm`() {
        // "Saxon" and "Taxonomy" used to be confirmed Axon activations (CRITICAL)
        for (name in listOf("Saxon Audio", "Taxonomy Lab", "PAXON-1")) {
            assertEquals(name, Level.UNCONFIRMED, classify(name, nordic = true))
            assertEquals(name, Level.NONE, classify(name))
        }
        for (name in listOf("Axon", "My AXON unit", "unit-axon3", "AxonBody", "AXON_SIGNAL")) {
            assertEquals(name, Level.CONFIRMED, classify(name))
        }
    }

    // ---- unconfirmed bursts of a rotating address ----

    private fun burst(mac: String, name: String? = null) = BleDetectionContext(
        macAddress = mac,
        deviceName = name,
        rssi = -60,
        serviceUuids = emptyList(),
        manufacturerData = mapOf(BleDetectionHandler.MANUFACTURER_ID_NORDIC to "0102030405"),
        advertisingRate = 40f
    )

    @Test
    fun `a rotating address keeps one unconfirmed burst row per episode`() {
        var now = 1_700_000_000_000L
        handler.trackerClock = { now }
        val unconfirmed = AxonSpikeEvidence.Level.UNCONFIRMED
        val first = handler.checkAdvertisingRateSpike(burst("4A:00:00:00:00:01"), unconfirmed)!!.detection
        assertEquals("4A:00:00:00:00:01", first.macAddress)
        // The same address 30 s later: its own row, as before
        now += 30_000L
        assertEquals("4A:00:00:00:00:01",
            handler.checkAdvertisingRateSpike(burst("4A:00:00:00:00:01"), unconfirmed)!!.detection.macAddress)
        // Rotated: the old address has gone quiet, the new one keeps bursting
        now += 90_000L
        val rotated = handler.checkAdvertisingRateSpike(burst("5B:00:00:00:00:02"), unconfirmed)!!.detection
        assertEquals("4A:00:00:00:00:01", rotated.macAddress)
        assertTrue(rotated.matchedPatterns!!.contains("5B:00:00:00:00:02"))
        assertEquals(AxonSpikeEvidence.UNCONFIRMED_SCORE, rotated.threatScore)
    }

    @Test
    fun `two devices bursting at once and a different advert stay apart`() {
        var now = 1_700_000_000_000L
        handler.trackerClock = { now }
        val unconfirmed = AxonSpikeEvidence.Level.UNCONFIRMED
        handler.checkAdvertisingRateSpike(burst("4A:00:00:00:00:11"), unconfirmed)
        now += 10_000L
        // Still bursting on the first address: a second device
        assertEquals("4A:00:00:00:00:12",
            handler.checkAdvertisingRateSpike(burst("4A:00:00:00:00:12"), unconfirmed)!!.detection.macAddress)
        now += 120_000L
        // Another advert shape (a name) is another device
        assertEquals("4A:00:00:00:00:13",
            handler.checkAdvertisingRateSpike(burst("4A:00:00:00:00:13", name = "Unit 7"), unconfirmed)!!.detection.macAddress)
    }

    @Test
    fun `an episode ends after a pause and two silent episodes are not guessed between`() {
        val episodes = UnconfirmedBurstEpisodes(episodeGapMs = 300_000L, silenceMs = 60_000L)
        assertEquals("A", episodes.rowAddressFor("s", "A", 0L))
        assertEquals("A", episodes.rowAddressFor("s", "B", 70_000L))
        // Long pause: a new episode
        assertEquals("C", episodes.rowAddressFor("s", "C", 70_000L + 300_001L))
        // Two quiet episodes of one shape: which one rotated is not known
        assertEquals("D", episodes.rowAddressFor("t", "D", 0L))
        assertEquals("E", episodes.rowAddressFor("t", "E", 1_000L))
        assertEquals("F", episodes.rowAddressFor("t", "F", 120_000L))
        episodes.clear()
        assertEquals("B", episodes.rowAddressFor("s", "B", 0L))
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
        // Twelve accessories heard three times each: many addresses, none of them single shot,
        // so only the smaller "multiple addresses" bonus
        val steady = handler.analyzeBleSpam(events(36, addresses = 12), "Apple")
        assertEquals(50, steady.threatScore)
        assertFalse(steady.isLikelySpam)
    }

    @Test
    fun `one consistent accessory at an ordinary rate is not spam`() {
        // Field case: one address, one model payload, about 4.5 adverts a second
        val analysis = handler.analyzeBleSpam(events(90, addresses = 1), "Fast Pair")
        assertEquals(55, analysis.threatScore)
        assertFalse(analysis.isLikelySpam)
        assertTrue(analysis.suspicionReasons.none { it.contains("Single source flooding") })
    }

    @Test
    fun `one address cycling model payloads is still spam`() {
        val cycling = events(90, addresses = 1).mapIndexed { i, e -> e.copy(manufacturerData = "071901%02X20".format(i % 40)) }
        val analysis = handler.analyzeBleSpam(cycling, "Apple")
        assertEquals(75, analysis.threatScore)
        assertTrue(analysis.isLikelySpam)
        // No payload to compare: consistency cannot be shown, so it is still counted
        val blank = events(90, addresses = 1).map { it.copy(manufacturerData = "") }
        assertTrue(handler.analyzeBleSpam(blank, "Fast Pair").isLikelySpam)
    }

    @Test
    fun `many repeating devices at an ordinary rate are not spam`() {
        // Field case: 30 addresses, about 7 adverts a second, every address heard repeatedly
        val dense = handler.analyzeBleSpam(events(140, addresses = 30), "Fast Pair")
        assertEquals(65, dense.threatScore)
        assertFalse(dense.isLikelySpam)
        // At a very high rate a dense window still counts
        val fast = handler.analyzeBleSpam(events(200, addresses = 30), "Fast Pair")
        assertEquals(75, fast.threatScore)
        assertTrue(fast.isLikelySpam)
    }

    @Test
    fun `a fast flood is spam with or without rotation`() {
        val oneSource = handler.analyzeBleSpam(events(200, addresses = 1), "Apple")
        assertTrue(oneSource.isLikelySpam)
        val rotating = handler.analyzeBleSpam(events(200, addresses = 200), "Apple")
        assertTrue(rotating.isLikelySpam)
        assertEquals(100, rotating.threatScore)
    }

    private fun context(
        manufacturerData: Map<Int, String> = emptyMap(),
        fastPair: String? = null,
        serviceData: Map<Int, String> = emptyMap()
    ) = BleDetectionContext(
        macAddress = "5B:00:00:00:00:01",
        deviceName = null,
        rssi = -70,
        serviceUuids = emptyList(),
        manufacturerData = manufacturerData,
        advertisingRate = 3f,
        fastPairServiceData = fastPair,
        serviceData16 = serviceData
    )

    @Test
    fun `only Fast Pair service data counts towards Fast Pair spam`() {
        // Google company ID 0x00E0 (Chromecast, Nest, phones) raises no Fast Pair notification
        handler.trackForBleSpam(context(manufacturerData = mapOf(0x00E0 to "0102030405")))
        assertTrue(handler.fastPairAdvertisements["aggregate"].isNullOrEmpty())
        handler.trackForBleSpam(context(fastPair = "00A1B2C3"))
        assertEquals(1, handler.fastPairAdvertisements["aggregate"]!!.size)
    }

    @Test
    fun `an attributed spam row carries none of the trigger packet's data`() {
        val trigger = context(
            manufacturerData = mapOf(0x004C to "1005031C6A"),
            fastPair = "00A1B2C3",
            serviceData = mapOf(0xFE9F to "0000000000")
        )
        val spam = events(35, addresses = 35)
        val result = handler.createBleSpamDetection(
            context = trigger,
            spamType = BleSpamType.FAST_PAIR,
            analysis = handler.analyzeBleSpam(spam, "Fast Pair"),
            attribution = BleSpamAttribution.attribute(spam)
        )
        val raw = result.detection.rawData!!
        assertFalse(raw, raw.contains("FE9F"))
        assertFalse(raw, raw.contains("0x004C"))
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
