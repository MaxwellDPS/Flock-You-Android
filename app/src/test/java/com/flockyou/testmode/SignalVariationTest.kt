package com.flockyou.testmode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SignalVariationTest {

    /** Always returns the lowest value of the requested range. */
    private object LowestRandom : Random() {
        override fun nextBits(bitCount: Int): Int = 0
        override fun nextInt(from: Int, until: Int): Int = from
        override fun nextDouble(from: Double, until: Double): Double = from
    }

    /** Always returns the highest value of the requested range. */
    private object HighestRandom : Random() {
        override fun nextBits(bitCount: Int): Int = 0
        override fun nextInt(from: Int, until: Int): Int = until - 1
        override fun nextDouble(from: Double, until: Double): Double = Math.nextDown(until)
    }

    private fun off(random: Random = Random(1)) = SignalVariation(random).apply { enabled = false }

    @Test
    fun `variation is on by default, like TestModeConfig`() {
        assertTrue(SignalVariation().enabled)
        assertTrue(TestModeConfig().simulateSignalVariation)
    }

    @Test
    fun `off returns every value unchanged`() {
        val variation = off()
        for (rssi in listOf(-120, -100, -99, -75, -50, -10, -1, 0, 5, -127)) {
            repeat(20) { assertEquals(rssi, variation.rssi(rssi)) }
            repeat(20) { assertEquals(rssi, variation.cellularDbm(rssi)) }
        }
        for (db in listOf(-90.0, -30.0, -25.5, -1.0, 0.0)) {
            repeat(20) { assertEquals(db, variation.amplitudeDb(db), 0.0) }
        }
        repeat(20) { assertEquals(0.85, variation.confidence(0.85), 0.0) }
    }

    @Test
    fun `off does not consume the random source`() {
        val counting = object : Random() {
            var calls = 0
            override fun nextBits(bitCount: Int): Int { calls++; return 0 }
        }
        val variation = off(counting)
        variation.rssi(-60); variation.cellularDbm(-80); variation.amplitudeDb(-30.0); variation.confidence(0.85)
        assertEquals(0, counting.calls)
    }

    @Test
    fun `on keeps rssi within the spread of the scenario value and varies it`() {
        val variation = SignalVariation(Random(42))
        val values = (1..500).map { variation.rssi(-65) }
        assertTrue(values.all { it in -70..-60 })
        assertEquals((-70..-60).toSet(), values.toSet())
    }

    @Test
    fun `on reaches exactly plus and minus the spread`() {
        assertEquals(-70, SignalVariation(LowestRandom).rssi(-65))
        assertEquals(-60, SignalVariation(HighestRandom).rssi(-65))
        assertEquals(-85, SignalVariation(LowestRandom).cellularDbm(-80))
        assertEquals(-75, SignalVariation(HighestRandom).cellularDbm(-80))
        assertEquals(-33.0, SignalVariation(LowestRandom).amplitudeDb(-30.0), 0.0)
        assertTrue(SignalVariation(HighestRandom).amplitudeDb(-30.0) <= -27.0)
        assertTrue(SignalVariation(HighestRandom).amplitudeDb(-30.0) > -27.001)
    }

    @Test
    fun `same seed gives the same sequence`() {
        val a = SignalVariation(Random(7))
        val b = SignalVariation(Random(7))
        assertEquals((1..50).map { a.rssi(-60) }, (1..50).map { b.rssi(-60) })
    }

    @Test
    fun `rssi is clamped at the weak and strong ends`() {
        assertEquals(SignalVariation.RSSI_MIN_DBM, SignalVariation(LowestRandom).rssi(-97))
        assertEquals(SignalVariation.RSSI_MIN_DBM, SignalVariation(LowestRandom).rssi(-99))
        assertEquals(SignalVariation.RSSI_MAX_DBM, SignalVariation(HighestRandom).rssi(-12))
        assertEquals(SignalVariation.RSSI_MAX_DBM, SignalVariation(HighestRandom).rssi(-10))
    }

    @Test
    fun `varied rssi is always a real measurement for the app`() {
        val variation = SignalVariation(Random(3))
        for (base in SignalVariation.RSSI_MIN_DBM..SignalVariation.RSSI_MAX_DBM) {
            repeat(50) {
                val rssi = variation.rssi(base)
                assertTrue("$base -> $rssi", com.flockyou.service.WifiRssi.isMeasured(rssi))
                assertTrue(rssi < 0)
                assertNotEquals(com.flockyou.service.WifiRssi.UNKNOWN_STORED_VALUE, rssi)
                // -100 is RemoteIdDetectionFactory.NO_RSSI, -127 is WifiInfo.INVALID_RSSI
                assertTrue(rssi > -100)
                assertTrue(kotlin.math.abs(rssi - base) <= SignalVariation.RSSI_SPREAD_DBM)
            }
        }
    }

    @Test
    fun `scenario value outside the valid window is passed through unchanged`() {
        val variation = SignalVariation(LowestRandom)
        assertEquals(0, variation.rssi(0))
        assertEquals(-127, variation.rssi(-127))
        assertEquals(-100, variation.rssi(-100))
        assertEquals(-9, variation.rssi(-9))
        assertEquals(-121, variation.cellularDbm(-121))
        assertEquals(-39, variation.cellularDbm(-39))
        assertEquals(0.0, variation.amplitudeDb(0.0), 0.0)
        assertEquals(-95.0, variation.amplitudeDb(-95.0), 0.0)
    }

    @Test
    fun `cellular dBm is clamped at both ends`() {
        assertEquals(SignalVariation.CELLULAR_MIN_DBM, SignalVariation(LowestRandom).cellularDbm(-118))
        assertEquals(SignalVariation.CELLULAR_MAX_DBM, SignalVariation(HighestRandom).cellularDbm(-42))
        val variation = SignalVariation(Random(9))
        for (base in SignalVariation.CELLULAR_MIN_DBM..SignalVariation.CELLULAR_MAX_DBM) {
            repeat(20) {
                val dbm = variation.cellularDbm(base)
                assertTrue(dbm in SignalVariation.CELLULAR_MIN_DBM..SignalVariation.CELLULAR_MAX_DBM)
                assertTrue(kotlin.math.abs(dbm - base) <= SignalVariation.CELLULAR_SPREAD_DBM)
            }
        }
    }

    @Test
    fun `amplitude stays negative and never rounds to the stored unknown value`() {
        assertEquals(SignalVariation.AMPLITUDE_MAX_DB, SignalVariation(HighestRandom).amplitudeDb(-2.0), 0.0)
        assertEquals(SignalVariation.AMPLITUDE_MIN_DB, SignalVariation(LowestRandom).amplitudeDb(-89.0), 0.0)
        val variation = SignalVariation(Random(11))
        for (base in listOf(-90.0, -60.0, -30.0, -25.0, -3.0, -1.0)) {
            repeat(200) {
                val db = variation.amplitudeDb(base)
                assertTrue(db <= -1.0 && db >= -90.0)
                assertTrue(db.toInt() < 0)
                assertTrue(kotlin.math.abs(db - base) <= SignalVariation.AMPLITUDE_SPREAD_DB)
            }
        }
    }

    @Test
    fun `scenario beacons stay above the detector's minimum amplitude when varied`() {
        // UltrasonicDetectionHandler threshold: min amplitude -35 dB
        val variation = SignalVariation(LowestRandom)
        val provider = TestScenarioProvider()
        val beacons = provider.getAllScenarios().flatMap { provider.getScenarioData(it).audioBeacons }
        assertTrue(beacons.isNotEmpty())
        beacons.forEach { assertTrue(variation.amplitudeDb(it.amplitudeDb) >= -35.0) }
    }

    @Test
    fun `confidence stays a probability`() {
        assertEquals(0.0, SignalVariation(LowestRandom).confidence(0.05), 0.0)
        assertTrue(SignalVariation(HighestRandom).confidence(0.95) <= 1.0)
        val variation = SignalVariation(Random(5))
        repeat(200) { assertTrue(variation.confidence(0.85) in 0.75..0.95) }
    }

    @Test
    fun `toggling applies to the next value`() {
        val variation = SignalVariation(LowestRandom)
        assertEquals(-70, variation.rssi(-65))
        variation.enabled = false
        assertEquals(-65, variation.rssi(-65))
        variation.enabled = true
        assertEquals(-70, variation.rssi(-65))
    }

    @Test
    fun `scenario data is the same on every build`() {
        // Names and MACs are randomised per build; signal values are not. The provider used to jitter RSSI when the scenario was built, regardless of the setting
        val provider = TestScenarioProvider()
        for (scenario in provider.getAllScenarios()) {
            val first = provider.getScenarioData(scenario)
            val second = provider.getScenarioData(scenario)
            assertEquals(first.wifiNetworks.map { it.rssi }, second.wifiNetworks.map { it.rssi })
            assertEquals(first.bleDevices.map { it.rssi }, second.bleDevices.map { it.rssi })
            assertEquals(first.cellularState?.signalStrength, second.cellularState?.signalStrength)
            assertEquals(first.audioBeacons.map { it.amplitudeDb }, second.audioBeacons.map { it.amplitudeDb })
        }
    }
}
