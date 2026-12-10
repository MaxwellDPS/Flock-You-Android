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

    // ==================== STALKING DETECTION HEURISTICS ====================

    data class StalkingHeuristic(val name: String, val condition: String, val suspicionLevel: SuspicionLevel, val interpretation: String, val actionRequired: String)

    enum class SuspicionLevel(val score: Int, val color: String) {
        CRITICAL(100, "RED"), HIGH(75, "ORANGE"), MEDIUM(50, "YELLOW"), LOW(25, "BLUE"), MINIMAL(10, "GREEN")
    }

    val stalkingHeuristics = listOf(
        StalkingHeuristic("Multiple Locations", "Same tracker at 3+ distinct locations", SuspicionLevel.CRITICAL, "Tracker is FOLLOWING you.", "Document and contact authorities."),
        StalkingHeuristic("Extended Presence", "Same tracker 30+ min while moving", SuspicionLevel.HIGH, "Tracker moving with you, hidden in belongings.", "Search belongings and vehicle."),
        StalkingHeuristic("Possession Signal", "Strong signal (-40 to -60 dBm) with low variance", SuspicionLevel.CRITICAL, "Tracker ON YOUR PERSON.", "Check pockets, bags, shoes immediately."),
        StalkingHeuristic("Home Departure", "Tracker appears when leaving home", SuspicionLevel.CRITICAL, "Planted at home or on vehicle.", "Check vehicle. Consider home security."),
        StalkingHeuristic("Person Correlation", "Disappears with specific person", SuspicionLevel.CRITICAL, "That person owns/planted it.", "Document pattern. May be domestic."),
        StalkingHeuristic("Work Hours Only", "Only appears during work hours", SuspicionLevel.HIGH, "Planted at workplace.", "Search work bag, laptop case, jacket."),
        StalkingHeuristic("Location-Triggered", "Appears after visiting a location", SuspicionLevel.HIGH, "Planted at that location.", "Think about when it first appeared."),
        StalkingHeuristic("Weak Fluctuating", "Weak signal with high variance", SuspicionLevel.MINIMAL, "Passing tracker, not targeting you.", "Monitor but likely safe.")
    )

    // ==================== STALKING RESPONSE GUIDANCE ====================

    object StalkingResponseGuidance {
        val immediateActions = listOf(
            "1. DOCUMENT - Screenshots with timestamps/locations",
            "2. DO NOT DESTROY - It's evidence. Removing battery is OK.",
            "3. If in danger, call 911",
            "4. Faraday bag/metal container stops transmission",
            "5. Note who had access to your belongings/vehicle/home"
        )

        val supportResources = mapOf(
            "National Domestic Violence Hotline" to "1-800-799-7233 (24/7)",
            "SPARC (Stalking Prevention)" to "stalkingawareness.org",
            "Cyber Civil Rights Initiative" to "cybercivilrights.org",
            "Tech Safety (NNEDV)" to "techsafety.org"
        )

        val whatNotToDo = listOf(
            "DO NOT confront stalker directly - can escalate",
            "DO NOT destroy tracker before documenting",
            "DO NOT ignore repeated detections",
            "DO NOT post on social media (alerts stalker)"
        )

        fun getGuidanceForSuspicionLevel(score: Int): String = when {
            score >= 80 -> "CRITICAL: Call 911 if danger. Document now. Hotline: 1-800-799-7233. DO NOT destroy tracker."
            score >= 60 -> "HIGH: Search belongings/vehicle/clothes. Document all. Consider police non-emergency line."
            score >= 40 -> "MODERATE: Monitor across locations. Casual search of items. Continue documenting."
            else -> "LOW: Likely passing tracker. Keep scanning to see if it reappears."
        }
    }

    // ==================== SURVEILLANCE EQUIPMENT CONTEXT ====================

    object SurveillanceEquipmentContext {
        val axonSignalInfo = mapOf(
            "description" to "Axon Signal Sidearm triggers body cameras when weapon drawn. ~1 pps normal, 20-50 pps activated.",
            "triggers" to listOf("Weapon unholstered", "TASER armed", "Siren activated", "Vehicle crash", "Manual button"),
            "what_it_means" to "Police engagement in progress. Multiple body cameras recording. You may be on video."
        )

        val ravenInfo = mapOf(
            "description" to "Flock Safety acoustic surveillance. Listens for gunfire AND 'human distress' (screaming). Solar, 24/7.",
            "vulnerability" to "GainSec research: leaks GPS, battery, network info, detection counts via BLE.",
            "concerns" to listOf("Continuous audio surveillance", "Vague 'distress' definition", "No warrant needed", "False positives trigger police")
        )
    }

    // ==================== SMART HOME PRIVACY CONTEXT ====================

    data class SmartHomeProfile(val manufacturer: String, val lawEnforcementSharing: Boolean, val details: String, val retention: String, val recommendations: List<String>)

    val smartHomeProfiles = mapOf(
        DeviceType.RING_DOORBELL to SmartHomeProfile("Ring (Amazon)", true, "2,500+ police partnerships. Can request footage without user consent.", "60 days", listOf("Disable Neighbors app", "Minimize cloud storage")),
        DeviceType.NEST_CAMERA to SmartHomeProfile("Google/Nest", true, "Can share via legal process. Always-on microphones.", "30 days (paid)", listOf("Review Google Activity", "Disable Familiar face")),
        DeviceType.EUFY_CAMERA to SmartHomeProfile("Eufy/Anker", false, "Claims 'local only' but caught sending thumbnails to cloud (2022).", "Local", listOf("Be skeptical of claims", "Monitor network traffic")),
        DeviceType.BLINK_CAMERA to SmartHomeProfile("Blink (Amazon)", true, "Same as Ring - Amazon ownership.", "60 days", listOf("Use local Sync Module", "Same Ring concerns"))
    )

    // ==================== MAC RANDOMIZATION CONTEXT ====================

    object MacRandomizationContext {
        val explanation = "Modern trackers rotate MACs (~15 min) but are identified by payload, manufacturer data, service UUIDs, and timing."
        val intervals = mapOf("AirTag" to "~15 min", "Tile" to "~10-15 min", "SmartTag" to "~15 min", "Generic" to "Varies")
    }

    // ==================== SSID Patterns ====================
    // Primary detection method - Flock cameras advertise specific SSIDs
    // Pattern data extracted to SsidPatterns.kt for maintainability
    val ssidPatterns: List<DetectionPattern> get() = SsidPatterns.entries

    // ==================== BLE Device Name Patterns ====================
    // Pattern data extracted to BleNamePatterns.kt for maintainability
    val bleNamePatterns: List<DetectionPattern> get() = BleNamePatterns.entries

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

    // ==================== UNKNOWN DEVICE ANALYSIS ====================

    /**
     * Comprehensive analysis result for an unknown BLE device.
     */
    data class UnknownDeviceAnalysis(
        val macAddress: String,
        val manufacturerFromOui: String?,
        val manufacturerCategory: ManufacturerCategory,
        val serviceUuidAnalysis: ServiceUuidAnalysis,
        val advertisingBehavior: AdvertisingBehavior,
        val signalCharacteristics: SignalCharacteristics,
        val classificationConfidence: Float,
        val suggestedDeviceType: DeviceType?,
        val threatAssessment: String,
        val investigationPriority: InvestigationPriority
    )

    /**
     * Categories of manufacturers for quick risk assessment.
     */
    enum class ManufacturerCategory(val riskLevel: Int, val description: String) {
        CONSUMER_ELECTRONICS(1, "Major consumer electronics (Apple, Samsung, Google)"),
        IOT_CHIPMAKER(2, "IoT chip manufacturers (Espressif, Nordic, TI)"),
        TELECOM_MODEM(3, "Cellular/LTE modem makers (Quectel, Telit, Sierra)"),
        NETWORKING(2, "Networking equipment (Cisco, Ubiquiti, TP-Link)"),
        LAW_ENFORCEMENT(5, "Known law enforcement suppliers"),
        SURVEILLANCE(5, "Surveillance equipment manufacturers"),
        UNKNOWN(3, "Unknown manufacturer - requires investigation")
    }

    /**
     * Service UUID analysis for unknown devices.
     */
    data class ServiceUuidAnalysis(
        val totalUuids: Int,
        val standardUuids: List<StandardUuidInfo>,
        val customUuids: List<String>,
        val suspiciousPatterns: List<String>
    )

    /**
     * Information about a standard BLE service UUID.
     */
    data class StandardUuidInfo(
        val uuid: String,
        val name: String,
        val description: String,
        val commonUsage: String
    )

    /**
     * Advertising behavior analysis.
     */
    data class AdvertisingBehavior(
        val advertisingRate: Float,
        val rateCategory: RateCategory,
        val isConsistent: Boolean,
        val behavioralNotes: List<String>
    )

    /**
     * Advertising rate categories.
     */
    enum class RateCategory(val description: String) {
        VERY_LOW("< 0.5 pps - power saving mode or beacon"),
        NORMAL("0.5-2 pps - typical BLE device"),
        ELEVATED("2-10 pps - active device or tracking"),
        HIGH("10-20 pps - aggressive advertising"),
        SPIKE("> 20 pps - activation event or attack")
    }

    /**
     * Signal characteristics analysis.
     */
    data class SignalCharacteristics(
        val rssi: Int,
        val estimatedDistance: String,
        val proximityCategory: ProximityCategory
    )

    /**
     * Proximity categories based on RSSI.
     */
    enum class ProximityCategory(val description: String) {
        IMMEDIATE("On your person or in direct contact"),
        NEAR("Within a few meters - same room"),
        MEDIUM("Within 10-20 meters - nearby"),
        FAR("Beyond 20 meters - could be incidental"),
        EDGE("At detection limit - may be unreliable")
    }

    /**
     * Investigation priority for unknown devices.
     */
    enum class InvestigationPriority(val urgency: Int, val action: String) {
        CRITICAL(4, "Investigate immediately - potential active surveillance"),
        HIGH(3, "Investigate soon - suspicious characteristics"),
        MEDIUM(2, "Monitor over time - gather more data"),
        LOW(1, "Note and continue - likely benign"),
        IGNORE(0, "No action needed - clearly benign")
    }

    // Standard BLE service UUIDs for identification
    private val standardServiceUuids = mapOf(
        "1800" to StandardUuidInfo("1800", "Generic Access", "Basic device info", "All BLE devices"),
        "1801" to StandardUuidInfo("1801", "Generic Attribute", "GATT service discovery", "All BLE devices"),
        "180A" to StandardUuidInfo("180A", "Device Information", "Manufacturer, model, serial", "All BLE devices"),
        "180F" to StandardUuidInfo("180F", "Battery Service", "Battery level", "Consumer devices"),
        "1809" to StandardUuidInfo("1809", "Health Thermometer", "Temperature readings", "Medical/health devices"),
        "1819" to StandardUuidInfo("1819", "Location and Navigation", "GPS/location data", "Fitness/tracking"),
        "FD5A" to StandardUuidInfo("FD5A", "Samsung SmartTag", "Samsung tracker", "Samsung trackers"),
        "FEED" to StandardUuidInfo("FEED", "Tile Tracker", "Tile service", "Tile trackers"),
        "7DFC9000" to StandardUuidInfo("7DFC9000", "Apple Find My", "Find My network", "AirTags, Find My devices"),
        "FE2C" to StandardUuidInfo("FE2C", "Google Fast Pair", "Quick pairing", "Android devices"),
        "FE9F" to StandardUuidInfo("FE9F", "Google", "Google LLC service", "Google devices"),
        "FEAA" to StandardUuidInfo("FEAA", "Eddystone", "Google beacon", "Retail/location beacons"),
        "0000" to StandardUuidInfo("0000", "Generic Service", "Custom implementation", "Various")
    )

    /**
     * Analyze an unknown BLE device comprehensively.
     */
    fun analyzeUnknownDevice(
        macAddress: String,
        deviceName: String?,
        serviceUuids: List<java.util.UUID>,
        manufacturerData: Map<Int, String>,
        rssi: Int,
        advertisingRate: Float
    ): UnknownDeviceAnalysis {
        // Get manufacturer from OUI
        val normalizedMac = macAddress.uppercase().replace("-", ":")
        val oui = normalizedMac.take(8)
        val manufacturer = getManufacturerFromOui(oui)

        // Categorize manufacturer
        val manufacturerCategory = categorizeManufacturer(manufacturer, manufacturerData)

        // Analyze service UUIDs
        val serviceUuidAnalysis = analyzeServiceUuids(serviceUuids)

        // Analyze advertising behavior
        val advertisingBehavior = analyzeAdvertisingBehavior(advertisingRate)

        // Analyze signal characteristics
        val signalCharacteristics = analyzeSignalCharacteristics(rssi)

        // Calculate classification confidence
        val classificationConfidence = calculateClassificationConfidence(
            manufacturer, deviceName, serviceUuids, manufacturerData
        )

        // Suggest device type
        val suggestedDeviceType = suggestDeviceType(
            manufacturer, deviceName, serviceUuids, manufacturerData, advertisingRate
        )

        // Build threat assessment
        val threatAssessment = buildThreatAssessment(
            manufacturerCategory, serviceUuidAnalysis, advertisingBehavior,
            signalCharacteristics, suggestedDeviceType
        )

        // Determine investigation priority
        val investigationPriority = determineInvestigationPriority(
            manufacturerCategory, serviceUuidAnalysis, advertisingBehavior,
            signalCharacteristics, classificationConfidence
        )

        return UnknownDeviceAnalysis(
            macAddress = macAddress,
            manufacturerFromOui = manufacturer,
            manufacturerCategory = manufacturerCategory,
            serviceUuidAnalysis = serviceUuidAnalysis,
            advertisingBehavior = advertisingBehavior,
            signalCharacteristics = signalCharacteristics,
            classificationConfidence = classificationConfidence,
            suggestedDeviceType = suggestedDeviceType,
            threatAssessment = threatAssessment,
            investigationPriority = investigationPriority
        )
    }

    private fun categorizeManufacturer(manufacturer: String?, manufacturerData: Map<Int, String>): ManufacturerCategory {
        // Check manufacturer data IDs first
        if (manufacturerData.containsKey(0x004C)) return ManufacturerCategory.CONSUMER_ELECTRONICS // Apple
        if (manufacturerData.containsKey(0x0075)) return ManufacturerCategory.CONSUMER_ELECTRONICS // Samsung
        if (manufacturerData.containsKey(0x00E0)) return ManufacturerCategory.CONSUMER_ELECTRONICS // Google
        if (manufacturerData.containsKey(0x0059)) return ManufacturerCategory.IOT_CHIPMAKER // Nordic

        return when (manufacturer?.lowercase()) {
            "apple", "samsung", "google", "lg", "oneplus", "htc", "xiaomi" ->
                ManufacturerCategory.CONSUMER_ELECTRONICS
            "espressif", "nordic semiconductor", "texas instruments", "dialog semiconductor" ->
                ManufacturerCategory.IOT_CHIPMAKER
            "quectel", "telit", "sierra wireless", "u-blox" ->
                ManufacturerCategory.TELECOM_MODEM
            "cisco", "ubiquiti", "tp-link", "cradlepoint", "digi international" ->
                ManufacturerCategory.NETWORKING
            "axon", "motorola solutions", "l3harris", "digital ally" ->
                ManufacturerCategory.LAW_ENFORCEMENT
            "flock safety", "soundthinking", "shotspotter" ->
                ManufacturerCategory.SURVEILLANCE
            null -> ManufacturerCategory.UNKNOWN
            else -> ManufacturerCategory.UNKNOWN
        }
    }

    private fun analyzeServiceUuids(serviceUuids: List<java.util.UUID>): ServiceUuidAnalysis {
        val standardUuidInfos = mutableListOf<StandardUuidInfo>()
        val customUuidStrings = mutableListOf<String>()
        val suspiciousPatterns = mutableListOf<String>()

        for (uuid in serviceUuids) {
            val uuidStr = uuid.toString().uppercase()
            val shortForm = uuidStr.substring(4, 8)

            // Check for standard UUID. 8-character keys (e.g. Apple Find My "7DFC9000") are the
            // leading part of a 128-bit UUID and never equal a 4-character short form.
            val standardInfo = standardServiceUuids.entries
                .firstOrNull { it.key.length == 8 && uuidStr.startsWith(it.key) }?.value
                ?: standardServiceUuids[shortForm]
            if (standardInfo != null) {
                standardUuidInfos.add(standardInfo)
                if (uuidStr.startsWith("7DFC9000")) {
                    suspiciousPatterns.add("Apple Find My network service detected")
                }

                // Check for suspicious standard services
                when (shortForm) {
                    "1819" -> suspiciousPatterns.add("Location/Navigation service - device may track position")
                    "1809" -> suspiciousPatterns.add("Health Thermometer - may be repurposed for data exfiltration")
                }
            } else {
                customUuidStrings.add(uuidStr)

                // Check for known suspicious patterns
                if (uuidStr.startsWith("00003")) {
                    suspiciousPatterns.add("Raven-like custom service UUID detected: $shortForm")
                }
                if (uuidStr.contains("7DFC9000", ignoreCase = true)) {
                    suspiciousPatterns.add("Apple Find My network service detected")
                }
            }
        }

        // Check for suspicious combinations
        if (serviceUuids.size > 5) {
            suspiciousPatterns.add("Unusually high number of services (${serviceUuids.size}) - may indicate complex device")
        }

        return ServiceUuidAnalysis(
            totalUuids = serviceUuids.size,
            standardUuids = standardUuidInfos,
            customUuids = customUuidStrings,
            suspiciousPatterns = suspiciousPatterns
        )
    }

    private fun analyzeAdvertisingBehavior(advertisingRate: Float): AdvertisingBehavior {
        val rateCategory = when {
            advertisingRate < 0.5f -> RateCategory.VERY_LOW
            advertisingRate < 2f -> RateCategory.NORMAL
            advertisingRate < 10f -> RateCategory.ELEVATED
            advertisingRate < 20f -> RateCategory.HIGH
            else -> RateCategory.SPIKE
        }

        val behavioralNotes = mutableListOf<String>()
        when (rateCategory) {
            RateCategory.VERY_LOW -> behavioralNotes.add("Low power mode - beacon or sleeping device")
            RateCategory.NORMAL -> behavioralNotes.add("Standard BLE advertising - typical consumer device")
            RateCategory.ELEVATED -> behavioralNotes.add("Elevated rate - active communication or tracking")
            RateCategory.HIGH -> behavioralNotes.add("High rate - aggressive advertising, potential tracker")
            RateCategory.SPIKE -> behavioralNotes.add("SPIKE DETECTED - possible activation event or attack")
        }

        return AdvertisingBehavior(
            advertisingRate = advertisingRate,
            rateCategory = rateCategory,
            isConsistent = true, // Would need historical data to determine
            behavioralNotes = behavioralNotes
        )
    }

    private fun analyzeSignalCharacteristics(rssi: Int): SignalCharacteristics {
        val estimatedDistance = when {
            rssi > -40 -> "< 1m (direct contact)"
            rssi > -50 -> "1-3m (very close)"
            rssi > -60 -> "3-10m (same room)"
            rssi > -70 -> "10-20m (nearby)"
            rssi > -80 -> "20-50m (medium distance)"
            else -> "> 50m (far/unreliable)"
        }

        val proximityCategory = when {
            rssi > -45 -> ProximityCategory.IMMEDIATE
            rssi > -55 -> ProximityCategory.NEAR
            rssi > -70 -> ProximityCategory.MEDIUM
            rssi > -85 -> ProximityCategory.FAR
            else -> ProximityCategory.EDGE
        }

        return SignalCharacteristics(
            rssi = rssi,
            estimatedDistance = estimatedDistance,
            proximityCategory = proximityCategory
        )
    }

    private fun calculateClassificationConfidence(
        manufacturer: String?,
        deviceName: String?,
        serviceUuids: List<java.util.UUID>,
        manufacturerData: Map<Int, String>
    ): Float {
        var confidence = 0.2f // Base confidence for unknown

        if (manufacturer != null) confidence += 0.2f
        if (deviceName != null && deviceName.isNotBlank()) confidence += 0.25f
        if (serviceUuids.isNotEmpty()) confidence += 0.15f
        if (manufacturerData.isNotEmpty()) confidence += 0.2f

        return confidence.coerceIn(0f, 1f)
    }

    private fun suggestDeviceType(
        manufacturer: String?,
        deviceName: String?,
        serviceUuids: List<java.util.UUID>,
        manufacturerData: Map<Int, String>,
        advertisingRate: Float
    ): DeviceType? {
        // Check manufacturer data for known trackers
        if (manufacturerData.containsKey(0x004C)) {
            // Apple - check for AirTag patterns
            val data = manufacturerData[0x004C] ?: ""
            if (data.startsWith("12") || data.startsWith("07")) {
                return DeviceType.AIRTAG
            }
        }
        if (manufacturerData.containsKey(0x067C)) return DeviceType.TILE_TRACKER
        if (manufacturerData.containsKey(0x0075)) return DeviceType.SAMSUNG_SMARTTAG

        // Check service UUIDs
        for (uuid in serviceUuids) {
            val shortForm = uuid.toString().uppercase().substring(4, 8)
            when {
                shortForm == "FD5A" -> return DeviceType.SAMSUNG_SMARTTAG
                shortForm.startsWith("FEED") -> return DeviceType.TILE_TRACKER
            }
        }

        // Check device name patterns
        deviceName?.let { name ->
            matchBleNamePattern(name)?.let { return it.deviceType }
        }

        // High advertising rate suggests activation
        if (advertisingRate > 20f) {
            if (manufacturerData.containsKey(0x0059)) { // Nordic
                return DeviceType.AXON_POLICE_TECH
            }
        }

        return null
    }

    private fun buildThreatAssessment(
        manufacturerCategory: ManufacturerCategory,
        serviceUuidAnalysis: ServiceUuidAnalysis,
        advertisingBehavior: AdvertisingBehavior,
        signalCharacteristics: SignalCharacteristics,
        suggestedDeviceType: DeviceType?
    ): String {
        val assessmentParts = mutableListOf<String>()

        // Manufacturer assessment
        when (manufacturerCategory) {
            ManufacturerCategory.LAW_ENFORCEMENT,
            ManufacturerCategory.SURVEILLANCE -> {
                assessmentParts.add("HIGH RISK: Manufacturer associated with surveillance equipment")
            }
            ManufacturerCategory.TELECOM_MODEM -> {
                assessmentParts.add("MODERATE RISK: LTE modem chip - used in IoT surveillance devices")
            }
            ManufacturerCategory.IOT_CHIPMAKER -> {
                assessmentParts.add("MODERATE RISK: IoT chipmaker - used in various devices including trackers")
            }
            ManufacturerCategory.UNKNOWN -> {
                assessmentParts.add("UNKNOWN RISK: Cannot identify manufacturer")
            }
            else -> {
                assessmentParts.add("LOW RISK: Common consumer electronics manufacturer")
            }
        }

        // Service UUID assessment
        if (serviceUuidAnalysis.suspiciousPatterns.isNotEmpty()) {
            assessmentParts.add("SUSPICIOUS: ${serviceUuidAnalysis.suspiciousPatterns.joinToString("; ")}")
        }

        // Advertising behavior assessment
        if (advertisingBehavior.rateCategory in listOf(RateCategory.HIGH, RateCategory.SPIKE)) {
            assessmentParts.add("WARNING: Abnormal advertising rate detected")
        }

        // Proximity assessment
        if (signalCharacteristics.proximityCategory == ProximityCategory.IMMEDIATE) {
            assessmentParts.add("PROXIMITY: Device is very close - check your belongings")
        }

        return assessmentParts.joinToString("\n")
    }

    private fun determineInvestigationPriority(
        manufacturerCategory: ManufacturerCategory,
        serviceUuidAnalysis: ServiceUuidAnalysis,
        advertisingBehavior: AdvertisingBehavior,
        signalCharacteristics: SignalCharacteristics,
        classificationConfidence: Float
    ): InvestigationPriority {
        var score = 0

        // Manufacturer risk
        score += manufacturerCategory.riskLevel

        // Suspicious patterns
        score += serviceUuidAnalysis.suspiciousPatterns.size

        // Advertising behavior
        when (advertisingBehavior.rateCategory) {
            RateCategory.HIGH -> score += 2
            RateCategory.SPIKE -> score += 4
            else -> {}
        }

        // Proximity
        when (signalCharacteristics.proximityCategory) {
            ProximityCategory.IMMEDIATE -> score += 3
            ProximityCategory.NEAR -> score += 2
            else -> {}
        }

        // Low confidence = more investigation needed
        if (classificationConfidence < 0.5f) score += 1

        return when {
            score >= 10 -> InvestigationPriority.CRITICAL
            score >= 7 -> InvestigationPriority.HIGH
            score >= 4 -> InvestigationPriority.MEDIUM
            score >= 2 -> InvestigationPriority.LOW
            else -> InvestigationPriority.IGNORE
        }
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

    // ==================== REAL-WORLD RF SURVEILLANCE KNOWLEDGE ====================
    // Comprehensive reference data for RF-based surveillance detection

    /**
     * Common surveillance RF frequencies and their typical uses.
     * Essential for understanding what devices operate on which bands.
     */
    object RfFrequencyReference {
        // ==================== Hidden Camera / Bug Detection ====================

        /** Older analog video transmitters - lower quality, easier to detect */
        const val FREQ_900_MHZ = 900_000_000L      // Analog video, old devices
        const val FREQ_1200_MHZ = 1_200_000_000L   // Video transmitters (1.2 GHz)
        const val FREQ_2400_MHZ = 2_400_000_000L   // WiFi cameras, cheap bugs, most IoT
        const val FREQ_5800_MHZ = 5_800_000_000L   // Higher quality video, FPV drones

        /** Remote controls and triggers */
        const val FREQ_315_MHZ = 315_000_000L      // US garage doors, remotes
        const val FREQ_433_MHZ = 433_920_000L      // EU remotes, cheap IoT, key fobs
        const val FREQ_868_MHZ = 868_000_000L      // EU ISM band, LoRa
        const val FREQ_915_MHZ = 915_000_000L      // US ISM band, Amazon Sidewalk

        /** GPS frequencies (for detecting jammers/spoofers) */
        const val GPS_L1_FREQ = 1_575_420_000L     // GPS L1 (primary civilian)
        const val GPS_L2_FREQ = 1_227_600_000L     // GPS L2
        const val GPS_L5_FREQ = 1_176_450_000L     // GPS L5 (newer)
        const val GLONASS_L1_FREQ = 1_602_000_000L // GLONASS
        const val GALILEO_E1_FREQ = 1_575_420_000L // Galileo E1

        /** Cellular bands (for IMSI catcher detection) */
        const val CELL_850_MHZ = 850_000_000L      // 2G/3G
        const val CELL_900_MHZ = 900_000_000L      // 2G/3G GSM
        const val CELL_1800_MHZ = 1_800_000_000L   // 2G DCS
        const val CELL_1900_MHZ = 1_900_000_000L   // 2G/3G PCS
        const val CELL_700_MHZ = 700_000_000L      // LTE Band 12/13/17
        const val CELL_2100_MHZ = 2_100_000_000L   // 3G UMTS
        const val CELL_2600_MHZ = 2_600_000_000L   // LTE Band 7

        val hiddenCameraBugFrequencies = listOf(
            FrequencyBand(900_000_000L, 50_000_000L, "900 MHz Analog Video",
                "Older analog devices - lower quality, easier to detect"),
            FrequencyBand(1_200_000_000L, 100_000_000L, "1.2 GHz Video Transmitters",
                "Higher quality analog video, moderate detection difficulty"),
            FrequencyBand(2_400_000_000L, 100_000_000L, "2.4 GHz WiFi/IoT",
                "Most cheap bugs, WiFi cameras, IoT devices - very common"),
            FrequencyBand(5_800_000_000L, 150_000_000L, "5.8 GHz High Quality",
                "Higher quality video, FPV systems, harder to detect")
        )

        val remoteControlFrequencies = listOf(
            FrequencyBand(315_000_000L, 5_000_000L, "315 MHz (US)",
                "US garage doors, car remotes, some trackers"),
            FrequencyBand(433_920_000L, 5_000_000L, "433 MHz (EU/US)",
                "EU remotes, cheap IoT, key fobs, many trackers")
        )

        data class FrequencyBand(
            val centerHz: Long,
            val bandwidthHz: Long,
            val name: String,
            val description: String
        ) {
            fun contains(frequency: Long): Boolean {
                val halfBandwidth = bandwidthHz / 2
                return frequency in (centerHz - halfBandwidth)..(centerHz + halfBandwidth)
            }

            val startHz: Long get() = centerHz - bandwidthHz / 2
            val endHz: Long get() = centerHz + bandwidthHz / 2

            fun formatRange(): String {
                val startMhz = startHz / 1_000_000.0
                val endMhz = endHz / 1_000_000.0
                return String.format("%.1f - %.1f MHz", startMhz, endMhz)
            }
        }
    }

    // ==================== GPS TRACKER PROFILES ====================

    /**
     * Comprehensive GPS tracker profiles based on real-world deployment patterns.
     * Includes OBD-II, magnetic, and hardwired trackers.
     */
    data class GpsTrackerProfile(
        val id: String,
        val name: String,
        val category: GpsTrackerCategory,
        val manufacturer: String?,
        val powerSource: PowerSource,
        val backhaul: BackhaulType,
        val typicalDeployment: List<String>,
        val physicalDescription: String,
        val detectionMethods: List<String>,
        val dataCollected: List<String>,
        val batteryLife: String?, // null for powered devices
        val commonLocations: List<String>,
        val legalStatus: String,
        val threatScore: Int
    )

    enum class GpsTrackerCategory(val displayName: String) {
        OBD_II_PORT("OBD-II Port Tracker"),
        MAGNETIC("Magnetic/Battery Tracker"),
        HARDWIRED("Hardwired Tracker"),
        PERSONAL("Personal/Asset Tracker"),
        FLEET("Fleet Management")
    }

    enum class PowerSource(val displayName: String) {
        OBD_VEHICLE_POWER("OBD-II Vehicle Power (always on)"),
        VEHICLE_HARDWIRE("Hardwired to Vehicle (always on)"),
        INTERNAL_BATTERY("Internal Battery"),
        BATTERY_WITH_SOLAR("Battery + Solar"),
        EXTERNAL_BATTERY_PACK("External Battery Pack")
    }

    enum class BackhaulType(val displayName: String) {
        CELLULAR_4G("4G LTE Cellular"),
        CELLULAR_3G("3G Cellular"),
        CELLULAR_2G("2G GSM (older)"),
        WIFI("WiFi (config only)"),
        BLUETOOTH("Bluetooth (proximity only)"),
        LORA("LoRa (long range, low power)"),
        SATELLITE("Satellite (Iridium/Globalstar)")
    }

    val gpsTrackerProfiles = detectionPatternsGpsTrackerProfiles

    // ==================== DRONE DETECTION PROFILES ====================

    /**
     * Comprehensive drone profiles with Remote ID information.
     * Remote ID became mandatory in the US starting September 2023.
     */
    data class DroneProfile(
        val id: String,
        val name: String,
        val manufacturer: String,
        val category: DroneCategory,
        val controlFrequencies: List<Long>,
        val controlProtocol: String,
        val hasRemoteId: Boolean, // Required since Sept 2023 in US
        val remoteIdBroadcast: RemoteIdBroadcastType?,
        val wifiPatterns: List<String>,
        val blePatterns: List<String>,
        val ouiPrefixes: List<String>,
        val typicalRange: String,
        val suspiciousIndicators: List<String>,
        val legalRequirements: List<String>
    )

    enum class DroneCategory(val displayName: String) {
        CONSUMER("Consumer/Prosumer"),
        COMMERCIAL("Commercial"),
        RACING_FPV("Racing/FPV"),
        ENTERPRISE("Enterprise"),
        GOVERNMENT("Government/Law Enforcement"),
        DIY("DIY/Custom Built")
    }

    enum class RemoteIdBroadcastType(val displayName: String) {
        WIFI_BEACON("WiFi Beacon Advertisement"),
        BLUETOOTH_5("Bluetooth 5 Long Range"),
        BOTH("WiFi + Bluetooth"),
        NONE("No Remote ID (illegal in US since 9/2023)")
    }

    val droneProfiles = detectionPatternsDroneProfiles

    /**
     * Remote ID information - broadcasts from drones since Sept 2023.
     * Per FAA regulations, drones must broadcast this information.
     */
    data class RemoteIdInfo(
        val serialNumber: String?,      // Drone serial number
        val latitude: Double?,          // Drone current location
        val longitude: Double?,
        val altitude: Double?,          // Altitude in meters
        val speed: Double?,             // Ground speed
        val heading: Double?,           // Direction of travel
        val operatorLatitude: Double?,  // Operator/controller location
        val operatorLongitude: Double?,
        val timestamp: Long,
        val emergencyStatus: Boolean
    )

    /**
     * Check Remote ID apps for drone detection:
     * - DroneScout (available on iOS/Android)
     * - OpenDroneID (open source reference)
     * - AirMap
     */
    val remoteIdDetectionApps = listOf(
        "DroneScout" to "Official FAA-recommended app",
        "OpenDroneID" to "Open source reference implementation",
        "AirMap" to "Commercial drone airspace management"
    )

    // ==================== JAMMING DEVICE SIGNATURES ====================

    /**
     * RF jamming device signatures and detection patterns.
     * NOTE: Jamming devices are ILLEGAL to operate in the US (FCC violation).
     */
    data class JammerProfile(
        val id: String,
        val name: String,
        val targetedBands: List<JammedBand>,
        val detectionSigns: List<String>,
        val typicalUsers: List<String>,
        val legalStatus: String,
        val countermeasures: List<String>
    )

    data class JammedBand(
        val name: String,
        val frequencyRange: String,
        val affectedServices: List<String>
    )

    val jammerProfiles = detectionPatternsJammerProfiles

    // ==================== PROFESSIONAL SURVEILLANCE EQUIPMENT ====================

    /**
     * Professional-grade surveillance equipment profiles.
     * Used by law enforcement, private investigators, and TSCM professionals.
     */
    data class ProfessionalSurveillanceProfile(
        val id: String,
        val name: String,
        val category: ProfessionalCategory,
        val manufacturer: String?,
        val typicalUsers: List<String>,
        val detectionMethods: List<String>,
        val dataCollected: List<String>,
        val legalFramework: String,
        val rfCharacteristics: RfCharacteristics?
    )

    enum class ProfessionalCategory(val displayName: String) {
        LAW_ENFORCEMENT_TRACKER("Law Enforcement GPS Tracker"),
        AUDIO_BUG("Audio Transmitter/Bug"),
        GSM_BUG("GSM/Cellular Bug"),
        TSCM_EQUIPMENT("TSCM Sweep Equipment"),
        FORENSIC_TOOL("Digital Forensics Tool")
    }

    data class RfCharacteristics(
        val frequencyBands: List<String>,
        val modulationType: String?,
        val transmitPower: String?,
        val detectionDifficulty: String
    )

    val professionalSurveillanceProfiles = detectionPatternsProfessionalSurveillanceProfiles

    // ==================== SMART HOME / IoT SECURITY PATTERNS ====================

    /**
     * Extended smart home and IoT security profiles with privacy context.
     */
    data class SmartHomeSecurityProfile(
        val id: String,
        val name: String,
        val manufacturer: String,
        val deviceType: SmartHomeDeviceType,
        val wifiCharacteristics: WifiCharacteristics,
        val bleCharacteristics: BleCharacteristics?,
        val cloudDependency: CloudDependency,
        val lawEnforcementAccess: LawEnforcementAccessProfile,
        val privacyConcerns: List<String>,
        val networkPatterns: List<String>
    )

    enum class SmartHomeDeviceType(val displayName: String) {
        VIDEO_DOORBELL("Video Doorbell"),
        SECURITY_CAMERA("Security Camera"),
        MESH_NETWORK("Mesh Network/Sidewalk"),
        SMART_SPEAKER("Smart Speaker"),
        SMART_LOCK("Smart Lock"),
        BABY_MONITOR("Baby Monitor"),
        MATTER_THREAD("Matter/Thread Device")
    }

    data class WifiCharacteristics(
        val ssidPatterns: List<String>,
        val macPrefixes: List<String>,
        val defaultPorts: List<Int>
    )

    data class BleCharacteristics(
        val namePatterns: List<String>,
        val serviceUuids: List<String>
    )

    enum class CloudDependency(val displayName: String, val description: String) {
        MANDATORY("Cloud Required", "Device requires cloud connection to function"),
        OPTIONAL("Cloud Optional", "Local control possible but cloud available"),
        LOCAL_ONLY("Local Only", "No cloud connectivity - fully local"),
        HYBRID("Hybrid", "Some features require cloud, basic function local")
    }

    data class LawEnforcementAccessProfile(
        val hasPartnership: Boolean,
        val partnershipDetails: String?,
        val canRequestWithoutWarrant: Boolean,
        val ownerNotified: Boolean
    )

    val smartHomeSecurityProfiles = detectionPatternsSmartHomeSecurityProfiles

    // ==================== LAW ENFORCEMENT EQUIPMENT PROFILES ====================

    /**
     * Detailed law enforcement equipment profiles for detection.
     */
    data class LawEnforcementEquipmentProfile(
        val id: String,
        val name: String,
        val category: LEEquipmentCategory,
        val manufacturer: String,
        val wifiPatterns: List<String>,
        val blePatterns: List<String>,
        val macPrefixes: List<String>,
        val capabilities: List<String>,
        val dataUploaded: String,
        val detectionIndicators: List<String>
    )

    enum class LEEquipmentCategory(val displayName: String) {
        BODY_CAMERA("Body Worn Camera"),
        IN_CAR_VIDEO("In-Car Video System"),
        LPR_ALPR("License Plate Reader"),
        RADIO_SYSTEM("Radio Communication"),
        FORENSIC_TOOL("Forensic Tool")
    }

    val lawEnforcementEquipmentProfiles = detectionPatternsLawEnforcementEquipmentProfiles

    // ==================== CONFIRMATION METHODS ====================

    /**
     * Confirmation methods for suspected surveillance devices.
     * Practical steps users can take to verify detections.
     */
    data class ConfirmationMethod(
        val deviceCategory: String,
        val steps: List<ConfirmationStep>,
        val equipment: List<String>,
        val warnings: List<String>
    )

    data class ConfirmationStep(
        val order: Int,
        val action: String,
        val details: String,
        val difficulty: ConfirmationDifficulty
    )

    enum class ConfirmationDifficulty(val displayName: String) {
        EASY("Easy - No special equipment"),
        MODERATE("Moderate - Basic tools/apps"),
        DIFFICULT("Difficult - Special equipment"),
        PROFESSIONAL("Professional - TSCM expertise required")
    }

    val confirmationMethods = detectionPatternsConfirmationMethods

    // ==================== DEVICE METADATA EXTENSIONS ====================

    /**
     * Extended metadata for device profiles including operational context.
     */
    data class DeviceOperationalMetadata(
        val deviceType: DeviceType,
        val estimatedRange: String,
        val powerRequirements: String,
        val typicalDeploymentScenarios: List<String>,
        val legalStatus: LegalStatus,
        val dataCollected: List<String>,
        val dataRetention: String,
        val typicalOperators: List<String>,
        val counterDetectionDifficulty: String,
        val recommendedResponse: List<String>
    )

    data class LegalStatus(
        val generalStatus: String,
        val variances: String?,
        val relevantLaws: List<String>
    )

    val deviceOperationalMetadata = detectionPatternsDeviceOperationalMetadata
}
