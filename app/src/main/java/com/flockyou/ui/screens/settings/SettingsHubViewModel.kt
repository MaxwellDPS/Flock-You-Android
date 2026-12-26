package com.flockyou.ui.screens.settings

import android.content.Context
import android.os.PowerManager
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.BuildConfig
import com.flockyou.ai.DetectionAnalyzer
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.AiSettings
import com.flockyou.data.AiSettingsRepository
import com.flockyou.data.BroadcastSettingsRepository
import com.flockyou.data.DetectionSettings
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.data.EspSnifferSettingsRepository
import com.flockyou.data.LlmEnginePreference
import com.flockyou.data.LockMethod
import com.flockyou.data.NetworkSettingsRepository
import com.flockyou.data.NotificationSettings
import com.flockyou.data.NotificationSettingsRepository
import com.flockyou.data.NukeSettings
import com.flockyou.data.NukeSettingsRepository
import com.flockyou.data.PrivacySettings
import com.flockyou.data.PrivacySettingsRepository
import com.flockyou.data.RuleSettingsRepository
import com.flockyou.data.SecuritySettings
import com.flockyou.data.SecuritySettingsRepository
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.torControlsShown
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.privilege.PrivilegeModeDetector
import com.flockyou.scanner.flipper.FlipperClient
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.scanner.flipper.FlipperScannerManager
import com.flockyou.service.BootReceiver
import com.flockyou.service.ScanStatistics
import com.flockyou.service.ScanningServiceConnection
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.screens.HealthSensorFeatures
import com.flockyou.ui.screens.HealthSensorInputs
import com.flockyou.ui.screens.NukeArmingPolicy
import com.flockyou.ui.screens.healthSensorRows
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** Battery and boot state, read from the system (refreshed when the hub resumes). */
@Immutable
data class HubSystemState(val batteryUnrestricted: Boolean = false, val startOnBoot: Boolean = false)

/** Build facts for the footer, About dialog and the advanced Technical details. From BuildConfig only. */
@Immutable
data class HubBuildInfo(
    val versionName: String,
    val versionCode: Int,
    val flavor: String,
    val buildType: String,
    val applicationId: String,
    val enabledFeatures: List<String>,
    val disabledFeatures: List<String>
)

/** Privilege mode detected at runtime, for the About dialog and Technical details. */
@Immutable
data class HubPrivilegeInfo(
    val summary: String,
    val detail: String,
    val capabilities: List<Pair<String, Boolean>>
)

/** The debounced search result for [query]; [query] lets the screen avoid a stale empty state. */
@Immutable
data class SettingsSearchOutcome(val query: String = "", val results: List<SettingsSearchEntry> = emptyList())

/**
 * Settings hub ViewModel: one [state] combining the stores the row summaries need, plus the
 * settings search. Settings are read straight from the multi-process DataStores; service
 * state comes from the process-local flows of [ScanningServiceConnection].
 */
@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
@HiltViewModel
class SettingsHubViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val savedStateHandle: SavedStateHandle,
    detectionSettingsRepository: DetectionSettingsRepository,
    ruleSettingsRepository: RuleSettingsRepository,
    notificationSettingsRepository: NotificationSettingsRepository,
    broadcastSettingsRepository: BroadcastSettingsRepository,
    securitySettingsRepository: SecuritySettingsRepository,
    nukeSettingsRepository: NukeSettingsRepository,
    privacySettingsRepository: PrivacySettingsRepository,
    networkSettingsRepository: NetworkSettingsRepository,
    aiSettingsRepository: AiSettingsRepository,
    flipperScannerManager: FlipperScannerManager,
    private val detectionAnalyzer: DetectionAnalyzer,
    private val serviceConnection: ScanningServiceConnection
) : ViewModel() {

    private companion object {
        const val TAG = "SettingsHubViewModel"
        const val KEY_QUERY = "settings_search_query"
        const val SEARCH_DEBOUNCE_MS = 150L
        const val STOP_TIMEOUT_MS = 5_000L
    }

    private val espSnifferSettingsRepository = EspSnifferSettingsRepository(context.applicationContext)

    val buildInfo: HubBuildInfo = HubBuildInfo(
        versionName = BuildConfig.VERSION_NAME,
        versionCode = BuildConfig.VERSION_CODE,
        flavor = BuildConfig.FLAVOR,
        buildType = BuildConfig.BUILD_TYPE,
        applicationId = BuildConfig.APPLICATION_ID,
        enabledFeatures = OemFeatureFlags.getEnabledFeatures(),
        disabledFeatures = OemFeatureFlags.getDisabledFeatures()
    )

    /** Built-in pattern counts per type, for the advanced Technical details. */
    val builtInPatternCounts: List<Pair<String, Int>> = listOf(
        "SSID patterns" to DetectionPatterns.ssidPatterns.size,
        "BLE name patterns" to DetectionPatterns.bleNamePatterns.size,
        "MAC prefixes" to DetectionPatterns.macPrefixes.size,
        "Raven service UUIDs" to DetectionPatterns.ravenServiceUuids.size
    )

    private val builtInRuleCount: Int = builtInPatternCounts.sumOf { it.second }

    private val _systemState = MutableStateFlow(HubSystemState())
    private val _hasAiCore = MutableStateFlow(false)
    private val _privilege = MutableStateFlow<HubPrivilegeInfo?>(null)

    /** Privilege mode detected at runtime; null until detected. */
    val privilege: StateFlow<HubPrivilegeInfo?> = _privilege.asStateFlow()

    /** Scan statistics (advanced Technical details); collected only while that section is shown. */
    val scanStats: StateFlow<ScanStatistics> = serviceConnection.scanStats

    // ---------- Summary inputs ----------

    private data class SettingsPart(
        val detection: DetectionSettings,
        val customRules: Int,
        val notifications: NotificationSettings,
        val broadcasts: Boolean,
        val security: SecuritySettings
    )

    /** Subtitle of the aircraft receiver row, or null while the row is hidden. */
    private val adsbSummary: Flow<String?> =
        if (!OemFeatureFlags.ADSB_ENABLED) flowOf(null)
        else combine(
            com.flockyou.data.AdsbSettingsRepository(context.applicationContext).settings, serviceConnection.adsbLive
        ) { settings, live -> com.flockyou.ui.screens.adsbHubSummary(settings, live) }.distinctUntilChanged()

    private data class PrivacyPart(
        val nuke: NukeSettings,
        val privacy: PrivacySettings,
        val tor: Boolean,
        val espSniffer: Boolean,
        val ai: AiSettings,
        val adsb: String?
    )

    private data class DevicePart(
        val flipperState: FlipperConnectionState,
        val flipperLink: String?,
        val activeEngine: String?,
        val hasAiCore: Boolean,
        val system: HubSystemState
    )

    private data class SensorCounts(val running: Int = 0, val paused: Int = 0, val total: Int = 0)

    private val settingsPart: Flow<SettingsPart> = combine(
        detectionSettingsRepository.settings,
        ruleSettingsRepository.settings.map { it.customRules.size + it.heuristicRules.size },
        notificationSettingsRepository.settings,
        broadcastSettingsRepository.settings.map { it.enabled },
        securitySettingsRepository.settings
    ) { detection, customRules, notifications, broadcasts, security ->
        SettingsPart(detection, customRules, notifications, broadcasts, security)
    }

    private val privacyPart: Flow<PrivacyPart> = combine(
        if (OemFeatureFlags.NUKE_ENABLED) nukeSettingsRepository.settings else flowOf(NukeSettings()),
        privacySettingsRepository.settings,
        networkSettingsRepository.settings.map { it.useTorProxy },
        combine(
            if (OemFeatureFlags.ESP32_SNIFFER_ENABLED) espSnifferSettingsRepository.settings.map { it.enabled } else flowOf(false),
            adsbSummary
        ) { esp, adsb -> esp to adsb },
        if (OemFeatureFlags.AI_ENABLED) aiSettingsRepository.settings else flowOf(AiSettings())
    ) { nuke, privacy, tor, hardware, ai -> PrivacyPart(nuke, privacy, tor, hardware.first, ai, hardware.second) }

    private val devicePart: Flow<DevicePart> = combine(
        if (OemFeatureFlags.FLIPPER_ZERO_ENABLED) flipperScannerManager.connectionState
        else flowOf(FlipperConnectionState.DISCONNECTED),
        if (OemFeatureFlags.FLIPPER_ZERO_ENABLED) flipperScannerManager.connectionType
        else flowOf(FlipperClient.ConnectionType.NONE),
        if (OemFeatureFlags.AI_ENABLED) detectionAnalyzer.activeEngineName else flowOf(""),
        _hasAiCore,
        _systemState
    ) { state, type, engine, aiCore, system ->
        val link = when (type) {
            FlipperClient.ConnectionType.USB -> "USB"
            FlipperClient.ConnectionType.BLUETOOTH -> "Bluetooth"
            FlipperClient.ConnectionType.NONE -> null
        }
        DevicePart(state, link, engine.ifBlank { null }, aiCore, system)
    }

    private val healthFeatures = HealthSensorFeatures.fromBuild()

    private val subsystemStatuses: Flow<List<SubsystemStatus>> = combine(
        serviceConnection.bleStatus,
        serviceConnection.wifiStatus,
        serviceConnection.locationStatus,
        serviceConnection.cellularStatus,
        serviceConnection.satelliteStatus
    ) { ble, wifi, location, cellular, satellite ->
        listOf(ble, wifi, location, cellular, satellite).map(SubsystemStatus::fromIpcString)
    }

    private val sensorCounts: Flow<SensorCounts> = combine(
        subsystemStatuses,
        serviceConnection.gnssMonitorStatus,
        serviceConnection.serviceFlags.map { it.shannonDiagStatus }.distinctUntilChanged(),
        serviceConnection.detectorHealth,
        serviceConnection.shannonStatus
    ) { s, gnss, shannon, health, shannonReport ->
        val rows = healthSensorRows(
            HealthSensorInputs(
                detectorHealth = health,
                bleStatus = s[0],
                wifiStatus = s[1],
                locationStatus = s[2],
                cellularStatus = s[3],
                satelliteStatus = s[4],
                gnssMonitorStatus = gnss,
                shannonDiagStatus = shannon,
                shannonReport = shannonReport
            ),
            healthFeatures
        )
        SensorCounts(
            running = rows.count { it.countsInSummary && it.running },
            paused = rows.count { it.countsInSummary && it.subsystemStatus is SubsystemStatus.Paused },
            total = rows.count { it.countsInSummary }
        )
    }.distinctUntilChanged()

    /** Every row subtitle, the ARMED flag, the footer and the masked raw inputs. */
    val state: StateFlow<SettingsHubState> = combine(
        settingsPart,
        privacyPart,
        devicePart,
        sensorCounts
    ) { s, p, d, counts ->
        buildSettingsHubState(
            SettingsHubInputs(
                preset = s.detection.currentPreset,
                sensorSummaries = protectionSensorSummaries(s.detection),
                builtInRuleCount = builtInRuleCount,
                customRuleCount = s.customRules,
                notifications = s.notifications,
                broadcastsEnabled = s.broadcasts,
                appLockEnabled = s.security.appLockEnabled,
                lockMethod = s.security.lockMethod,
                nukeEnabled = p.nuke.nukeEnabled,
                nukeTriggersOn = NukeArmingPolicy.enabledTriggerLabels(p.nuke, asksForPin(s.security)).size,
                duressPinSet = p.nuke.duressPinHash.isNotBlank(),
                retention = p.privacy.retentionPeriod,
                ephemeralMode = p.privacy.ephemeralModeEnabled,
                torAvailable = torControlsShown(OemFeatureFlags.TOR_ENABLED, p.tor),
                torEnabled = p.tor,
                flipperState = d.flipperState,
                flipperLink = d.flipperLink.takeIf {
                    d.flipperState == FlipperConnectionState.READY || d.flipperState == FlipperConnectionState.CONNECTED
                },
                espSnifferEnabled = p.espSniffer,
                adsbSummary = p.adsb,
                aiPreference = LlmEnginePreference.entries.find { it.id == p.ai.preferredEngine }
                    ?: LlmEnginePreference.AUTO,
                activeAiEngine = d.activeEngine,
                hasAiCore = d.hasAiCore,
                aiExplanationsOn = p.ai.enabled,
                batteryUnrestricted = d.system.batteryUnrestricted,
                startOnBoot = d.system.startOnBoot,
                sensorsRunning = counts.running,
                sensorsPaused = counts.paused,
                sensorsTotal = counts.total,
                advancedMode = s.detection.advancedMode,
                versionName = buildInfo.versionName,
                flavor = buildInfo.flavor
            )
        )
    }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .catch { e -> Log.e(TAG, "Settings hub summaries failed", e) }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            buildSettingsHubState(SettingsHubInputs(versionName = buildInfo.versionName, flavor = buildInfo.flavor))
        )

    // ---------- Search ----------

    /** The search query, kept in [SavedStateHandle] so it survives process death. */
    val query: StateFlow<String> = savedStateHandle.getStateFlow(KEY_QUERY, "")

    private val advancedMode: Flow<Boolean> = detectionSettingsRepository.advancedMode.distinctUntilChanged()

    /** Debounced (150 ms) search, run on [Dispatchers.Default]; a blank query clears at once. */
    val searchOutcome: StateFlow<SettingsSearchOutcome> = combine(
        query.debounce { if (it.isBlank()) 0L else SEARCH_DEBOUNCE_MS },
        advancedMode,
        _hasAiCore
    ) { q, advanced, aiCore -> Triple(q, advanced, aiCore) }
        .mapLatest { (q, advanced, aiCore) ->
            val results = withContext(Dispatchers.Default) {
                searchSettings(q, settingsSearchEntries, advancedMode = advanced, hasAiCore = aiCore)
            }
            SettingsSearchOutcome(q, results)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), SettingsSearchOutcome())

    /** Results of the current (debounced) query. */
    val searchResults: StateFlow<List<SettingsSearchEntry>> = searchOutcome
        .map { it.results }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

    fun onQueryChange(query: String) {
        savedStateHandle[KEY_QUERY] = query
    }

    init {
        refreshSystemState()
        viewModelScope.launch(Dispatchers.Default) {
            _privilege.value = try {
                val mode = PrivilegeModeDetector.detect(context)
                HubPrivilegeInfo(
                    summary = privilegeLabel(mode),
                    detail = PrivilegeModeDetector.getModeDescription(mode) + " (" + mode.toString() + ")",
                    capabilities = PrivilegeModeDetector.getCapabilitiesSummary(mode)
                )
            } catch (e: Exception) {
                Log.w(TAG, "Privilege mode detection failed", e)
                null
            }
        }
        if (OemFeatureFlags.AI_ENABLED) {
            viewModelScope.launch(Dispatchers.Default) {
                _hasAiCore.value = try {
                    detectionAnalyzer.getDeviceCapabilities().hasAiCore
                } catch (e: Exception) {
                    Log.w(TAG, "AI capability check failed", e)
                    false
                }
            }
        }
    }

    /** Re-reads battery optimisation and start-on-boot; called when the hub resumes. */
    fun refreshSystemState() {
        viewModelScope.launch(Dispatchers.IO) {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val unrestricted = try {
                powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true
            } catch (e: Exception) {
                false
            }
            _systemState.value = HubSystemState(
                batteryUnrestricted = unrestricted,
                startOnBoot = BootReceiver.isAutoStartOnBoot(context)
            )
        }
    }
}

/** The app lock asks for a PIN: failed unlocks and the duress PIN are only seen there. */
private fun asksForPin(s: SecuritySettings): Boolean = s.appLockEnabled &&
    (s.lockMethod == LockMethod.PIN || s.lockMethod == LockMethod.PIN_OR_BIOMETRIC)

private fun privilegeLabel(mode: PrivilegeMode): String = when (mode) {
    is PrivilegeMode.Sideload -> "Sideload"
    is PrivilegeMode.System -> "System"
    is PrivilegeMode.OEM -> "OEM"
}
