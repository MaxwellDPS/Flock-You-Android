package com.flockyou.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.flockyou.MainActivity
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.NukeSettingsRepository
import com.flockyou.data.PrivacySettingsRepository
import com.flockyou.data.SecuritySettingsRepository
import com.flockyou.utils.TestHelpers
import com.flockyou.utils.TestHelpers.assumeMainShell
import com.flockyou.utils.TestHelpers.openSettingsHub
import com.flockyou.utils.TestHelpers.openSettingsRow
import com.flockyou.utils.TestHelpers.openSettingsScreen
import com.flockyou.utils.TestHelpers.waitForNode
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import javax.inject.Inject

/**
 * E2E tests for the Settings hub and its Privacy and security screens, in MainActivity.
 *
 * Path after the UI rework: Home top bar "Settings" > hub group "Privacy and security" >
 * "App lock" (SecuritySettingsScreen), "Data and retention" (PrivacySettingsScreen) and
 * "Emergency wipe" (NukeSettingsScreen, only with OEM_FEATURE_NUKE_ENABLED).
 *
 * Tests are skipped (assumption) when MainActivity shows the permission wizard or the lock
 * screen instead of the main shell.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class SettingsScreenE2ETest {

    @get:Rule(order = 0)
    var hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    @Inject
    lateinit var securitySettingsRepository: SecuritySettingsRepository

    @Inject
    lateinit var privacySettingsRepository: PrivacySettingsRepository

    @Inject
    lateinit var nukeSettingsRepository: NukeSettingsRepository

    private val context = TestHelpers.getContext()

    @Before
    fun setup() {
        hiltRule.inject()
        TestHelpers.clearAppData(context)
    }

    @After
    fun cleanup() {
        runBlocking {
            nukeSettingsRepository.setNukeEnabled(false)
            privacySettingsRepository.setEphemeralModeEnabled(false)
        }
    }

    private fun openScreen(rowTitle: String) {
        composeTestRule.assumeMainShell()
        composeTestRule.openSettingsScreen(rowTitle)
    }

    /** Scrolls the current screen's LazyColumn to [matcher]. */
    private fun scrollTo(matcher: SemanticsMatcher) {
        composeTestRule.waitForNode(hasScrollToIndexAction())
        composeTestRule.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToNode(matcher)
        composeTestRule.waitForIdle()
    }

    // ==================== Settings hub ====================

    @Test
    fun settingsHub_showsPrivacyAndSecurityGroup() {
        composeTestRule.assumeMainShell()
        composeTestRule.openSettingsHub()

        scrollTo(hasText("Privacy and security"))
        composeTestRule.onAllNodesWithText("Privacy and security").onFirst().assertExists()
        scrollTo(hasText("App lock") and hasClickAction())
        scrollTo(hasText("Data and retention") and hasClickAction())
    }

    @Test
    fun settingsHub_rowsAreClickable() {
        composeTestRule.assumeMainShell()
        composeTestRule.openSettingsHub()

        scrollTo(hasText("App lock") and hasClickAction())
        composeTestRule.onAllNodes(hasText("App lock") and hasClickAction()).onFirst().assertHasClickAction()
        scrollTo(hasText("Data and retention") and hasClickAction())
        composeTestRule.onAllNodes(hasText("Data and retention") and hasClickAction()).onFirst().assertHasClickAction()
    }

    // ==================== App lock (SecuritySettingsScreen) ====================

    @Test
    fun appLock_displaysAppLockToggle() {
        openScreen("App lock")

        scrollTo(hasText("Enable App Lock"))
        composeTestRule.onNodeWithText("Enable App Lock").assertExists()
    }

    @Test
    fun appLock_toggleDisabledWithoutPinOrBiometric() {
        openScreen("App lock")

        // A fresh install has no PIN; the switch stays off until one is set up
        scrollTo(hasText("Enable App Lock"))
        composeTestRule.onNode(hasText("Enable App Lock") and isToggleable()).assertIsOff()
        val settings = runBlocking { securitySettingsRepository.settings.first() }
        assertFalse("App lock should be off on a fresh install", settings.appLockEnabled)
    }

    @Test
    fun appLock_displaysPinSetup() {
        openScreen("App lock")

        scrollTo(hasText("Set Up PIN"))
        composeTestRule.onNodeWithText("Set Up PIN").assertExists()
    }

    // ==================== Data and retention (PrivacySettingsScreen) ====================

    @Test
    fun dataAndRetention_displaysEphemeralModeToggle() {
        openScreen("Data and retention")

        scrollTo(hasText("Ephemeral mode"))
        composeTestRule.onNodeWithText("Ephemeral mode").assertExists()
    }

    @Test
    fun dataAndRetention_displaysRetentionPeriod() {
        openScreen("Data and retention")

        scrollTo(hasText("Auto-delete history after"))
        composeTestRule.onNodeWithText("Auto-delete history after").assertExists()
    }

    @Test
    fun dataAndRetention_displaysLocationStorageToggle() {
        openScreen("Data and retention")

        scrollTo(hasText("Store location with detections"))
        composeTestRule.onNodeWithText("Store location with detections").assertExists()
    }

    @Test
    fun dataAndRetention_displaysClearData() {
        openScreen("Data and retention")

        scrollTo(hasText("Clear data"))
        composeTestRule.onAllNodesWithText("Clear data").onFirst().assertExists()
    }

    @Test
    fun dataAndRetention_ephemeralToggleAsksForConfirmation() {
        openScreen("Data and retention")

        scrollTo(hasText("Ephemeral mode"))
        composeTestRule.onNode(hasText("Ephemeral mode") and isToggleable()).performClick()

        composeTestRule.waitForNode(hasText("Enable ephemeral mode?"))
        composeTestRule.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).performClick()
        composeTestRule.waitForIdle()

        val settings = runBlocking { privacySettingsRepository.settings.first() }
        assertFalse("Cancel must not enable ephemeral mode", settings.ephemeralModeEnabled)
    }

    // ==================== Emergency wipe (NukeSettingsScreen) ====================

    @Test
    fun emergencyWipe_showsArmWhenDisarmed() {
        assumeTrue("Emergency wipe is compiled out of this build", OemFeatureFlags.NUKE_ENABLED)
        runBlocking { nukeSettingsRepository.setNukeEnabled(false) }

        openScreen("Emergency wipe")

        scrollTo(hasText("Arm") and hasClickAction())
        composeTestRule.onNode(hasText("Arm") and hasClickAction()).assertExists()
    }

    @Test
    fun emergencyWipe_showsDisarmWhenArmed() {
        assumeTrue("Emergency wipe is compiled out of this build", OemFeatureFlags.NUKE_ENABLED)
        runBlocking { nukeSettingsRepository.setNukeEnabled(true) }

        openScreen("Emergency wipe")

        scrollTo(hasText("Disarm") and hasClickAction())
        composeTestRule.onNode(hasText("Disarm") and hasClickAction()).assertExists()
    }

    @Test
    fun emergencyWipe_armAsksForConfirmation() {
        assumeTrue("Emergency wipe is compiled out of this build", OemFeatureFlags.NUKE_ENABLED)
        runBlocking { nukeSettingsRepository.setNukeEnabled(false) }

        openScreen("Emergency wipe")
        scrollTo(hasText("Arm") and hasClickAction())
        composeTestRule.onNode(hasText("Arm") and hasClickAction()).performClick()

        composeTestRule.waitForNode(hasText("Arm emergency wipe?"))
    }

    // ==================== Navigation ====================

    @Test
    fun settings_backNavigationReturnsToHub() {
        openScreen("App lock")

        composeTestRule.onNodeWithContentDescription("Back").performClick()

        composeTestRule.waitForNode(hasText("Privacy and security") or hasText("Protection"))
        composeTestRule.onNodeWithText("Settings").assertIsDisplayed()
    }

    @Test
    fun settings_deepNavigationAndBackWorks() {
        openScreen("App lock")

        composeTestRule.onNodeWithContentDescription("Back").performClick()
        composeTestRule.waitForNode(hasText("Protection"))

        composeTestRule.openSettingsRow("Data and retention")
        composeTestRule.waitForNode(hasText("Data and retention") and !hasClickAction())
    }
}
