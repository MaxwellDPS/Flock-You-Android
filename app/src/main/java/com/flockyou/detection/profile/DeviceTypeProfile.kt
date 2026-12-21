package com.flockyou.detection.profile

import com.flockyou.data.model.DeviceType

/**
 * Centralized device type profile system.
 * Contains comprehensive information about each surveillance device type including:
 * - Device descriptions and categories
 * - Privacy impact assessments
 * - Data collection capabilities
 * - Legal frameworks
 * - Actionable recommendations
 * - AI prompt templates for LLM analysis
 * - Threat scoring with contextual modifiers
 */

// ==================== ENUMS ====================

/**
 * Privacy impact level for surveillance devices.
 */
enum class PrivacyImpact(val displayName: String, val description: String) {
    CRITICAL("Critical", "Immediate and severe privacy violation - active interception or invasive surveillance"),
    HIGH("High", "Significant privacy concerns - persistent tracking or recording of personal data"),
    MEDIUM("Medium", "Moderate privacy impact - data collection that could enable profiling"),
    LOW("Low", "Limited privacy implications - minimal personal data exposure"),
    MINIMAL("Minimal", "Negligible privacy concerns - standard infrastructure or consumer devices")
}

/**
 * Urgency level for recommendations.
 */
enum class RecommendationUrgency(val displayName: String, val color: String) {
    IMMEDIATE("Immediate Action", "#FF0000"),
    HIGH("High Priority", "#FF6600"),
    MEDIUM("Medium Priority", "#FFAA00"),
    LOW("Low Priority", "#00AA00"),
    INFORMATIONAL("For Awareness", "#0066FF")
}

// ==================== DATA CLASSES ====================

/**
 * Actionable recommendation for a detected device.
 */
data class Recommendation(
    val priority: Int, // 1-5, where 1 is highest priority
    val action: String,
    val urgency: RecommendationUrgency,
    val explanation: String? = null
)

/**
 * Threat score modifier based on contextual conditions.
 */
data class ThreatModifier(
    val condition: String,
    val scoreAdjustment: Int, // Positive or negative adjustment
    val description: String
)

/**
 * Comprehensive profile for a surveillance device type.
 */
data class DeviceTypeProfile(
    val deviceType: DeviceType,
    val description: String,
    val category: String,
    val surveillanceType: String,
    val typicalOperator: String,
    val legalFramework: String?,
    val dataCollected: List<String>,
    val privacyImpact: PrivacyImpact,
    val recommendations: List<Recommendation>,
    val aiPromptTemplate: String?,
    val threatScoreBase: Int,
    val threatModifiers: List<ThreatModifier>,
    // User-friendly fields for different explanation levels
    val simpleDescription: String? = null,
    val simplePrivacyImpact: String? = null
)

// ==================== REGISTRY ====================

/**
 * Registry containing profiles for all 76+ device types.
 * Provides centralized access to device information previously scattered
 * across DetectionAnalyzer.kt methods (getDeviceInfo, getDataCollectionTypes, getRecommendations).
 */
object DeviceTypeProfileRegistry {

    private val profiles: Map<DeviceType, DeviceTypeProfile> by lazy {
        buildProfileMap()
    }

    /**
     * Get the profile for a specific device type.
     * Returns a default profile if the device type is not found.
     */
    fun getProfile(deviceType: DeviceType): DeviceTypeProfile {
        return profiles[deviceType] ?: createDefaultProfile(deviceType)
    }

    /**
     * Get all registered profiles.
     */
    fun getAllProfiles(): Collection<DeviceTypeProfile> = profiles.values

    /**
     * Get profiles by category.
     */
    fun getProfilesByCategory(category: String): List<DeviceTypeProfile> {
        return profiles.values.filter { it.category.equals(category, ignoreCase = true) }
    }

    /**
     * Get profiles by privacy impact level.
     */
    fun getProfilesByPrivacyImpact(impact: PrivacyImpact): List<DeviceTypeProfile> {
        return profiles.values.filter { it.privacyImpact == impact }
    }

    /**
     * Get all unique categories.
     */
    fun getAllCategories(): Set<String> {
        return profiles.values.map { it.category }.toSet()
    }

    private fun buildProfileMap(): Map<DeviceType, DeviceTypeProfile> {
        // The first profile groups live in InfrastructureAndConsumerProfiles.kt and
        // NetworkAndCommercialProfiles.kt; the order of the groups is unchanged.
        return infrastructureAndConsumerProfiles() + networkAndCommercialProfiles() + mapOf(
            // ==================== Military/Government ====================
            DeviceType.L3HARRIS_SURVEILLANCE to DeviceTypeProfile(
                deviceType = DeviceType.L3HARRIS_SURVEILLANCE,
                description = "L3Harris surveillance technology detected. Major defense contractor providing military-grade surveillance, communications, and intelligence equipment.",
                category = "Military Surveillance",
                surveillanceType = "Advanced Surveillance",
                typicalOperator = "Military, intelligence agencies, law enforcement",
                legalFramework = "Subject to classification and oversight",
                dataCollected = listOf(
                    "Advanced surveillance data",
                    "Communications interception capability",
                    "Intelligence gathering"
                ),
                privacyImpact = PrivacyImpact.CRITICAL,
                recommendations = listOf(
                    Recommendation(1, "Military-grade surveillance equipment detected", RecommendationUrgency.HIGH),
                    Recommendation(2, "Exercise extreme caution with communications", RecommendationUrgency.HIGH)
                ),
                aiPromptTemplate = null,
                threatScoreBase = 90,
                threatModifiers = emptyList()
            ),

            // ==================== Ultrasonic ====================
            DeviceType.ULTRASONIC_JAMMER to DeviceTypeProfile(
                deviceType = DeviceType.ULTRASONIC_JAMMER,
                description = "Possible ultrasonic microphone jammer: strong energy filling the very top of the microphone's range (22-24 kHz at 48 kHz capture) in several scans, well above the band below it. A recording blocker leaves this pattern when part of its output falls inside what the phone captures; steady added noise in the audible range at the same time corroborates it. The source is not identified: any strong emitter filling that band reads the same, and an emitter wholly above 24 kHz is not seen at all.",
                category = "Audio Interference",
                surveillanceType = "Recording Denial",
                typicalOperator = "Not identified",
                legalFramework = null,
                // A jammer collects nothing; what it does is listed under recommendations
                dataCollected = emptyList(),
                privacyImpact = PrivacyImpact.LOW,
                recommendations = listOf(
                    Recommendation(1, "If you rely on a recording or a call here, check that it is intelligible", RecommendationUrgency.MEDIUM),
                    Recommendation(2, "Move away from the source: the effect falls off quickly with distance", RecommendationUrgency.LOW),
                    Recommendation(3, "Check the technical details: the band levels are measured; the source is not identified", RecommendationUrgency.INFORMATIONAL)
                ),
                aiPromptTemplate = "Analyze this possible ultrasonic microphone jammer finding. Use only the measured band levels and their persistence. The source is not identified: say that other strong ultrasonic emitters give the same reading, and do not name a product.",
                threatScoreBase = 45,
                threatModifiers = listOf(
                    ThreatModifier("Steady audible noise at the same time", 10, "By-products of a jammer in the microphone")
                ),
                simpleDescription = "Something nearby may be emitting strong ultrasound that spoils recordings",
                simplePrivacyImpact = "Recordings and calls made here may come out noisy"
            ),
            DeviceType.ULTRASONIC_BEACON to DeviceTypeProfile(
                deviceType = DeviceType.ULTRASONIC_BEACON,
                description = "Near-ultrasonic carrier detected: an inaudible tone (about 17.5-22 kHz) above the noise floor. Such tones are used as audio beacons that apps with microphone access can pick up, and they are also produced by ordinary electronics. The detector measures frequency, level above the noise floor, on-time, duty cycle and on/off timing, whether several tones alternate, sweep or sound together, and whether the same carrier is heard at several separate places. It does not decode the signal and cannot identify who emits it.",
                category = "Cross-Device Tracking",
                surveillanceType = "Ultrasonic Tracking",
                typicalOperator = "Advertisers, retailers, app developers",
                legalFramework = "FTC has taken action against undisclosed tracking",
                // What an audio beacon can let a listening app infer; not measured by this app
                dataCollected = listOf(
                    "That a device with a listening app was near the emitter (presence at a place or near a broadcast)",
                    "Linking of devices that heard the same beacon",
                    "When and for how long the device was near the emitter"
                ),
                privacyImpact = PrivacyImpact.HIGH,
                recommendations = listOf(
                    Recommendation(1, "Close apps with microphone permissions when not needed", RecommendationUrgency.HIGH),
                    Recommendation(2, "Check the technical details: duration, on/off pattern and tones are measured; the source is not identified", RecommendationUrgency.MEDIUM),
                    Recommendation(3, "If it was heard at several places, check whether one of your own devices emits it", RecommendationUrgency.HIGH),
                    Recommendation(4, "Consider disabling microphone access for advertising/shopping apps", RecommendationUrgency.MEDIUM),
                    Recommendation(5, "A plain steady tone is often ordinary electronics; coded or bursting signals are more likely beacons", RecommendationUrgency.INFORMATIONAL)
                ),
                aiPromptTemplate = "Analyze this near-ultrasonic carrier detection. Use only the measured traits (frequency, duration, on/off pattern, tones, places heard). Do not name a company or product: the source is not identified. Consider benign electronics as well as audio beacons, and give app permission recommendations.",
                threatScoreBase = 65,
                threatModifiers = listOf(
                    ThreatModifier("Following user across locations", 20, "Active tracking pattern"),
                    ThreatModifier("Known advertising network", 10, "Commercial tracking confirmed"),
                    ThreatModifier("Retail environment", -10, "Expected beacon presence")
                ),
                simpleDescription = "Hidden sounds that track you across your devices",
                simplePrivacyImpact = "Your phone, tablet, and computer activities can be linked together"
            ),

            // ==================== Satellite ====================
            DeviceType.SATELLITE_NTN to DeviceTypeProfile(
                deviceType = DeviceType.SATELLITE_NTN,
                description = "Non-terrestrial network (satellite) device detected. Could be legitimate satellite connectivity or spoofed signal.",
                category = "Satellite Communication",
                surveillanceType = "Satellite Monitoring",
                typicalOperator = "Satellite providers, potentially spoofing actors",
                legalFramework = "Subject to FCC and international regulations",
                dataCollected = listOf(
                    "Satellite communication data",
                    "Device location via satellite"
                ),
                privacyImpact = PrivacyImpact.MEDIUM,
                recommendations = listOf(
                    Recommendation(1, "Verify satellite connectivity is expected", RecommendationUrgency.MEDIUM),
                    Recommendation(2, "Check for unexpected satellite handoffs", RecommendationUrgency.LOW)
                ),
                aiPromptTemplate = null,
                threatScoreBase = 45,
                threatModifiers = listOf(
                    ThreatModifier("Unexpected in urban area", 15, "Possible spoofing")
                )
            ),

            // ==================== GNSS Threats ====================
            DeviceType.GNSS_SPOOFER to DeviceTypeProfile(
                deviceType = DeviceType.GNSS_SPOOFER,
                description = "GPS/GNSS spoofing device detected. Transmits fake satellite signals to manipulate location data. Detection analysis includes: constellation fingerprinting (expected vs observed GPS/GLONASS/Galileo/BeiDou), C/N0 baseline deviation (abnormal signal strength uniformity indicates fake signals), clock drift accumulation tracking (spoofed signals often show erratic drift patterns), satellite geometry analysis (spoofed signals may show unnaturally uniform spacing or angles), and composite spoofing likelihood scoring (0-100%). Your reported position may be inaccurate.",
                category = "GNSS Attack",
                surveillanceType = "Location Manipulation",
                typicalOperator = "Criminal actors, hostile state actors, pranksters",
                legalFramework = "Federal crime to interfere with GPS signals",
                dataCollected = listOf(
                    "Target device's reliance on GPS for location",
                    "Effectiveness of location manipulation on target",
                    "Time synchronization disruption capability",
                    "Navigation system confusion/misdirection",
                    "Geofencing bypass for location-restricted apps",
                    "False alibi generation through location spoofing",
                    "Disruption of location-based emergency services"
                ),
                privacyImpact = PrivacyImpact.CRITICAL,
                recommendations = listOf(
                    Recommendation(1, "Your GPS location may be inaccurate - verify with visual landmarks", RecommendationUrgency.IMMEDIATE),
                    Recommendation(2, "Use alternative navigation (WiFi positioning, cell triangulation, maps offline)", RecommendationUrgency.IMMEDIATE),
                    Recommendation(3, "Be cautious of location-dependent apps (banking, delivery, rideshare)", RecommendationUrgency.HIGH),
                    Recommendation(4, "Check technical details for constellation analysis and spoofing likelihood", RecommendationUrgency.HIGH),
                    Recommendation(5, "If C/N0 deviation is high or clock drift erratic, spoofing is very likely", RecommendationUrgency.MEDIUM),
                    Recommendation(6, "Navigation-critical activities should be postponed until GPS normalizes", RecommendationUrgency.MEDIUM)
                ),
                aiPromptTemplate = "Analyze this GNSS spoofing detection. Consider: spoofing likelihood score, affected constellations, C/N0 deviation significance, clock drift patterns, and safety implications for navigation.",
                threatScoreBase = 85,
                threatModifiers = listOf(
                    ThreatModifier("High spoofing likelihood", 15, "Active attack confirmed"),
                    ThreatModifier("Multiple constellations affected", 10, "Sophisticated attack"),
                    ThreatModifier("Near critical infrastructure", 10, "Potential serious implications")
                ),
                simpleDescription = "A device sending fake GPS signals to your phone",
                simplePrivacyImpact = "Your location apps may show wrong positions"
            ),

            DeviceType.GNSS_JAMMER to DeviceTypeProfile(
                deviceType = DeviceType.GNSS_JAMMER,
                description = "GPS/GNSS jamming device detected. Blocks legitimate satellite signals, preventing accurate positioning.",
                category = "GNSS Attack",
                surveillanceType = "Signal Denial",
                typicalOperator = "Criminal actors, hostile entities",
                legalFramework = "Federal crime under Communications Act",
                dataCollected = listOf(
                    "Target device's reliance on GPS for location",
                    "Effectiveness of location manipulation on target",
                    "Time synchronization disruption capability",
                    "Navigation system confusion/misdirection",
                    "Geofencing bypass for location-restricted apps",
                    "False alibi generation through location spoofing",
                    "Disruption of location-based emergency services"
                ),
                privacyImpact = PrivacyImpact.HIGH,
                recommendations = listOf(
                    Recommendation(1, "GPS signals are being blocked in this area", RecommendationUrgency.IMMEDIATE),
                    Recommendation(2, "Use alternative navigation methods", RecommendationUrgency.HIGH),
                    Recommendation(3, "Report to authorities if jamming is persistent", RecommendationUrgency.MEDIUM)
                ),
                aiPromptTemplate = null,
                threatScoreBase = 75,
                threatModifiers = listOf(
                    ThreatModifier("Near critical infrastructure", 15, "Serious safety concern")
                )
            ),

            // ==================== RF Threats ====================
            DeviceType.RF_JAMMER to DeviceTypeProfile(
                deviceType = DeviceType.RF_JAMMER,
                description = "RF jamming device detected. Blocks wireless communications in the area. May affect cellular, WiFi, and GPS signals.",
                category = "Signal Jamming",
                surveillanceType = "Communications Denial",
                typicalOperator = "Criminal actors, occasionally law enforcement",
                legalFramework = "Illegal under FCC regulations",
                dataCollected = listOf(
                    "No data collected - denial of service device"
                ),
                privacyImpact = PrivacyImpact.HIGH,
                recommendations = listOf(
                    Recommendation(1, "Wireless communications may be blocked", RecommendationUrgency.IMMEDIATE),
                    Recommendation(2, "Move away from this area to regain connectivity", RecommendationUrgency.HIGH),
                    Recommendation(3, "Report persistent jamming to FCC", RecommendationUrgency.MEDIUM)
                ),
                aiPromptTemplate = null,
                threatScoreBase = 80,
                threatModifiers = listOf(
                    ThreatModifier("Near emergency services", 20, "Public safety concern")
                )
            ),

            DeviceType.HIDDEN_TRANSMITTER to DeviceTypeProfile(
                deviceType = DeviceType.HIDDEN_TRANSMITTER,
                description = "Hidden RF transmitter detected. Could be a covert listening device (bug) or other surveillance equipment.",
                category = "Covert Surveillance",
                surveillanceType = "Audio/Video Transmission",
                typicalOperator = "Unknown - potentially illegal",
                legalFramework = "Illegal to use for eavesdropping without consent",
                dataCollected = listOf(
                    "Audio transmission (if bug)",
                    "Video transmission (if camera)",
                    "Location data"
                ),
                privacyImpact = PrivacyImpact.CRITICAL,
                recommendations = listOf(
                    Recommendation(1, "Search the area for hidden surveillance devices", RecommendationUrgency.IMMEDIATE),
                    Recommendation(2, "Use RF detector to locate the transmitter", RecommendationUrgency.HIGH),
                    Recommendation(3, "Contact authorities if found", RecommendationUrgency.HIGH)
                ),
                aiPromptTemplate = null,
                threatScoreBase = 85,
                threatModifiers = listOf(
                    ThreatModifier("Private space", 15, "Illegal eavesdropping likely")
                )
            ),

            DeviceType.RF_INTERFERENCE to DeviceTypeProfile(
                deviceType = DeviceType.RF_INTERFERENCE,
                description = "Significant RF interference detected. May indicate jamming, environmental factors, or equipment malfunction.",
                category = "RF Anomaly",
                surveillanceType = "Signal Analysis",
                typicalOperator = "Unknown",
                legalFramework = "Intentional interference is illegal",
                dataCollected = listOf(
                    "Interference patterns"
                ),
                privacyImpact = PrivacyImpact.LOW,
                recommendations = listOf(
                    Recommendation(1, "Wireless connectivity may be degraded", RecommendationUrgency.LOW),
                    Recommendation(2, "If persistent, may indicate intentional interference", RecommendationUrgency.INFORMATIONAL)
                ),
                aiPromptTemplate = null,
                threatScoreBase = 30,
                threatModifiers = emptyList()
            ),

            DeviceType.RF_ANOMALY to DeviceTypeProfile(
                deviceType = DeviceType.RF_ANOMALY,
                description = "Unusual RF activity pattern detected indicating potential covert surveillance infrastructure. Analysis shows anomalous hidden WiFi network characteristics including signal patterns, manufacturer clustering, temporal behavior, and channel distribution that deviate from typical residential or commercial environments.",
                category = "RF Anomaly",
                surveillanceType = "Signal Analysis",
                typicalOperator = "Law enforcement, private investigators, corporate security, government agencies",
                legalFramework = "Varies by jurisdiction; covert surveillance generally requires warrants",
                dataCollected = listOf(
                    "Presence detection via WiFi probe requests",
                    "Device MAC addresses and identifiers",
                    "Signal strength for proximity estimation",
                    "Movement patterns through coverage area",
                    "Behavioral profiling via connection patterns",
                    "Potential audio/video if hidden cameras present",
                    "Network traffic metadata if rogue AP involved"
                ),
                privacyImpact = PrivacyImpact.HIGH,
                recommendations = listOf(
                    Recommendation(1, "Note this location - high hidden network density detected", RecommendationUrgency.HIGH),
                    Recommendation(2, "Disable WiFi auto-connect to prevent rogue AP attacks", RecommendationUrgency.HIGH),
                    Recommendation(3, "Consider using VPN if connecting to any network here", RecommendationUrgency.MEDIUM),
                    Recommendation(4, "Check detection details for surveillance vendor indicators", RecommendationUrgency.MEDIUM),
                    Recommendation(5, "If persistent across visits, this may be coordinated surveillance", RecommendationUrgency.INFORMATIONAL)
                ),
                aiPromptTemplate = "Analyze this RF anomaly detection. Consider: hidden network patterns, manufacturer clustering, surveillance vendor indicators, temporal patterns, and potential coordinated deployment.",
                threatScoreBase = 60,
                threatModifiers = listOf(
                    ThreatModifier("Known surveillance vendor OUI", 20, "Confirmed surveillance hardware"),
                    ThreatModifier("Consistent across multiple visits", 15, "Persistent infrastructure"),
                    ThreatModifier("Near sensitive location", 10, "Targeted surveillance possible")
                )
            ),

            // ==================== Vehicle tyre sensors (TPMS) ====================
            DeviceType.VEHICLE_TPMS to DeviceTypeProfile(
                deviceType = DeviceType.VEHICLE_TPMS,
                description = "A tyre-pressure sensor (TPMS) of a vehicle that is not yours. Each sensor broadcasts a fixed, unencrypted ID. The same foreign ID heard at several separate places means the same vehicle was near you at each of them. This identifies a wheel, not a driver or an intent: commuters, neighbours and delivery vehicles produce the same pattern.",
                category = "Vehicle Following",
                surveillanceType = "Physical Surveillance",
                typicalOperator = "Unknown - any vehicle with direct TPMS; a repeat sighting may be a tail or an ordinary shared route",
                legalFramework = "TPMS is mandatory vehicle safety equipment; following a person may be stalking or harassment depending on jurisdiction",
                dataCollected = listOf(
                    "Nothing is collected by the sensor itself - it only transmits",
                    "Its fixed ID lets anyone with a receiver recognise the vehicle",
                    "Repeated presence near you reveals that a vehicle shares your movements"
                ),
                privacyImpact = PrivacyImpact.HIGH,
                recommendations = listOf(
                    Recommendation(1, "Check whether the sensor belongs to a vehicle you use and mark it as yours", RecommendationUrgency.HIGH),
                    Recommendation(2, "Note the places and times, and look for the same vehicle visually", RecommendationUrgency.MEDIUM),
                    Recommendation(3, "Vary your route; a vehicle that stays with you through unnecessary turns is not a coincidence", RecommendationUrgency.MEDIUM),
                    Recommendation(4, "If you believe you are being followed, drive to a public, staffed place and contact the authorities", RecommendationUrgency.HIGH),
                    Recommendation(5, "Absence of a detection proves nothing: many vehicles have no transmitting sensors and most bursts are missed", RecommendationUrgency.INFORMATIONAL)
                ),
                aiPromptTemplate = "Analyze this repeated tyre-sensor (TPMS) sighting. Consider: number of distinct places, separation in distance and time, separate encounters, whether the route is a shared commute, and that an ID identifies a vehicle, not intent.",
                threatScoreBase = 40,
                threatModifiers = listOf(
                    ThreatModifier("Seen at three or more separate places", 20, "Unlikely to be a single shared stretch of road"),
                    ThreatModifier("Seen on separate encounters", 20, "The vehicle found you again after losing contact"),
                    ThreatModifier("Places lie on a routine commute", -20, "Other commuters share the same route and times")
                )
            ),

            // ==================== Fleet/Commercial Vehicles ====================
            DeviceType.FLEET_VEHICLE to DeviceTypeProfile(
                deviceType = DeviceType.FLEET_VEHICLE,
                description = "Commercial fleet vehicle tracking system detected. May include GPS tracking, cameras, and telemetry systems.",
                category = "Fleet Management",
                surveillanceType = "Vehicle Tracking",
                typicalOperator = "Commercial fleet operators",
                legalFramework = "Legal for company-owned vehicles",
                dataCollected = listOf(
                    "Vehicle location and route",
                    "Telemetry data",
                    "Driver behavior"
                ),
                privacyImpact = PrivacyImpact.LOW,
                recommendations = listOf(
                    Recommendation(1, "Commercial vehicle tracking - standard fleet management", RecommendationUrgency.INFORMATIONAL)
                ),
                aiPromptTemplate = null,
                threatScoreBase = 20,
                threatModifiers = emptyList()
            ),

            DeviceType.SURVEILLANCE_VAN to DeviceTypeProfile(
                deviceType = DeviceType.SURVEILLANCE_VAN,
                description = "Possible mobile surveillance van detected. May contain advanced monitoring equipment including IMSI catchers, cameras, or listening devices.",
                category = "Mobile Surveillance",
                surveillanceType = "Multi-Modal Surveillance",
                typicalOperator = "Law enforcement, intelligence agencies, private investigators",
                legalFramework = "Subject to warrant requirements for most surveillance",
                dataCollected = listOf(
                    "Varies by equipment carried",
                    "Potentially communications, video, audio",
                    "Location tracking"
                ),
                privacyImpact = PrivacyImpact.CRITICAL,
                recommendations = listOf(
                    Recommendation(1, "Mobile surveillance platform may be operating", RecommendationUrgency.HIGH),
                    Recommendation(2, "Exercise caution with communications", RecommendationUrgency.HIGH),
                    Recommendation(3, "Note vehicle description and location", RecommendationUrgency.MEDIUM)
                ),
                aiPromptTemplate = null,
                threatScoreBase = 80,
                threatModifiers = listOf(
                    ThreatModifier("Stationary for extended period", 15, "Active surveillance likely")
                )
            ),

            // ==================== Misc Surveillance ====================
            DeviceType.SURVEILLANCE_INFRASTRUCTURE to DeviceTypeProfile(
                deviceType = DeviceType.SURVEILLANCE_INFRASTRUCTURE,
                description = "General surveillance infrastructure detected. May be part of a larger monitoring system.",
                category = "Infrastructure",
                surveillanceType = "General Surveillance",
                typicalOperator = "Various - depends on location",
                legalFramework = "Varies by type and location",
                dataCollected = listOf(
                    "Varies by infrastructure type"
                ),
                privacyImpact = PrivacyImpact.MEDIUM,
                recommendations = listOf(
                    Recommendation(1, "Surveillance infrastructure present in area", RecommendationUrgency.INFORMATIONAL)
                ),
                aiPromptTemplate = null,
                threatScoreBase = 40,
                threatModifiers = emptyList()
            ),

            DeviceType.TRACKING_DEVICE to DeviceTypeProfile(
                deviceType = DeviceType.TRACKING_DEVICE,
                description = "Generic tracking device detected. May be used for asset tracking or personal surveillance.",
                category = "Tracking",
                surveillanceType = "Location Tracking",
                typicalOperator = "Unknown",
                legalFramework = "Illegal for non-consensual personal tracking",
                dataCollected = listOf(
                    "Location data",
                    "Movement patterns"
                ),
                privacyImpact = PrivacyImpact.MEDIUM,
                recommendations = listOf(
                    Recommendation(1, "Check belongings for tracking devices", RecommendationUrgency.HIGH),
                    Recommendation(2, "If unwanted tracker found, contact authorities", RecommendationUrgency.MEDIUM)
                ),
                aiPromptTemplate = null,
                threatScoreBase = 55,
                threatModifiers = listOf(
                    ThreatModifier("Detected multiple times", 20, "Possible stalking")
                )
            ),

            // ==================== Vendor Specific ====================
            DeviceType.PENGUIN_SURVEILLANCE to DeviceTypeProfile(
                deviceType = DeviceType.PENGUIN_SURVEILLANCE,
                description = "Penguin Surveillance system detected. Commercial surveillance platform.",
                category = "Commercial Surveillance",
                surveillanceType = "Video Surveillance",
                typicalOperator = "Businesses, security companies",
                legalFramework = "Legal for authorized surveillance",
                dataCollected = listOf(
                    "Video footage",
                    "Analytics data"
                ),
                privacyImpact = PrivacyImpact.MEDIUM,
                recommendations = listOf(
                    Recommendation(1, "Commercial surveillance system in area", RecommendationUrgency.INFORMATIONAL)
                ),
                aiPromptTemplate = null,
                threatScoreBase = 35,
                threatModifiers = emptyList()
            ),

            DeviceType.PIGVISION_SYSTEM to DeviceTypeProfile(
                deviceType = DeviceType.PIGVISION_SYSTEM,
                description = "Pigvision surveillance system detected. Agricultural/industrial monitoring system.",
                category = "Commercial Surveillance",
                surveillanceType = "Industrial Monitoring",
                typicalOperator = "Agricultural/industrial facilities",
                legalFramework = "Legal for property monitoring",
                dataCollected = listOf(
                    "Video footage",
                    "Environmental monitoring data"
                ),
                privacyImpact = PrivacyImpact.LOW,
                recommendations = listOf(
                    Recommendation(1, "Industrial monitoring system", RecommendationUrgency.INFORMATIONAL)
                ),
                aiPromptTemplate = null,
                threatScoreBase = 20,
                threatModifiers = emptyList()
            ),

            // ==================== Unknown/Catch-all ====================
            DeviceType.UNKNOWN_SURVEILLANCE to DeviceTypeProfile(
                deviceType = DeviceType.UNKNOWN_SURVEILLANCE,
                description = "Unknown surveillance device detected based on wireless signature patterns. Unable to determine specific type, but characteristics suggest surveillance capability.",
                category = "Unknown",
                surveillanceType = "Unknown",
                typicalOperator = "Unknown",
                legalFramework = "Unknown - depends on device type",
                dataCollected = listOf(
                    "Device-specific data collection varies",
                    "May include location and identifiers",
                    "Behavioral patterns possible",
                    "Check device documentation"
                ),
                privacyImpact = PrivacyImpact.MEDIUM,
                recommendations = listOf(
                    Recommendation(1, "Exercise caution - unknown surveillance device", RecommendationUrgency.MEDIUM),
                    Recommendation(2, "Monitor for pattern of repeated detection", RecommendationUrgency.LOW)
                ),
                aiPromptTemplate = "Analyze this unknown surveillance device. Consider: signal characteristics, detection context, potential device types matching the signature, and appropriate precautions.",
                threatScoreBase = 45,
                threatModifiers = listOf(
                    ThreatModifier("Strong signal strength", 10, "Close proximity"),
                    ThreatModifier("Repeated detection", 15, "Persistent presence")
                )
            )
        // Hacking tool profiles live in HackingToolProfiles.kt, camera glasses in WearableRecordingProfiles.kt
        ) + hackingToolProfiles() + wearableRecordingProfiles() + observationProfiles()
    }

    private fun createDefaultProfile(deviceType: DeviceType): DeviceTypeProfile {
        return DeviceTypeProfile(
            deviceType = deviceType,
            description = "Device type detected: ${deviceType.displayName}. Limited information available for this device type.",
            category = "Uncategorized",
            surveillanceType = "Unknown",
            typicalOperator = "Unknown",
            legalFramework = null,
            dataCollected = listOf(
                "Data collection capabilities unknown",
                "Exercise standard privacy precautions"
            ),
            privacyImpact = PrivacyImpact.MEDIUM,
            recommendations = listOf(
                Recommendation(1, "Exercise standard privacy precautions", RecommendationUrgency.MEDIUM),
                Recommendation(2, "Monitor for repeated detections", RecommendationUrgency.LOW)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 40,
            threatModifiers = emptyList()
        )
    }
}
