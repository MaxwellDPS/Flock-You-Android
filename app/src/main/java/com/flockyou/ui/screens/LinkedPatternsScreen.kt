@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.ui.components.EmptyStateView
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.LinkedPatternCard
import com.flockyou.ui.components.LoadingState
import com.flockyou.ui.components.LocalAppSnackbarHostState
import com.flockyou.ui.components.SectionHeader
import com.flockyou.ui.components.UiTestTags
import com.flockyou.ui.components.previewPatterns
import com.flockyou.ui.components.rememberAppSnackbarHostState
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import com.flockyou.util.CopyText
import kotlinx.coroutines.launch

/** What a linked pattern is, and what it is not. */
internal const val LINKED_PATTERNS_INTRO =
    "Detections the app thinks may belong together. A link comes from time, place, movement or maker. It is not proof."

/** How long a dismissal lasts, as MainUiState.dismissedCorrelationIds keeps it. */
internal const val DISMISSED_NOTE =
    "A dismissed pattern comes back when its detections change or the app restarts."

/** Title and message when there is no pattern to show. Pure. */
internal fun linkedPatternsEmptyText(state: LinkedPatternsUiState): Pair<String, String> {
    val title = "No linked patterns right now"
    val hidden = state.dismissed.isNotEmpty() || (state.quietedCount > 0 && !state.showQuieted)
    val message = when {
        !state.isScanning -> "Scanning is off, so the app is not looking for new links."
        hidden -> "Only patterns you dismissed or quieted are left. They are listed below."
        else -> "The app compares recent detections while it scans. Patterns it links appear here."
    }
    return title to message
}

/** "2 patterns are made only of trackers you quieted." Null when there is none. Pure. */
internal fun quietedPatternsText(count: Int, shown: Boolean): String? = when {
    count <= 0 -> null
    shown -> "Showing ${CopyText.count(count, "pattern")} made only of trackers you quieted."
    count == 1 -> "1 pattern is made only of trackers you quieted."
    else -> "$count patterns are made only of trackers you quieted."
}

/** Dismisses a pattern and offers Undo in the snackbar. */
@Composable
internal fun rememberDismissPattern(viewModel: MainViewModel, snackbar: SnackbarHostState): (String) -> Unit {
    val scope = rememberCoroutineScope()
    return remember(viewModel, snackbar, scope) {
        { id ->
            viewModel.dismissCorrelation(id)
            scope.launch {
                val result = snackbar.showSnackbar("Pattern dismissed", "Undo", duration = SnackbarDuration.Short)
                if (result == SnackbarResult.ActionPerformed) viewModel.showCorrelation(id)
            }
        }
    }
}

/** Every linked pattern, with the dismissed ones and a way to the quieted ones. */
@Composable
fun LinkedPatternsScreen(
    viewModel: MainViewModel,
    onNavigateBack: () -> Unit,
    onOpenPattern: (String) -> Unit
) {
    val flow = remember(viewModel) { viewModel.linkedPatternsFlow() }
    val state by flow.collectAsStateWithLifecycle(LinkedPatternsUiState())
    val snackbar = rememberAppSnackbarHostState()
    LinkedPatternsContent(
        state = state,
        onNavigateBack = onNavigateBack,
        onOpenPattern = onOpenPattern,
        onDismiss = rememberDismissPattern(viewModel, snackbar),
        onRestore = { viewModel.showCorrelation(it) },
        onToggleQuieted = { viewModel.toggleShowQuietedTrackers() },
        snackbarHost = { if (LocalAppSnackbarHostState.current == null) SnackbarHost(snackbar) }
    )
}

@Composable
internal fun LinkedPatternsContent(
    state: LinkedPatternsUiState,
    onNavigateBack: () -> Unit,
    onOpenPattern: (String) -> Unit,
    onDismiss: (String) -> Unit,
    onRestore: (String) -> Unit,
    onToggleQuieted: () -> Unit,
    snackbarHost: @Composable () -> Unit = {}
) {
    val spacing = FlockTheme.spacing
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = snackbarHost,
        topBar = { FlockTopBar(title = "Linked patterns", onBack = onNavigateBack) }
    ) { inner ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .testTag(UiTestTags.LINKED_PATTERNS_LIST),
            contentPadding = PaddingValues(
                start = spacing.lg,
                end = spacing.lg,
                bottom = spacing.xl + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            ),
            verticalArrangement = Arrangement.spacedBy(spacing.sm)
        ) {
            if (state.isLoading) {
                item(key = "loading") { LoadingState(message = "Loading patterns...") }
                return@LazyColumn
            }
            if (state.isEmpty) {
                item(key = "empty") {
                    val (title, message) = linkedPatternsEmptyText(state)
                    EmptyStateView(icon = Icons.Default.Hub, title = title, message = message)
                }
            } else {
                item(key = "intro") { SupportingText(LINKED_PATTERNS_INTRO) }
                patternSection("Look at these first", "first", state.first) {
                    LinkedPatternCard(it, onOpen = { onOpenPattern(it.id) }, onDismiss = { onDismiss(it.id) })
                }
                patternSection("Other links", "other", state.other) {
                    LinkedPatternCard(it, onOpen = { onOpenPattern(it.id) }, onDismiss = { onDismiss(it.id) })
                }
                if (state.limitReached) item(key = "limit") {
                    SupportingText("Only the most serious patterns are sent to this screen, so there may be more.")
                }
            }
            quietedPatternsText(state.quietedCount, state.showQuieted)?.let { text ->
                item(key = "quieted") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SupportingText(text, Modifier.weight(1f))
                        TextButton(onClick = onToggleQuieted) { Text(if (state.showQuieted) "Hide" else "Show") }
                    }
                }
            }
            if (state.dismissed.isNotEmpty()) {
                patternSection("Dismissed", "dismissed", state.dismissed) {
                    LinkedPatternCard(it, onOpen = { onOpenPattern(it.id) }, onRestore = { onRestore(it.id) })
                }
                item(key = "dismissed_note") { SupportingText(DISMISSED_NOTE) }
            }
        }
    }
}

private fun LazyListScope.patternSection(
    title: String,
    key: String,
    patterns: List<LinkedPatternModel>,
    card: @Composable (LinkedPatternModel) -> Unit
) {
    if (patterns.isEmpty()) return
    item(key = "header_$key", contentType = "header") {
        SectionHeader(title = title, modifier = Modifier.padding(top = FlockTheme.spacing.sm))
    }
    items(patterns, key = { "pattern_${it.id}" }, contentType = { "linked_pattern" }) { card(it) }
}

@Composable
internal fun SupportingText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
    )
}

// ==================== PREVIEWS ====================

private val previewState = LinkedPatternsUiState(
    isLoading = false,
    isScanning = true,
    first = previewPatterns.take(2),
    other = previewPatterns.drop(2),
    dismissed = listOf(previewPatterns[2].copy(id = "dismissed")),
    quietedCount = 2
)

@Composable
private fun PreviewScreen(state: LinkedPatternsUiState) {
    LinkedPatternsContent(state, onNavigateBack = {}, onOpenPattern = {}, onDismiss = {}, onRestore = {}, onToggleQuieted = {})
}

@Preview(name = "Linked patterns - dark", widthDp = 390, heightDp = 1100)
@Composable
private fun LinkedPatternsDarkPreview() {
    FlockYouTheme { PreviewScreen(previewState) }
}

@Preview(name = "Linked patterns - light", widthDp = 390, heightDp = 1100)
@Composable
private fun LinkedPatternsLightPreview() {
    FlockYouTheme(darkTheme = false) { PreviewScreen(previewState) }
}

@Preview(name = "Linked patterns - empty, scanning off", widthDp = 390, heightDp = 600)
@Composable
private fun LinkedPatternsEmptyPreview() {
    FlockYouTheme { PreviewScreen(LinkedPatternsUiState(isLoading = false)) }
}

@Preview(name = "Linked patterns - 320dp, font scale 2", widthDp = 320, heightDp = 2000, fontScale = 2f)
@Composable
private fun LinkedPatternsLargeFontPreview() {
    FlockYouTheme { PreviewScreen(previewState) }
}
