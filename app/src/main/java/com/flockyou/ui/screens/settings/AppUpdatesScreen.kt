@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens.settings

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.flockyou.BuildConfig
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SettingsRow
import com.flockyou.ui.components.SwitchRow
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.update.AppUpdateSettings
import com.flockyou.update.AppUpdateSettingsRepository
import com.flockyou.update.AppUpdateState
import com.flockyou.update.AppUpdateWorker
import com.flockyou.update.AppUpdater
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AppUpdatesViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val updater: AppUpdater,
    private val repository: AppUpdateSettingsRepository
) : ViewModel() {
    val state: StateFlow<AppUpdateState> = updater.state
    val settings: StateFlow<AppUpdateSettings> =
        repository.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppUpdateSettings())

    fun check() {
        viewModelScope.launch {
            try {
                updater.check()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Already in updater.state, which the screen shows.
            }
        }
    }

    fun install() = AppUpdateWorker.installNow(context)

    fun setAutoUpdate(enabled: Boolean) {
        viewModelScope.launch {
            repository.setAutoUpdateEnabled(enabled)
            AppUpdateWorker.applySetting(context, repository.settings.first())
        }
    }
}

/** What the button of the page does in a given state. */
internal enum class AppUpdateAction(val label: String) {
    CHECK("Check for updates"),
    INSTALL("Download and install"),
    NONE("Working…")
}

internal fun appUpdateAction(state: AppUpdateState): AppUpdateAction = when (state) {
    AppUpdateState.Checking, is AppUpdateState.Downloading, is AppUpdateState.Installing -> AppUpdateAction.NONE
    // Pressing it again after dismissing Android's prompt starts over.
    is AppUpdateState.Available, is AppUpdateState.NeedsConfirmation -> AppUpdateAction.INSTALL
    AppUpdateState.Idle, AppUpdateState.UpToDate, is AppUpdateState.Failed -> AppUpdateAction.CHECK
}

/** One line on where the update stands. [lastChecked] is null when no check has worked yet. */
internal fun appUpdateStatus(state: AppUpdateState, lastChecked: String?, lastError: String?): String = when (state) {
    AppUpdateState.Idle -> when {
        lastError != null -> lastError
        lastChecked != null -> "Last checked $lastChecked"
        else -> "Not checked yet"
    }
    AppUpdateState.Checking -> "Checking…"
    AppUpdateState.UpToDate -> "This is the newest version"
    is AppUpdateState.Available ->
        "Version ${state.release.versionName} is available (${(state.release.apk.size + 500_000) / 1_000_000} MB)"
    is AppUpdateState.Downloading -> "Downloading ${state.release.versionName}: ${state.percent}%"
    is AppUpdateState.Installing -> "Installing ${state.versionName}. The app restarts when it is done"
    is AppUpdateState.NeedsConfirmation -> "Confirm the installation of ${state.versionName} in Android's prompt"
    is AppUpdateState.Failed -> state.message
}

/** System > App updates. Only in builds that can update themselves (Route.isEnabled()). */
@Composable
fun AppUpdatesScreen(onNavigateBack: () -> Unit) {
    val viewModel: AppUpdatesViewModel = hiltViewModel()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val action = appUpdateAction(state)
    val lastChecked = settings.lastCheckTimestamp.takeIf { it > 0 }
        ?.let { DateUtils.getRelativeTimeSpanString(it).toString() }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = { FlockTopBar(title = "App updates", onBack = onNavigateBack) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)
        ) {
            item(key = "version", contentType = "group") {
                SettingsGroup(title = "Version") {
                    SettingsRow(
                        title = "Installed: ${BuildConfig.VERSION_NAME}",
                        subtitle = appUpdateStatus(state, lastChecked, settings.lastError),
                        icon = Icons.Filled.Info
                    )
                    Button(
                        onClick = { if (action == AppUpdateAction.INSTALL) viewModel.install() else viewModel.check() },
                        enabled = action != AppUpdateAction.NONE,
                        modifier = Modifier.fillMaxWidth().padding(
                            start = FlockTheme.spacing.lg,
                            end = FlockTheme.spacing.lg,
                            bottom = FlockTheme.spacing.md
                        )
                    ) { Text(action.label) }
                }
            }
            item(key = "automatic", contentType = "group") {
                SettingsGroup(title = "Automatic") {
                    SwitchRow(
                        title = "Update automatically",
                        subtitle = "Checks once a day while charging on an unmetered network. " +
                            "Scanning stops for a moment while the app restarts",
                        icon = Icons.Filled.SystemUpdate,
                        checked = settings.autoUpdateEnabled,
                        onCheckedChange = viewModel::setAutoUpdate
                    )
                    SettingsDivider()
                    Text(
                        text = "A check asks the ChaOS server for this phone model's newest version. The server " +
                            "sees your IP address and phone model, nothing about your detections. With Tor " +
                            "routing on, it goes through Tor.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(FlockTheme.spacing.lg)
                    )
                }
            }
        }
    }
}
