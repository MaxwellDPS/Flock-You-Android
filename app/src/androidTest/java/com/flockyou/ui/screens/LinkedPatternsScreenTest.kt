package com.flockyou.ui.screens

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.flockyou.ui.components.UiTestTags
import com.flockyou.ui.components.previewPatterns
import com.flockyou.ui.theme.FlockYouTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The Linked patterns overview, driven with fake state (no Hilt graph). */
@RunWith(AndroidJUnit4::class)
class LinkedPatternsScreenTest {

    @get:Rule
    val rule = createComposeRule()

    private val opened = mutableListOf<String>()
    private val dismissed = mutableListOf<String>()
    private val restored = mutableListOf<String>()

    private fun show(state: LinkedPatternsUiState) = rule.setContent {
        FlockYouTheme {
            LinkedPatternsContent(
                state = state, onNavigateBack = {}, onOpenPattern = { opened += it },
                onDismiss = { dismissed += it }, onRestore = { restored += it }, onToggleQuieted = {}
            )
        }
    }

    @Test
    fun card_speaksItsSummary_opensAndDismisses() {
        val pattern = previewPatterns[0]
        show(LinkedPatternsUiState(isLoading = false, isScanning = true, first = listOf(pattern)))
        rule.onNodeWithContentDescription(pattern.spokenSummary).performClick()
        rule.onNodeWithContentDescription("Dismiss: ${pattern.title}").performClick()
        assertEquals(listOf(pattern.id), opened)
        assertEquals(listOf(pattern.id), dismissed)
    }

    @Test
    fun dismissedPattern_canBeRestored() {
        val pattern = previewPatterns[2]
        show(LinkedPatternsUiState(isLoading = false, isScanning = true, dismissed = listOf(pattern)))
        val restore = hasContentDescription("Restore: ${pattern.title}")
        rule.onNodeWithTag(UiTestTags.LINKED_PATTERNS_LIST).performScrollToNode(restore)
        rule.onNode(restore).performClick()
        assertEquals(listOf(pattern.id), restored)
    }

    @Test
    fun empty_saysWhenScanningIsOff() {
        show(LinkedPatternsUiState(isLoading = false))
        rule.onNodeWithText("No linked patterns right now").assertExists()
        rule.onNodeWithText("Scanning is off, so the app is not looking for new links.").assertExists()
    }
}
