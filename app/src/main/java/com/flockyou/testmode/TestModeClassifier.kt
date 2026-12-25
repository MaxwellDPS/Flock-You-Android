package com.flockyou.testmode

import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.VendorBleSignatures
import com.flockyou.detection.handler.WifiNameOnlyRules
import java.util.UUID

/**
 * Classifies test-mode mock advertisements with the real signature database (name / SSID
 * regexes, SIG vendor signatures, MAC OUIs), so a scenario's detections show the device type the
 * live pipeline would assign instead of a generic placeholder.
 */
internal object TestModeClassifier {

    data class Match(
        val deviceType: DeviceType,
        val manufacturer: String?,
        val threatScore: Int,
        val method: DetectionMethod,
        val description: String
    )

    fun classifyBle(
        name: String?,
        serviceUuids: List<String>,
        manufacturerData: Map<Int, ByteArray>,
        macAddress: String
    ): Match? {
        name?.takeIf { it.isNotBlank() }?.let { n ->
            DetectionPatterns.matchBleNamePattern(n)?.let {
                return Match(it.deviceType, it.manufacturer, it.threatScore, DetectionMethod.BLE_DEVICE_NAME, it.description)
            }
        }
        val uuids = serviceUuids.mapNotNull { runCatching { UUID.fromString(it) }.getOrNull() }
        val hexData = manufacturerData.mapValues { (_, bytes) -> bytes.joinToString("") { "%02X".format(it) } }
        VendorBleSignatures.match(uuids, hexData)?.let {
            val method = if (it.matchedByUuid(uuids)) DetectionMethod.BLE_SERVICE_UUID else DetectionMethod.MANUFACTURER_OUI
            return Match(it.deviceType, it.manufacturer, it.threatScore, method, it.description)
        }
        return macMatch(macAddress)
    }

    fun classifyWifi(ssid: String?, bssid: String): Match? {
        ssid?.takeIf { it.isNotBlank() }?.let { s ->
            DetectionPatterns.matchSsidPattern(s)?.let {
                val verdict = WifiNameOnlyRules.verdict(it, s, bssid)
                return Match(
                    it.deviceType, if (verdict != null) verdict.manufacturer else it.manufacturer,
                    verdict?.threatScore ?: it.threatScore, DetectionMethod.SSID_PATTERN, it.description
                )
            }
        }
        return macMatch(bssid)
    }

    private fun macMatch(mac: String): Match? = DetectionPatterns.matchMacPrefix(mac)?.let {
        Match(it.deviceType, it.manufacturer, it.threatScore, DetectionMethod.MAC_PREFIX, it.description)
    }
}
