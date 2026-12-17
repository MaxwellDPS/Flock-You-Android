package com.flockyou.service

import android.os.Build
import android.util.Log
import com.flockyou.data.RuleSettingsRepository
import com.flockyou.data.model.Detection
import com.flockyou.data.sigpack.SignaturePackRepository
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
 *  - [checkUserRulesBle] / [checkUserRulesWifi]: run custom rules, then the active signature
 *    packs, on scan results that no built-in signature matched and feed matches into the
 *    normal detection pipeline (handleDetection)
 *  - collects the signature pack state and keeps a compiled [SignaturePackMatcher]; packs are
 *    re-validated and re-verified in this process, and a pack that fails is simply not loaded
 */

private const val TAG = "ScanningService"

@EntryPoint
@InstallIn(SingletonComponent::class)
interface RuleSettingsEntryPoint {
    fun ruleSettingsRepository(): RuleSettingsRepository
    fun signaturePackRepository(): SignaturePackRepository
}

/** Process-local rule state of the scanning service. */
internal object UserRuleState {
    @Volatile var ruleSettings: RuleSettingsRepository.RuleSettings? = null
    @Volatile var matcher: CustomRuleMatcher = CustomRuleMatcher(emptyList())
    @Volatile var job: Job? = null
    @Volatile var packMatcher: SignaturePackMatcher = SignaturePackMatcher(emptyList())
    @Volatile var packJob: Job? = null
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
    startSignaturePackCollector()
}

/** Keep the compiled matcher of the active signature packs in step with the pack store. */
private fun ScanningService.startSignaturePackCollector() {
    UserRuleState.packJob?.cancel()
    val repository = EntryPointAccessors
        .fromApplication(applicationContext, RuleSettingsEntryPoint::class.java)
        .signaturePackRepository()
    UserRuleState.packJob = serviceScope.launch {
        try {
            repository.state.collect { state ->
                // A pack must never take the scanner down: anything unexpected unloads all packs
                UserRuleState.packMatcher = try {
                    SignaturePackMatcher.fromInstalled(state.packs)
                } catch (e: Exception) {
                    Log.e(TAG, "Signature packs could not be compiled; none are active", e)
                    SignaturePackMatcher(emptyList())
                }
                // The same packs' aircraft addresses, for the ADS-B receiver (AdsbDetections.kt)
                AircraftDetectionState.updateWatchList(state.packs)
                val matcher = UserRuleState.packMatcher
                Log.d(TAG, "Signature packs updated - ${state.activePacks.size} active pack(s), " +
                    "${matcher.entryCount} entr(ies), ${matcher.droppedEntries} over the cap")
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Signature pack store could not be read; none are active", e)
            UserRuleState.packMatcher = SignaturePackMatcher(emptyList())
        }
    }
}

internal fun stopRuleSettingsCollector() {
    UserRuleState.job?.cancel()
    UserRuleState.job = null
    UserRuleState.packJob?.cancel()
    UserRuleState.packJob = null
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
 * Run custom rules, then signature packs, on a BLE advertisement that no built-in signature
 * matched. [manufacturerIds] are the Bluetooth company identifiers of its manufacturer data.
 * @return true when a rule or pack entry matched (and the detection was handed to the pipeline)
 */
internal suspend fun ScanningService.checkUserRulesBle(
    macAddress: String,
    deviceName: String?,
    rssi: Int,
    serviceUuids: List<java.util.UUID>,
    manufacturerIds: Collection<Int> = emptyList()
): Boolean {
    val matcher = UserRuleState.matcher
    val packs = UserRuleState.packMatcher
    if (matcher.isEmpty && packs.isEmpty) return false
    val latitude = currentLocation?.latitude
    val longitude = currentLocation?.longitude
    val detection = matcher.matchBle(macAddress, deviceName, rssi, serviceUuids, latitude, longitude)
        ?: packs.matchBle(macAddress, deviceName, rssi, serviceUuids, manufacturerIds, latitude, longitude)
        ?: return false
    handleDetection(detection)
    return true
}

/** Run custom rules, then signature packs, on the WiFi networks of a scan that no built-in signature matched. */
internal suspend fun ScanningService.checkUserRulesWifi(
    results: List<android.net.wifi.ScanResult>,
    alreadyMatchedBssids: Set<String>
) {
    val matcher = UserRuleState.matcher
    val packs = UserRuleState.packMatcher
    if (matcher.isEmpty && packs.isEmpty) return
    for (result in results) {
        val bssid = result.BSSID ?: continue
        if (bssid in alreadyMatchedBssids) continue
        val ssid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            result.wifiSsid?.toString()?.removeSurrounding("\"") ?: ""
        } else {
            @Suppress("DEPRECATION")
            result.SSID ?: ""
        }
        val latitude = currentLocation?.latitude
        val longitude = currentLocation?.longitude
        (matcher.matchWifi(ssid, bssid, result.level, latitude, longitude)
            ?: packs.matchWifi(ssid, bssid, result.level, latitude, longitude))
            ?.let { handleDetection(it) }
    }
}
