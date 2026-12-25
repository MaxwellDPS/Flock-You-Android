package com.flockyou.ui.screens

import app.cash.turbine.test
import com.flockyou.ai.correlation.CorrelatedThreat
import com.flockyou.ai.correlation.CorrelationType
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.RfSignalAnalyzer
import com.flockyou.service.ScanStatistics
import com.flockyou.service.SeenDevice
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MainFeatureFlowsTest {

    private val now = 1_700_000_000_000L

    private fun detection(id: String, firstSeen: Long, name: String? = null) = Detection(
        id = id,
        timestamp = firstSeen,
        lastSeenTimestamp = firstSeen,
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = DeviceType.AIRTAG,
        deviceName = name,
        rssi = -60,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = ThreatLevel.MEDIUM,
        threatScore = 50,
        fpScore = null
    )

    private fun rfAnomaly(
        id: String,
        type: RfSignalAnalyzer.RfAnomalyType,
        confidence: RfSignalAnalyzer.AnomalyConfidence
    ) = RfSignalAnalyzer.RfAnomaly(
        id = id,
        timestamp = now,
        type = type,
        severity = ThreatLevel.HIGH,
        confidence = confidence,
        description = id,
        technicalDetails = "",
        latitude = null,
        longitude = null
    )

    private fun TestScope.flows(
        state: MutableStateFlow<MainUiState>,
        ownKeys: Set<String> = emptySet(),
        isOwn: (Detection, Set<String>) -> Boolean = { _, _ -> false }
    ) = MainFeatureFlows(
        scope = backgroundScope,
        state = state,
        ownDeviceKeys = MutableStateFlow(ownKeys),
        isOwnDevice = isOwn,
        defaultDispatcher = StandardTestDispatcher(testScheduler),
        now = { now }
    )

    @Test
    fun `an unrelated field change does not emit a new cellular state`() = runTest {
        val state = MutableStateFlow(MainUiState())
        val flows = flows(state)
        flows.cellular.test {
            assertEquals(CellularUiState(), awaitItem())
            state.value = state.value.copy(scanStats = ScanStatistics(totalBleScans = 5))
            state.value = state.value.copy(seenBleDevices = listOf(SeenDevice("x", null, "BLE", -50)))
            advanceUntilIdle()
            expectNoEvents()

            state.value = state.value.copy(isScanning = true)
            assertTrue(awaitItem().isScanning)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `search query changes are debounced by 150 ms`() = runTest {
        val tracker = detection("tracker", now - 1_000, name = "Tracker")
        val other = detection("other", now - 2_000, name = "Speaker")
        val state = MutableStateFlow(MainUiState(isLoading = false, detections = listOf(tracker, other), hideFalsePositives = false))
        val flows = flows(state)
        val seen = mutableListOf<DetectionListUiState>()
        backgroundScope.launch { flows.detectionList.collect { seen += it } }
        runCurrent()
        // The first value is not delayed
        assertEquals(listOf("tracker", "other"), seen.last().items.map { it.id })
        assertFalse(seen.last().isLoading)
        assertTrue(seen.last().hasAnyDetections)

        state.value = state.value.copy(searchQuery = "t")
        advanceTimeBy(50)
        state.value = state.value.copy(searchQuery = "tra")
        advanceTimeBy(100)
        runCurrent()
        // 100 ms after the last key: still the unfiltered list
        assertEquals(listOf("tracker", "other"), seen.last().items.map { it.id })

        advanceTimeBy(60)
        runCurrent()
        assertEquals(listOf("tracker"), seen.last().items.map { it.id })

        // A filter change (not the query) applies at once
        state.value = state.value.copy(sortOrder = SortOrder.OLDEST_FIRST, searchQuery = "")
        runCurrent()
        assertEquals(listOf("other", "tracker"), seen.last().items.map { it.id })
    }

    @Test
    fun `nearby emits the first value at once and then at most once per second`() = runTest {
        fun device(i: Int) = SeenDevice("dev$i", null, "BLE", -50 - i)
        val state = MutableStateFlow(MainUiState(seenBleDevices = listOf(device(0))))
        val flows = flows(state)
        val emissions = mutableListOf<Pair<Long, NearbyUiState>>()
        backgroundScope.launch {
            flows.nearby.collect { emissions += testScheduler.currentTime to it }
        }
        runCurrent()
        assertEquals(0L, emissions.last().first)
        assertEquals(listOf("dev0"), emissions.last().second.seenBleDevices.map { it.id })

        for (i in 1..50) {
            state.value = state.value.copy(seenBleDevices = listOf(device(i)))
            advanceTimeBy(100)
            runCurrent()
        }
        val real = emissions.filter { it.second.seenBleDevices.isNotEmpty() }
        real.zipWithNext().forEach { (a, b) ->
            assertTrue("emissions ${a.first} and ${b.first} closer than 1 s", b.first - a.first >= 1_000)
        }
        // 5 s of updates every 100 ms: about 6 emissions instead of 50
        assertTrue("got ${real.size} emissions", real.size in 5..7)

        // The latest value always arrives
        advanceTimeBy(1_100)
        runCurrent()
        assertEquals(listOf("dev50"), emissions.last().second.seenBleDevices.map { it.id })
    }

    @Test
    fun `advanced-only RF anomalies appear only in advanced mode`() = runTest {
        val jammer = rfAnomaly("jammer", RfSignalAnalyzer.RfAnomalyType.POSSIBLE_JAMMER, RfSignalAnalyzer.AnomalyConfidence.HIGH)
        val noise = rfAnomaly("noise", RfSignalAnalyzer.RfAnomalyType.SIGNAL_INTERFERENCE, RfSignalAnalyzer.AnomalyConfidence.LOW)
        assertTrue(noise.isAdvancedOnly)
        assertFalse(jammer.isAdvancedOnly)
        val state = MutableStateFlow(MainUiState(rfAnomalies = listOf(jammer, noise), advancedMode = false))
        val flows = flows(state)
        val rf = mutableListOf<RfUiState>()
        val counts = mutableListOf<HomeModuleCounts>()
        backgroundScope.launch { flows.rf.collect { rf += it } }
        backgroundScope.launch { flows.homeModuleCounts.collect { counts += it } }
        runCurrent()
        assertEquals(listOf("jammer"), rf.last().anomalies.map { it.id })
        assertFalse(rf.last().advancedMode)
        assertEquals(1, counts.last().rfAnomalyCount)

        state.value = state.value.copy(advancedMode = true)
        runCurrent()
        assertEquals(listOf("jammer", "noise"), rf.last().anomalies.map { it.id })
        assertTrue(rf.last().advancedMode)
        assertEquals(2, counts.last().rfAnomalyCount)
    }

    @Test
    fun `quieted trackers are hidden from the list, counted and shown on request`() = runTest {
        val tag = detection("tag", now - 1_000)
        val loud = detection("loud", now - 2_000).copy(threatLevel = ThreatLevel.HIGH, threatScore = 80)
        val state = MutableStateFlow(MainUiState(isLoading = false, detections = listOf(tag, loud)))
        val flows = flows(state)
        val seen = mutableListOf<DetectionListUiState>()
        backgroundScope.launch { flows.detectionList.collect { seen += it } }
        runCurrent()
        assertEquals(listOf("tag", "loud"), seen.last().items.map { it.id })
        assertEquals(0, seen.last().quietedTrackerCount)

        state.value = state.value.copy(quietedTrackerTypes = setOf(DeviceType.AIRTAG))
        runCurrent()
        // Only the ordinary AirTag is hidden; a HIGH one stays listed
        assertEquals(listOf("loud"), seen.last().items.map { it.id })
        assertEquals(1, seen.last().quietedTrackerCount)
        assertFalse(seen.last().showQuietedTrackers)

        state.value = state.value.copy(showQuietedTrackers = true)
        runCurrent()
        assertEquals(listOf("tag", "loud"), seen.last().items.map { it.id })
        assertEquals(1, seen.last().quietedTrackerCount)
        assertTrue(seen.last().showQuietedTrackers)
    }

    private fun pattern(id: String, type: CorrelationType, level: ThreatLevel, vararg members: Detection) =
        CorrelatedThreat(
            id = id,
            detections = members.toList(),
            correlationType = type,
            correlationScore = 0.6f,
            timeWindow = 60_000L,
            spatialProximity = null,
            analysis = "test",
            combinedThreatLevel = level,
            recommendations = emptyList()
        )

    @Test
    fun `linked pattern counts match the page and leave out dismissed and quieted patterns`() = runTest {
        val tags = listOf(detection("a", now - 1_000), detection("b", now - 2_000))
        val camera = detection("cam", now - 3_000).copy(deviceType = DeviceType.FLOCK_SAFETY_CAMERA)
        val state = MutableStateFlow(
            MainUiState(
                isLoading = false,
                detections = tags + camera,
                correlatedThreats = listOf(
                    pattern("follow", CorrelationType.FOLLOWING_PATTERN, ThreatLevel.MEDIUM, camera),
                    pattern("high", CorrelationType.COORDINATED_SURVEILLANCE, ThreatLevel.HIGH, camera, tags[0]),
                    pattern("area", CorrelationType.SPATIAL_CLUSTERING, ThreatLevel.MEDIUM, camera, tags[1]),
                    pattern("tags", CorrelationType.TRACKER_NETWORK, ThreatLevel.MEDIUM, *tags.toTypedArray())
                )
            )
        )
        val flows = flows(state)
        val seen = mutableListOf<DetectionListUiState>()
        backgroundScope.launch { flows.detectionList.collect { seen += it } }
        fun check(count: Int, prominent: Int) {
            runCurrent()
            assertEquals(count, seen.last().linkedPatternCount)
            assertEquals(prominent, seen.last().prominentPatternCount)
            val page = state.value.toLinkedPatternsUiState(now)
            assertEquals(page.first.size + page.other.size, seen.last().linkedPatternCount)
            assertEquals(page.first.size, seen.last().prominentPatternCount)
        }
        check(count = 4, prominent = 2)

        // Members stay in the day groups
        assertEquals(setOf("a", "b", "cam"), seen.last().groups.flatMap { it.items }.map { it.id }.toSet())

        state.value = state.value.copy(dismissedCorrelationIds = setOf("high"))
        check(count = 3, prominent = 1)

        state.value = state.value.copy(quietedTrackerTypes = setOf(DeviceType.AIRTAG))
        check(count = 2, prominent = 1)
        state.value = state.value.copy(showQuietedTrackers = true)
        check(count = 3, prominent = 1)
    }

    @Test
    fun `the linked patterns button says how many to look at first`() {
        assertEquals("Linked patterns", linkedPatternsActionLabel(0, 0))
        assertEquals("Linked patterns, 2", linkedPatternsActionLabel(2, 0))
        assertEquals("Linked patterns, 3, 1 to look at first", linkedPatternsActionLabel(3, 1))
    }

    @Test
    fun `list state carries groups, own devices, counts and reorder requests`() = runTest {
        val mine = detection("mine", now - 1_000)
        val fp = detection("fp", now - 2_000).copy(fpScore = 0.9f)
        val old = detection("old", now - 30 * 60_000L)
        val state = MutableStateFlow(MainUiState(isLoading = false, detections = listOf(old, fp, mine)))
        val flows = flows(state, ownKeys = setOf("k")) { d, keys -> "k" in keys && d.id == "mine" }
        val seen = mutableListOf<DetectionListUiState>()
        backgroundScope.launch { flows.detectionList.collect { seen += it } }
        runCurrent()
        val list = seen.last()
        // FP hidden by default; newest first by first seen
        assertEquals(listOf("mine", "old"), list.items.map { it.id })
        assertEquals(1, list.falsePositiveCount)
        assertEquals(setOf("mine"), list.ownDeviceIds)
        assertEquals(listOf("Just Now", "Last Hour"), list.groups.map { it.label })
        assertEquals(list.groups.size, list.groups.map { it.key }.toSet().size)
        // Row models are aligned 1:1 with the detections they draw
        list.groups.forEach { g -> assertEquals(g.items.map { it.id }, g.rows.map { it.id }) }

        // A first-seen time rewritten into another group: held in place, pill offered, reorder applies it
        state.value = state.value.copy(detections = listOf(old, fp, mine.copy(timestamp = now - 2 * 86_400_000L)))
        runCurrent()
        assertEquals(listOf("mine", "old"), seen.last().items.map { it.id })
        assertTrue(seen.last().reorderPending)
        flows.requestReorder()
        runCurrent()
        assertEquals(listOf("old", "mine"), seen.last().items.map { it.id })
        assertFalse(seen.last().reorderPending)
    }

    @Test
    fun `rows that read the same are stacked and a new or raised one shows at once`() = runTest {
        val crowd = (1..3).map { detection("t$it", now - it * 1_000L) }
        val state = MutableStateFlow(MainUiState(isLoading = false, detections = crowd))
        val flows = flows(state)
        val seen = mutableListOf<DetectionListUiState>()
        backgroundScope.launch { flows.detectionList.collect { seen += it } }
        runCurrent()
        fun entries() = seen.last().groups.single().entries!!
        assertEquals(3, (entries().single() as DetectionListEntry.Stack).model.count)
        // Nothing is dropped from the list itself
        assertEquals(3, seen.last().groups.single().rows.size)

        // One more of the kind: counted. One of them raised: a row of its own.
        state.value = state.value.copy(detections = crowd + detection("t4", now))
        runCurrent()
        assertEquals(4, (entries().single() as DetectionListEntry.Stack).model.count)
        state.value = state.value.copy(
            detections = crowd + detection("t4", now).copy(threatLevel = ThreatLevel.HIGH, threatScore = 75)
        )
        runCurrent()
        assertEquals(1, entries().count { it is DetectionListEntry.Row })
        assertEquals(3, entries().filterIsInstance<DetectionListEntry.Stack>().single().model.count)
    }

    @Test
    fun `row models follow the items, carry related counts and the new filters apply`() = runTest {
        val crit = detection("crit", now - 1_000).copy(threatLevel = ThreatLevel.CRITICAL, threatScore = 95)
        val med = detection("med", now - 2_000)
        val info = detection("info", now - 3_000).copy(threatLevel = ThreatLevel.INFO, threatScore = 5)
        val reviewed = detection("reviewed", now - 4_000).copy(threatLevel = ThreatLevel.HIGH, fpCategory = "USER_REVIEWED")
        val state = MutableStateFlow(
            MainUiState(
                isLoading = false,
                detections = listOf(crit, med, info, reviewed),
                relatedDetectionCounts = mapOf("med" to 3)
            )
        )
        val flows = flows(state)
        val seen = mutableListOf<DetectionListUiState>()
        backgroundScope.launch { flows.detectionList.collect { seen += it } }
        runCurrent()
        val all = seen.last()
        assertEquals(listOf("crit", "med", "info", "reviewed"), all.items.map { it.id })
        val rows = all.groups.flatMap { it.rows }
        assertEquals(all.items.map { it.id }, rows.map { it.id })
        assertEquals(3, rows.single { it.id == "med" }.relatedCount)
        assertEquals(ThreatLevel.CRITICAL, rows.first().threatLevel)

        state.value = state.value.copy(filterMinThreatLevel = ThreatLevel.MEDIUM)
        runCurrent()
        assertEquals(listOf("crit", "med", "reviewed"), seen.last().items.map { it.id })

        state.value = state.value.copy(filterNeedsReview = true)
        runCurrent()
        assertEquals(listOf("crit", "med"), seen.last().items.map { it.id })
    }

    @Test
    fun `advanced mode shows false positives unless the user chose to hide them`() = runTest {
        val fp = detection("fp", now - 1_000).copy(fpScore = 0.9f)
        val ok = detection("ok", now - 2_000)
        val state = MutableStateFlow(MainUiState(isLoading = false, detections = listOf(fp, ok), advancedMode = true))
        val flows = flows(state)
        val seen = mutableListOf<DetectionListUiState>()
        val filters = mutableListOf<DetectionFilterUiState>()
        backgroundScope.launch { flows.detectionList.collect { seen += it } }
        backgroundScope.launch { flows.detectionFilter.collect { filters += it } }
        runCurrent()
        assertEquals(listOf("fp", "ok"), seen.last().items.map { it.id })
        assertFalse(filters.last().hideFalsePositives)

        state.value = state.value.copy(hideFalsePositivesOverride = true)
        runCurrent()
        assertEquals(listOf("ok"), seen.last().items.map { it.id })
        assertTrue(filters.last().hideFalsePositives)
    }

    @Test
    fun `observeDetection follows one row until it is deleted`() = runTest {
        val a = detection("a", now)
        val state = MutableStateFlow(MainUiState(detections = listOf(a)))
        val flows = flows(state)
        flows.observeDetection("a").test {
            assertEquals(a, awaitItem())
            state.value = state.value.copy(isScanning = true)
            state.value = state.value.copy(detections = listOf(a.copy(userNote = "n")))
            assertEquals("n", awaitItem()?.userNote)
            state.value = state.value.copy(detections = emptyList())
            assertNull(awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `refresh result message matches the old snackbar text`() {
        assertEquals("Updated - 1 new detection", refreshResultMessage(1))
        assertEquals("Updated - 3 new detections", refreshResultMessage(3))
        assertEquals("Updated - Removed 1 detection", refreshResultMessage(-1))
        assertEquals("Updated - Removed 2 detections", refreshResultMessage(-2))
        assertEquals("Updated - No new detections", refreshResultMessage(0))
    }

}
