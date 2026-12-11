package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.flockyou.MainActivity
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.data.model.DeviceType
import com.flockyou.locate.LocateTarget
import com.flockyou.service.SeenDevice
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.theme.FlockYouTheme
import com.flockyou.utils.TestHelpers
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import javax.inject.Inject

/**
 * App-level tests of the Nearby tab ([NearbyDevicesScreen]) inside MainActivity.
 *
 * The old screen was a pushed page with six pager tabs (BLE, WiFi, Cell, GNSS, Audio, Sat). The
 * new tab has segments Bluetooth / Wi-Fi / Cell, plus GNSS / Audio / Sat in advanced mode only,
 * and a "Hold list" freeze. Advanced mode is switched through the single persisted switch
 * ([DetectionSettingsRepository.setAdvancedMode]), which MainActivity provides as LocalAdvancedMode.
 *
 * Tests are skipped (assumption) when MainActivity shows the permission wizard instead of the shell.
 * Per-device raw fields are covered by [NearbyDeviceRowTest] below with fake rows.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class NearbyDevicesScreenTest {

    @get:Rule(order = 0)
    var hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    @Inject
    lateinit var detectionSettingsRepository: DetectionSettingsRepository

    private val context = TestHelpers.getContext()

    @Before
    fun setup() {
        hiltRule.inject()
        TestHelpers.clearAppData(context)
        setAdvanced(false)
    }

    @After
    fun cleanup() {
        setAdvanced(false)
    }

    private fun setAdvanced(enabled: Boolean) {
        runBlocking { detectionSettingsRepository.setAdvancedMode(enabled) }
        composeTestRule.waitForIdle()
    }

    private fun tab(label: String): SemanticsMatcher = hasContentDescription(label, substring = true) and isSelectable()

    /** A segment of the CountSegmentedRow: a selectable surface whose text includes [label]. */
    private fun segment(label: String): SemanticsMatcher = hasText(label) and isSelectable()

    private fun openNearby() {
        val shown = runCatching {
            composeTestRule.waitUntil(SHELL_TIMEOUT_MS) {
                composeTestRule.onAllNodes(tab("Nearby")).fetchSemanticsNodes().isNotEmpty()
            }
        }.isSuccess
        assumeTrue("Main shell not shown (permissions not granted or app locked)", shown)
        composeTestRule.onNode(tab("Nearby")).performClick()
        composeTestRule.waitUntil(SHELL_TIMEOUT_MS) {
            composeTestRule.onAllNodes(segment("Bluetooth")).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForSegment(label: String, present: Boolean) {
        composeTestRule.waitUntil(SHELL_TIMEOUT_MS) {
            composeTestRule.onAllNodes(segment(label)).fetchSemanticsNodes().isNotEmpty() == present
        }
    }

    // ==================== Segments ====================

    @Test
    fun simpleMode_showsBluetoothWifiCellSegments() {
        openNearby()

        composeTestRule.onNode(segment("Bluetooth")).assertExists()
        composeTestRule.onNode(segment("Wi-Fi")).assertExists()
        composeTestRule.onNode(segment("Cell")).assertExists()
    }

    @Test
    fun simpleMode_hidesGnssAudioSatSegments() {
        openNearby()

        composeTestRule.onNode(segment("GNSS")).assertDoesNotExist()
        composeTestRule.onNode(segment("Audio")).assertDoesNotExist()
        composeTestRule.onNode(segment("Sat")).assertDoesNotExist()
    }

    @Test
    fun advancedMode_showsExtraSegments() {
        openNearby()
        setAdvanced(true)

        waitForSegment("GNSS", present = true)
        composeTestRule.onNode(segment("GNSS")).assertExists()
        composeTestRule.onNode(segment("Sat")).assertExists()
        if (OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED) {
            composeTestRule.onNode(segment("Audio")).assertExists()
        } else {
            composeTestRule.onNode(segment("Audio")).assertDoesNotExist()
        }
    }

    @Test
    fun advancedSegment_fallsBackToBluetoothWhenAdvancedTurnedOff() {
        openNearby()
        setAdvanced(true)
        waitForSegment("GNSS", present = true)
        composeTestRule.onNode(segment("GNSS")).performClick()
        composeTestRule.waitForIdle()

        setAdvanced(false)
        waitForSegment("GNSS", present = false)

        composeTestRule.onNode(segment("Bluetooth")).assertIsSelected()
    }

    @Test
    fun bluetoothSegmentIsDefault() {
        openNearby()

        composeTestRule.onNode(segment("Bluetooth")).assertIsSelected()
        composeTestRule.onNodeWithText(
            "Devices that don't match surveillance patterns will appear here",
            substring = true
        ).assertExists()
    }

    @Test
    fun canSwitchSegments() {
        openNearby()

        composeTestRule.onNode(segment("Wi-Fi")).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNode(segment("Wi-Fi")).assertIsSelected()

        composeTestRule.onNode(segment("Cell")).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNode(segment("Cell")).assertIsSelected()
        composeTestRule.onAllNodes(hasText("Cellular Monitoring", substring = true)).onFirst().assertExists()
    }

    @Test
    fun advancedMode_canOpenEveryExtraSegment() {
        openNearby()
        setAdvanced(true)
        waitForSegment("GNSS", present = true)

        listOf("GNSS", "Sat").forEach { label ->
            composeTestRule.onNode(segment(label)).performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNode(segment(label)).assertIsSelected()
        }
    }

    // ==================== Hold list, clear, chrome ====================

    @Test
    fun holdList_freezesTheList() {
        openNearby()

        composeTestRule.onNodeWithText("Hold list").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onAllNodes(hasText("Held ·", substring = true)).onFirst().assertExists()

        composeTestRule.onNodeWithText("Hold list").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNode(hasText("Held ·", substring = true)).assertDoesNotExist()
    }

    @Test
    fun clearButton_asksForConfirmation() {
        openNearby()

        composeTestRule.onNodeWithContentDescription("Clear nearby devices").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Clear nearby devices?").assertExists()
        composeTestRule.onNodeWithText("Cancel").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Clear nearby devices?").assertDoesNotExist()
    }

    @Test
    fun titleIsNearby() {
        openNearby()

        composeTestRule.onAllNodes(hasText("Nearby")).onFirst().assertExists()
    }

    @Test
    fun rapidSegmentSwitchingDoesNotCrash() {
        openNearby()

        repeat(5) {
            listOf("Bluetooth", "Wi-Fi", "Cell").forEach { composeTestRule.onNode(segment(it)).performClick() }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNode(segment("Cell")).assertIsSelected()
    }

    private companion object {
        const val SHELL_TIMEOUT_MS = 5_000L
    }
}

/**
 * Tests of one Nearby device row ([NearbyDeviceRow]) with fake [SeenDevice] data, in simple and in
 * advanced mode. No Hilt graph: the OUI results are a plain state map.
 *
 * Covered:
 * - Advanced mode: full address on the row; "Technical details" starts collapsed and, once opened,
 *   shows the raw fields (service UUIDs, manufacturer data, TX power, connectable, address type) and
 *   the generic RawFieldsSection fallback.
 * - Simple mode: technical details collapsed; once expanded they show the address and service
 *   UUIDs, but not the advanced-only manufacturer data.
 * - Tapping a row toggles its expansion.
 */
@RunWith(AndroidJUnit4::class)
class NearbyDeviceRowTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val bleDevice = SeenDevice(
        id = "C4:7C:8D:12:34:56",
        name = "Nearby Test Beacon",
        type = "BLE",
        rssi = -63,
        firstSeen = 1_765_000_000_000L,
        lastSeen = 1_765_000_060_000L,
        seenCount = 3,
        manufacturer = "Test Vendor",
        serviceUuids = listOf("0000feed-0000-1000-8000-00805f9b34fb"),
        manufacturerData = mapOf(0x004C to "0215AABBCC"),
        advertisingRate = 1.5f,
        txPowerLevel = -12,
        isConnectable = true,
        addressType = "public"
    )

    /** Pattern lookups that never tag the device. */
    private object NoTagLookup : NearbyDeviceLookup {
        override fun locateTarget(device: SeenDevice): LocateTarget? = null
        override fun patternDeviceType(device: SeenDevice, isBle: Boolean, isRandom: Boolean): DeviceType? = null
        override fun prefixManufacturer(id: String): String? = null
    }

    private fun rowModel(device: SeenDevice = bleDevice): NearbyDeviceRowModel =
        nearbyDeviceRows(listOf(device), isBle = true, ownKeys = emptySet(), lookup = NoTagLookup).single()

    private fun setRow(advanced: Boolean, initiallyExpanded: Boolean = true) {
        composeTestRule.setContent {
            FlockYouTheme {
                ProvideAdvancedMode(advancedMode = advanced) {
                    var expanded by remember { mutableStateOf(initiallyExpanded) }
                    val ouiResults = remember { mutableStateOf<Map<String, String?>>(emptyMap()) }
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        NearbyDeviceRow(
                            row = rowModel(),
                            expanded = expanded,
                            onToggleExpanded = { expanded = !expanded },
                            onLocate = {},
                            ouiResults = ouiResults,
                            onRequestOui = {}
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    /** A value drawn as text or inside a KeyValueRow description ("label: value"). */
    private fun showsValue(value: String): SemanticsMatcher =
        hasText(value, substring = true) or hasContentDescription(value, substring = true)

    private val technicalHeader = hasText("Technical details") and hasClickAction()

    private fun stateIs(state: String): SemanticsMatcher =
        SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, state)

    /** "Technical details" is collapsed by default in both modes: open it. */
    private fun openTechnicalDetails() {
        composeTestRule.onNode(technicalHeader).performScrollTo().performClick()
        composeTestRule.waitForIdle()
    }

    @Test
    fun advancedMode_technicalDetailsStartCollapsed() {
        setRow(advanced = true)

        composeTestRule.onNode(technicalHeader).assert(stateIs("Collapsed"))
        composeTestRule.onNode(showsValue("0x004C: 0215AABBCC")).assertDoesNotExist()
    }

    @Test
    fun advancedMode_showsServiceUuids() {
        setRow(advanced = true)
        openTechnicalDetails()

        composeTestRule.onNode(technicalHeader).assert(stateIs("Expanded"))
        composeTestRule.onAllNodes(showsValue("0000feed-0000-1000-8000-00805f9b34fb")).onFirst().assertExists()
    }

    @Test
    fun advancedMode_showsManufacturerData() {
        setRow(advanced = true)
        openTechnicalDetails()

        composeTestRule.onAllNodes(showsValue("0x004C: 0215AABBCC")).onFirst().assertExists()
    }

    @Test
    fun advancedMode_showsRawAdvertisingFields() {
        setRow(advanced = true)
        openTechnicalDetails()

        composeTestRule.onAllNodes(showsValue("TX power: -12 dBm")).onFirst().assertExists()
        composeTestRule.onAllNodes(showsValue("Connectable: Yes")).onFirst().assertExists()
        composeTestRule.onAllNodes(showsValue("Address type: public")).onFirst().assertExists()
    }

    @Test
    fun advancedMode_rowShowsFullAddress() {
        setRow(advanced = true, initiallyExpanded = false)

        composeTestRule.onAllNodes(showsValue(bleDevice.id)).onFirst().assertExists()
    }

    @Test
    fun simpleMode_technicalDetailsCollapsed() {
        setRow(advanced = false)

        composeTestRule.onNode(technicalHeader).assert(stateIs("Collapsed"))
        composeTestRule.onNode(showsValue("0000feed-0000-1000-8000-00805f9b34fb")).assertDoesNotExist()
        composeTestRule.onNode(showsValue("0x004C: 0215AABBCC")).assertDoesNotExist()
    }

    @Test
    fun simpleMode_expandedTechnicalDetailsShowUuidsButNotManufacturerData() {
        setRow(advanced = false)

        composeTestRule.onNode(technicalHeader).performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onAllNodes(showsValue("0000feed-0000-1000-8000-00805f9b34fb")).onFirst().assertExists()
        composeTestRule.onNode(showsValue("0x004C: 0215AABBCC")).assertDoesNotExist()
    }

    @Test
    fun tapOnRowTogglesExpansion() {
        setRow(advanced = false, initiallyExpanded = false)
        val rowHeader = hasText(bleDevice.name!!) and hasClickAction()

        composeTestRule.onNode(rowHeader).assert(stateIs("Collapsed"))
        composeTestRule.onNode(technicalHeader).assertDoesNotExist()

        composeTestRule.onNode(rowHeader).performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNode(rowHeader).assert(stateIs("Expanded"))
        composeTestRule.onNode(technicalHeader).assertExists()
    }

    @Test
    fun rowShowsRssi() {
        setRow(advanced = false, initiallyExpanded = false)

        composeTestRule.onAllNodes(showsValue("-63 dBm")).onFirst().assertExists()
    }

    @Test
    fun rowModel_keepsEveryDevice() {
        val second = bleDevice.copy(id = "C4:7C:8D:65:43:21", name = null)
        val rows = nearbyDeviceRows(listOf(bleDevice, second), isBle = true, ownKeys = emptySet(), lookup = NoTagLookup)

        assertEquals(2, rows.size)
        assertEquals(2, rows.map { it.key }.toSet().size)
    }
}
