package com.flockyou.ui.components

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * The app-wide snackbar host. The app scaffold provides one [SnackbarHostState] and draws its
 * SnackbarHost above the bottom bar, so tab screens and pushed screens share one host and a message
 * survives a tab switch. Null when nothing provides it (previews, isolated tests).
 */
val LocalAppSnackbarHostState = staticCompositionLocalOf<SnackbarHostState?> { null }

/**
 * The provided [LocalAppSnackbarHostState], or a remembered local host when none is provided.
 *
 * A screen that calls this outside the app scaffold must draw its own SnackbarHost for the fallback
 * to be visible.
 */
@Composable
fun rememberAppSnackbarHostState(): SnackbarHostState {
    val provided = LocalAppSnackbarHostState.current
    val fallback = remember { SnackbarHostState() }
    return provided ?: fallback
}
