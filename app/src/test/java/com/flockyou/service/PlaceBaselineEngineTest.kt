package com.flockyou.service

import android.util.Log
import com.flockyou.baseline.BaselineAssessment
import com.flockyou.baseline.BaselineIdentity
import com.flockyou.baseline.BaselineSnapshot
import com.flockyou.baseline.BaselineStatus
import com.flockyou.baseline.BaselineTestData
import com.flockyou.baseline.BaselineTestData.AWAY_LAT
import com.flockyou.baseline.BaselineTestData.AWAY_LON
import com.flockyou.baseline.BaselineTestData.HOME_LAT
import com.flockyou.baseline.BaselineTestData.HOME_LON
import com.flockyou.baseline.BaselineTestData.MINUTE
import com.flockyou.baseline.BaselineTestData.NOW
import com.flockyou.baseline.BaselineTestData.ble
import com.flockyou.baseline.BaselineTestData.home
import com.flockyou.baseline.BaselineTestData.keysOf
import com.flockyou.baseline.BaselineTestData.wifi
import com.flockyou.baseline.IdentityKind
import com.flockyou.baseline.LearningBatch
import com.flockyou.baseline.PlaceBaselineSettings
import com.flockyou.data.PlaceBaselineRepository
import com.flockyou.data.model.DeviceType
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaceBaselineEngineTest {

    private val store = MutableStateFlow(BaselineSnapshot())
    private val batches = mutableListOf<LearningBatch>()
    private val repository = mockk<PlaceBaselineRepository>()
    private lateinit var engine: PlaceBaselineEngine

    private fun fix(
        lat: Double = HOME_LAT,
        lon: Double = HOME_LON,
        at: Long = NOW,
        accuracy: Float? = 20f,
        speed: Float? = 0f
    ) = PlaceFix(lat, lon, accuracy, at, speed)

    /** Deliver [fix] at the moment it was taken. */
    private fun deliver(fix: PlaceFix) = engine.onLocation(fix, fix.receivedAt)

    private val cellA = BaselineIdentity.ofCell("262", "01", 4711, "123456", "5G")!!
    private val cellB = BaselineIdentity.ofCell("262", "01", 4711, "999999", "5G")!!

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { repository.snapshot } returns store
        coEvery { repository.applyLearning(any(), any()) } answers {
            batches += firstArg<LearningBatch>()
            true
        }
        engine = PlaceBaselineEngine(repository)
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    /** Run [block] with the engine collecting [snapshot]. */
    private fun withEngine(snapshot: BaselineSnapshot, block: suspend () -> Unit) = runTest(UnconfinedTestDispatcher()) {
        store.value = snapshot
        val job = engine.start(backgroundScope)
        assertEquals(snapshot, engine.snapshot)
        block()
        job.cancel()
    }

    // ==================== Fix quality ====================

    @Test
    fun `coarse and invalid fixes are not usable`() {
        deliver(fix())
        assertNotNull(engine.usableFix(NOW))
        deliver(fix(accuracy = null))
        assertNotNull(engine.usableFix(NOW))
        deliver(fix(accuracy = PlaceBaselineEngine.MAX_FIX_ACCURACY_M + 1))
        assertNull(engine.usableFix(NOW))
        deliver(fix(lat = 0.0, lon = 0.0))
        assertNull(engine.usableFix(NOW))
        // A fix "from the future" (clock change) is not trusted either
        deliver(fix(at = NOW + MINUTE))
        assertNull(engine.usableFix(NOW))
    }

    @Test
    fun `a coarse fix replaces a good one instead of being ignored`() {
        deliver(fix())
        // The device moved and only a coarse position is known: where it is now is unknown
        deliver(fix(lat = AWAY_LAT, lon = AWAY_LON, at = NOW + MINUTE, accuracy = 900f))
        assertNull(engine.usableFix(NOW + MINUTE))
    }

    @Test
    fun `an old fix stays usable while the device has not moved`() {
        // No cell information at all: only "location is on" and the age limit apply
        deliver(fix())
        assertNotNull(engine.usableFix(NOW + PlaceBaselineEngine.MAX_FIX_AGE_MS))
        assertNotNull(engine.usableFix(NOW + 3 * 60 * MINUTE))
        assertNotNull(engine.usableFix(NOW + PlaceBaselineEngine.MAX_STATIONARY_AGE_MS))
        assertNull(engine.usableFix(NOW + PlaceBaselineEngine.MAX_STATIONARY_AGE_MS + 1))
    }

    @Test
    fun `an old fix is dropped when location was switched off`() {
        deliver(fix())
        engine.isLocationEnabled = { false }
        // Still fresh: fine
        assertNotNull(engine.usableFix(NOW + MINUTE))
        // Old: no update could have arrived, so it proves nothing
        assertNull(engine.usableFix(NOW + 60 * MINUTE))
    }

    @Test
    fun `an old fix is dropped when the phone is on a different, unknown cell`() {
        engine.servingCell = { cellA }
        deliver(fix())
        assertNotNull(engine.usableFix(NOW + 60 * MINUTE))

        // Moved without a fix (underground, indoors): the serving cell gives it away
        engine.servingCell = { cellB }
        assertNull(engine.usableFix(NOW + 60 * MINUTE))
        // A fresh fix is never doubted because of the cell
        assertNotNull(engine.usableFix(NOW + MINUTE))

        // Cell information lost (no service): cannot be corroborated any more
        engine.servingCell = { null }
        assertNull(engine.usableFix(NOW + 60 * MINUTE))
    }

    @Test
    fun `a cell learned at the place keeps an old fix usable`() {
        val learned = BaselineSnapshot(
            places = listOf(home),
            baselines = mapOf(
                "home" to BaselineTestData.matureBaseline(
                    entries = listOf(BaselineTestData.baselineEntry(cellB.keys).copy(kind = IdentityKind.CELL))
                )
            )
        )
        engine.servingCell = { cellA }
        withEngine(learned) {
            deliver(fix())
            // Phones hop between the towers around a building
            engine.servingCell = { cellB }
            assertNotNull(engine.usableFix(NOW + 60 * MINUTE))
        }
        // The same hop away from any place is not accepted
        withEngine(learned) {
            engine.servingCell = { cellA }
            deliver(fix(lat = AWAY_LAT, lon = AWAY_LON, at = NOW + 120 * MINUTE))
            engine.servingCell = { cellB }
            assertNull(engine.usableFix(NOW + 180 * MINUTE))
        }
    }

    @Test
    fun `a fix that was already old when delivered is never extended`() {
        // The cached "last known" value handed out when updates start
        engine.onLocation(fix(at = NOW - 30 * MINUTE), NOW)
        assertNull(engine.usableFix(NOW))
        assertNull(engine.usableFix(NOW + MINUTE))
    }

    @Test
    fun `appearing cell information does not validate an old fix`() {
        deliver(fix())
        engine.servingCell = { cellA }
        assertNull(engine.usableFix(NOW + 60 * MINUTE))
    }

    // ==================== Assessment ====================

    @Test
    fun `assess answers no baseline without places, without a fix and with a stale fix`() {
        val detection = wifi()
        // No snapshot collected yet
        assertSame(BaselineAssessment.NONE, engine.assess(detection, NOW))

        withEngine(BaselineTestData.snapshotWithBaseline(detection)) {
            // No fix yet
            assertSame(BaselineAssessment.NONE, engine.assess(detection, NOW))
            deliver(fix())
            assertTrue(engine.assess(detection, NOW).suppressible)
            // Still there an hour later (no update means no movement)...
            assertTrue(engine.assess(detection, NOW + 60 * MINUTE).suppressible)
            // ...but a fix from yesterday says nothing about where the device is
            assertSame(BaselineAssessment.NONE, engine.assess(detection, NOW + 24 * 60 * MINUTE))
        }
    }

    @Test
    fun `assess uses the device position, not the detection's stored one`() {
        // Location storage disabled: the stored detection has no coordinates
        val detection = wifi(lat = null, lon = null)
        withEngine(BaselineTestData.snapshotWithBaseline(detection)) {
            deliver(fix())
            assertTrue(engine.assess(detection, NOW).suppressible)
            deliver(fix(lat = AWAY_LAT, lon = AWAY_LON, at = NOW + MINUTE))
            assertFalse(engine.assess(detection, NOW + MINUTE).suppressible)
        }
    }

    @Test
    fun `assess passes escalations through as not suppressible`() {
        val detection = wifi()
        withEngine(BaselineTestData.snapshotWithBaseline(detection)) {
            deliver(fix())
            val escalated = engine.assess(detection, NOW, isEscalation = true)
            assertEquals(BaselineStatus.BASELINE, escalated.status)
            assertFalse(escalated.suppressible)
        }
    }

    // ==================== Learning ====================

    @Test
    fun `a sighting at a place is written with presence on the next flush`() {
        val detection = wifi()
        withEngine(BaselineSnapshot(places = listOf(home))) {
            deliver(fix())
            engine.observe(detection, NOW)
            engine.observe(detection, NOW + 1000)
            assertTrue(batches.isEmpty())
            engine.flush()

            val batch = batches.single()
            val sighting = batch.sightings.single()
            assertEquals("home", sighting.placeId)
            assertEquals(keysOf(detection), sighting.keys)
            assertEquals(detection.id, sighting.detectionId)
            assertEquals(NOW + 1000, sighting.timestamp)
            assertEquals(listOf("home"), batch.presence.map { it.placeId })
            assertTrue(batch.away.isEmpty())

            // Nothing new: nothing is written
            engine.flush()
            assertEquals(1, batches.size)
        }
    }

    @Test
    fun `nothing is learned or written while learning is not allowed, and assessment still works`() {
        val detection = wifi()
        withEngine(BaselineTestData.snapshotWithBaseline(detection)) {
            deliver(fix())
            // Collected while allowed, then ephemeral mode is switched on before the flush
            engine.observe(detection, NOW)
            engine.isLearningAllowed = { false }
            engine.flush()
            assertTrue(batches.isEmpty())
            // Nothing new is collected either
            engine.observe(detection, NOW + 1000)
            engine.tick(NOW + 10 * MINUTE)
            engine.isLearningAllowed = { true }
            engine.flush()
            assertTrue(batches.isEmpty())
            // What was learned before is still used
            engine.isLearningAllowed = { false }
            assertTrue(engine.assess(detection, NOW).suppressible)
        }
    }

    @Test
    fun `nothing is learned without a usable fix, at a paused place, or from test mode`() {
        val detection = wifi()
        withEngine(BaselineSnapshot(places = listOf(home.copy(learningPaused = true)))) {
            engine.observe(detection, NOW) // no fix
            deliver(fix())
            engine.observe(detection, NOW) // paused
            engine.flush()
            assertTrue(batches.isEmpty())
        }
        withEngine(BaselineSnapshot(places = listOf(home))) {
            deliver(fix(at = NOW + 10 * MINUTE))
            engine.flush()
            batches.clear()
            engine.observe(wifi(matchedPatterns = "[TEST_MODE]"), NOW + 10 * MINUTE)
            engine.observe(wifi(bssid = null), NOW + 10 * MINUTE) // no identity
            engine.flush()
            assertTrue(batches.isEmpty())
        }
    }

    @Test
    fun `a tracker seen clearly away from every place is remembered`() {
        val tile = ble(type = DeviceType.TILE_TRACKER)
        val camera = wifi()
        withEngine(BaselineSnapshot(places = listOf(home))) {
            deliver(fix(lat = AWAY_LAT, lon = AWAY_LON))
            engine.observe(tile, NOW)
            engine.observe(camera, NOW) // not a tracker: nothing to remember
            engine.flush()

            val batch = batches.single()
            assertEquals(keysOf(tile).toSet(), batch.away.keys)
            assertTrue(batch.sightings.isEmpty())
        }
    }

    @Test
    fun `a tracker just outside a place is neither learned nor marked away`() {
        val tile = ble(type = DeviceType.TILE_TRACKER)
        withEngine(BaselineSnapshot(places = listOf(home))) {
            // About 222 m from the centre: outside the radius, inside the away margin
            deliver(fix(lat = HOME_LAT + 0.002))
            engine.observe(tile, NOW)
            engine.flush()
            assertTrue(batches.isEmpty())
        }
    }

    // ==================== Location ticks ====================

    @Test
    fun `location ticks record presence and the serving cell, at most every five minutes`() {
        engine.servingCell = { cellA }
        withEngine(BaselineSnapshot(places = listOf(home))) {
            deliver(fix(at = NOW))
            deliver(fix(at = NOW + MINUTE))
            engine.flush()
            val first = batches.single()
            assertEquals(NOW, first.presence.single().timestamp)
            assertEquals(IdentityKind.CELL, first.sightings.single().kind)
            assertNull(first.sightings.single().detectionId)

            // Within the tick interval: nothing more
            deliver(fix(at = NOW + 2 * MINUTE))
            engine.flush()
            assertEquals(1, batches.size)

            deliver(fix(at = NOW + PlaceBaselineEngine.TICK_INTERVAL_MS))
            engine.flush()
            assertEquals(2, batches.size)

            // Without a new fix (the device is not moving) the timer keeps presence going
            engine.tick(NOW + 60 * MINUTE)
            engine.flush()
            assertEquals(3, batches.size)
            assertEquals(NOW + 60 * MINUTE, batches.last().presence.single().timestamp)
        }
    }

    @Test
    fun `dwell is only sampled when suggestions are on, away from places and standing still`() {
        withEngine(BaselineSnapshot(places = listOf(home))) {
            deliver(fix(lat = AWAY_LAT, lon = AWAY_LON))
            engine.flush()
            assertTrue(batches.isEmpty())
        }
        val suggesting = BaselineSnapshot(places = listOf(home), settings = PlaceBaselineSettings(suggestPlaces = true))
        withEngine(suggesting) {
            // Driving
            deliver(fix(lat = AWAY_LAT, lon = AWAY_LON, at = NOW + 10 * MINUTE, speed = 15f))
            engine.flush()
            assertTrue(batches.isEmpty())
            // Standing still
            deliver(fix(lat = AWAY_LAT, lon = AWAY_LON, at = NOW + 20 * MINUTE))
            // At home: presence, never dwell
            deliver(fix(at = NOW + 30 * MINUTE))
            engine.flush()
            val batch = batches.single()
            assertEquals(1, batch.dwell.size)
            assertEquals(AWAY_LAT, batch.dwell.single().latitude, 0.0)
            assertEquals(listOf("home"), batch.presence.map { it.placeId })
        }
    }

    @Test
    fun `a failed write does not throw`() = runTest(UnconfinedTestDispatcher()) {
        coEvery { repository.applyLearning(any(), any()) } returns false
        store.value = BaselineSnapshot(places = listOf(home))
        val job = engine.start(backgroundScope)
        deliver(fix())
        engine.observe(wifi(), NOW)
        engine.flush()
        coEvery { repository.applyLearning(any(), any()) } throws IllegalStateException("store gone")
        engine.observe(wifi(), NOW)
        engine.flush()
        coVerify(exactly = 2) { repository.applyLearning(any(), any()) }
        job.cancel()
    }
}
