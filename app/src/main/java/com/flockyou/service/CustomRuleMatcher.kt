package com.flockyou.service

import com.flockyou.data.CustomRule
import com.flockyou.data.RuleRegexSafety
import com.flockyou.data.RuleType
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.data.model.scoreToThreatLevel
import com.google.gson.Gson
import java.util.UUID

/**
 * The user's enabled custom rules (SSID regex, BLE name regex, MAC prefix, BLE service UUID),
 * compiled once whenever the rule list changes, and matched against WiFi / BLE scan results.
 *
 * Regex rules are re-validated with [RuleRegexSafety] (rules saved by older versions were not
 * checked) and matched with a step budget; a rule that fails validation is skipped.
 * Other rule types (cellular, satellite, RF, ultrasonic) are not evaluated.
 */
class CustomRuleMatcher(
    rules: List<CustomRule>,
    /**
     * The matchedPatterns line of a detection. Signature packs ([SignaturePackMatcher]) reuse
     * this matcher for their entries and cite the pack instead of a custom rule.
     */
    private val citation: (CustomRule) -> String = { "${DetectionSettingsGate.CUSTOM_RULE_MARKER} ${it.name}: ${it.pattern}" }
) {

    private class Compiled(val rule: CustomRule, val regex: Regex?, val normalized: String?)

    private val compiled: List<Compiled> = rules
        .filter { it.enabled && it.type in RuleRegexSafety.EVALUATED_TYPES }
        .filter { RuleRegexSafety.validateRule(it.type, it.pattern) == null }
        .mapNotNull { rule ->
            when (rule.type) {
                RuleType.SSID_REGEX, RuleType.BLE_NAME_REGEX ->
                    RuleRegexSafety.compile(rule.pattern)?.let { Compiled(rule, it, null) }
                RuleType.MAC_PREFIX -> Compiled(rule, null, normalizeMac(rule.pattern))
                RuleType.BLE_SERVICE_UUID -> Compiled(rule, null, normalizeUuid(rule.pattern))
                else -> null
            }
        }

    val isEmpty: Boolean get() = compiled.isEmpty()

    /** First matching rule for a WiFi network, as a detection; null when none matches. */
    fun matchWifi(ssid: String, bssid: String, rssi: Int, latitude: Double?, longitude: Double?): Detection? {
        val mac = normalizeMac(bssid)
        for (c in compiled) {
            val hit = when (c.rule.type) {
                RuleType.SSID_REGEX -> ssid.isNotEmpty() && RuleRegexSafety.containsMatch(c.regex!!, ssid)
                RuleType.MAC_PREFIX -> mac.startsWith(c.normalized!!)
                else -> false
            }
            if (hit) {
                return build(c.rule, DetectionProtocol.WIFI, DetectionSource.NATIVE_WIFI,
                    deviceName = null, mac = bssid, ssid = ssid.ifEmpty { null }, rssi = rssi,
                    latitude = latitude, longitude = longitude, serviceUuids = null)
            }
        }
        return null
    }

    /** First matching rule for a BLE advertisement, as a detection; null when none matches. */
    fun matchBle(
        macAddress: String,
        deviceName: String?,
        rssi: Int,
        serviceUuids: List<UUID>,
        latitude: Double?,
        longitude: Double?
    ): Detection? {
        val mac = normalizeMac(macAddress)
        val uuids = serviceUuids.map { it.toString().lowercase() }
        for (c in compiled) {
            val hit = when (c.rule.type) {
                RuleType.BLE_NAME_REGEX -> !deviceName.isNullOrEmpty() && RuleRegexSafety.containsMatch(c.regex!!, deviceName)
                RuleType.BLE_SERVICE_UUID -> c.normalized in uuids
                RuleType.MAC_PREFIX -> mac.startsWith(c.normalized!!)
                else -> false
            }
            if (hit) {
                return build(c.rule, DetectionProtocol.BLUETOOTH_LE, DetectionSource.NATIVE_BLE,
                    deviceName = deviceName, mac = macAddress, ssid = null, rssi = rssi,
                    latitude = latitude, longitude = longitude,
                    serviceUuids = serviceUuids.takeIf { it.isNotEmpty() }?.joinToString(",") { it.toString() })
            }
        }
        return null
    }

    private fun build(
        rule: CustomRule,
        protocol: DetectionProtocol,
        source: DetectionSource,
        deviceName: String?,
        mac: String,
        ssid: String?,
        rssi: Int,
        latitude: Double?,
        longitude: Double?,
        serviceUuids: String?
    ): Detection = buildDetection(
        rule,
        method = when (rule.type) {
            RuleType.SSID_REGEX -> DetectionMethod.SSID_PATTERN
            RuleType.BLE_NAME_REGEX -> DetectionMethod.BLE_DEVICE_NAME
            RuleType.BLE_SERVICE_UUID -> DetectionMethod.BLE_SERVICE_UUID
            else -> DetectionMethod.MAC_PREFIX
        },
        citation = citation(rule),
        protocol = protocol, source = source, deviceName = deviceName, mac = mac, ssid = ssid, rssi = rssi,
        latitude = latitude, longitude = longitude, serviceUuids = serviceUuids
    )

    companion object {
        private val GSON = Gson()

        fun normalizeMac(mac: String): String = mac.uppercase().replace('-', ':')

        /** Full UUID, or a 16-bit short UUID expanded on the Bluetooth base UUID. */
        fun normalizeUuid(pattern: String): String {
            val p = pattern.trim().lowercase()
            return if (p.length == 4) "0000$p-0000-1000-8000-00805f9b34fb" else p
        }

        /** The detection a matched rule produces; shared with [SignaturePackMatcher]. */
        internal fun buildDetection(
            rule: CustomRule,
            method: DetectionMethod,
            citation: String,
            protocol: DetectionProtocol,
            source: DetectionSource,
            deviceName: String?,
            mac: String,
            ssid: String?,
            rssi: Int,
            latitude: Double?,
            longitude: Double?,
            serviceUuids: String?
        ): Detection = Detection(
            protocol = protocol,
            detectionMethod = method,
            deviceType = rule.deviceType,
            deviceName = deviceName,
            macAddress = mac,
            ssid = ssid,
            rssi = rssi,
            signalStrength = rssiToSignalStrength(rssi),
            latitude = latitude,
            longitude = longitude,
            threatLevel = scoreToThreatLevel(rule.threatScore),
            threatScore = rule.threatScore,
            serviceUuids = serviceUuids,
            matchedPatterns = GSON.toJson(listOf(citation)),
            detectionSource = source
        )
    }
}
