@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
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
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.flockyou.BuildConfig
import com.flockyou.config.NetworkConfig
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SettingsRow
import com.flockyou.ui.components.SwitchRow
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.update.AppUpdatePolicy
import com.flockyou.update.AppUpdateSettings
import com.flockyou.update.AppUpdateSettingsRepository
import com.flockyou.update.AppUpdateSource
import com.flockyou.update.AppUpdateState
import com.flockyou.update.AppUpdateWorker
import com.flockyou.update.AppUpdater
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

    private val _installAllowed = MutableStateFlow(updater.installAllowed())
    /** Android's "Install unknown apps" setting for this app; always true in OEM builds. */
    val installAllowed: StateFlow<Boolean> = _installAllowed.asStateFlow()

    /** The setting is changed outside the app, so it is read again whenever the page is shown. */
    fun refreshInstallAllowed() {
        _installAllowed.value = updater.installAllowed()
    }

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
    ALLOW_INSTALLS("Allow app installs"),
    OPEN_RELEASES("Open the releases page"),
    NONE("Working…")
}

internal fun appUpdateAction(state: AppUpdateState, installAllowed: Boolean = true): AppUpdateAction = when (state) {
    AppUpdateState.Checking, is AppUpdateState.Downloading, is AppUpdateState.Installing -> AppUpdateAction.NONE
    // Pressing it again after dismissing Android's prompt starts over.
    is AppUpdateState.Available, is AppUpdateState.NeedsConfirmation ->
        if (installAllowed) AppUpdateAction.INSTALL else AppUpdateAction.ALLOW_INSTALLS
    is AppUpdateState.ManualInstall -> AppUpdateAction.OPEN_RELEASES
    AppUpdateState.Idle, AppUpdateState.UpToDate, AppUpdateState.NothingInstallable, is AppUpdateState.Failed -> AppUpdateAction.CHECK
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
    AppUpdateState.NothingInstallable ->
        "There are newer releases, but none this app can install as an update. See the releases page"
    is AppUpdateState.ManualInstall -> AppUpdatePolicy.installByHandMessage(state.versionName)
    is AppUpdateState.Failed -> state.message
}

/** What a check sends and who sees it. */
internal fun appUpdatePrivacyText(source: AppUpdateSource): String = when (source) {
    AppUpdateSource.DEVICE_FEED ->
        "A check asks the ChaOS server for this phone model's newest version. The server " +
            "sees your IP address and phone model, nothing about your detections. With Tor " +
            "routing on, it goes through Tor."
    AppUpdateSource.GITHUB_RELEASES ->
        "A check reads the list of releases of this app on GitHub; an update is downloaded from there. " +
            "GitHub sees your IP address, the time and which files you fetch, nothing about your " +
            "phone or your detections. With Tor routing on, it goes through Tor."
}

internal fun appUpdateAutomaticText(source: AppUpdateSource): String =
    "Checks once a day while charging on an unmetered network. " +
        (if (source == AppUpdateSource.GITHUB_RELEASES) {
            "Android may ask you to confirm an update; you then get a notification. "
        } else {
            ""
        }) +
        "Scanning stops for a moment while the app restarts"

private fun openInstallSettings(context: Context) {
    val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
    // A phone without this settings page has nothing else to open.
    runCatching { context.startActivity(intent) }
}

private fun openReleases(context: Context) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("${NetworkConfig.GITHUB_REPO_URL.trimEnd('/')}/releases"))
    runCatching { context.startActivity(intent) }
}

/** System > App updates. Only in builds that can update themselves (Route.isEnabled()). */
@Composable
fun AppUpdatesScreen(onNavigateBack: () -> Unit) {
    val viewModel: AppUpdatesViewModel = hiltViewModel()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val installAllowed by viewModel.installAllowed.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val action = appUpdateAction(state, installAllowed)
    val lastChecked = settings.lastCheckTimestamp.takeIf { it > 0 }
        ?.let { DateUtils.getRelativeTimeSpanString(it).toString() }

    LifecycleResumeEffect(viewModel) {
        viewModel.refreshInstallAllowed()
        onPauseOrDispose { }
    }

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
                        onClick = {
                            when (action) {
                                AppUpdateAction.CHECK -> viewModel.check()
                                AppUpdateAction.INSTALL -> viewModel.install()
                                AppUpdateAction.ALLOW_INSTALLS -> openInstallSettings(context)
                                AppUpdateAction.OPEN_RELEASES -> openReleases(context)
                                AppUpdateAction.NONE -> Unit
                            }
                        },
                        enabled = action != AppUpdateAction.NONE,
                        modifier = Modifier.fillMaxWidth().padding(
                            start = FlockTheme.spacing.lg,
                            end = FlockTheme.spacing.lg,
                            bottom = FlockTheme.spacing.md
                        )
                    ) { Text(action.label) }
                    if (!installAllowed) {
                        SettingsDivider()
                        SettingsRow(
                            title = "Installs are not allowed yet",
                            subtitle = "Android needs your permission before this app can install its own " +
                                "updates: \"Install unknown apps\". Tap to open that setting",
                            icon = Icons.Filled.Lock,
                            onClick = { openInstallSettings(context) },
                            showChevron = true
                        )
                    }
                }
            }
            item(key = "automatic", contentType = "group") {
                SettingsGroup(title = "Automatic") {
                    SwitchRow(
                        title = "Update automatically",
                        subtitle = appUpdateAutomaticText(AppUpdateSource.current),
                        icon = Icons.Filled.SystemUpdate,
                        checked = settings.autoUpdateEnabled,
                        onCheckedChange = viewModel::setAutoUpdate
                    )
                    SettingsDivider()
                    Text(
                        text = appUpdatePrivacyText(AppUpdateSource.current),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(FlockTheme.spacing.lg)
                    )
                }
            }
        }
    }
}
