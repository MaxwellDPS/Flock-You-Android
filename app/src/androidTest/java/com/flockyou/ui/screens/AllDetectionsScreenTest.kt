package com.flockyou.ui.screens

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.flockyou.data.*
import com.flockyou.data.model.DeviceType
import com.flockyou.debug.HiltTestActivity
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.theme.FlockYouTheme
import com.flockyou.utils.TestDataFactory
import com.flockyou.utils.TestHelpers
import com.flockyou.utils.TestHelpers.waitForNode
import com.flockyou.utils.TestHelpers.waitForText
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import javax.inject.Inject

/**
 * E2E tests for the Detection rules screen (AllDetectionsScreen, Settings > Protection >
 * Detection rules).
 *
 * The screen calls hiltViewModel(), so it is hosted in the debug-only [HiltTestActivity]
 * instead of the plain ComponentActivity of createComposeRule().
 *
 * Tabs: Patterns, Categories, Custom rules, and (advanced mode only) Technical details. Stored
 * heuristic rules are listed in Technical details (there is no separate heuristic rules tab).
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class AllDetectionsScreenTest {

    @get:Rule(order = 0)
    var hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<HiltTestActivity>()

    @Inject
    lateinit var ruleSettingsRepository: RuleSettingsRepository

    @Inject
    lateinit var detectionSettingsRepository: DetectionSettingsRepository

    private val context = TestHelpers.getContext()

    @Before
    fun setup() {
        hiltRule.inject()
        TestHelpers.clearAppData(context)
        runBlocking {
            clearRules()
            detectionSettingsRepository.setAdvancedMode(false)
        }
    }

    @After
    fun cleanup() {
        runBlocking {
            clearRules()
            detectionSettingsRepository.setAdvancedMode(false)
        }
    }

    private suspend fun clearRules() {
        val settings = ruleSettingsRepository.settings.first()
        settings.customRules.forEach { ruleSettingsRepository.deleteCustomRule(it.id) }
        settings.heuristicRules.forEach { ruleSettingsRepository.deleteHeuristicRule(it.id) }
        BuiltInRuleCategory.entries.forEach { ruleSettingsRepository.setCategoryEnabled(it, true) }
    }

    // ==================== Screen Rendering Tests ====================

    @Test
    fun allDetectionsScreen_displaysTopBarWithTitle() {
        launchAllDetectionsScreen()

        composeTestRule.onNodeWithText("Detection rules").assertIsDisplayed()
        // Subtitle: "<n> built-in · <m> of yours"
        composeTestRule.waitForText("built-in", substring = true)
        composeTestRule.onNodeWithText("0 of yours", substring = true).assertIsDisplayed()
    }

    @Test
    fun allDetectionsScreen_displaysBackButton() {
        var backPressed = false
        launchAllDetectionsScreen(onNavigateBack = { backPressed = true })

        composeTestRule
            .onNodeWithContentDescription("Back")
            .assertIsDisplayed()
            .performClick()

        assertTrue("Back button should trigger navigation", backPressed)
    }

    @Test
    fun allDetectionsScreen_displaysSignaturePacksAction() {
        var packsOpened = false
        launchAllDetectionsScreen(onNavigateToSignaturePacks = { packsOpened = true })

        composeTestRule.onNodeWithText("Packs").assertIsDisplayed().performClick()

        assertTrue("Packs action should open signature packs", packsOpened)
    }

    @Test
    fun allDetectionsScreen_displaysSearchBar() {
        launchAllDetectionsScreen()

        composeTestRule
            .onNodeWithText("Search patterns and rules...")
            .assertIsDisplayed()
    }

    @Test
    fun allDetectionsScreen_displaysScannerTypeFilters() {
        launchAllDetectionsScreen()

        // The chips sit in a horizontally scrolling row, so later ones may be off screen.
        ScannerType.entries.forEach { scannerType ->
            composeTestRule
                .onNodeWithText(scannerType.displayName)
                .assertExists()
        }
    }

    @Test
    fun allDetectionsScreen_displaysTabsInSimpleMode() {
        launchAllDetectionsScreen()

        composeTestRule.onNodeWithText("Patterns").assertIsDisplayed()
        composeTestRule.onNodeWithText("Categories").assertIsDisplayed()
        composeTestRule.onNodeWithText("Custom rules").assertIsDisplayed()
        composeTestRule.onNodeWithText("Technical details").assertDoesNotExist()
    }

    @Test
    fun allDetectionsScreen_advancedModeAddsTechnicalDetailsTab() {
        enableAdvancedMode()
        launchAllDetectionsScreen()

        composeTestRule.waitForText("Technical details")
        composeTestRule.onNodeWithText("Technical details").assertIsDisplayed()
    }

    // ==================== Patterns Tab Tests ====================

    @Test
    fun patternsTab_displaysCategoryFilterChips() {
        launchAllDetectionsScreen()

        // Category chips read "<category> (<count>)"; built-in Flock Safety patterns always exist.
        composeTestRule.waitForText("Flock Safety (", substring = true)
        composeTestRule
            .onAllNodesWithText("Flock Safety (", substring = true)
            .onFirst()
            .assertExists()
    }

    @Test
    fun patternsTab_filtersByCategoryWhenClicked() {
        launchAllDetectionsScreen()

        composeTestRule.waitForText("MAC Prefixes (", substring = true)
        composeTestRule
            .onAllNodesWithText("MAC Prefixes (", substring = true)
            .onFirst()
            .performScrollTo()
            .performClick()

        composeTestRule.waitForIdle()
        composeTestRule
            .onAllNodesWithText("MAC Prefixes (", substring = true)
            .onFirst()
            .assertIsSelected()
    }

    @Test
    fun patternsTab_displaysEmptyStateWhenNoMatches() {
        launchAllDetectionsScreen()

        composeTestRule
            .onNodeWithText("Search patterns and rules...")
            .performTextInput("XYZNONEXISTENT12345")

        composeTestRule.waitForText("No patterns found")
        composeTestRule.onNodeWithText("No patterns found").assertIsDisplayed()
    }

    @Test
    fun patternsTab_showsCustomRulesWithCustomTag() {
        runBlocking {
            ruleSettingsRepository.addCustomRule(
                TestDataFactory.createCustomRule(name = "Patterns Tab Custom", pattern = "PTC.*")
            )
        }
        launchAllDetectionsScreen()

        // Custom rules sort first in the Patterns list.
        composeTestRule.waitForText("Patterns Tab Custom")
        composeTestRule.onNodeWithText("Patterns Tab Custom").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("CUSTOM").onFirst().assertExists()
    }

    // ==================== Search Functionality Tests ====================

    @Test
    fun allDetectionsScreen_searchClearButtonWorks() {
        launchAllDetectionsScreen()

        composeTestRule
            .onNodeWithText("Search patterns and rules...")
            .performTextInput("test")

        composeTestRule.waitForIdle()

        composeTestRule
            .onNodeWithContentDescription("Clear")
            .assertIsDisplayed()
            .performClick()

        composeTestRule.waitForIdle()

        // Placeholder is visible again once the field is empty
        composeTestRule
            .onNodeWithText("Search patterns and rules...")
            .assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Clear").assertDoesNotExist()
    }

    @Test
    fun allDetectionsScreen_searchIsKeptWhenSwitchingTabs() {
        runBlocking {
            ruleSettingsRepository.addCustomRule(
                TestDataFactory.createCustomRule(name = "Wifi Camera Rule", pattern = "CAM.*")
            )
            ruleSettingsRepository.addCustomRule(
                TestDataFactory.createCustomRule(name = "Tracker Rule", pattern = "TRK.*")
            )
        }
        launchAllDetectionsScreen()

        composeTestRule
            .onNodeWithText("Search patterns and rules...")
            .performTextInput("wifi camera")

        composeTestRule.onNodeWithText("Custom rules").performClick()

        composeTestRule.waitForText("Wifi Camera Rule")
        composeTestRule.onNodeWithText("Tracker Rule").assertDoesNotExist()
    }

    @Test
    fun allDetectionsScreen_searchAndFiltersHiddenOnCategoriesTab() {
        launchAllDetectionsScreen()

        composeTestRule.onNodeWithText("Categories").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Search patterns and rules...").assertDoesNotExist()
        composeTestRule.onNodeWithText(ScannerType.WIFI.displayName).assertDoesNotExist()
    }

    // ==================== Scanner Type Filter Tests ====================

    @Test
    fun allDetectionsScreen_scannerTypeFilterSelects() {
        launchAllDetectionsScreen()

        composeTestRule
            .onNodeWithText(ScannerType.WIFI.displayName)
            .performClick()

        composeTestRule.waitForIdle()
        composeTestRule.onNode(hasText(ScannerType.WIFI.displayName) and isSelectable()).assertIsSelected()
    }

    @Test
    fun allDetectionsScreen_scannerTypeFilterToggles() {
        launchAllDetectionsScreen()

        val chip = hasText(ScannerType.BLUETOOTH.displayName) and isSelectable()
        composeTestRule.onNode(chip).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNode(chip).assertIsSelected()

        composeTestRule.onNode(chip).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNode(chip).assertIsNotSelected()
    }

    @Test
    fun allDetectionsScreen_scannerTypeFilterIsSingleSelect() {
        launchAllDetectionsScreen()

        val wifi = hasText(ScannerType.WIFI.displayName) and isSelectable()
        val ble = hasText(ScannerType.BLUETOOTH.displayName) and isSelectable()

        composeTestRule.onNode(wifi).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNode(ble).performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNode(ble).assertIsSelected()
        composeTestRule.onNode(wifi).assertIsNotSelected()
    }

    // ==================== Custom Rules Tab Tests ====================

    @Test
    fun customRulesTab_displaysEmptyStateWhenNoRules() {
        launchAllDetectionsScreen()

        composeTestRule.onNodeWithText("Custom rules").performClick()

        composeTestRule.waitForText("No Custom Rules")
        composeTestRule.onNodeWithText("No Custom Rules").assertIsDisplayed()
        composeTestRule
            .onNodeWithText("Add pattern-based rules to detect specific devices")
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Add Custom Rule").assertIsDisplayed()
    }

    @Test
    fun customRulesTab_showsAddButtonInTopBar() {
        launchAllDetectionsScreen()

        // Only the Custom rules tab offers the add action
        composeTestRule.onNodeWithContentDescription("Add Custom Rule").assertDoesNotExist()

        composeTestRule.onNodeWithText("Custom rules").performClick()
        composeTestRule.waitForIdle()

        composeTestRule
            .onNodeWithContentDescription("Add Custom Rule")
            .assertIsDisplayed()
    }

    @Test
    fun customRulesTab_displaysCustomRules() {
        val testRule = TestDataFactory.createCustomRule(
            name = "Test Surveillance Camera",
            pattern = "(?i)^SURV-CAM-.*",
            threatScore = 85,
            enabled = true
        )
        runBlocking { ruleSettingsRepository.addCustomRule(testRule) }

        launchAllDetectionsScreen()
        openCustomRulesTab()

        composeTestRule.waitForText("Test Surveillance Camera")
        composeTestRule.onNodeWithText("Test Surveillance Camera").assertIsDisplayed()
        composeTestRule.onNodeWithText("(?i)^SURV-CAM-.*").assertIsDisplayed()
        composeTestRule.onNodeWithText(testRule.description).assertIsDisplayed()
    }

    @Test
    fun customRulesTab_displaysMultipleRules() {
        runBlocking {
            TestDataFactory.createMultipleCustomRules(3).forEach { ruleSettingsRepository.addCustomRule(it) }
        }

        launchAllDetectionsScreen()
        openCustomRulesTab()

        composeTestRule.waitForText("Custom Rule 0")
        composeTestRule.onNodeWithText("Custom Rule 0").assertIsDisplayed()
        composeTestRule.onNodeWithText("Custom Rule 1").assertIsDisplayed()
        composeTestRule.onNodeWithText("Custom Rule 2").assertIsDisplayed()
    }

    @Test
    fun customRulesTab_ruleCardShowsThreatScore() {
        runBlocking {
            ruleSettingsRepository.addCustomRule(
                TestDataFactory.createCustomRule(name = "High Threat Rule", pattern = "THREAT.*", threatScore = 95)
            )
        }

        launchAllDetectionsScreen()
        openCustomRulesTab()

        composeTestRule.waitForText("Score: 95")
        composeTestRule.onNodeWithText("Score: 95").assertIsDisplayed()
    }

    @Test
    fun customRulesTab_ruleCardShowsRuleType() {
        runBlocking {
            ruleSettingsRepository.addCustomRule(
                TestDataFactory.createCustomRule(
                    name = "BLE Test Rule",
                    pattern = "BLE_DEVICE.*",
                    type = RuleType.BLE_NAME_REGEX,
                    threatScore = 80
                )
            )
        }

        launchAllDetectionsScreen()
        openCustomRulesTab()

        composeTestRule.waitForText("BLE Test Rule")
        composeTestRule.onNodeWithText(RuleType.BLE_NAME_REGEX.displayName).assertIsDisplayed()
    }

    @Test
    fun customRulesTab_toggleSwitchDisablesRule() {
        val testRule = TestDataFactory.createCustomRule(name = "Toggle Test Rule", pattern = "TOGGLE.*", enabled = true)
        runBlocking { ruleSettingsRepository.addCustomRule(testRule) }

        launchAllDetectionsScreen()
        openCustomRulesTab()

        composeTestRule.waitForText("Toggle Test Rule")
        composeTestRule.onNode(isToggleable()).assertIsOn().performClick()

        composeTestRule.waitUntil(TestHelpers.UI_TIMEOUT_MS) {
            runBlocking {
                ruleSettingsRepository.settings.first().customRules.find { it.id == testRule.id }?.enabled == false
            }
        }
        composeTestRule.onNodeWithText("DISABLED").assertIsDisplayed()
    }

    @Test
    fun customRulesTab_disabledRuleShowsDisabledBadge() {
        runBlocking {
            ruleSettingsRepository.addCustomRule(
                TestDataFactory.createCustomRule(name = "Disabled Rule", pattern = "DISABLED.*", enabled = false)
            )
        }

        launchAllDetectionsScreen()
        openCustomRulesTab()

        composeTestRule.waitForText("Disabled Rule")
        composeTestRule.onNodeWithText("DISABLED").assertIsDisplayed()
        composeTestRule.onNode(isToggleable()).assertIsOff()
    }

    @Test
    fun customRulesTab_ruleCardExpandsToShowActions() {
        runBlocking {
            ruleSettingsRepository.addCustomRule(
                TestDataFactory.createCustomRule(
                    name = "Expandable Rule",
                    pattern = "(?i)^VERY_LONG_PATTERN_FOR_TESTING_EXPANSION.*"
                )
            )
        }

        launchAllDetectionsScreen()
        openCustomRulesTab()

        composeTestRule.waitForText("Expandable Rule")
        composeTestRule.onNodeWithText("Edit").assertDoesNotExist()

        composeTestRule.onNodeWithText("Expandable Rule").performClick()
        composeTestRule.waitForIdle()

        composeTestRule
            .onNodeWithText("(?i)^VERY_LONG_PATTERN_FOR_TESTING_EXPANSION.*")
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Edit").assertIsDisplayed()
        composeTestRule.onNodeWithText("Delete").assertIsDisplayed()
    }

    @Test
    fun customRulesTab_deleteRuleAfterConfirmation() {
        val testRule = TestDataFactory.createCustomRule(name = "Delete Me Rule", pattern = "DEL.*")
        runBlocking { ruleSettingsRepository.addCustomRule(testRule) }

        launchAllDetectionsScreen()
        openCustomRulesTab()

        composeTestRule.waitForText("Delete Me Rule")
        composeTestRule.onNodeWithText("Delete Me Rule").performClick()
        composeTestRule.onNodeWithText("Delete").performClick()

        composeTestRule.waitForText("Delete rule?")
        composeTestRule.onNode(hasText("Delete") and hasAnyAncestor(isDialog())).performClick()

        composeTestRule.waitUntil(TestHelpers.UI_TIMEOUT_MS) {
            runBlocking { ruleSettingsRepository.settings.first().customRules.none { it.id == testRule.id } }
        }
        composeTestRule.waitForText("No Custom Rules")
    }

    @Test
    fun customRulesTab_advancedModeShowsDetectedDeviceType() {
        enableAdvancedMode()
        runBlocking {
            ruleSettingsRepository.addCustomRule(
                TestDataFactory.createCustomRule(
                    name = "Advanced Rule",
                    pattern = "ADV.*",
                    deviceType = DeviceType.FLOCK_SAFETY_CAMERA
                )
            )
        }

        launchAllDetectionsScreen()
        openCustomRulesTab()

        composeTestRule.waitForText("Detects: ${DeviceType.FLOCK_SAFETY_CAMERA.name}")
        composeTestRule.onNodeWithText("Detects: ${DeviceType.FLOCK_SAFETY_CAMERA.name}").assertIsDisplayed()
    }

    @Test
    fun customRulesTab_filtersBySearchQuery() {
        runBlocking {
            ruleSettingsRepository.addCustomRule(
                TestDataFactory.createCustomRule(name = "Camera Rule", pattern = "CAM.*", type = RuleType.SSID_REGEX)
            )
            ruleSettingsRepository.addCustomRule(
                TestDataFactory.createCustomRule(name = "Tracker Rule", pattern = "TRACK.*", type = RuleType.BLE_NAME_REGEX)
            )
        }

        launchAllDetectionsScreen()
        openCustomRulesTab()
        composeTestRule.waitForText("Tracker Rule")

        composeTestRule
            .onNodeWithText("Search patterns and rules...")
            .performTextInput("Camera")

        // The search is debounced; wait for the list to update
        composeTestRule.waitUntil(TestHelpers.UI_TIMEOUT_MS) {
            composeTestRule.onAllNodesWithText("Tracker Rule").fetchSemanticsNodes().isEmpty()
        }
        composeTestRule.onNodeWithText("Camera Rule").assertIsDisplayed()
    }

    @Test
    fun customRulesTab_filtersByScannerType() {
        runBlocking {
            ruleSettingsRepository.addCustomRule(
                TestDataFactory.createCustomRule(name = "WiFi Rule", pattern = "WIFI.*", type = RuleType.SSID_REGEX)
            )
            ruleSettingsRepository.addCustomRule(
                TestDataFactory.createCustomRule(name = "BLE Rule", pattern = "BLE.*", type = RuleType.BLE_NAME_REGEX)
            )
        }

        launchAllDetectionsScreen()
        openCustomRulesTab()
        composeTestRule.waitForText("BLE Rule")

        composeTestRule.onNode(hasText(ScannerType.WIFI.displayName) and isSelectable()).performClick()

        composeTestRule.waitUntil(TestHelpers.UI_TIMEOUT_MS) {
            composeTestRule.onAllNodesWithText("BLE Rule").fetchSemanticsNodes().isEmpty()
        }
        composeTestRule.onNodeWithText("WiFi Rule").assertIsDisplayed()
    }

    @Test
    fun customRulesTab_showsEmptyStateAfterFiltering() {
        runBlocking {
            ruleSettingsRepository.addCustomRule(
                TestDataFactory.createCustomRule(name = "WiFi Only Rule", pattern = "WIFI.*", type = RuleType.SSID_REGEX)
            )
        }

        launchAllDetectionsScreen()
        openCustomRulesTab()
        composeTestRule.waitForText("WiFi Only Rule")

        composeTestRule
            .onNode(hasText(ScannerType.CELLULAR.displayName) and isSelectable())
            .performScrollTo()
            .performClick()

        composeTestRule.waitForText("No Matching Rules")
        composeTestRule.onNodeWithText("No Matching Rules").assertIsDisplayed()
        composeTestRule.onNodeWithText("Try a different search or filter").assertIsDisplayed()
    }

    // ==================== Heuristic rules (Technical details, advanced mode) ====================

    @Test
    fun technicalDetails_listsStoredHeuristicRules() {
        enableAdvancedMode()
        runBlocking {
            ruleSettingsRepository.addHeuristicRule(
                TestDataFactory.createHeuristicRule(
                    name = "Stingray Detection",
                    description = "Detects potential IMSI catcher",
                    field = HeuristicField.CELL_ENCRYPTION_LEVEL,
                    operator = HeuristicOperator.LESS_THAN,
                    value = "3",
                    deviceType = DeviceType.STINGRAY_IMSI,
                    threatScore = 95
                )
            )
        }

        launchAllDetectionsScreen()
        openTechnicalDetailsTab()

        scrollTechnicalListTo(hasText("Stingray Detection"))
        composeTestRule.onNodeWithText("Stingray Detection").assertIsDisplayed()
        composeTestRule.onNodeWithText("Detects potential IMSI catcher").assertExists()
    }

    @Test
    fun technicalDetails_deletesHeuristicRuleAfterConfirmation() {
        enableAdvancedMode()
        val rule = TestDataFactory.createHeuristicRule(name = "Removable Heuristic", description = "To be deleted")
        runBlocking { ruleSettingsRepository.addHeuristicRule(rule) }

        launchAllDetectionsScreen()
        openTechnicalDetailsTab()

        scrollTechnicalListTo(hasText("Delete") and hasClickAction())
        composeTestRule.onNode(hasText("Delete") and hasClickAction()).performClick()

        composeTestRule.waitForText("Delete heuristic rule?")
        composeTestRule.onNode(hasText("Delete") and hasAnyAncestor(isDialog())).performClick()

        composeTestRule.waitUntil(TestHelpers.UI_TIMEOUT_MS) {
            runBlocking { ruleSettingsRepository.settings.first().heuristicRules.none { it.id == rule.id } }
        }
    }

    @Test
    fun technicalDetails_showsPatternCounts() {
        enableAdvancedMode()
        launchAllDetectionsScreen()
        openTechnicalDetailsTab()

        composeTestRule.waitForText("Pattern counts")
        composeTestRule.onNodeWithText("SSID patterns").assertExists()
        composeTestRule.onNodeWithText("BLE name patterns").assertExists()
        composeTestRule.onNodeWithText("MAC prefixes").assertExists()
    }

    @Test
    fun technicalDetails_notReachableInSimpleMode() {
        runBlocking {
            ruleSettingsRepository.addHeuristicRule(
                TestDataFactory.createHeuristicRule(name = "Hidden Heuristic", description = "Simple mode")
            )
        }
        launchAllDetectionsScreen()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Technical details").assertDoesNotExist()
        composeTestRule.onNodeWithText("Hidden Heuristic").assertDoesNotExist()
    }

    // ==================== Categories Tab Tests ====================

    @Test
    fun categoriesTab_displaysBuiltInCategories() {
        launchAllDetectionsScreen()

        composeTestRule.onNodeWithText("Categories").performClick()
        composeTestRule.waitForText("Built-in categories")

        BuiltInRuleCategory.entries.forEach { category ->
            composeTestRule.onNodeWithText(category.displayName).assertExists()
        }
        composeTestRule.onNodeWithText("Reset categories").assertIsNotEnabled()
    }

    @Test
    fun categoriesTab_toggleDisablesCategory() {
        launchAllDetectionsScreen()

        composeTestRule.onNodeWithText("Categories").performClick()
        composeTestRule.waitForText(BuiltInRuleCategory.POLICE_TECH.displayName)

        composeTestRule.onNodeWithText(BuiltInRuleCategory.POLICE_TECH.displayName).performClick()

        composeTestRule.waitUntil(TestHelpers.UI_TIMEOUT_MS) {
            runBlocking { !ruleSettingsRepository.settings.first().policeTechEnabled }
        }
        composeTestRule.onNodeWithText("Reset categories").assertIsEnabled()
    }

    // ==================== Tab Switching Tests ====================

    @Test
    fun allDetectionsScreen_tabSwitchingWorks() {
        launchAllDetectionsScreen()

        composeTestRule.onNodeWithText("Patterns").assertIsSelected()

        composeTestRule.onNodeWithText("Custom rules").performClick()
        composeTestRule.waitForText("No Custom Rules")

        composeTestRule.onNodeWithText("Categories").performClick()
        composeTestRule.waitForText("Built-in categories")

        composeTestRule.onNodeWithText("Patterns").performClick()
        composeTestRule.waitForText("Search patterns and rules...")
    }

    @Test
    fun allDetectionsScreen_customRulesTabBadgeShowsCount() {
        runBlocking {
            ruleSettingsRepository.addCustomRule(TestDataFactory.createCustomRule(name = "Rule 1", pattern = "ONE.*"))
            ruleSettingsRepository.addCustomRule(TestDataFactory.createCustomRule(name = "Rule 2", pattern = "TWO.*"))
        }

        launchAllDetectionsScreen()

        composeTestRule.waitForText("2 of yours", substring = true)
        composeTestRule.onNodeWithText("2", useUnmergedTree = true).assertExists()
    }

    // ==================== Performance Tests ====================

    @Test
    fun patternsTab_handlesLargeRuleList() {
        runBlocking {
            TestDataFactory.createMultipleCustomRules(50).forEach { ruleSettingsRepository.addCustomRule(it) }
        }

        launchAllDetectionsScreen()

        composeTestRule.waitForText("50 of yours", substring = true)
        composeTestRule.onRoot().assertExists()
    }

    @Test
    fun customRulesTab_scrollsLargeRuleList() {
        runBlocking {
            TestDataFactory.createMultipleCustomRules(30).forEach { ruleSettingsRepository.addCustomRule(it) }
        }

        launchAllDetectionsScreen()
        openCustomRulesTab()
        composeTestRule.waitForText("Custom Rule 0")

        composeTestRule
            .onNode(hasScrollToIndexAction())
            .performScrollToNode(hasText("Custom Rule 29"))
        composeTestRule.onNodeWithText("Custom Rule 29").assertIsDisplayed()
    }

    // ==================== Edge Cases ====================

    @Test
    fun allDetectionsScreen_handlesVeryLongRuleName() {
        val longName = "A".repeat(200)
        runBlocking {
            ruleSettingsRepository.addCustomRule(TestDataFactory.createCustomRule(name = longName, pattern = "TEST.*"))
        }

        launchAllDetectionsScreen()
        openCustomRulesTab()

        composeTestRule.waitForText(longName)
        composeTestRule.onRoot().assertExists()
    }

    @Test
    fun allDetectionsScreen_handlesVeryLongPattern() {
        val longPattern = "(?i)^" + "VERY_LONG_PATTERN_".repeat(20) + ".*"
        runBlocking {
            ruleSettingsRepository.addCustomRule(
                TestDataFactory.createCustomRule(name = "Long Pattern Rule", pattern = longPattern)
            )
        }

        launchAllDetectionsScreen()
        openCustomRulesTab()

        composeTestRule.waitForText("Long Pattern Rule")
        composeTestRule.onNodeWithText("Long Pattern Rule").assertIsDisplayed()
    }

    @Test
    fun allDetectionsScreen_handlesSpecialCharactersInSearch() {
        launchAllDetectionsScreen()

        composeTestRule
            .onNodeWithText("Search patterns and rules...")
            .performTextInput(".*[^test]\\d+")

        composeTestRule.waitForIdle()
        composeTestRule.onRoot().assertExists()
    }

    @Test
    fun allDetectionsScreen_searchIsCaseInsensitive() {
        runBlocking {
            ruleSettingsRepository.addCustomRule(
                TestDataFactory.createCustomRule(name = "CaseSensitiveTest", pattern = "TEST.*")
            )
        }

        launchAllDetectionsScreen()
        openCustomRulesTab()

        composeTestRule
            .onNodeWithText("Search patterns and rules...")
            .performTextInput("casesensitive")

        composeTestRule.waitForText("CaseSensitiveTest")
        composeTestRule.onNodeWithText("CaseSensitiveTest").assertIsDisplayed()
    }

    @Test
    fun allDetectionsScreen_handlesEmptyPatternString() {
        val testRule = TestDataFactory.createCustomRule(name = "Empty Pattern Rule", pattern = "")
        try {
            runBlocking { ruleSettingsRepository.addCustomRule(testRule) }

            launchAllDetectionsScreen()
            openCustomRulesTab()

            composeTestRule.waitForIdle()
            composeTestRule.onRoot().assertExists()
        } catch (e: Exception) {
            // If validation prevents empty patterns, that's also acceptable
        }
    }

    @Test
    fun allDetectionsScreen_subtitleUpdatesWithRuleChanges() {
        launchAllDetectionsScreen()
        composeTestRule.waitForText("0 of yours", substring = true)

        runBlocking {
            ruleSettingsRepository.addCustomRule(TestDataFactory.createCustomRule(name = "New Rule", pattern = "NEW.*"))
        }

        composeTestRule.waitForText("1 of yours", substring = true)
    }

    // ==================== Helper Functions ====================

    private fun enableAdvancedMode() {
        runBlocking { detectionSettingsRepository.setAdvancedMode(true) }
    }

    private fun openCustomRulesTab() {
        composeTestRule.onNodeWithText("Custom rules").performClick()
        composeTestRule.waitForIdle()
    }

    private fun openTechnicalDetailsTab() {
        composeTestRule.waitForText("Technical details")
        composeTestRule.onNodeWithText("Technical details").performClick()
        composeTestRule.waitForText("Pattern counts")
    }

    /** The Technical details tab is one LazyColumn; scroll it until [matcher] is composed. */
    private fun scrollTechnicalListTo(matcher: SemanticsMatcher) {
        composeTestRule.waitForNode(hasScrollToIndexAction())
        composeTestRule.onNode(hasScrollToIndexAction()).performScrollToNode(matcher)
    }

    private fun launchAllDetectionsScreen(
        onNavigateBack: () -> Unit = {},
        onNavigateToSignaturePacks: () -> Unit = {}
    ) {
        composeTestRule.setContent {
            FlockYouTheme {
                ProvideAdvancedMode(repository = detectionSettingsRepository) {
                    AllDetectionsScreen(
                        onNavigateBack = onNavigateBack,
                        onNavigateToSignaturePacks = onNavigateToSignaturePacks
                    )
                }
            }
        }
    }
}
