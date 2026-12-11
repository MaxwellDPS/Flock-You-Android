package com.flockyou.testmode

import android.util.Log
import com.flockyou.testmode.scanner.MockAudioScanner
import com.flockyou.testmode.scanner.MockBleScanner
import com.flockyou.testmode.scanner.MockCellularScanner
import com.flockyou.testmode.scanner.MockWifiNetwork
import com.flockyou.testmode.scanner.MockWifiScanner
import io.mockk.every
import io.mockk.mockkStatic
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.random.Random
import com.flockyou.scanner.CellularAnomalyType as ScannerAnomalyType
import com.flockyou.testmode.scanner.MockBleDevice as ScannerBleDevice

/** The mock scanners emit the scenario's signal values, jittered only when variation is on. */
class MockScannerSignalVariationTest {

    /** Always the lowest value of the range: variation on then means exactly "minus the spread". */
    private object LowestRandom : Random() {
        override fun nextBits(bitCount: Int): Int = 0
        override fun nextInt(from: Int, until: Int): Int = from
        override fun nextDouble(from: Double, until: Double): Double = from
    }

    private val stoppers = mutableListOf<() -> Unit>()

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.v(any(), any()) } returns 0
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
    }

    @After
    fun tearDown() {
        stoppers.forEach { it() }
        // android.util.Log stays mocked on purpose. The mock scanners emit on
        // Dispatchers.Default; an iteration already running when stop() cancels it can
        // still log after this method returns, and with Log unmocked that throws in a
        // coroutine nobody awaits, which kotlinx-coroutines-test then reports against
        // whichever runTest starts next in the same JVM.
    }

    // ---- BLE ----

    private fun bleScanner(enabled: Boolean) =
        MockBleScanner(SignalVariation(LowestRandom)).apply {
            setRssiVariationEnabled(enabled)
            stoppers += { stop() }
        }

    @Test
    fun `BLE emits the scenario RSSI exactly when variation is off`() = runBlocking {
        val scanner = bleScanner(enabled = false)
        scanner.setMockData(listOf(ScannerBleDevice(name = "Tile", address = "C0:A5:3E:00:00:01", rssi = -70)))
        scanner.start()
        repeat(3) {
            val result = withTimeout(5_000) { scanner.mockResults.first() }
            assertEquals(-70, result.rssi)
        }
        assertFalse(scanner.isRssiVariationEnabled())
    }

    @Test
    fun `BLE emits a varied RSSI when variation is on`() = runBlocking {
        val scanner = bleScanner(enabled = true)
        scanner.setMockData(listOf(ScannerBleDevice(name = "Tile", address = "C0:A5:3E:00:00:01", rssi = -70)))
        scanner.start()
        val result = withTimeout(5_000) { scanner.mockResults.first() }
        assertEquals(-70 - SignalVariation.RSSI_SPREAD_DBM, result.rssi)
        // the scenario device itself is not rewritten
        assertEquals(-70, result.device.rssi)
    }

    @Test
    fun `BLE default scanner varies within the spread`() {
        val scanner = MockBleScanner()
        assertTrue(scanner.isRssiVariationEnabled())
        val device = ScannerBleDevice(name = "Tile", address = "C0:A5:3E:00:00:01", rssi = -70)
        val values = (1..300).map { scanner.emittedRssi(device) }
        assertTrue(values.all { it in -75..-65 })
        assertTrue(values.toSet().size > 1)
        scanner.setRssiVariationEnabled(false)
        assertTrue((1..50).all { scanner.emittedRssi(device) == -70 })
    }

    // ---- WiFi ----
    // android.net.wifi.ScanResult cannot be built on the JVM, so the emitted list is empty in
    // unit tests; the RSSI the scanner writes into each result is checked directly.

    @Test
    fun `WiFi uses the scenario RSSI exactly when variation is off`() {
        val scanner = MockWifiScanner(SignalVariation(LowestRandom))
        scanner.setSignalVariationEnabled(false)
        val network = MockWifiNetwork(ssid = "Flock-1A2B", bssid = "B4:1E:52:00:00:01", rssi = -55)
        repeat(10) { assertEquals(-55, scanner.emittedRssi(network)) }
        assertFalse(scanner.isSignalVariationEnabled())
    }

    @Test
    fun `WiFi varies the RSSI when variation is on`() {
        val scripted = MockWifiScanner(SignalVariation(LowestRandom))
        val network = MockWifiNetwork(ssid = "Flock-1A2B", bssid = "B4:1E:52:00:00:01", rssi = -55)
        assertEquals(-60, scripted.emittedRssi(network))

        val default = MockWifiScanner()
        assertTrue(default.isSignalVariationEnabled())
        val values = (1..300).map { default.emittedRssi(network) }
        assertTrue(values.all { it in -60..-50 })
        assertTrue(values.toSet().size > 1)
    }

    // ---- Cellular ----

    private fun cellularScanner(enabled: Boolean) =
        MockCellularScanner(SignalVariation(LowestRandom)).apply {
            setSignalVariation(enabled)
            stoppers += { stop() }
        }

    private fun stingray(signal: Int) = MockCellularState(
        cellId = 999999, lac = 65535, mcc = 310, mnc = 260,
        signalStrength = signal, networkType = "GSM",
        anomalyType = CellularAnomalyType.ENCRYPTION_DOWNGRADE
    )

    @Test
    fun `cellular reports the scenario signal exactly when variation is off`() = runBlocking {
        val scanner = cellularScanner(enabled = false)
        scanner.setMockData(stingray(-45))
        scanner.start()
        val anomalies = withTimeout(5_000) { scanner.anomalies.first { it.isNotEmpty() } }
        assertTrue(anomalies.all { it.signalStrength == -45 })
        assertFalse(scanner.isSignalVariationEnabled())
    }

    @Test
    fun `cellular reports a varied signal when variation is on`() = runBlocking {
        val scanner = cellularScanner(enabled = true)
        scanner.setMockData(stingray(-45))
        scanner.start()
        val anomalies = withTimeout(5_000) { scanner.anomalies.first { it.isNotEmpty() } }
        assertTrue(anomalies.all { it.signalStrength == -45 - SignalVariation.CELLULAR_SPREAD_DBM })
    }

    @Test
    fun `cellular anomaly set follows the scenario value, not the jitter`() = runBlocking {
        // -45 is "too strong" (> -50) in the scenario; jittered down to -50 it still is reported
        val strong = cellularScanner(enabled = true)
        strong.setMockData(stingray(-45))
        strong.start()
        val strongTypes = withTimeout(5_000) { strong.anomalies.first { it.isNotEmpty() } }.map { it.type }.toSet()
        assertTrue(ScannerAnomalyType.SIGNAL_TOO_STRONG in strongTypes)

        val off = cellularScanner(enabled = false)
        off.setMockData(stingray(-45))
        off.start()
        val offTypes = withTimeout(5_000) { off.anomalies.first { it.isNotEmpty() } }.map { it.type }.toSet()
        assertEquals(offTypes, strongTypes)
    }

    // ---- Ultrasonic ----

    private fun audioScanner(enabled: Boolean) =
        MockAudioScanner(SignalVariation(LowestRandom)).apply {
            setAmplitudeVariation(enabled)
            stoppers += { stop() }
        }

    private val beacon = MockAudioBeacon(
        frequencyHz = 18_000, amplitudeDb = -30.0, durationMs = 500, beaconType = MockAudioBeacon.TYPE_AD_TRACKING
    )

    @Test
    fun `ultrasonic emits the scenario amplitude and a fixed confidence when variation is off`() = runBlocking {
        val scanner = audioScanner(enabled = false)
        scanner.setMockBeacons(listOf(beacon))
        scanner.start()
        val detection = withTimeout(5_000) { scanner.detections.first() }
        assertEquals(-30.0, detection.amplitudeDb, 0.0)
        assertEquals(0.85, detection.confidence, 0.0)
        assertFalse(scanner.isAmplitudeVariationEnabled())
    }

    @Test
    fun `ultrasonic varies the amplitude when variation is on`() = runBlocking {
        val scanner = audioScanner(enabled = true)
        scanner.setMockBeacons(listOf(beacon))
        scanner.start()
        val detection = withTimeout(5_000) { scanner.detections.first() }
        assertEquals(-30.0 - SignalVariation.AMPLITUDE_SPREAD_DB, detection.amplitudeDb, 0.0)
        assertEquals(0.75, detection.confidence, 1e-9)
    }
}
