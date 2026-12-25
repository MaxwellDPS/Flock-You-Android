package com.flockyou.data.repository

import android.util.Log
import com.flockyou.ai.EnrichedDetectorData
import com.flockyou.shannon.ShannonAnomaly
import com.flockyou.shannon.ShannonAnomalyType
import com.flockyou.shannon.ShannonSeverity
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class DetectorReadingsCodecTest {

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
    }

    @After
    fun tearDown() = unmockkStatic(Log::class)

    private val satellite = EnrichedDetectorData.Satellite(
        detectorType = "NTN", metadata = mapOf("a" to "b"), signalCharacteristics = emptyMap(),
        riskIndicators = listOf("forced"), timestamp = 5L
    )

    private val rf = EnrichedDetectorData.RfEnvironment(
        anomalyType = "x", anomalyConfidence = "y", anomalyDescription = "z", contributingFactors = listOf("f"),
        totalNetworks = 3, hiddenNetworkCount = 1, avgSignalStrength = -60, signalVariance = Float.NaN,
        suspiciousPatterns = emptyList(), rfThreatScore = 40, hiddenNetworkAnalysis = null,
        environmentStatus = null, falsePositiveLikelihood = 50f, fpIndicators = emptyList()
    )

    @Test
    fun `every readings type has a stored name`() {
        val types = EnrichedDetectorData::class.java.declaredClasses
            .filter { EnrichedDetectorData::class.java.isAssignableFrom(it) }.toSet()
        assertEquals(types, DetectorReadingsCodec.KINDS.values.toSet())
    }

    @Test
    fun `readings survive a round trip, including enums and NaN`() {
        val shannon = EnrichedDetectorData.Shannon(
            ShannonAnomaly("id", 1L, ShannonAnomalyType.values().first(), ShannonSeverity.values().first(), 0.5f, "d")
        )
        for (data in listOf(satellite, rf, shannon)) {
            assertEquals(data, DetectorReadingsCodec.decode(DetectorReadingsCodec.encode("d1", data, 9L)!!))
        }
    }

    @Test
    fun `readings written with other fields are ignored instead of read with nulls`() {
        val row = DetectorReadingsCodec.encode("d1", satellite, 9L)!!
        assertNull(DetectorReadingsCodec.decode(row.copy(layout = "older", json = "{}")))
    }

    @Test
    fun `an unknown kind is never turned into a class`() {
        val row = DetectorReadingsCodec.encode("d1", satellite, 9L)!!
        assertNull(DetectorReadingsCodec.decode(row.copy(kind = "com.flockyou.ai.EnrichedDetectorData\$Satellite")))
    }

    @Test
    fun `oversized readings are not stored`() {
        val big = satellite.copy(riskIndicators = listOf("x".repeat(DetectorReadingsCodec.MAX_JSON_CHARS)))
        assertNull(DetectorReadingsCodec.encode("d1", big, 9L))
    }

    @Test
    fun `the layout differs between types and is stable`() {
        val layouts = DetectorReadingsCodec.KINDS.values.map(DetectorReadingsCodec::layoutOf)
        assertEquals(layouts.size, layouts.toSet().size)
        assertEquals(layouts, DetectorReadingsCodec.KINDS.values.map(DetectorReadingsCodec::layoutOf))
        assertNotEquals("", layouts.first())
    }

    @Test
    fun `a failing database never reaches the caller`() = runTest {
        val dao = mockk<DetectorReadingsDao>()
        coEvery { dao.get(any()) } throws IllegalStateException("closed")
        coEvery { dao.saveIfDetectionExists(any(), any(), any(), any(), any()) } throws IllegalStateException("closed")
        val store = DetectorReadingsStore { dao }
        store.save("d1", satellite)
        assertNull(store.load("d1"))
        coVerify(exactly = 1) { dao.saveIfDetectionExists("d1", "satellite", any(), any(), any()) }
    }
}
