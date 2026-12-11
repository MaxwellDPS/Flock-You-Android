package com.flockyou.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.ui.components.EmptyStateView
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SettingsNavRow
import com.flockyou.ui.navigation.Route
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/**
 * Settings search results, shown in place of the hub groups while the query is not blank.
 * Each result shows its title and breadcrumb ("System › Developer"); tapping opens the page
 * that holds the setting. The list comes ready from the ViewModel (nothing filtered here).
 *
 * The empty state is shown only once [outcome] belongs to the current [query], so typing does
 * not flash "No settings match" while the debounced search is still running.
 */
@Composable
fun SettingsSearchResults(
    query: String,
    outcome: SettingsSearchOutcome,
    onNavigate: (Route) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(
        horizontal = FlockTheme.spacing.lg,
        vertical = FlockTheme.spacing.sm
    )
) {
    val current = outcome.query == query
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = contentPadding
    ) {
        if (outcome.results.isEmpty()) {
            if (current) {
                item(key = "search_empty", contentType = "search_empty") {
                    // Polite live region: the empty result is a real status change of the search.
                    EmptyStateView(
                        icon = Icons.Default.SearchOff,
                        title = "No settings match '${query.trim()}'",
                        message = "Try another word, such as AirTag, Tor, battery or advanced.",
                        modifier = Modifier.semantics(mergeDescendants = true) {
                            liveRegion = LiveRegionMode.Polite
                        }
                    )
                }
            }
        } else {
            items(
                items = outcome.results,
                key = { it.id },
                contentType = { "search_result" }
            ) { entry ->
                SettingsGroup(modifier = Modifier.padding(vertical = FlockTheme.spacing.xxs)) {
                    // One node that reads the breadcrumb, then the title ("System › Developer, Advanced mode").
                    SettingsNavRow(
                        title = entry.title,
                        subtitle = entry.breadcrumb,
                        onClick = { onNavigate(entry.route) },
                        modifier = Modifier.semantics {
                            contentDescription = searchResultContentDescription(entry.breadcrumb, entry.title)
                        }
                    )
                }
            }
        }
    }
}

/** Spoken form of a search result row: breadcrumb, then title. */
internal fun searchResultContentDescription(breadcrumb: String, title: String): String =
    if (breadcrumb.isBlank()) title else "$breadcrumb, $title"

// region Previews

@Preview(name = "Settings search - results, dark")
@Composable
private fun SettingsSearchResultsPreview() {
    FlockYouTheme {
        val results = searchSettings("track", settingsSearchEntries, advancedMode = false, hasAiCore = false)
        SettingsSearchResults(
            query = "track",
            outcome = SettingsSearchOutcome("track", results),
            onNavigate = {},
            modifier = Modifier.background(MaterialTheme.colorScheme.background)
        )
    }
}

@Preview(name = "Settings search - empty, light")
@Composable
private fun SettingsSearchEmptyPreview() {
    FlockYouTheme(darkTheme = false) {
        SettingsSearchResults(
            query = "zzz",
            outcome = SettingsSearchOutcome("zzz", emptyList()),
            onNavigate = {},
            modifier = Modifier.background(MaterialTheme.colorScheme.background)
        )
    }
}

// endregion
