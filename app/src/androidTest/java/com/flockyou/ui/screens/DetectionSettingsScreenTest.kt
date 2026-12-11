package com.flockyou.ui.screens

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.flockyou.data.CellularPattern
import com.flockyou.data.DetectionSettings
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.data.ProtectionPreset
import com.flockyou.debug.HiltTestActivity
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.navigation.ProtectionSensors
import com.flockyou.ui.navigation.Route
import com.flockyou.ui.navigation.isEnabled
import com.flockyou.ui.screens.settings.ProtectionScreen
import com.flockyou.ui.screens.settings.ProtectionSensorScreen
import com.flockyou.ui.screens.settings.sensorDisplayName
import com.flockyou.ui.theme.FlockYouTheme
import com.flockyou.utils.TestHelpers
import com.flockyou.utils.TestHelpers.waitForNode
import com.flockyou.utils.TestHelpers.waitForText
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import javax.inject.Inject

/**
 * Tests of the detection settings after the UI rework.
 *
 * The old DetectionSettingsScreen (seven tabs) was replaced in Phase 4 by:
 * - Settings > Protection ([ProtectionScreen], route `protection`; the legacy `detection_settings`
 *   route opens it too): preset cards, the "Sensors" card with one switch per sensor and, per
 *   expanded row, sensitivity and a "Which devices to look for" link; in advanced mode the
 *   technical details and "Reset all detection settings to defaults".
 * - Settings > Protection > <sensor> ([ProtectionSensorScreen]): header switch, help, overflow
 *   (Alerts by device type, Reset to defaults), the sensor's device (pattern) list and its
 *   thresholds (collapsed in simple mode, expanded in advanced mode).
 *
 * Both screens get their view models from hiltViewModel(), so they are hosted in the debug-only
 * [HiltTestActivity]. Advanced mode is switched through [DetectionSettingsRepository.setAdvancedMode]
 * and reset in [cleanup].
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class DetectionSettingsScreenTest {

    @get:Rule(order = 0)
    var hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<HiltTestActivity>()

    @Inject
    lateinit var detectionSettingsRepository: DetectionSettingsRepository

    private val context = TestHelpers.getContext()

    @Before
    fun setup() {
        hiltRule.inject()
        TestHelpers.clearAppData(context)
        runBlocking {
            detectionSettingsRepository.resetToDefaults()
            detectionSettingsRepository.setAdvancedMode(false)
        }
    }

    @After
    fun cleanup() {
        runBlocking {
            detectionSettingsRepository.resetToDefaults()
            detectionSettingsRepository.setAdvancedMode(false)
        }
    }

    // ==================== Hosts ====================

    private fun launchProtection(onNavigate: (Route) -> Unit = {}, onNavigateBack: () -> Unit = {}) {
        composeTestRule.setContent {
            FlockYouTheme {
                ProvideAdvancedMode(repository = detectionSettingsRepository) {
                    ProtectionScreen(onNavigateBack = onNavigateBack, onNavigate = onNavigate)
                }
            }
        }
        composeTestRule.waitForText("Protection level")
        composeTestRule.waitForText("Sensors")
    }

    private fun launchSensor(
        sensor: String,
        onNavigate: (Route) -> Unit = {},
        onNavigateBack: () -> Unit = {}
    ) {
        composeTestRule.setContent {
            FlockYouTheme {
                ProvideAdvancedMode(repository = detectionSettingsRepository) {
                    ProtectionSensorScreen(sensor = sensor, onNavigateBack = onNavigateBack, onNavigate = onNavigate)
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    private fun enableAdvancedMode() = runBlocking { detectionSettingsRepository.setAdvancedMode(true) }

    private fun settings() = runBlocking { detectionSettingsRepository.settings.first() }

    /** Waits until the persisted settings satisfy [condition]. */
    private fun waitForSettings(condition: (DetectionSettings) -> Boolean) {
        composeTestRule.waitUntil(TestHelpers.UI_TIMEOUT_MS) { condition(settings()) }
    }

    /** Scrolls the screen's LazyColumn until [matcher] is composed. */
    private fun scrollTo(matcher: SemanticsMatcher) {
        composeTestRule.waitForNode(hasScrollToIndexAction())
        composeTestRule.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToNode(matcher)
        composeTestRule.waitForIdle()
    }

    /** A Protection "Sensors" row: one switch node described "<name>, <subtitle>". */
    private fun sensorRow(name: String): SemanticsMatcher =
        SemanticsMatcher("Protection sensor row '$name'") { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription)
                ?.any { it.startsWith("$name,") } == true
        } and isToggleable()

    private val buildSensors: List<String>
        get() = ProtectionSensors.all.filter { Route.ProtectionSensor(it).isEnabled() }

    // ==================== Protection page ====================

    @Test
    fun protection_showsTitleAndPresetCards() {
        launchProtection()

        composeTestRule.onNodeWithText("Protection level").assertIsDisplayed()
        listOf(ProtectionPreset.ESSENTIAL, ProtectionPreset.BALANCED, ProtectionPreset.PARANOID).forEach {
            composeTestRule.onNodeWithText(it.displayName).assertExists()
        }
    }

    @Test
    fun protection_listsEverySensorOfTheBuild() {
        launchProtection()

        buildSensors.forEach { id ->
            composeTestRule.onNode(sensorRow(sensorDisplayName(id))).assertExists()
        }
    }

    @Test
    fun protection_sensorSwitchPersists() {
        assertTrue("Cellular is on by default", settings().enableCellularDetection)
        launchProtection()

        // The row's single accessibility node toggles the sensor (a touch on the row opens it instead)
        composeTestRule.onNode(sensorRow("Cellular")).performSemanticsAction(SemanticsActions.OnClick)

        waitForSettings { !it.enableCellularDetection }
    }

    @Test
    fun protection_bluetoothRowStartsExpandedWithDeviceListLink() {
        val routes = mutableListOf<Route>()
        launchProtection(onNavigate = { routes += it })

        scrollTo(hasText("Which devices to look for", substring = true))
        composeTestRule.onAllNodesWithText("Which devices to look for", substring = true).onFirst().performClick()

        composeTestRule.waitForIdle()
        assertEquals(listOf<Route>(Route.ProtectionSensor(ProtectionSensors.BLE)), routes)
    }

    @Test
    fun protection_simpleModeHasNoResetAll() {
        launchProtection()

        composeTestRule.onNodeWithText("Reset all detection settings to defaults").assertDoesNotExist()
    }

    @Test
    fun protection_advancedModeShowsResetAllWithConfirmation() {
        enableAdvancedMode()
        launchProtection()

        scrollTo(hasText("Reset all detection settings to defaults"))
        composeTestRule.onNodeWithText("Reset all detection settings to defaults").performClick()

        composeTestRule.waitForText("Reset all detection settings?")
        composeTestRule.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).performClick()
        composeTestRule.onNodeWithText("Reset all detection settings?").assertDoesNotExist()
    }

    @Test
    fun protection_resetAllRestoresDefaults() {
        runBlocking { detectionSettingsRepository.setGlobalDetectionEnabled(cellular = false) }
        enableAdvancedMode()
        launchProtection()

        scrollTo(hasText("Reset all detection settings to defaults"))
        composeTestRule.onNodeWithText("Reset all detection settings to defaults").performClick()
        composeTestRule.waitForText("Reset all detection settings?")
        composeTestRule.onNode(hasText("Reset") and hasAnyAncestor(isDialog())).performClick()

        waitForSettings { it.enableCellularDetection }
    }

    @Test
    fun protection_backButtonNavigatesBack() {
        var back = false
        launchProtection(onNavigateBack = { back = true })

        composeTestRule.onNodeWithContentDescription("Back").performClick()

        assertTrue(back)
    }

    // ==================== Sensor page: device list ====================

    @Test
    fun sensor_showsSensorNameInTopBar() {
        launchSensor(ProtectionSensors.BLE)

        composeTestRule.waitForText(sensorDisplayName(ProtectionSensors.BLE))
        composeTestRule.onNode(hasContentDescription("Bluetooth LE detection") and isToggleable()).assertExists()
    }

    @Test
    fun sensor_cellularPatternsDisplayed() {
        launchSensor(ProtectionSensors.CELLULAR)

        scrollTo(hasText(CellularPattern.ENCRYPTION_DOWNGRADE.displayName))
        composeTestRule.onNodeWithText(CellularPattern.ENCRYPTION_DOWNGRADE.displayName).assertExists()
        scrollTo(hasText(CellularPattern.SUSPICIOUS_NETWORK_ID.displayName))
        composeTestRule.onNodeWithText(CellularPattern.SUSPICIOUS_NETWORK_ID.displayName).assertExists()
    }

    @Test
    fun sensor_cellularPatternTogglePersists() {
        val pattern = CellularPattern.ENCRYPTION_DOWNGRADE
        assertTrue("Pattern is on by default", pattern in settings().enabledCellularPatterns)
        launchSensor(ProtectionSensors.CELLULAR)

        scrollTo(hasText(pattern.displayName))
        composeTestRule.onNode(hasText(pattern.displayName) and isToggleable()).performClick()

        waitForSettings { pattern !in it.enabledCellularPatterns }
    }

    @Test
    fun sensor_patternsDisabledWhenSensorOff() {
        runBlocking { detectionSettingsRepository.setGlobalDetectionEnabled(cellular = false) }
        launchSensor(ProtectionSensors.CELLULAR)

        val pattern = CellularPattern.ENCRYPTION_DOWNGRADE
        scrollTo(hasText(pattern.displayName))
        composeTestRule.onNode(hasText(pattern.displayName) and isToggleable()).assertIsNotEnabled()
    }

    @Test
    fun sensor_headerSwitchPersists() {
        launchSensor(ProtectionSensors.CELLULAR)

        composeTestRule.waitForNode(hasContentDescription("Cellular detection") and isToggleable())
        composeTestRule.onNode(hasContentDescription("Cellular detection") and isToggleable())
            .assertIsOn()
            .performClick()

        waitForSettings { !it.enableCellularDetection }
    }

    // ==================== Sensor page: thresholds ====================

    @Test
    fun sensor_thresholdsCollapsedInSimpleMode() {
        launchSensor(ProtectionSensors.CELLULAR)

        scrollTo(hasText("Thresholds"))
        composeTestRule.onNodeWithText("Signal Spike Threshold", substring = true).assertDoesNotExist()

        composeTestRule.onNode(hasText("Thresholds") and hasClickAction()).performClick()
        scrollTo(hasText("Signal Spike Threshold", substring = true))
        composeTestRule.onAllNodesWithText("Signal Spike Threshold", substring = true).onFirst().assertExists()
    }

    @Test
    fun sensor_thresholdsExpandedInAdvancedMode() {
        enableAdvancedMode()
        launchSensor(ProtectionSensors.CELLULAR)

        scrollTo(hasText("Signal Spike Threshold", substring = true))
        composeTestRule.onAllNodesWithText("Signal Spike Threshold", substring = true).onFirst().assertExists()
        composeTestRule.onAllNodesWithText("Rapid Switch (Stationary)", substring = true).onFirst().assertExists()
    }

    @Test
    fun sensor_bleThresholdsShownInAdvancedMode() {
        enableAdvancedMode()
        launchSensor(ProtectionSensors.BLE)

        scrollTo(hasText("Thresholds"))
        composeTestRule.onAllNodesWithText("Thresholds").onFirst().assertExists()
    }

    // ==================== Sensor page: help, reset, navigation ====================

    @Test
    fun sensor_helpDialogDisplaysAndDismisses() {
        launchSensor(ProtectionSensors.CELLULAR)

        composeTestRule.onNodeWithContentDescription("Open detection tuning help").performClick()
        composeTestRule.waitForText("Detection tuning help")

        composeTestRule.onNodeWithText("Got it").performClick()
        composeTestRule.onNodeWithText("Detection tuning help").assertDoesNotExist()
    }

    @Test
    fun sensor_resetToDefaultsRestoresPatterns() {
        val pattern = CellularPattern.ENCRYPTION_DOWNGRADE
        runBlocking { detectionSettingsRepository.toggleCellularPattern(pattern, false) }
        launchSensor(ProtectionSensors.CELLULAR)

        composeTestRule.onNodeWithContentDescription("More Cellular options").performClick()
        composeTestRule.onNodeWithText("Reset to defaults").performClick()
        composeTestRule.waitForText("Reset Cellular to defaults?")
        composeTestRule.onNode(hasText("Reset") and hasAnyAncestor(isDialog())).performClick()

        waitForSettings { pattern in it.enabledCellularPatterns }
    }

    @Test
    fun sensor_resetDialogCanBeCancelled() {
        val pattern = CellularPattern.ENCRYPTION_DOWNGRADE
        runBlocking { detectionSettingsRepository.toggleCellularPattern(pattern, false) }
        launchSensor(ProtectionSensors.CELLULAR)

        composeTestRule.onNodeWithContentDescription("More Cellular options").performClick()
        composeTestRule.onNodeWithText("Reset to defaults").performClick()
        composeTestRule.waitForText("Reset Cellular to defaults?")
        composeTestRule.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).performClick()

        composeTestRule.waitForIdle()
        assertTrue("Cancel keeps the change", pattern !in settings().enabledCellularPatterns)
    }

    @Test
    fun sensor_overflowOpensAlertsByDeviceType() {
        val routes = mutableListOf<Route>()
        launchSensor(ProtectionSensors.CELLULAR, onNavigate = { routes += it })

        composeTestRule.onNodeWithContentDescription("More Cellular options").performClick()
        composeTestRule.onNodeWithText("Alerts by device type").performClick()

        composeTestRule.waitForIdle()
        assertEquals(listOf<Route>(Route.AlertCustomization), routes)
    }

    @Test
    fun sensor_invalidIdShowsError() {
        var back = false
        launchSensor("not-a-sensor", onNavigateBack = { back = true })

        composeTestRule.waitForText("This sensor isn't available")
        composeTestRule.onNode(hasText("Back") and hasClickAction()).performClick()
        assertTrue(back)
    }

    @Test
    fun sensor_settingsPersistAcrossRecomposition() {
        val pattern = CellularPattern.SUSPICIOUS_NETWORK_ID
        launchSensor(ProtectionSensors.CELLULAR)

        scrollTo(hasText(pattern.displayName))
        composeTestRule.onNode(hasText(pattern.displayName) and isToggleable()).performClick()
        waitForSettings { pattern !in it.enabledCellularPatterns }

        // The screen reads the persisted value back
        composeTestRule.onNode(hasText(pattern.displayName) and isToggleable()).assertIsOff()
    }
}
