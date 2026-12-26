package com.flockyou.ui.screens

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.flockyou.ai.PeriodSummary
import com.flockyou.ai.PeriodSummaryBuilder
import com.flockyou.ai.SummaryPeriod
import com.flockyou.ui.theme.FlockYouTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The Summary page, driven with fake state (no Hilt graph). */
@RunWith(AndroidJUnit4::class)
class PeriodSummaryScreenTest {

    @get:Rule
    val rule = createComposeRule()

    private val written = mutableListOf<PeriodSummary>()
    private val selected = mutableListOf<SummaryPeriod>()

    private fun show(overview: OverviewState = OverviewState.None, aiOffered: Boolean = true) = rule.setContent {
        FlockYouTheme {
            PeriodSummaryContent(
                period = SummaryPeriod.WEEK, summary = previewSummary, overview = overview, aiOffered = aiOffered,
                onSelectPeriod = { selected += it }, onWriteOverview = { written += it }, onOpenDetection = {},
                onNavigateBack = {}
            )
        }
    }

    @Test
    fun figuresAreShown_andOverviewIsWrittenOnlyOnRequest() {
        show()
        rule.onNodeWithText(PeriodSummaryBuilder.headline(previewSummary)).assertExists()
        assertEquals(emptyList<PeriodSummary>(), written)
        rule.onNodeWithText("Write an AI overview", useUnmergedTree = true).performClick()
        rule.onNodeWithText("30 days").performClick()
        assertEquals(listOf(previewSummary), written)
        assertEquals(listOf(SummaryPeriod.MONTH), selected)
    }

    @Test
    fun overviewOfOlderFigures_saysSo() {
        show(OverviewState.Ready("Most were cameras.", previewSummary.copy(total = 3)))
        rule.onNodeWithText(OVERVIEW_AI_NOTE).assertExists()
        rule.onNodeWithText(OVERVIEW_OUTDATED).assertExists()
    }

    @Test
    fun withoutAi_noOverviewIsOffered() {
        show(aiOffered = false)
        rule.onNodeWithText("Write an AI overview", useUnmergedTree = true).assertDoesNotExist()
    }
}
