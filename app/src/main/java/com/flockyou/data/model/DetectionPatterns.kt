package com.flockyou.data.model

import java.util.UUID

/**
 * Database of known surveillance device signatures
 * Based on data from deflock.me, GainSec research, and FCC filings
 * 
 * Detection methodology:
 * - WiFi: SSID patterns, MAC OUI prefixes from LTE modems
 * - BLE: Device names, Service UUIDs (especially for Raven)
 * 
 * Flock cameras use cellular LTE modems (Quectel, Telit, Sierra Wireless)
 * and emit WiFi for configuration/management
 */
object DetectionPatterns {

    // ==================== CONSUMER TRACKER SPECIFICATIONS ====================
    // Comprehensive real-world knowledge about Bluetooth trackers for stalking detection

    /**
     * Detailed specifications and stalking-relevant information for consumer trackers.
     */
    data class TrackerSpecification(
        val manufacturerId: Int,
        val manufacturerName: String,
        val models: List<TrackerModel>,
        val antiStalkingFeatures: AntiStalkingFeatures,
        val confirmationMethods: List<String>,
        val physicalCharacteristics: PhysicalCharacteristics,
        val networkType: NetworkType,
        val stalkingRisk: StalkingRisk
    )

    data class TrackerModel(
        val name: String,
        val range: String,
        val soundLevel: String,
        val hasUwb: Boolean,
        val batteryType: String,
        val batteryLife: String,
        val dimensions: String,
        val weight: String
    )

    data class AntiStalkingFeatures(
        val alertsVictim: Boolean,
        val alertPlatform: String,
        val playsSoundAutomatically: Boolean,
        val soundDelayHours: IntRange?,
        val canBeScannedByOtherApps: Boolean,
        val ownerInfoAccessible: Boolean,
        val ownerInfoMethod: String?
    )

    data class PhysicalCharacteristics(
        val shape: String,
        val commonHidingSpots: List<String>,
        val visualIdentifiers: String,
        val nfcCapable: Boolean
    )

    enum class NetworkType {
        APPLE_FIND_MY, TILE_NETWORK, SAMSUNG_SMARTTHINGS, STANDALONE_BLE, IBEACON_COMPATIBLE
    }

    enum class StalkingRisk(val level: Int, val description: String) {
        CRITICAL(5, "Frequently used for stalking, hard to detect"),
        HIGH(4, "Often misused, moderate detection difficulty"),
        MEDIUM(3, "Can be misused, but has anti-stalking features"),
        LOW(2, "Rarely used for stalking, easy to detect"),
        MINIMAL(1, "Designed with anti-stalking as priority")
    }

    val trackerSpecifications = detectionPatternsTrackerSpecifications

    // The stalking rule itself (which sightings raise the suspicion score, and by how much) is
    // computed and documented in detection/handler/BleTrackerAnalysis.kt (analyzeTracker).

    // ==================== SSID Patterns ====================
    // Primary detection method - Flock cameras advertise specific SSIDs
    // Pattern data extracted to SsidPatterns.kt for maintainability
    val ssidPatterns: List<DetectionPattern> = SsidPatterns.entries + OpticsSignatures.ssidEntries + RoadsideSignatures.ssidEntries

    // ==================== BLE Device Name Patterns ====================
    // Pattern data extracted to BleNamePatterns.kt for maintainability
    val bleNamePatterns: List<DetectionPattern> = BleNamePatterns.entries + OpticsSignatures.bleNameEntries + RoadsideSignatures.bleNameEntries

    // ==================== Raven Service UUIDs ====================
    // Based on GainSec research - raven_configurations.json
    // Firmware versions 1.1.7, 1.2.0, 1.3.1
    data class RavenServiceInfo(
        val uuid: UUID,
        val name: String,
        val description: String,
        val dataExposed: String,
        val firmwareVersions: List<String>
    )
    
    val ravenServiceUuids = detectionPatternsRavenServiceUuids
    
    val ravenServiceUuidSet: Set<UUID> = ravenServiceUuids.map { it.uuid }.toSet()

    /** Standard Bluetooth SIG services that Raven also exposes; not Raven-specific on their own. */
    val ravenStandardSigServiceUuids: Set<UUID> = setOf(
        UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb"),
        UUID.fromString("00001809-0000-1000-8000-00805f9b34fb"),
        UUID.fromString("00001819-0000-1000-8000-00805f9b34fb")
    )

    // ==================== CACHED REGEX PATTERNS ====================
    // Pre-compile all regex patterns for performance - avoids recompilation on every match

    /**
     * Cache of compiled Regex objects for SSID patterns.
     * Lazy-initialized on first access to avoid startup overhead.
     */
    private val ssidPatternRegexCache: Map<String, Regex> by lazy {
        ssidPatterns.mapNotNull { pattern ->
            try {
                pattern.pattern to Regex(pattern.pattern)
            } catch (e: Exception) {
                null // Skip invalid patterns
            }
        }.toMap()
    }

    /**
     * Cache of compiled Regex objects for BLE name patterns.
     * Lazy-initialized on first access to avoid startup overhead.
     */
    private val bleNamePatternRegexCache: Map<String, Regex> by lazy {
        bleNamePatterns.mapNotNull { pattern ->
            try {
                pattern.pattern to Regex(pattern.pattern)
            } catch (e: Exception) {
                null // Skip invalid patterns
            }
        }.toMap()
    }

    /**
     * Get a cached compiled Regex for the given pattern string.
     * Returns null if the pattern is invalid.
     */
    private fun getCachedSsidRegex(patternString: String): Regex? {
        return ssidPatternRegexCache[patternString]
    }

    /**
     * Get a cached compiled Regex for the given BLE name pattern string.
     * Returns null if the pattern is invalid.
     */
    private fun getCachedBleNameRegex(patternString: String): Regex? {
        return bleNamePatternRegexCache[patternString]
    }

    /**
     * Estimate Raven firmware version based on advertised services
     */
    fun estimateRavenFirmwareVersion(serviceUuids: List<UUID>): String {
        val hasLegacyHealth = serviceUuids.contains(UUID.fromString("00001809-0000-1000-8000-00805f9b34fb"))
        val hasLegacyLocation = serviceUuids.contains(UUID.fromString("00001819-0000-1000-8000-00805f9b34fb"))
        val hasGps = serviceUuids.contains(UUID.fromString("00003100-0000-1000-8000-00805f9b34fb"))
        val hasPower = serviceUuids.contains(UUID.fromString("00003200-0000-1000-8000-00805f9b34fb"))
        val hasUpload = serviceUuids.contains(UUID.fromString("00003400-0000-1000-8000-00805f9b34fb"))
        val hasError = serviceUuids.contains(UUID.fromString("00003500-0000-1000-8000-00805f9b34fb"))
        
        return when {
            hasUpload || hasError -> "1.3.x (Latest - Full diagnostics)"
            hasGps && hasPower -> "1.2.x (GPS + Power monitoring)"
            hasLegacyHealth || hasLegacyLocation -> "1.1.x (Legacy firmware)"
            else -> "Unknown version"
        }
    }
    
    // ==================== MAC Address Prefixes (OUI) ====================
    // LTE modems commonly used in surveillance equipment
    // Flock uses cellular connectivity - these are modem manufacturer OUIs
    // Curated entries first, then IEEE vendor OUIs (cameras, ALPR, glasses) - DetectionPatternsVendorOuis.kt
    val macPrefixes = detectionPatternsMacPrefixes + detectionPatternsVendorMacPrefixes
    
    data class MacPrefix(
        val prefix: String,
        val deviceType: DeviceType,
        val manufacturer: String,
        val threatScore: Int,
        val description: String = "",
        val sourceUrl: String? = null
    )
    
    /**
     * Check if a MAC address matches any known prefix
     */
    fun matchMacPrefix(macAddress: String): MacPrefix? {
        val normalizedMac = macAddress.uppercase().replace("-", ":")
        return macPrefixes.find { normalizedMac.startsWith(it.prefix.uppercase()) }
    }
    
    /**
     * Check if SSID matches any known pattern.
     * Uses pre-compiled cached Regex objects for performance.
     */
    fun matchSsidPattern(ssid: String): DetectionPattern? {
        return ssidPatterns.find { pattern ->
            getCachedSsidRegex(pattern.pattern)?.matches(ssid) ?: false
        }
    }

    /**
     * Check if BLE device name matches any known pattern.
     * Uses pre-compiled cached Regex objects for performance.
     */
    fun matchBleNamePattern(deviceName: String): DetectionPattern? {
        return bleNamePatterns.find { pattern ->
            getCachedBleNameRegex(pattern.pattern)?.matches(deviceName) ?: false
        }
    }
    
    /**
     * Check if any service UUIDs match Raven patterns
     */
    fun matchRavenServices(serviceUuids: List<UUID>): List<RavenServiceInfo> {
        return ravenServiceUuids.filter { it.uuid in serviceUuids }
    }
    
    /**
     * Check if this is a Raven device based on service UUIDs
     */
    fun isRavenDevice(serviceUuids: List<UUID>): Boolean {
        // Need at least 2 Raven services to confirm - but three entries in the list are
        // standard Bluetooth SIG services (Device Information 0x180A, Health Thermometer 0x1809,
        // Location and Navigation 0x1819) that ordinary thermometers and bike computers
        // advertise. Those only count alongside a Raven custom service (0x3100-0x3500), or when
        // all three appear together (the legacy 1.1.x firmware profile).
        val matched = serviceUuids.filter { it in ravenServiceUuidSet }.toSet()
        if (matched.size < 2) return false
        val customCount = matched.count { it !in ravenStandardSigServiceUuids }
        return customCount >= 1 || matched.containsAll(ravenStandardSigServiceUuids)
    }
    
    /**
     * Get detailed info about a device type
     */
    // Device type info data extracted to DeviceTypeInfoEntries.kt for maintainability
    fun getDeviceTypeInfo(deviceType: DeviceType): DeviceTypeInfo {
        return DeviceTypeInfoEntries.getInfo(deviceType)
    }

    data class DeviceTypeInfo(
        val name: String,
        val shortDescription: String,
        val fullDescription: String,
        val capabilities: List<String>,
        val privacyConcerns: List<String>,
        val recommendations: List<String> = emptyList()
    )
    
    // ==================== OUI Manufacturer Lookup ====================
    // Common manufacturer OUIs for quick identification
    private val ouiManufacturers = detectionPatternsOuiManufacturers
    
    /**
     * Try to identify manufacturer from MAC OUI (first 3 octets)
     */
    fun getManufacturerFromOui(oui: String): String? {
        val normalizedOui = oui.uppercase().replace("-", ":").take(8)
        return ouiManufacturers[normalizedOui] ?: macPrefixes.find {
            normalizedOui.startsWith(it.prefix.uppercase())
        }?.manufacturer
    }

    /**
     * Get all built-in patterns as SurveillancePattern objects.
     * Used for merging with custom/downloaded patterns.
     */
    val allPatterns: List<SurveillancePattern> by lazy {
        val patterns = mutableListOf<SurveillancePattern>()

        // Group SSID patterns by device type
        val ssidByDevice = ssidPatterns.groupBy { it.deviceType }
        ssidByDevice.forEach { (deviceType, detectionPatterns) ->
            patterns.add(
                SurveillancePattern(
                    id = "builtin_ssid_${deviceType.name.lowercase()}",
                    name = deviceType.displayName,
                    description = detectionPatterns.first().description,
                    deviceType = deviceType,
                    manufacturer = detectionPatterns.first().manufacturer,
                    threatLevel = scoreToThreatLevel(detectionPatterns.maxOf { it.threatScore }),
                    ssidPatterns = detectionPatterns.map { it.pattern },
                    isBuiltIn = true
                )
            )
        }

        // Group BLE name patterns by device type
        val bleByDevice = bleNamePatterns.groupBy { it.deviceType }
        bleByDevice.forEach { (deviceType, detectionPatterns) ->
            // Check if we already have an entry for this device
            val existingIndex = patterns.indexOfFirst { it.deviceType == deviceType }
            if (existingIndex >= 0) {
                // Merge BLE patterns into existing entry
                val existing = patterns[existingIndex]
                patterns[existingIndex] = existing.copy(
                    bleNamePatterns = detectionPatterns.map { it.pattern }
                )
            } else {
                patterns.add(
                    SurveillancePattern(
                        id = "builtin_ble_${deviceType.name.lowercase()}",
                        name = deviceType.displayName,
                        description = detectionPatterns.first().description,
                        deviceType = deviceType,
                        manufacturer = detectionPatterns.first().manufacturer,
                        threatLevel = scoreToThreatLevel(detectionPatterns.maxOf { it.threatScore }),
                        bleNamePatterns = detectionPatterns.map { it.pattern },
                        isBuiltIn = true
                    )
                )
            }
        }

        // Group MAC prefixes by device type
        val macByDevice = macPrefixes.groupBy { it.deviceType }
        macByDevice.forEach { (deviceType, macPrefixList) ->
            val existingIndex = patterns.indexOfFirst { it.deviceType == deviceType }
            if (existingIndex >= 0) {
                val existing = patterns[existingIndex]
                patterns[existingIndex] = existing.copy(
                    macPrefixes = macPrefixList.map { it.prefix }
                )
            } else {
                patterns.add(
                    SurveillancePattern(
                        id = "builtin_mac_${deviceType.name.lowercase()}",
                        name = deviceType.displayName,
                        description = macPrefixList.first().description,
                        deviceType = deviceType,
                        manufacturer = macPrefixList.first().manufacturer,
                        threatLevel = scoreToThreatLevel(macPrefixList.maxOf { it.threatScore }),
                        macPrefixes = macPrefixList.map { it.prefix },
                        isBuiltIn = true
                    )
                )
            }
        }

        patterns.toList()
    }
}
