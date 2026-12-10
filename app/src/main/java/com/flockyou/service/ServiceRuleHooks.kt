package com.flockyou.service

import android.os.Build
import android.util.Log
import com.flockyou.data.RuleSettingsRepository
import com.flockyou.data.model.Detection
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Scanning-service side of the Detection rules screen and of the pattern toggles:
 *  - collects the rule settings (custom rules + built-in category switches) in the
 *    `:scanning` process and keeps a compiled [CustomRuleMatcher]
 *  - [patternAllows] / [anomalyAllowed]: the single place emitters ask whether the user's
 *    pattern / category toggles allow a detection
 *  - [checkUserRulesBle] / [checkUserRulesWifi]: run custom rules on scan results and feed
 *    matches into the normal detection pipeline (handleDetection)
 */

private const val TAG = "ScanningService"

@EntryPoint
@InstallIn(SingletonComponent::class)
interface RuleSettingsEntryPoint {
    fun ruleSettingsRepository(): RuleSettingsRepository
}

/** Process-local rule state of the scanning service. */
internal object UserRuleState {
    @Volatile var ruleSettings: RuleSettingsRepository.RuleSettings? = null
    @Volatile var matcher: CustomRuleMatcher = CustomRuleMatcher(emptyList())
    @Volatile var job: Job? = null
}

/** (Re)start the rule settings collector; called with the other settings collectors. */
internal fun ScanningService.startRuleSettingsCollector() {
    UserRuleState.job?.cancel()
    val repository = EntryPointAccessors
        .fromApplication(applicationContext, RuleSettingsEntryPoint::class.java)
        .ruleSettingsRepository()
    UserRuleState.job = serviceScope.launch {
        repository.settings.collect { settings ->
            UserRuleState.ruleSettings = settings
            UserRuleState.matcher = CustomRuleMatcher(settings.customRules)
            Log.d(TAG, "Rule settings updated - ${settings.enabledCustomRules.size} enabled custom rule(s)")
        }
    }
}

internal fun stopRuleSettingsCollector() {
    UserRuleState.job?.cancel()
    UserRuleState.job = null
}

/** Pattern toggles + built-in categories for a finished detection. */
internal fun ScanningService.patternAllows(detection: Detection): Boolean {
    val allowed = DetectionSettingsGate.allows(detection, currentDetectionSettings, UserRuleState.ruleSettings)
    if (!allowed) Log.d(TAG, "Detection suppressed by user toggle: ${detection.protocol} ${detection.detectionMethod} ${detection.deviceType}")
    return allowed
}

/** Pattern toggle for an anomaly before it is broadcast or converted. Null passes. */
internal fun ScanningService.anomalyAllowed(pattern: Enum<*>?): Boolean =
    DetectionSettingsGate.isPatternEnabled(pattern, currentDetectionSettings)

/**
 * Run custom rules on a BLE advertisement that no built-in signature matched.
 * @return true when a rule matched (and the detection was handed to the pipeline)
 */
internal suspend fun ScanningService.checkUserRulesBle(
    macAddress: String,
    deviceName: String?,
    rssi: Int,
    serviceUuids: List<java.util.UUID>
): Boolean {
    val matcher = UserRuleState.matcher
    if (matcher.isEmpty) return false
    val detection = matcher.matchBle(
        macAddress, deviceName, rssi, serviceUuids, currentLocation?.latitude, currentLocation?.longitude
    ) ?: return false
    handleDetection(detection)
    return true
}

/** Run custom rules on the WiFi networks of a scan that no built-in signature matched. */
internal suspend fun ScanningService.checkUserRulesWifi(
    results: List<android.net.wifi.ScanResult>,
    alreadyMatchedBssids: Set<String>
) {
    val matcher = UserRuleState.matcher
    if (matcher.isEmpty) return
    for (result in results) {
        val bssid = result.BSSID ?: continue
        if (bssid in alreadyMatchedBssids) continue
        val ssid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            result.wifiSsid?.toString()?.removeSurrounding("\"") ?: ""
        } else {
            @Suppress("DEPRECATION")
            result.SSID ?: ""
        }
        matcher.matchWifi(ssid, bssid, result.level, currentLocation?.latitude, currentLocation?.longitude)
            ?.let { handleDetection(it) }
    }
}
