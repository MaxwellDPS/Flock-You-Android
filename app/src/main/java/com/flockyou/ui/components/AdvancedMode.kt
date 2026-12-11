package com.flockyou.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.DetectionSettingsRepository

/**
 * The single app-wide Advanced mode value.
 *
 * - `false`: simple mode (default). Plain language and curated fields.
 * - `true`: advanced mode. A strict superset of everything shown in simple mode, plus the
 *   technical details (identifiers, raw fields, diagnostics).
 *
 * Read it from any composable with `LocalAdvancedMode.current`; no ViewModel is needed.
 * It is provided once near the root by [ProvideAdvancedMode].
 */
val LocalAdvancedMode = staticCompositionLocalOf { false }

/**
 * Provides [LocalAdvancedMode] from the persisted switch in [repository]
 * ([DetectionSettingsRepository.advancedMode]).
 */
@Composable
fun ProvideAdvancedMode(
    repository: DetectionSettingsRepository,
    content: @Composable () -> Unit
) {
    val advancedMode by repository.advancedMode.collectAsStateWithLifecycle(initialValue = false)
    ProvideAdvancedMode(advancedMode = advancedMode, content = content)
}

/** Provides a fixed [LocalAdvancedMode] value; for previews and tests. */
@Composable
fun ProvideAdvancedMode(
    advancedMode: Boolean,
    content: @Composable () -> Unit
) {
    CompositionLocalProvider(LocalAdvancedMode provides advancedMode, content = content)
}
