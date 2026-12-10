package com.flockyou.data.model

import com.flockyou.data.model.DetectionPatterns.BleCharacteristics
import com.flockyou.data.model.DetectionPatterns.CloudDependency
import com.flockyou.data.model.DetectionPatterns.ConfirmationDifficulty
import com.flockyou.data.model.DetectionPatterns.ConfirmationMethod
import com.flockyou.data.model.DetectionPatterns.ConfirmationStep
import com.flockyou.data.model.DetectionPatterns.DeviceOperationalMetadata
import com.flockyou.data.model.DetectionPatterns.LEEquipmentCategory
import com.flockyou.data.model.DetectionPatterns.LawEnforcementAccessProfile
import com.flockyou.data.model.DetectionPatterns.LawEnforcementEquipmentProfile
import com.flockyou.data.model.DetectionPatterns.LegalStatus
import com.flockyou.data.model.DetectionPatterns.SmartHomeDeviceType
import com.flockyou.data.model.DetectionPatterns.SmartHomeSecurityProfile
import com.flockyou.data.model.DetectionPatterns.WifiCharacteristics

/**
 * Equipment profile tables of [DetectionPatterns]: smart home security devices, law enforcement
 * equipment, confirmation methods and per-device operational metadata. Extracted for file-size
 * management; [DetectionPatterns] exposes them under their original names.
 */

internal val detectionPatternsSmartHomeSecurityProfiles = listOf(
    SmartHomeSecurityProfile(
        id = "ring_doorbell",
        name = "Ring Video Doorbell",
        manufacturer = "Ring (Amazon)",
        deviceType = SmartHomeDeviceType.VIDEO_DOORBELL,
        wifiCharacteristics = WifiCharacteristics(
            ssidPatterns = listOf("(?i)^ring[_-]?(doorbell|cam|setup|stick).*"),
            macPrefixes = listOf("44:73:D6", "18:B4:30", "0C:47:C9"),
            defaultPorts = listOf(443, 9999)
        ),
        bleCharacteristics = BleCharacteristics(
            namePatterns = listOf("(?i)^ring[_-]?.*"),
            serviceUuids = listOf()
        ),
        cloudDependency = CloudDependency.MANDATORY,
        lawEnforcementAccess = LawEnforcementAccessProfile(
            hasPartnership = true,
            partnershipDetails = "Partners with 2,500+ police departments via Neighbors app. " +
                "Police can request footage through Neighbors Public Safety Service.",
            canRequestWithoutWarrant = true,
            ownerNotified = false // Under new policy (2022), Ring requires warrant unless emergency
        ),
        privacyConcerns = listOf(
            "Footage shared with 2,500+ law enforcement agencies",
            "Neighbors app creates surveillance network",
            "Audio recording range: 15-25 feet",
            "Video recording: 180 degree view",
            "Cloud storage on Amazon servers",
            "Facial recognition capability (Neighbors app)",
            "Always-on microphone"
        ),
        networkPatterns = listOf(
            "Constant outbound connection to Ring servers",
            "Video upload on motion detection",
            "Periodic health check packets"
        )
    ),

    SmartHomeSecurityProfile(
        id = "amazon_sidewalk",
        name = "Amazon Sidewalk Network",
        manufacturer = "Amazon",
        deviceType = SmartHomeDeviceType.MESH_NETWORK,
        wifiCharacteristics = WifiCharacteristics(
            ssidPatterns = listOf("(?i)^(amazon[_-]?sidewalk|sidewalk[_-]?bridge).*"),
            macPrefixes = listOf("44:73:D6", "18:B4:30"),
            defaultPorts = listOf()
        ),
        bleCharacteristics = BleCharacteristics(
            namePatterns = listOf("(?i)^sidewalk.*"),
            serviceUuids = listOf()
        ),
        cloudDependency = CloudDependency.MANDATORY,
        lawEnforcementAccess = LawEnforcementAccessProfile(
            hasPartnership = true,
            partnershipDetails = "Part of Amazon ecosystem with Ring partnerships",
            canRequestWithoutWarrant = false,
            ownerNotified = true
        ),
        privacyConcerns = listOf(
            "Uses 900 MHz (LoRa) and Bluetooth for mesh network",
            "Borrows bandwidth from Ring/Echo devices",
            "Can track Tile trackers via network",
            "Privacy: Shared with neighbors' devices",
            "Creates neighborhood-wide tracking network",
            "Low-bandwidth but persistent connectivity"
        ),
        networkPatterns = listOf(
            "900 MHz LoRa transmissions",
            "BLE advertisements",
            "Mesh routing between Amazon devices"
        )
    ),

    SmartHomeSecurityProfile(
        id = "matter_thread",
        name = "Matter/Thread Device",
        manufacturer = "Various (Standard)",
        deviceType = SmartHomeDeviceType.MATTER_THREAD,
        wifiCharacteristics = WifiCharacteristics(
            ssidPatterns = listOf(),
            macPrefixes = listOf(),
            defaultPorts = listOf(5540) // Matter port
        ),
        bleCharacteristics = BleCharacteristics(
            namePatterns = listOf(),
            serviceUuids = listOf("FFF6") // Matter commissioning
        ),
        cloudDependency = CloudDependency.OPTIONAL,
        lawEnforcementAccess = LawEnforcementAccessProfile(
            hasPartnership = false,
            partnershipDetails = "Local control standard - varies by manufacturer",
            canRequestWithoutWarrant = false,
            ownerNotified = true
        ),
        privacyConcerns = listOf(
            "New smart home standard (2022+)",
            "Uses 2.4 GHz (Thread) or WiFi",
            "Local control possible - more private than cloud-dependent",
            "Interoperability across ecosystems",
            "Privacy depends on manufacturer implementation"
        ),
        networkPatterns = listOf(
            "Thread mesh on 2.4 GHz (IEEE 802.15.4)",
            "Matter over WiFi",
            "Local mDNS/DNS-SD discovery"
        )
    )
)

internal val detectionPatternsLawEnforcementEquipmentProfiles = listOf(
    // Body Worn Cameras
    LawEnforcementEquipmentProfile(
        id = "axon_body_3",
        name = "Axon Body 3/4",
        category = LEEquipmentCategory.BODY_CAMERA,
        manufacturer = "Axon Enterprise",
        wifiPatterns = listOf("(?i)^axon[_-]?(body|signal).*", "(?i)^ab[234].*"),
        blePatterns = listOf("(?i)^axon.*", "(?i)^(body|flex)[_-]?[234].*"),
        macPrefixes = listOf(), // Nordic Semiconductor typically
        capabilities = listOf(
            "HD video recording",
            "GPS location logging",
            "Automatic activation via Axon Signal",
            "Real-time streaming (Axon Respond)",
            "WiFi and LTE upload",
            "10+ hour battery life"
        ),
        dataUploaded = "Evidence.com cloud storage",
        detectionIndicators = listOf(
            "BLE beacon for Axon Signal triggers",
            "WiFi connection for docking/upload",
            "Axon-specific BLE service UUIDs"
        )
    ),

    LawEnforcementEquipmentProfile(
        id = "motorola_si500",
        name = "Motorola Si500",
        category = LEEquipmentCategory.BODY_CAMERA,
        manufacturer = "Motorola Solutions",
        wifiPatterns = listOf("(?i)^(moto|si)[_-]?500.*", "(?i)^v[35]00.*"),
        blePatterns = listOf("(?i)^(si|v)[0-9]+.*"),
        macPrefixes = listOf(),
        capabilities = listOf(
            "Video recording",
            "WiFi upload",
            "BLE connectivity",
            "Integration with Motorola radios"
        ),
        dataUploaded = "CommandCentral Vault",
        detectionIndicators = listOf(
            "Motorola BLE advertising",
            "WiFi upload patterns"
        )
    ),

    LawEnforcementEquipmentProfile(
        id = "digital_ally_firstvu",
        name = "Digital Ally FirstVU",
        category = LEEquipmentCategory.BODY_CAMERA,
        manufacturer = "Digital Ally",
        wifiPatterns = listOf("(?i)^(digital[_-]?ally|firstvu).*"),
        blePatterns = listOf("(?i)^(da|firstvu).*"),
        macPrefixes = listOf(),
        capabilities = listOf(
            "HD video",
            "WiFi upload",
            "Cloud storage"
        ),
        dataUploaded = "Digital Ally cloud",
        detectionIndicators = listOf(
            "WiFi direct for upload",
            "Digital Ally branding in SSID"
        )
    ),

    LawEnforcementEquipmentProfile(
        id = "watchguard_4re",
        name = "WatchGuard 4RE",
        category = LEEquipmentCategory.IN_CAR_VIDEO,
        manufacturer = "Motorola Solutions (WatchGuard)",
        wifiPatterns = listOf("(?i)^watchguard.*", "(?i)^4re.*"),
        blePatterns = listOf("(?i)^watchguard.*"),
        macPrefixes = listOf(),
        capabilities = listOf(
            "Multiple camera angles",
            "In-car video recording",
            "Body camera integration",
            "WiFi/cellular upload",
            "Automatic trigger on lights/siren"
        ),
        dataUploaded = "Evidence Library cloud",
        detectionIndicators = listOf(
            "WiFi AP in patrol vehicle",
            "Multiple camera streams",
            "Integration with body cameras"
        )
    ),

    // License Plate Readers
    LawEnforcementEquipmentProfile(
        id = "vigilant_motorola",
        name = "Vigilant ALPR (Motorola)",
        category = LEEquipmentCategory.LPR_ALPR,
        manufacturer = "Motorola Solutions",
        wifiPatterns = listOf("(?i)^vigilant.*"),
        blePatterns = listOf(),
        macPrefixes = listOf(),
        capabilities = listOf(
            "Mobile and fixed ALPR",
            "Real-time plate lookups",
            "Integration with LEARN database",
            "Hot list alerts"
        ),
        dataUploaded = "Vigilant LEARN database",
        detectionIndicators = listOf(
            "WiFi upload from mobile unit",
            "Cellular connectivity",
            "IR illumination visible at night"
        )
    ),

    LawEnforcementEquipmentProfile(
        id = "flock_safety_lpr",
        name = "Flock Safety ALPR",
        category = LEEquipmentCategory.LPR_ALPR,
        manufacturer = "Flock Safety",
        wifiPatterns = listOf("(?i)^flock.*", "(?i)^falcon.*", "(?i)^sparrow.*", "(?i)^condor.*"),
        blePatterns = listOf("(?i)^flock.*"),
        macPrefixes = listOf("50:29:4D", "B4:1E:52"), // field-observed prefix, Flock Safety IEEE OUI
        capabilities = listOf(
            "License plate capture",
            "Vehicle fingerprint (make/model/color)",
            "Direction of travel",
            "Real-time alerts",
            "Cross-jurisdiction sharing"
        ),
        dataUploaded = "Flock Safety cloud (30-day retention typically)",
        detectionIndicators = listOf(
            "Solar-powered pole mount",
            "Quectel LTE modem OUI",
            "Flock SSID patterns"
        )
    ),

    LawEnforcementEquipmentProfile(
        id = "elsag_alpr",
        name = "ELSAG ALPR",
        category = LEEquipmentCategory.LPR_ALPR,
        manufacturer = "Leonardo DRS",
        wifiPatterns = listOf("(?i)^elsag.*"),
        blePatterns = listOf(),
        macPrefixes = listOf(),
        capabilities = listOf(
            "Mobile ALPR on patrol vehicles",
            "Fixed position cameras",
            "EOC integration"
        ),
        dataUploaded = "ELSAG Enterprise Operations Center",
        detectionIndicators = listOf(
            "Mounted on patrol vehicle",
            "Multiple cameras per vehicle",
            "IR flash at night"
        )
    )
)

internal val detectionPatternsConfirmationMethods = mapOf(
    "hidden_camera" to ConfirmationMethod(
        deviceCategory = "Hidden Cameras",
        steps = listOf(
            ConfirmationStep(1, "Visual inspection with flashlight",
                "Shine a bright flashlight around the room looking for reflections from camera lenses. " +
                "Camera lenses will reflect light differently than other surfaces.",
                ConfirmationDifficulty.EASY),
            ConfirmationStep(2, "Scan with phone camera for IR LEDs",
                "Use your phone's front camera (less IR filtering) to look for invisible IR LEDs. " +
                "Night vision cameras emit IR light that phone cameras can detect as purple/white glow.",
                ConfirmationDifficulty.EASY),
            ConfirmationStep(3, "Check for small holes in objects",
                "Examine smoke detectors, clocks, USB chargers, air fresheners, picture frames, " +
                "and other common objects for tiny holes that could house a camera.",
                ConfirmationDifficulty.EASY),
            ConfirmationStep(4, "Use RF detector in sweep mode",
                "If the camera transmits wirelessly, an RF detector can locate it. " +
                "Sweep the room slowly, focusing on areas where detection app showed signals.",
                ConfirmationDifficulty.MODERATE),
            ConfirmationStep(5, "Network scan for unknown devices",
                "Use a network scanner app to identify all devices on the WiFi network. " +
                "Unknown devices with video-related ports may be cameras.",
                ConfirmationDifficulty.MODERATE)
        ),
        equipment = listOf(
            "Flashlight (bright)",
            "Smartphone camera (front camera preferred)",
            "RF detector (optional)",
            "WiFi network scanner app"
        ),
        warnings = listOf(
            "Do not tamper with devices in rental properties - document and report instead",
            "Hidden cameras in private spaces are illegal in most jurisdictions",
            "If you find a camera, take photos before touching it"
        )
    ),

    "gps_tracker" to ConfirmationMethod(
        deviceCategory = "GPS Trackers",
        steps = listOf(
            ConfirmationStep(1, "Inspect OBD-II port",
                "Check the OBD-II diagnostic port under the driver's side dashboard. " +
                "Look for any plugged-in device that isn't a standard code reader.",
                ConfirmationDifficulty.EASY),
            ConfirmationStep(2, "Check vehicle undercarriage",
                "Use a flashlight to inspect under the vehicle, focusing on flat metal surfaces " +
                "where a magnetic tracker could attach. Check frame rails and crossmembers.",
                ConfirmationDifficulty.EASY),
            ConfirmationStep(3, "Inspect wheel wells",
                "Feel inside all four wheel wells for magnetic devices. " +
                "Trackers are often placed in the plastic liner or on metal components.",
                ConfirmationDifficulty.EASY),
            ConfirmationStep(4, "Check bumpers and trunk",
                "Look behind front and rear bumpers (accessible from below). " +
                "Check spare tire compartment and trunk lining.",
                ConfirmationDifficulty.EASY),
            ConfirmationStep(5, "Professional TSCM sweep",
                "For hardwired trackers or persistent suspicion, hire a professional " +
                "TSCM (Technical Surveillance Countermeasures) expert.",
                ConfirmationDifficulty.PROFESSIONAL)
        ),
        equipment = listOf(
            "Flashlight",
            "Mirror on stick (for hard to see areas)",
            "Mechanic's creeper (for under-vehicle inspection)",
            "Magnetic wand or stud finder (helps locate magnetic devices)"
        ),
        warnings = listOf(
            "If you find a tracker, DO NOT remove it immediately - it may be law enforcement",
            "Document the device with photos before any action",
            "Removing a tracker may be destruction of property if it belongs to someone else",
            "Consult an attorney if you suspect illegal tracking"
        )
    ),

    "drone" to ConfirmationMethod(
        deviceCategory = "Drones",
        steps = listOf(
            ConfirmationStep(1, "Visual scan of sky",
                "Look up and scan the sky for the drone. Most consumer drones are visible " +
                "and audible within 100 meters. Look for flashing lights at night.",
                ConfirmationDifficulty.EASY),
            ConfirmationStep(2, "Listen for motor sound",
                "Drones make a distinctive buzzing/whirring sound from their propellers. " +
                "The sound is most noticeable when the drone is stationary/hovering.",
                ConfirmationDifficulty.EASY),
            ConfirmationStep(3, "Check Remote ID apps",
                "Use DroneScout, OpenDroneID, or AirMap apps to detect Remote ID broadcasts. " +
                "Since Sept 2023, most drones must broadcast their ID and location.",
                ConfirmationDifficulty.MODERATE),
            ConfirmationStep(4, "WiFi scan for drone networks",
                "Scan for WiFi networks with drone manufacturer names (DJI, Parrot, etc.). " +
                "Drone control WiFi networks are usually visible when nearby.",
                ConfirmationDifficulty.MODERATE),
            ConfirmationStep(5, "Track signal direction",
                "Use the app's signal strength indicator to determine the drone's direction. " +
                "Walk in the direction of stronger signal to locate.",
                ConfirmationDifficulty.MODERATE)
        ),
        equipment = listOf(
            "Remote ID app (DroneScout, OpenDroneID)",
            "Binoculars (for distant drones)",
            "WiFi scanner app"
        ),
        warnings = listOf(
            "Do not attempt to shoot down or interfere with drones - this is illegal",
            "Drones without Remote ID are illegal in US since Sept 2023",
            "If drone is over your property, document and report to local authorities",
            "Commercial/government drones may be operating legally with permissions"
        )
    ),

    "audio_bug" to ConfirmationMethod(
        deviceCategory = "Audio Bugs/Transmitters",
        steps = listOf(
            ConfirmationStep(1, "Visual inspection of room",
                "Check electrical outlets, power strips, smoke detectors, lamps, and USB chargers. " +
                "Bugs are often hidden in or near power sources.",
                ConfirmationDifficulty.EASY),
            ConfirmationStep(2, "Listen for feedback",
                "Call your own phone and listen for electronic feedback or clicking. " +
                "Some bugs cause interference with phone signals.",
                ConfirmationDifficulty.EASY),
            ConfirmationStep(3, "RF detector sweep",
                "Use an RF detector to sweep the room. Focus on the frequency ranges: " +
                "100-300 MHz (VHF) and 300-500 MHz (UHF) for traditional bugs.",
                ConfirmationDifficulty.MODERATE),
            ConfirmationStep(4, "GSM bug detection",
                "Use a cellular activity detector or make calls to find GSM bugs. " +
                "These only transmit when active, making them harder to detect.",
                ConfirmationDifficulty.DIFFICULT),
            ConfirmationStep(5, "Professional TSCM sweep",
                "For high-assurance situations, hire a TSCM professional with " +
                "spectrum analyzers and non-linear junction detectors.",
                ConfirmationDifficulty.PROFESSIONAL)
        ),
        equipment = listOf(
            "Flashlight",
            "RF detector (pocket-sized available ~\$20-100)",
            "Cell phone for interference testing",
            "NLJD (professional equipment)"
        ),
        warnings = listOf(
            "Do not discuss sensitive topics while searching - assume you're being heard",
            "If found, document before removal",
            "Wiretapping is illegal - report to law enforcement if you find a bug",
            "In some states, all-party consent is required for recording"
        )
    )
)

internal val detectionPatternsDeviceOperationalMetadata = mapOf(
    DeviceType.HIDDEN_CAMERA to DeviceOperationalMetadata(
        deviceType = DeviceType.HIDDEN_CAMERA,
        estimatedRange = "WiFi cameras: network dependent; Analog: 50-500m depending on power",
        powerRequirements = "Battery (hours to days) or hardwired (continuous)",
        typicalDeploymentScenarios = listOf(
            "Airbnb/hotel room surveillance (illegal)",
            "Workplace monitoring (varies by jurisdiction)",
            "Nanny cams (legal with notice in most states)",
            "Voyeurism (illegal everywhere)"
        ),
        legalStatus = LegalStatus(
            generalStatus = "Illegal in private spaces without consent",
            variances = "Workplace rules vary; bathrooms/changing rooms always illegal",
            relevantLaws = listOf(
                "Video Voyeurism Prevention Act (federal)",
                "State wiretapping/eavesdropping laws",
                "Invasion of privacy torts"
            )
        ),
        dataCollected = listOf(
            "Video footage (continuous or motion-triggered)",
            "Audio (if microphone equipped)",
            "Timestamps",
            "Motion events"
        ),
        dataRetention = "Varies - SD card storage or cloud (days to indefinite)",
        typicalOperators = listOf(
            "Airbnb/hotel guests checking for cameras",
            "Property owners (legal on own property)",
            "Stalkers/voyeurs (illegal)",
            "Private investigators"
        ),
        counterDetectionDifficulty = "Easy-Moderate: RF detection, lens reflection, IR detection",
        recommendedResponse = listOf(
            "Document the device with photos",
            "Do not touch or tamper with the device",
            "Report to property management/police",
            "Leave the area if in rental property"
        )
    ),

    DeviceType.DRONE to DeviceOperationalMetadata(
        deviceType = DeviceType.DRONE,
        estimatedRange = "Control: 1-10km depending on model; Visual: typically <500m",
        powerRequirements = "Battery - 15-45 minutes typical flight time",
        typicalDeploymentScenarios = listOf(
            "Recreational flying (legal with FAA rules)",
            "Photography/videography",
            "Real estate photography",
            "Law enforcement surveillance",
            "Stalking/harassment (illegal)",
            "Package delivery (Amazon, etc.)"
        ),
        legalStatus = LegalStatus(
            generalStatus = "Legal with FAA registration and Remote ID (since 9/2023)",
            variances = "Restricted near airports, over crowds, at night without waiver",
            relevantLaws = listOf(
                "FAA Part 107 (commercial)",
                "FAA recreational rules",
                "State/local drone laws",
                "Remote ID rule (effective 9/16/2023)"
            )
        ),
        dataCollected = listOf(
            "Video/photos",
            "GPS coordinates of footage",
            "Flight path/telemetry",
            "Potentially facial recognition"
        ),
        dataRetention = "Varies by operator",
        typicalOperators = listOf(
            "Recreational hobbyists",
            "Commercial photographers",
            "Law enforcement",
            "Real estate agents",
            "Infrastructure inspectors"
        ),
        counterDetectionDifficulty = "Easy: Visual, audible, Remote ID detection",
        recommendedResponse = listOf(
            "Check Remote ID apps for registration info",
            "Document time, location, behavior",
            "If persistent/suspicious, report to local police",
            "Do NOT attempt to shoot down or interfere"
        )
    ),

    DeviceType.RF_JAMMER to DeviceOperationalMetadata(
        deviceType = DeviceType.RF_JAMMER,
        estimatedRange = "GPS jammers: 5-50m typical; Cell jammers: 10-100m; WiFi: 10-50m",
        powerRequirements = "Battery (cigarette lighter adapter) or wall power",
        typicalDeploymentScenarios = listOf(
            "Criminals avoiding GPS tracking",
            "Car thieves defeating trackers",
            "Burglars disabling WiFi security",
            "Exam cheaters (illegal)",
            "Prisons (legal with federal waiver)"
        ),
        legalStatus = LegalStatus(
            generalStatus = "ILLEGAL to operate, sell, or market in the US",
            variances = "Only federal government can authorize use",
            relevantLaws = listOf(
                "Communications Act of 1934",
                "47 U.S.C. Section 333",
                "FCC enforcement actions - up to \$100K+ fines",
                "Criminal penalties possible"
            )
        ),
        dataCollected = listOf("N/A - jamming devices collect no data"),
        dataRetention = "N/A",
        typicalOperators = listOf(
            "Criminals",
            "Fleet drivers avoiding tracking (illegal)",
            "Prisons (federally authorized)"
        ),
        counterDetectionDifficulty = "Moderate: Detection by signal loss pattern analysis",
        recommendedResponse = listOf(
            "DANGER: Cannot make emergency calls in jammed area",
            "Leave the area immediately if possible",
            "Note time, location, duration for FCC report",
            "Report persistent jamming to FCC Enforcement Bureau",
            "Consider using wired alternatives"
        )
    ),

    DeviceType.STINGRAY_IMSI to DeviceOperationalMetadata(
        deviceType = DeviceType.STINGRAY_IMSI,
        estimatedRange = "Effective range: 1-2 km radius",
        powerRequirements = "High power - typically vehicle-mounted with generator",
        typicalDeploymentScenarios = listOf(
            "Law enforcement surveillance (warrant varies by jurisdiction)",
            "Mass event monitoring (protests, gatherings)",
            "Locating specific phones/individuals",
            "Foreign intelligence (illegal domestic use)"
        ),
        legalStatus = LegalStatus(
            generalStatus = "Legal for law enforcement with appropriate legal process",
            variances = "DOJ requires warrant except for exigent circumstances",
            relevantLaws = listOf(
                "Fourth Amendment (search/seizure)",
                "Carpenter v. United States (2018)",
                "State cell-site simulator laws",
                "DOJ policy requires warrant"
            )
        ),
        dataCollected = listOf(
            "IMSI (SIM identifier) of all nearby phones",
            "IMEI (device identifier)",
            "Phone calls (with active interception)",
            "SMS messages",
            "Precise location",
            "Device model information"
        ),
        dataRetention = "Varies - often destroyed after investigation",
        typicalOperators = listOf(
            "FBI",
            "DEA",
            "US Marshals",
            "State/local law enforcement",
            "Foreign intelligence (illegal in US)"
        ),
        counterDetectionDifficulty = "Difficult: Requires cellular protocol analysis",
        recommendedResponse = listOf(
            "Enable airplane mode for complete privacy",
            "Use encrypted messaging (Signal) if phone must stay on",
            "Disable 2G if phone supports it",
            "Note location/time for potential legal challenges",
            "Use WiFi calling on trusted network"
        )
    ),

    DeviceType.AIRTAG to DeviceOperationalMetadata(
        deviceType = DeviceType.AIRTAG,
        estimatedRange = "BLE: ~10-30m direct; Find My network: global",
        powerRequirements = "CR2032 battery - ~1 year lifespan",
        typicalDeploymentScenarios = listOf(
            "Personal item tracking (keys, bags)",
            "Pet tracking",
            "Vehicle tracking",
            "Stalking (illegal use)"
        ),
        legalStatus = LegalStatus(
            generalStatus = "Legal for personal property; illegal to track others without consent",
            variances = "Anti-stalking laws apply in all states",
            relevantLaws = listOf(
                "State stalking/cyberstalking laws",
                "Federal stalking statutes (18 U.S.C. 2261A)",
                "Apple's anti-stalking measures"
            )
        ),
        dataCollected = listOf(
            "Real-time location via Find My network",
            "Location history (on owner's device)",
            "Timestamps of location updates"
        ),
        dataRetention = "Apple: 24 hours; Owner device: varies",
        typicalOperators = listOf(
            "Consumers tracking belongings",
            "Parents tracking children's items",
            "Stalkers/abusers (illegal)"
        ),
        counterDetectionDifficulty = "Easy: iOS alerts, Android AirGuard app, audio chirp",
        recommendedResponse = listOf(
            "If unknown AirTag found, disable it (remove battery)",
            "Use AirGuard app on Android for detection",
            "iOS will alert you to unknown AirTags traveling with you",
            "Report to police if you believe you're being stalked"
        )
    ),

    DeviceType.RING_DOORBELL to DeviceOperationalMetadata(
        deviceType = DeviceType.RING_DOORBELL,
        estimatedRange = "WiFi dependent; Audio: 15-25 feet; Video: 180 degrees",
        powerRequirements = "Battery (rechargeable) or hardwired",
        typicalDeploymentScenarios = listOf(
            "Home security",
            "Package theft prevention",
            "Visitor monitoring",
            "Neighborhood surveillance (Neighbors app)"
        ),
        legalStatus = LegalStatus(
            generalStatus = "Legal on own property; recordings of public areas generally legal",
            variances = "Audio recording laws vary by state (one-party vs all-party consent)",
            relevantLaws = listOf(
                "State wiretapping laws (audio)",
                "Privacy laws for public areas",
                "Amazon/Ring law enforcement partnerships"
            )
        ),
        dataCollected = listOf(
            "Video footage (motion-triggered or continuous)",
            "Audio recordings",
            "Motion detection events",
            "Facial recognition (via Neighbors app)",
            "Visitor patterns"
        ),
        dataRetention = "Cloud: 60 days (Ring Protect); Can be shared with police",
        typicalOperators = listOf(
            "Homeowners",
            "Landlords",
            "Business owners",
            "Law enforcement (via requests)"
        ),
        counterDetectionDifficulty = "Easy: Visible device, WiFi scan",
        recommendedResponse = listOf(
            "Be aware you may be recorded approaching property",
            "Ring footage may be shared with 2,500+ police departments",
            "Audio is captured - be mindful of conversations",
            "Check if property has Ring via visible device or Neighbors app"
        )
    ),

    DeviceType.FLOCK_SAFETY_CAMERA to DeviceOperationalMetadata(
        deviceType = DeviceType.FLOCK_SAFETY_CAMERA,
        estimatedRange = "ALPR capture: effective on passing vehicles at normal speeds",
        powerRequirements = "Solar powered with cellular backhaul",
        typicalDeploymentScenarios = listOf(
            "Neighborhood entrance monitoring",
            "HOA/private community surveillance",
            "Law enforcement vehicle tracking",
            "Business parking lot monitoring"
        ),
        legalStatus = LegalStatus(
            generalStatus = "Legal - no expectation of privacy for license plates in public",
            variances = "Some states have ALPR data retention limits",
            relevantLaws = listOf(
                "State ALPR laws (CA, ME, NH have restrictions)",
                "Fourth Amendment considerations",
                "Data retention policies vary"
            )
        ),
        dataCollected = listOf(
            "License plate numbers and images",
            "Vehicle make, model, color",
            "Direction of travel",
            "Timestamps and GPS coordinates",
            "Vehicle 'fingerprint' for re-identification"
        ),
        dataRetention = "Flock: 30 days standard; Law enforcement may retain longer",
        typicalOperators = listOf(
            "HOAs and private communities",
            "Law enforcement agencies",
            "Business parks",
            "Schools"
        ),
        counterDetectionDifficulty = "Easy: Visible pole-mounted cameras, WiFi/BLE detection",
        recommendedResponse = listOf(
            "Your vehicle movements are being tracked in this area",
            "Data may be shared across 1,500+ law enforcement agencies",
            "Consider varying routes if concerned about pattern analysis",
            "Check flockos.com or local government for camera locations"
        )
    )
)
