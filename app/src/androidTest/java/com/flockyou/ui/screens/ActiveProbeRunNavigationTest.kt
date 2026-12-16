package com.flockyou.ui.screens

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.flockyou.scanner.probes.execution.ProbeExecutorKind
import com.flockyou.scanner.probes.execution.ProbeExecutionMode
import com.flockyou.scanner.probes.execution.ProbeRadioResource
import com.flockyou.scanner.probes.execution.ProbeRun
import com.flockyou.scanner.probes.execution.ProbeRunCreation
import com.flockyou.scanner.probes.execution.ProbeRunSnapshot
import com.flockyou.ui.navigation.Route
import com.flockyou.ui.navigation.activeProbeRunDetail
import com.flockyou.ui.navigation.isEnabled
import com.flockyou.ui.theme.FlockYouTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Compose/navigation evidence only. No Flipper, CC1101, LF waveform, decoder or physical sensor is verified. */
@RunWith(AndroidJUnit4::class)
class ActiveProbeRunNavigationTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun historyOpensUuidDetailAndShowsIndependentUnknownMilestones() {
        val snapshot = snapshot()
        lateinit var navController: androidx.navigation.NavHostController

        composeTestRule.setContent {
            FlockYouTheme {
                navController = rememberNavController()
                NavHost(navController = navController, startDestination = Route.ActiveProbeHistory) {
                    composable<Route.ActiveProbeHistory> {
                        ActiveProbeHistoryContent(
                            state = ActiveProbeHistoryUiState(loading = false, runs = listOf(snapshot)),
                            ephemeralMode = true,
                            onNavigateBack = {},
                            onOpenRun = { id -> navController.navigate(Route.activeProbeRunDetail(id)) }
                        )
                    }
                    composable<Route.ActiveProbeRunDetail> { entry ->
                        val route = entry.toRoute<Route.ActiveProbeRunDetail>()
                        ActiveProbeRunDetailContent(
                            snapshot = snapshot,
                            state = ActiveProbeRunDetailUiState(runId = route.id),
                            contentPadding = PaddingValues(0.dp),
                            onOperatorVerdict = { _, _ -> }
                        )
                    }
                }
            }
        }

        composeTestRule.onNodeWithText("Tire Kicker").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.runOnIdle {
            assertTrue(navController.currentBackStackEntry?.destination?.hasRoute(Route.ActiveProbeRunDetail::class) == true)
            assertEquals(
                RUN_ID,
                navController.currentBackStackEntry?.toRoute<Route.ActiveProbeRunDetail>()?.id
            )
        }
        composeTestRule.onNodeWithText("Request written: Not reported / unknown")
            .performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Transmitted: Not reported / unknown")
            .performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Operator UNSET: Not reported / unknown")
            .performScrollTo().assertIsDisplayed()

        composeTestRule.runOnIdle { navController.popBackStack() }
        composeTestRule.waitForIdle()
        composeTestRule.runOnIdle {
            assertTrue(navController.currentBackStackEntry?.destination?.hasRoute(Route.ActiveProbeHistory::class) == true)
        }
    }

    @Test
    fun invalidRunDetailUuidIsNotNavigable() {
        assertTrue(Route.isValidActiveProbeRunId(RUN_ID))
        assertTrue(Route.activeProbeRunDetail(RUN_ID).isEnabled())
        assertTrue(!Route.activeProbeRunDetail("123").isEnabled())
    }

    private fun snapshot(): ProbeRunSnapshot = ProbeRunSnapshot(
        ProbeRun.created(
            ProbeRunCreation(
                id = RUN_ID,
                probeId = "tire_kicker",
                executorKind = ProbeExecutorKind.FLIPPER,
                radioResource = ProbeRadioResource.FLIPPER_RFID_LF_AND_CC1101,
                ownerKey = "ui.flipper",
                executionMode = ProbeExecutionMode.LEGACY,
                parametersJson = "{}",
                authorizationTimestampMs = 1_000,
                authorizationExpiresAtMs = 2_000
            ),
            atMs = 1_500
        ),
        emptyList()
    )

    private companion object {
        const val RUN_ID = "3f2b8c1e-9a4d-4e7f-b2c1-0a9d8e7f6c5b"
    }
}
