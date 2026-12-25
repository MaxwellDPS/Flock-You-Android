package com.flockyou.service

import android.util.Log
import com.flockyou.ai.BleAnalysisData
import com.flockyou.ai.BleDeviceCategory
import com.flockyou.ai.DescriptionGenerator
import com.flockyou.ai.EnrichedDataCache
import com.flockyou.ai.EnrichedDetectorData
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.DetectorReadingsStore
import com.flockyou.detection.handler.BleDetectionContext
import com.flockyou.detection.handler.TrackerAnalysis
import com.flockyou.detection.handler.bleCategoryOf
import com.flockyou.detection.handler.bleReadings
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DetectorReadingsHooksTest {

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
    }

    @After
    fun tearDown() = unmockkStatic(Log::class)

    private val row = Detection(
        protocol = DetectionProtocol.BLUETOOTH_LE, detectionMethod = DetectionMethod.AIRTAG_DETECTED,
        deviceType = DeviceType.AIRTAG, macAddress = "D8:00:00:00:00:01", rssi = -60,
        signalStrength = SignalStrength.GOOD, threatLevel = ThreatLevel.MEDIUM, threatScore = 55
    )
    private val context = BleDetectionContext(
        macAddress = "D8:00:00:00:00:01", deviceName = null, rssi = -60, serviceUuids = emptyList(),
        manufacturerData = emptyMap(), advertisingRate = 1f, timestamp = 1L, latitude = 10.0, longitude = 20.0
    )

    private fun tracker(following: Boolean, passing: Boolean = false) = TrackerAnalysis(
        macAddress = "D8:00:00:00:00:01", deviceType = DeviceType.AIRTAG, distinctLocationsCount = 4,
        isFollowingUser = following, durationMinutes = 90, averageRssi = -58, rssiVariance = 4.0,
        rssiSampleCount = 12, isPossessionSignal = true, isPassingBy = passing, suspicionScore = 80,
        suspicionReasons = listOf("raw")
    )

    private fun ble(following: Boolean): EnrichedDetectorData.Ble =
        EnrichedDetectorData.Ble(bleReadings(context, row, tracker(following), 7, listOf("worded")))

    @Test
    fun `tracker readings carry the measurements and the row's wording`() {
        val a: BleAnalysisData = ble(following = true).analysis
        assertTrue(a.isTrackerDevice && a.isFollowingUser && a.isPossessionSignal)
        assertEquals(4, a.distinctLocationCount)
        assertEquals(7, a.trackerSightingCount)
        assertEquals(listOf("worded"), a.suspicionReasons)
        assertNull(a.estimatedDistanceMeters)
        assertEquals(BleDeviceCategory.CONSUMER_TRACKER, a.deviceCategory)
    }

    @Test
    fun `readings never change the false-positive estimate`() {
        for (passing in listOf(true, false)) {
            val with = EnrichedDetectorData.Ble(bleReadings(context, row, tracker(following = false, passing = passing)))
            assertEquals(
                DescriptionGenerator.estimateFalsePositiveLikelihood(row, null),
                DescriptionGenerator.estimateFalsePositiveLikelihood(row, with)
            )
        }
    }

    @Test
    fun `police vehicles and unknown equipment are not called smart home devices`() {
        assertEquals(BleDeviceCategory.LAW_ENFORCEMENT, bleCategoryOf(DeviceType.POLICE_VEHICLE))
        assertEquals(BleDeviceCategory.UNKNOWN, bleCategoryOf(DeviceType.SURVEILLANCE_INFRASTRUCTURE))
        assertEquals(BleDeviceCategory.SMART_HOME, bleCategoryOf(DeviceType.RING_DOORBELL))
    }

    @Test
    fun `a re-sighting refreshes readings but keeps the evidence of a raised row`() {
        assertTrue(replacesReadings(null, ble(false)))
        assertTrue(replacesReadings(ble(false), ble(true)))
        assertTrue(replacesReadings(ble(true), ble(true)))
        assertFalse(replacesReadings(ble(true), ble(false)))
        val other = EnrichedDetectorData.Satellite("NTN", emptyMap(), emptyMap(), emptyList(), 1L)
        assertFalse(replacesReadings(other, ble(true)))
    }

    @Test
    fun `persist writes at most once per interval and only what is cached`() = runTest {
        val store = mockk<DetectorReadingsStore>(relaxed = true)
        val cache = EnrichedDataCache(store)
        cache.persist("d1")
        coVerify(exactly = 0) { store.save(any(), any()) }

        cache.put("d1", ble(true))
        cache.persist("d1", minIntervalMs = READINGS_REFRESH_MS)
        cache.persist("d1", minIntervalMs = READINGS_REFRESH_MS)
        coVerify(exactly = 1) { store.save("d1", any()) }
        cache.persist("d1") // a raised row is always written
        coVerify(exactly = 2) { store.save("d1", any()) }
    }

    @Test
    fun `load prefers memory, then the database, and keeps no copy`() = runTest {
        val stored = ble(true)
        val store = mockk<DetectorReadingsStore>()
        coEvery { store.load("d1") } returns stored
        val cache = EnrichedDataCache(store)
        assertEquals(stored, cache.load("d1"))
        assertNull(cache.get("d1"))
        val newer = ble(false)
        cache.put("d1", newer)
        assertEquals(newer, cache.load("d1"))
    }

    @Test
    fun `signal variance is measured, not guessed`() {
        assertEquals(0f, signalVarianceOf(listOf(-60)), 0f)
        assertEquals(25f, signalVarianceOf(listOf(-60, -70)), 0.001f)
    }
}
