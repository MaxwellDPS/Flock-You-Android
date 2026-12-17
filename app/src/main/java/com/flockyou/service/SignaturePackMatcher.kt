package com.flockyou.service

import com.flockyou.data.CustomRule
import com.flockyou.data.RuleType
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.sigpack.InstalledPack
import com.flockyou.data.sigpack.PackEntry
import com.flockyou.data.sigpack.PackEntryType
import com.flockyou.data.sigpack.SignaturePack
import com.flockyou.data.sigpack.SignaturePackLimits
import com.flockyou.data.sigpack.SignaturePackPolicy
import java.util.UUID

/**
 * The entries of all active signature packs, compiled for the scanning service.
 *
 * SSID / BLE name / MAC prefix / service UUID entries are turned into [CustomRule]s and run
 * by the same [CustomRuleMatcher] as the user's own rules (same regex validation, same step
 * budget). Bluetooth company IDs, which custom rules do not have, are matched here.
 *
 * Verified packs are consulted before unverified ones. An unverified pack's score is capped
 * below CRITICAL ([SignaturePackLimits.MAX_UNVERIFIED_SCORE]). Entries beyond the global
 * caps are left out rather than slowing the scan loop.
 */
class SignaturePackMatcher(activePacks: List<Source>) {

    /** A pack as the matcher needs it; [verified] decides order, score cap and the label. */
    data class Source(val pack: SignaturePack, val verified: Boolean)

    private val citations = HashMap<String, String>()
    private val companyRules = LinkedHashMap<Int, CustomRule>()
    private val rules: CustomRuleMatcher

    /** Entries left out because of the global caps. */
    val droppedEntries: Int
    val entryCount: Int

    init {
        val converted = mutableListOf<CustomRule>()
        var regexCount = 0
        var total = 0
        var dropped = 0
        val ordered = activePacks.sortedWith(compareByDescending<Source> { it.verified }.thenBy { it.pack.id })
        for (source in ordered) {
            source.pack.entries.forEachIndexed { index, entry ->
                // Aircraft addresses are matched by the ADS-B watch list (adsb/detect/AircraftWatchList.kt)
                if (entry.type == PackEntryType.ICAO_ADDRESS) return@forEachIndexed
                val overTotal = total >= SignaturePackLimits.MAX_ACTIVE_ENTRIES
                val overRegex = entry.type.isRegex && regexCount >= SignaturePackLimits.MAX_ACTIVE_REGEX_ENTRIES
                if (overTotal || overRegex) {
                    dropped++
                    return@forEachIndexed
                }
                val rule = toRule(source, index, entry)
                citations[rule.id] = cite(source, entry)
                if (entry.type == PackEntryType.BLE_COMPANY_ID) {
                    val id = entry.pattern.removePrefix("0x").toIntOrNull(16) ?: return@forEachIndexed
                    companyRules.putIfAbsent(id, rule)
                } else {
                    converted.add(rule)
                }
                total++
                if (entry.type.isRegex) regexCount++
            }
        }
        droppedEntries = dropped
        entryCount = total
        rules = CustomRuleMatcher(converted) { citations[it.id] ?: "$PACK_MARKER ${it.name}: ${it.pattern}" }
    }

    val isEmpty: Boolean get() = entryCount == 0

    fun matchWifi(ssid: String, bssid: String, rssi: Int, latitude: Double?, longitude: Double?): Detection? =
        rules.matchWifi(ssid, bssid, rssi, latitude, longitude)

    fun matchBle(
        macAddress: String,
        deviceName: String?,
        rssi: Int,
        serviceUuids: List<UUID>,
        manufacturerIds: Collection<Int>,
        latitude: Double?,
        longitude: Double?
    ): Detection? {
        rules.matchBle(macAddress, deviceName, rssi, serviceUuids, latitude, longitude)?.let { return it }
        if (companyRules.isEmpty()) return null
        for (id in manufacturerIds) {
            val rule = companyRules[id and 0xFFFF] ?: continue
            return CustomRuleMatcher.buildDetection(
                rule,
                // No dedicated method exists for a company identifier; this is the closest
                // ("manufacturer") and the citation states the company ID.
                method = DetectionMethod.MANUFACTURER_OUI,
                citation = citations[rule.id] ?: "$PACK_MARKER ${rule.name}: ${rule.pattern}",
                protocol = DetectionProtocol.BLUETOOTH_LE, source = DetectionSource.NATIVE_BLE,
                deviceName = deviceName, mac = macAddress, ssid = null, rssi = rssi,
                latitude = latitude, longitude = longitude,
                serviceUuids = serviceUuids.takeIf { it.isNotEmpty() }?.joinToString(",") { it.toString() }
            )
        }
        return null
    }

    private fun toRule(source: Source, index: Int, entry: PackEntry) = CustomRule(
        id = "${source.pack.id}#$index",
        name = entry.name,
        pattern = entry.pattern,
        type = when (entry.type) {
            PackEntryType.SSID_REGEX -> RuleType.SSID_REGEX
            PackEntryType.BLE_NAME_REGEX -> RuleType.BLE_NAME_REGEX
            PackEntryType.MAC_OUI -> RuleType.MAC_PREFIX
            PackEntryType.BLE_SERVICE_UUID -> RuleType.BLE_SERVICE_UUID
            // Not evaluated by CustomRuleMatcher; kept in companyRules only
            PackEntryType.BLE_COMPANY_ID -> RuleType.BLE_SERVICE_UUID
            // Never reaches here (skipped in init)
            PackEntryType.ICAO_ADDRESS -> RuleType.BLE_SERVICE_UUID
        },
        deviceType = entry.deviceType,
        threatScore = SignaturePackPolicy.effectiveScore(entry.threatScore, source.verified),
        description = entry.description,
        enabled = true,
        createdAt = 0L
    )

    companion object {
        /** Prefix put in matchedPatterns by detections from signature packs. */
        const val PACK_MARKER = "[SIGNATURE_PACK]"

        fun cite(source: Source, entry: PackEntry): String {
            val what = if (entry.type == PackEntryType.BLE_COMPANY_ID) "company ID ${entry.pattern}" else entry.pattern
            val status = if (source.verified) "verified" else "unverified"
            return "$PACK_MARKER ${source.pack.name} v${source.pack.version} ($status): ${entry.name}: $what"
        }

        fun fromInstalled(packs: List<InstalledPack>): SignaturePackMatcher =
            SignaturePackMatcher(packs.filter { it.active }.map { Source(it.pack, it.verification.isVerified) })
    }
}
