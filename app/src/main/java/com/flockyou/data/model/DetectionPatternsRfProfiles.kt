package com.flockyou.data.model

import com.flockyou.data.model.DetectionPatterns.BackhaulType
import com.flockyou.data.model.DetectionPatterns.DroneCategory
import com.flockyou.data.model.DetectionPatterns.DroneProfile
import com.flockyou.data.model.DetectionPatterns.GpsTrackerCategory
import com.flockyou.data.model.DetectionPatterns.GpsTrackerProfile
import com.flockyou.data.model.DetectionPatterns.JammedBand
import com.flockyou.data.model.DetectionPatterns.JammerProfile
import com.flockyou.data.model.DetectionPatterns.PowerSource
import com.flockyou.data.model.DetectionPatterns.ProfessionalCategory
import com.flockyou.data.model.DetectionPatterns.ProfessionalSurveillanceProfile
import com.flockyou.data.model.DetectionPatterns.RemoteIdBroadcastType
import com.flockyou.data.model.DetectionPatterns.RfCharacteristics

/**
 * RF-side profile tables of [DetectionPatterns]: GPS trackers, drones, jammers and professional
 * surveillance equipment. Extracted for file-size management; [DetectionPatterns] exposes them
 * under their original names.
 */

internal val detectionPatternsGpsTrackerProfiles = listOf(
    // OBD-II Port Trackers
    GpsTrackerProfile(
        id = "bouncie",
        name = "Bouncie GPS Tracker",
        category = GpsTrackerCategory.OBD_II_PORT,
        manufacturer = "Bouncie",
        powerSource = PowerSource.OBD_VEHICLE_POWER,
        backhaul = BackhaulType.CELLULAR_4G,
        typicalDeployment = listOf(
            "Consumer vehicle tracking",
            "Teen driver monitoring",
            "Fleet management"
        ),
        physicalDescription = "Small OBD-II plug-in device, usually blue or black, ~2x3 inches",
        detectionMethods = listOf(
            "Check OBD-II port under dashboard (driver's side)",
            "Look for small device plugged into diagnostic port",
            "Use OBD-II scanner to detect unknown device",
            "Check for cellular signal near OBD port area"
        ),
        dataCollected = listOf(
            "GPS location (real-time)",
            "Vehicle speed",
            "Trip history",
            "Rapid acceleration/braking events",
            "Vehicle diagnostics (DTCs)",
            "Geofence alerts"
        ),
        batteryLife = null, // Vehicle powered
        commonLocations = listOf("OBD-II port under driver's side dashboard"),
        legalStatus = "Legal for vehicle owners; requires consent for others",
        threatScore = 75
    ),

    GpsTrackerProfile(
        id = "vyncs",
        name = "Vyncs GPS Tracker",
        category = GpsTrackerCategory.OBD_II_PORT,
        manufacturer = "Vyncs (Agnik)",
        powerSource = PowerSource.OBD_VEHICLE_POWER,
        backhaul = BackhaulType.CELLULAR_4G,
        typicalDeployment = listOf(
            "Consumer vehicle tracking",
            "Insurance telematics",
            "Parental monitoring"
        ),
        physicalDescription = "OBD-II dongle, black plastic, ~2x2 inches",
        detectionMethods = listOf(
            "Visual inspection of OBD-II port",
            "Device has LED indicators when active",
            "Check for unfamiliar device in vehicle"
        ),
        dataCollected = listOf(
            "GPS location",
            "Driving behavior analytics",
            "Vehicle health data",
            "Fuel economy",
            "Trip summaries"
        ),
        batteryLife = null,
        commonLocations = listOf("OBD-II port"),
        legalStatus = "Legal for vehicle owners",
        threatScore = 70
    ),

    GpsTrackerProfile(
        id = "motosafety",
        name = "MOTOsafety GPS Tracker",
        category = GpsTrackerCategory.OBD_II_PORT,
        manufacturer = "MOTOsafety",
        powerSource = PowerSource.OBD_VEHICLE_POWER,
        backhaul = BackhaulType.CELLULAR_4G,
        typicalDeployment = listOf(
            "Teen driver monitoring",
            "Business fleet tracking",
            "Family vehicle monitoring"
        ),
        physicalDescription = "OBD-II plug device, branded logo visible",
        detectionMethods = listOf(
            "Inspect OBD-II port",
            "Look for 'MOTOsafety' branding",
            "Check mobile app stores for active subscriptions"
        ),
        dataCollected = listOf(
            "Real-time GPS tracking",
            "Speed alerts",
            "Curfew violations",
            "Rapid acceleration/braking",
            "Idle time"
        ),
        batteryLife = null,
        commonLocations = listOf("OBD-II port"),
        legalStatus = "Legal for vehicle owners; consent required for non-owners",
        threatScore = 70
    ),

    // Magnetic GPS Trackers
    GpsTrackerProfile(
        id = "landairsea_overdrive",
        name = "LandAirSea Overdrive",
        category = GpsTrackerCategory.MAGNETIC,
        manufacturer = "LandAirSea",
        powerSource = PowerSource.INTERNAL_BATTERY,
        backhaul = BackhaulType.CELLULAR_4G,
        typicalDeployment = listOf(
            "Private investigation",
            "Law enforcement (with warrant)",
            "Asset tracking",
            "Stalking (illegal use)"
        ),
        physicalDescription = "Small black box, ~3x2x1 inches, strong magnet on bottom, waterproof",
        detectionMethods = listOf(
            "Physical search of vehicle undercarriage",
            "Check wheel wells (all four)",
            "Inspect behind bumpers",
            "Look in trunk spare tire area",
            "Use flashlight to check frame rails",
            "Feel for magnetic attachment points"
        ),
        dataCollected = listOf(
            "GPS location (configurable intervals)",
            "Movement history",
            "Geofence alerts",
            "Speed tracking",
            "Battery level"
        ),
        batteryLife = "Up to 2 weeks active / 6 months standby",
        commonLocations = listOf(
            "Under vehicle frame",
            "Inside wheel wells",
            "Behind bumpers (front/rear)",
            "Under trunk/cargo area",
            "Attached to metal frame components"
        ),
        legalStatus = "Requires warrant for law enforcement; illegal for unauthorized tracking",
        threatScore = 85
    ),

    GpsTrackerProfile(
        id = "spytec_gl300",
        name = "SpyTec GL300",
        category = GpsTrackerCategory.MAGNETIC,
        manufacturer = "SpyTec",
        powerSource = PowerSource.INTERNAL_BATTERY,
        backhaul = BackhaulType.CELLULAR_4G,
        typicalDeployment = listOf(
            "Personal asset tracking",
            "Vehicle tracking",
            "Private investigation",
            "Rental car monitoring"
        ),
        physicalDescription = "Small rectangular device, ~3x1.5x1 inches, waterproof case available",
        detectionMethods = listOf(
            "Thorough vehicle search",
            "Magnetic sweep of undercarriage",
            "Check all hidden compartments",
            "Inspect wheel wells"
        ),
        dataCollected = listOf(
            "Real-time GPS location",
            "Historical tracking data",
            "Geofence alerts",
            "Speed monitoring"
        ),
        batteryLife = "Up to 2.5 weeks",
        commonLocations = listOf(
            "Vehicle undercarriage",
            "Wheel wells",
            "Inside personal bags/belongings"
        ),
        legalStatus = "Legal for own property; illegal for tracking others without consent",
        threatScore = 80
    ),

    GpsTrackerProfile(
        id = "optimus_2",
        name = "Optimus 2.0 GPS Tracker",
        category = GpsTrackerCategory.MAGNETIC,
        manufacturer = "Optimus",
        powerSource = PowerSource.INTERNAL_BATTERY,
        backhaul = BackhaulType.CELLULAR_4G,
        typicalDeployment = listOf(
            "Vehicle tracking",
            "Teen monitoring",
            "Asset protection"
        ),
        physicalDescription = "Compact black device with magnetic case option",
        detectionMethods = listOf(
            "Physical vehicle inspection",
            "Magnetic wand sweep",
            "Check common hiding spots"
        ),
        dataCollected = listOf(
            "GPS coordinates",
            "Speed",
            "Trip history",
            "SOS alerts"
        ),
        batteryLife = "Up to 2 weeks",
        commonLocations = listOf(
            "Under vehicle",
            "In wheel wells",
            "Attached to frame"
        ),
        legalStatus = "Requires consent for tracking individuals",
        threatScore = 80
    ),

    // Hardwired Trackers
    GpsTrackerProfile(
        id = "fleet_hardwired",
        name = "Hardwired Fleet Tracker",
        category = GpsTrackerCategory.HARDWIRED,
        manufacturer = null,
        powerSource = PowerSource.VEHICLE_HARDWIRE,
        backhaul = BackhaulType.CELLULAR_4G,
        typicalDeployment = listOf(
            "Commercial fleet management",
            "Professional installation",
            "Long-term vehicle tracking",
            "Law enforcement (with warrant)"
        ),
        physicalDescription = "Small black box connected to vehicle wiring, often hidden in dashboard or under seats",
        detectionMethods = listOf(
            "Professional TSCM sweep",
            "Check for non-factory wiring",
            "Inspect under dashboard",
            "Look behind panels",
            "Trace unusual wires to hidden devices",
            "Use RF detector near wiring harness"
        ),
        dataCollected = listOf(
            "Continuous GPS tracking",
            "Vehicle ignition status",
            "Mileage",
            "Driver behavior",
            "Engine diagnostics"
        ),
        batteryLife = null, // Hardwired
        commonLocations = listOf(
            "Behind dashboard panels",
            "Under driver/passenger seats",
            "In center console",
            "Near OBD-II port (tapped into)",
            "Inside door panels"
        ),
        legalStatus = "Professional installation; requires consent or warrant",
        threatScore = 90
    )
)

internal val detectionPatternsDroneProfiles = listOf(
    DroneProfile(
        id = "dji_mavic",
        name = "DJI Mavic Series",
        manufacturer = "DJI",
        category = DroneCategory.CONSUMER,
        controlFrequencies = listOf(2_400_000_000L, 5_800_000_000L),
        controlProtocol = "OcuSync 2.0/3.0 (proprietary)",
        hasRemoteId = true,
        remoteIdBroadcast = RemoteIdBroadcastType.WIFI_BEACON,
        wifiPatterns = listOf("(?i)^mavic[-_]?(pro|air|mini|[0-9]).*"),
        blePatterns = listOf("(?i)^(mavic|dji)[-_]?.*"),
        // IEEE registry (assets/oui.csv): SZ DJI Technology. 60:C7:98 was removed: Verifone, Inc.
        ouiPrefixes = listOf("60:60:1F", "34:D2:62", "48:1C:B9"),
        typicalRange = "Up to 10km (OcuSync 3.0)",
        suspiciousIndicators = listOf(
            "Hovering over private property",
            "Following specific person/vehicle",
            "Operating at night without lights",
            "No Remote ID broadcast (illegal)",
            "Operating near airports/restricted areas"
        ),
        legalRequirements = listOf(
            "Remote ID broadcast required (US since 9/2023)",
            "FAA registration required for >250g",
            "Visual line of sight required (unless waiver)",
            "Cannot fly over people without certification"
        )
    ),

    DroneProfile(
        id = "dji_phantom",
        name = "DJI Phantom Series",
        manufacturer = "DJI",
        category = DroneCategory.CONSUMER,
        controlFrequencies = listOf(2_400_000_000L, 5_800_000_000L),
        controlProtocol = "Lightbridge/OcuSync",
        hasRemoteId = true,
        remoteIdBroadcast = RemoteIdBroadcastType.WIFI_BEACON,
        wifiPatterns = listOf("(?i)^phantom[-_]?[0-9].*"),
        blePatterns = listOf("(?i)^phantom.*"),
        // IEEE registry (assets/oui.csv): SZ DJI Technology. 60:C7:98 was removed: Verifone, Inc.
        ouiPrefixes = listOf("60:60:1F"),
        typicalRange = "Up to 7km",
        suspiciousIndicators = listOf(
            "Large drone near residence",
            "Extended hovering",
            "Camera pointed at windows"
        ),
        legalRequirements = listOf(
            "Remote ID required",
            "FAA registration required"
        )
    ),

    DroneProfile(
        id = "autel_evo",
        name = "Autel EVO Series",
        manufacturer = "Autel Robotics",
        category = DroneCategory.CONSUMER,
        controlFrequencies = listOf(2_400_000_000L, 5_800_000_000L),
        controlProtocol = "Autel SkyLink",
        hasRemoteId = true,
        remoteIdBroadcast = RemoteIdBroadcastType.WIFI_BEACON,
        wifiPatterns = listOf("(?i)^(autel|evo)[-_]?(ii|2|lite).*"),
        blePatterns = listOf("(?i)^autel.*"),
        ouiPrefixes = listOf(), // Add when known
        typicalRange = "Up to 9km",
        suspiciousIndicators = listOf(
            "US-made drone alternative to DJI",
            "May be used by government/enterprises"
        ),
        legalRequirements = listOf(
            "Remote ID required",
            "FAA registration required"
        )
    ),

    DroneProfile(
        id = "skydio",
        name = "Skydio Drones",
        manufacturer = "Skydio (USA)",
        category = DroneCategory.ENTERPRISE,
        controlFrequencies = listOf(2_400_000_000L, 5_800_000_000L),
        controlProtocol = "Skydio Autonomy",
        hasRemoteId = true,
        remoteIdBroadcast = RemoteIdBroadcastType.BOTH,
        wifiPatterns = listOf("(?i)^skydio[-_]?[0-9x].*"),
        blePatterns = listOf("(?i)^skydio.*"),
        ouiPrefixes = listOf(),
        typicalRange = "Up to 6km",
        suspiciousIndicators = listOf(
            "US-made autonomous drone",
            "Used by law enforcement/military",
            "Autonomous following capability"
        ),
        legalRequirements = listOf(
            "Remote ID required",
            "Often used by government agencies"
        )
    ),

    DroneProfile(
        id = "parrot_anafi",
        name = "Parrot Anafi",
        manufacturer = "Parrot (France)",
        category = DroneCategory.CONSUMER,
        controlFrequencies = listOf(2_400_000_000L, 5_800_000_000L),
        controlProtocol = "WiFi Direct",
        hasRemoteId = true,
        remoteIdBroadcast = RemoteIdBroadcastType.WIFI_BEACON,
        wifiPatterns = listOf("(?i)^(parrot|anafi|bebop)[-_]?.*"),
        blePatterns = listOf("(?i)^parrot.*"),
        ouiPrefixes = listOf("A0:14:3D", "90:03:B7", "00:12:1C", "00:26:7E"),
        typicalRange = "Up to 4km",
        suspiciousIndicators = listOf(
            "French-made drone",
            "Thermal imaging variants exist"
        ),
        legalRequirements = listOf(
            "Remote ID required in US",
            "CE marking for EU operation"
        )
    )
)

internal val detectionPatternsJammerProfiles = listOf(
    JammerProfile(
        id = "gps_jammer",
        name = "GPS/GNSS Jammer",
        targetedBands = listOf(
            JammedBand("GPS L1", "1575.42 MHz", listOf("GPS navigation", "Fleet tracking", "Timing systems")),
            JammedBand("GPS L2", "1227.60 MHz", listOf("Precision GPS", "Survey equipment")),
            JammedBand("GLONASS L1", "1602 MHz", listOf("Russian navigation"))
        ),
        detectionSigns = listOf(
            "Sudden GPS signal loss while stationary",
            "GPS 'jumps' or erratic position",
            "GNSS receiver reports no satellites",
            "Multiple devices lose GPS simultaneously",
            "GPS accuracy degrades dramatically"
        ),
        typicalUsers = listOf(
            "Truckers avoiding fleet tracking (illegal)",
            "Criminals avoiding location tracking",
            "Car thieves defeating GPS trackers"
        ),
        legalStatus = "ILLEGAL in US (FCC violation) - up to \$100K fine + criminal charges",
        countermeasures = listOf(
            "Note time and location of jamming",
            "Report to FCC if persistent",
            "Use cellular-based tracking as backup",
            "Professional TSCM equipment can locate jammer"
        )
    ),

    JammerProfile(
        id = "cell_jammer",
        name = "Cellular Phone Jammer",
        targetedBands = listOf(
            JammedBand("2G/GSM", "850/900/1800/1900 MHz", listOf("2G voice calls", "SMS")),
            JammedBand("3G/UMTS", "850/1900/2100 MHz", listOf("3G calls/data")),
            JammedBand("4G/LTE", "700-2600 MHz", listOf("LTE data/calls", "Most smartphones"))
        ),
        detectionSigns = listOf(
            "All phones lose signal simultaneously",
            "Phones show 'No Service' or 'Emergency Only'",
            "Calls drop immediately when entering area",
            "Data connections fail completely",
            "Multiple carriers affected simultaneously"
        ),
        typicalUsers = listOf(
            "Prisons (with legal waiver)",
            "Theaters (ILLEGALLY)",
            "Criminals during robberies",
            "Exam cheating prevention (illegal)"
        ),
        legalStatus = "ILLEGAL in US except for federal government with waiver",
        countermeasures = listOf(
            "Leave the area if possible",
            "Use WiFi calling if WiFi is available",
            "Note location for reporting to FCC",
            "Cannot make 911 calls in jammed area - DANGER"
        )
    ),

    JammerProfile(
        id = "wifi_jammer",
        name = "WiFi Jammer",
        targetedBands = listOf(
            JammedBand("2.4 GHz", "2400-2483 MHz", listOf("WiFi", "Bluetooth", "IoT devices")),
            JammedBand("5 GHz", "5150-5850 MHz", listOf("WiFi 5/6", "FPV drones"))
        ),
        detectionSigns = listOf(
            "Massive deauth packets on all channels",
            "All WiFi networks become unreachable",
            "Bluetooth devices disconnect",
            "Smart home devices go offline",
            "Persistent interference across all channels"
        ),
        typicalUsers = listOf(
            "Criminals defeating security cameras",
            "Burglars disabling WiFi alarms",
            "Corporate espionage"
        ),
        legalStatus = "ILLEGAL - FCC violation",
        countermeasures = listOf(
            "Use wired security cameras as backup",
            "Local recording (SD card) for cameras",
            "Cellular backup for alarm systems",
            "Report persistent jamming to FCC"
        )
    )
)

internal val detectionPatternsProfessionalSurveillanceProfiles = listOf(
    ProfessionalSurveillanceProfile(
        id = "le_vehicle_tracker",
        name = "Law Enforcement Vehicle Tracker",
        category = ProfessionalCategory.LAW_ENFORCEMENT_TRACKER,
        manufacturer = null, // Various
        typicalUsers = listOf(
            "FBI",
            "DEA",
            "State/Local Law Enforcement",
            "Federal agencies"
        ),
        detectionMethods = listOf(
            "Professional TSCM vehicle sweep",
            "RF detector sweep of vehicle",
            "Physical inspection by trained professional",
            "Check for unusual cellular activity from vehicle",
            "Look for magnetic devices under vehicle"
        ),
        dataCollected = listOf(
            "Real-time GPS location",
            "Historical movement patterns",
            "Speed and direction",
            "Stop locations and duration",
            "Pattern of life analysis"
        ),
        legalFramework = "Requires court-approved warrant (US v. Jones 2012)",
        rfCharacteristics = RfCharacteristics(
            frequencyBands = listOf("4G LTE cellular bands"),
            modulationType = "Cellular protocol",
            transmitPower = "Low (battery conservation)",
            detectionDifficulty = "High - professional sweep required"
        )
    ),

    ProfessionalSurveillanceProfile(
        id = "uhf_audio_bug",
        name = "UHF Audio Transmitter (Bug)",
        category = ProfessionalCategory.AUDIO_BUG,
        manufacturer = null,
        typicalUsers = listOf(
            "Law enforcement (with warrant)",
            "Corporate espionage (illegal)",
            "Private investigators",
            "Stalkers (illegal)"
        ),
        detectionMethods = listOf(
            "Sweep with RF detector in 300-500 MHz range",
            "Non-linear junction detector (NLJD)",
            "Physical search for hidden devices",
            "Check power outlets, lamps, smoke detectors",
            "Thermal imaging for active electronics"
        ),
        dataCollected = listOf(
            "Audio conversations",
            "Ambient sounds",
            "Voice recordings"
        ),
        legalFramework = "Wiretapping laws vary by state; generally requires warrant or consent",
        rfCharacteristics = RfCharacteristics(
            frequencyBands = listOf("300-500 MHz (UHF)"),
            modulationType = "FM/AM narrowband",
            transmitPower = "10-100 mW typically",
            detectionDifficulty = "Medium - RF sweep can detect active transmission"
        )
    ),

    ProfessionalSurveillanceProfile(
        id = "vhf_audio_bug",
        name = "VHF Audio Transmitter",
        category = ProfessionalCategory.AUDIO_BUG,
        manufacturer = null,
        typicalUsers = listOf(
            "Older surveillance equipment",
            "Budget devices"
        ),
        detectionMethods = listOf(
            "RF detector sweep in 100-300 MHz range",
            "Broadband receiver scan",
            "Physical inspection"
        ),
        dataCollected = listOf(
            "Audio conversations"
        ),
        legalFramework = "Wiretapping laws apply",
        rfCharacteristics = RfCharacteristics(
            frequencyBands = listOf("100-300 MHz (VHF)"),
            modulationType = "FM typically",
            transmitPower = "Variable",
            detectionDifficulty = "Medium-Low - older technology, easier to detect"
        )
    ),

    ProfessionalSurveillanceProfile(
        id = "gsm_bug",
        name = "GSM/Cellular Audio Bug",
        category = ProfessionalCategory.GSM_BUG,
        manufacturer = null,
        typicalUsers = listOf(
            "Surveillance professionals",
            "Corporate espionage",
            "Private investigators"
        ),
        detectionMethods = listOf(
            "Call the room and listen for ringtone",
            "RF detector checking for cellular activity",
            "Cell network analyzer looking for unknown devices",
            "Physical search of room",
            "Check for SIM cards in unusual objects"
        ),
        dataCollected = listOf(
            "Audio - caller can listen remotely",
            "Some models have GPS",
            "Can be activated remotely via phone call"
        ),
        legalFramework = "Wiretapping laws apply; illegal without consent/warrant",
        rfCharacteristics = RfCharacteristics(
            frequencyBands = listOf("Cellular bands (850/900/1800/1900 MHz)"),
            modulationType = "GSM/LTE cellular",
            transmitPower = "Standard cellular",
            detectionDifficulty = "High - only transmits when activated"
        )
    ),

    ProfessionalSurveillanceProfile(
        id = "tscm_equipment",
        name = "TSCM Sweep Equipment",
        category = ProfessionalCategory.TSCM_EQUIPMENT,
        manufacturer = "REI, JJN Digital, Others",
        typicalUsers = listOf(
            "TSCM professionals",
            "Corporate security",
            "Government counter-intelligence"
        ),
        detectionMethods = listOf(
            "If detected, may indicate sweep in progress",
            "Look for professional vehicles/personnel",
            "High-end RF detection equipment signatures"
        ),
        dataCollected = listOf(
            "Detects bugs, not collects data",
            "Spectrum analysis",
            "NLJD signatures"
        ),
        legalFramework = "Legal for authorized security sweeps",
        rfCharacteristics = RfCharacteristics(
            frequencyBands = listOf("Wideband receivers", "0-6 GHz coverage typically"),
            modulationType = "Receiver only",
            transmitPower = "N/A - detection equipment",
            detectionDifficulty = "N/A"
        )
    )
)
