package com.flockyou.detection.profile

import com.flockyou.data.model.DeviceType

/**
 * Profiles for fixed surveillance infrastructure and consumer devices: ALPR and traffic cameras,
 * acoustic surveillance, cell site simulators, forensic equipment, smart home cameras, security
 * systems, personal trackers and mesh networks.
 *
 * Kept in a separate file from [DeviceTypeProfileRegistry] to respect the file size limit.
 */

internal fun infrastructureAndConsumerProfiles(): Map<DeviceType, DeviceTypeProfile> {
    return mapOf(
        // ==================== ALPR & Traffic Cameras ====================
        DeviceType.FLOCK_SAFETY_CAMERA to DeviceTypeProfile(
            deviceType = DeviceType.FLOCK_SAFETY_CAMERA,
            description = "Flock Safety is an Automatic License Plate Recognition (ALPR) camera system. It captures images of all passing vehicles, extracting license plates, vehicle make/model/color, and timestamps. Data is stored in searchable databases accessible to law enforcement agencies and shared across jurisdictions.",
            category = "License Plate Reader",
            surveillanceType = "Vehicle Tracking",
            typicalOperator = "Law enforcement, HOAs, businesses",
            legalFramework = "Varies by state; some states restrict ALPR data retention",
            dataCollected = listOf(
                "License plate numbers and images",
                "Vehicle make, model, and color",
                "Timestamps and GPS coordinates",
                "Direction of travel",
                "Potentially visible occupant images",
                "Historical travel pattern analysis"
            ),
            privacyImpact = PrivacyImpact.HIGH,
            recommendations = listOf(
                Recommendation(1, "Be aware that your vehicle is being recorded and tracked", RecommendationUrgency.HIGH),
                Recommendation(2, "Consider varying your routes and travel times", RecommendationUrgency.MEDIUM),
                Recommendation(3, "Note this location for future awareness", RecommendationUrgency.LOW),
                Recommendation(4, "Check if your state has ALPR data retention limits", RecommendationUrgency.INFORMATIONAL)
            ),
            aiPromptTemplate = "Analyze this Flock Safety ALPR camera detection. Consider: data retention policies, cross-jurisdictional sharing, potential for pattern-of-life analysis from repeated captures.",
            threatScoreBase = 70,
            threatModifiers = listOf(
                ThreatModifier("Near residence", 15, "ALPR near home enables precise movement tracking"),
                ThreatModifier("Multiple cameras in cluster", 10, "Network of cameras increases tracking capability"),
                ThreatModifier("High traffic area", -5, "Common infrastructure in busy areas")
            ),
            simpleDescription = "A camera that reads and records license plates of passing cars",
            simplePrivacyImpact = "Your car's movements can be tracked and stored in databases"
        ),

        DeviceType.LICENSE_PLATE_READER to DeviceTypeProfile(
            deviceType = DeviceType.LICENSE_PLATE_READER,
            description = "Generic license plate reader system that captures and stores vehicle plate data. May be stationary or mobile-mounted on police vehicles. Creates detailed records of vehicle movements over time.",
            category = "License Plate Reader",
            surveillanceType = "Vehicle Tracking",
            typicalOperator = "Law enforcement, parking enforcement",
            legalFramework = "Subject to local ALPR regulations",
            dataCollected = listOf(
                "License plate numbers and images",
                "Vehicle make, model, and color",
                "Timestamps and GPS coordinates",
                "Direction of travel",
                "Potentially visible occupant images",
                "Historical travel pattern analysis"
            ),
            privacyImpact = PrivacyImpact.HIGH,
            recommendations = listOf(
                Recommendation(1, "Be aware that your vehicle is being recorded", RecommendationUrgency.HIGH),
                Recommendation(2, "Consider varying your routes", RecommendationUrgency.MEDIUM),
                Recommendation(3, "Note this location for future awareness", RecommendationUrgency.LOW)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 65,
            threatModifiers = listOf(
                ThreatModifier("Mobile/police vehicle mounted", 10, "Active surveillance capability"),
                ThreatModifier("Near residence", 15, "Enables precise movement tracking")
            )
        ),

        DeviceType.SPEED_CAMERA to DeviceTypeProfile(
            deviceType = DeviceType.SPEED_CAMERA,
            description = "Automated speed enforcement camera that captures vehicle speed and plate data. May issue automated citations. Stores vehicle images and speed records.",
            category = "Traffic Enforcement",
            surveillanceType = "Vehicle Monitoring",
            typicalOperator = "Municipal traffic enforcement",
            legalFramework = "Varies by jurisdiction; some states ban automated enforcement",
            dataCollected = listOf(
                "Vehicle speed measurements",
                "License plate numbers and images",
                "Timestamps and location",
                "Vehicle images for citation evidence"
            ),
            privacyImpact = PrivacyImpact.MEDIUM,
            recommendations = listOf(
                Recommendation(1, "Note this location for future awareness", RecommendationUrgency.LOW),
                Recommendation(2, "Obey speed limits in this area", RecommendationUrgency.INFORMATIONAL)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 40,
            threatModifiers = listOf(
                ThreatModifier("Combined with ALPR", 15, "Also tracking vehicle movements"),
                ThreatModifier("School zone", -10, "Expected safety infrastructure")
            )
        ),

        DeviceType.RED_LIGHT_CAMERA to DeviceTypeProfile(
            deviceType = DeviceType.RED_LIGHT_CAMERA,
            description = "Intersection camera that captures vehicles running red lights. Records vehicle images, plates, and violation evidence. May be combined with speed enforcement.",
            category = "Traffic Enforcement",
            surveillanceType = "Vehicle Monitoring",
            typicalOperator = "Municipal traffic enforcement",
            legalFramework = "Legal status varies by state and municipality",
            dataCollected = listOf(
                "License plate numbers and images",
                "Traffic violation evidence",
                "Timestamps and location",
                "Vehicle images"
            ),
            privacyImpact = PrivacyImpact.MEDIUM,
            recommendations = listOf(
                Recommendation(1, "Note this location for future awareness", RecommendationUrgency.LOW),
                Recommendation(2, "Obey traffic signals in this area", RecommendationUrgency.INFORMATIONAL)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 35,
            threatModifiers = listOf(
                ThreatModifier("Combined with ALPR", 15, "Also tracking vehicle movements")
            )
        ),

        DeviceType.TOLL_READER to DeviceTypeProfile(
            deviceType = DeviceType.TOLL_READER,
            description = "Electronic toll collection reader (E-ZPass, SunPass, etc.). Tracks vehicle movements through toll points. Data may be subpoenaed for investigations.",
            category = "Toll System",
            surveillanceType = "Vehicle Tracking",
            typicalOperator = "Toll authorities, DOT",
            legalFramework = "Toll data subject to subpoena; retention varies",
            dataCollected = listOf(
                "Vehicle transponder ID",
                "License plate (for non-transponder vehicles)",
                "Timestamps of passage",
                "Toll location",
                "Account holder information"
            ),
            privacyImpact = PrivacyImpact.MEDIUM,
            recommendations = listOf(
                Recommendation(1, "Be aware toll data creates travel records", RecommendationUrgency.LOW),
                Recommendation(2, "Consider cash payment for anonymity (where available)", RecommendationUrgency.INFORMATIONAL)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 30,
            threatModifiers = listOf(
                ThreatModifier("Near residence", 10, "Regular passage creates pattern")
            )
        ),

        DeviceType.TRAFFIC_SENSOR to DeviceTypeProfile(
            deviceType = DeviceType.TRAFFIC_SENSOR,
            description = "Traffic monitoring sensor for flow analysis. May use radar, cameras, or induction loops. Some systems capture individual vehicle data.",
            category = "Traffic Infrastructure",
            surveillanceType = "Traffic Analysis",
            typicalOperator = "DOT, municipal traffic management",
            legalFramework = "Generally considered public infrastructure",
            dataCollected = listOf(
                "Vehicle counts and speeds",
                "Traffic flow patterns",
                "May capture individual vehicle data"
            ),
            privacyImpact = PrivacyImpact.LOW,
            recommendations = listOf(
                Recommendation(1, "No immediate action required", RecommendationUrgency.INFORMATIONAL)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 20,
            threatModifiers = emptyList()
        ),

        // ==================== Acoustic Surveillance ====================
        DeviceType.RAVEN_GUNSHOT_DETECTOR to DeviceTypeProfile(
            deviceType = DeviceType.RAVEN_GUNSHOT_DETECTOR,
            description = "Raven is an acoustic gunshot detection system using networked microphones to detect and triangulate gunfire. While designed for public safety, it continuously monitors ambient audio in the area and may capture conversations.",
            category = "Acoustic Surveillance",
            surveillanceType = "Audio Monitoring",
            typicalOperator = "Law enforcement",
            legalFramework = "Generally considered public space monitoring",
            dataCollected = listOf(
                "Continuous ambient audio monitoring",
                "Acoustic signatures and sound patterns",
                "Precise location via triangulation",
                "Audio snippets around detected events",
                "Timestamps of all acoustic events"
            ),
            privacyImpact = PrivacyImpact.CRITICAL,
            recommendations = listOf(
                Recommendation(1, "Be aware that audio may be captured in this area", RecommendationUrgency.HIGH),
                Recommendation(2, "Avoid sensitive conversations in public spaces near sensors", RecommendationUrgency.HIGH),
                Recommendation(3, "Document this detection with timestamp and location", RecommendationUrgency.MEDIUM)
            ),
            aiPromptTemplate = "Analyze this Raven gunshot detector. Consider: continuous audio monitoring capabilities, potential for conversation capture, triangulation accuracy, and data retention policies.",
            threatScoreBase = 85,
            threatModifiers = listOf(
                ThreatModifier("Multiple sensors nearby", 10, "Triangulation capability active"),
                ThreatModifier("Near residence", 15, "Persistent audio monitoring of private area")
            ),
            simpleDescription = "A microphone system that listens for gunshots but also captures other sounds",
            simplePrivacyImpact = "Conversations and sounds in the area may be recorded"
        ),

        DeviceType.SHOTSPOTTER to DeviceTypeProfile(
            deviceType = DeviceType.SHOTSPOTTER,
            description = "ShotSpotter is a citywide acoustic surveillance network. Uses arrays of sensitive microphones that continuously record and analyze ambient audio for gunshot-like sounds. Audio snippets are reviewed by analysts.",
            category = "Acoustic Surveillance",
            surveillanceType = "Continuous Audio Monitoring",
            typicalOperator = "Law enforcement (contracted service)",
            legalFramework = "Has faced legal challenges over audio retention",
            dataCollected = listOf(
                "Continuous ambient audio monitoring",
                "Acoustic signatures and sound patterns",
                "Precise location via triangulation",
                "Audio snippets around detected events",
                "Timestamps of all acoustic events"
            ),
            privacyImpact = PrivacyImpact.CRITICAL,
            recommendations = listOf(
                Recommendation(1, "Be aware that audio is continuously monitored", RecommendationUrgency.IMMEDIATE),
                Recommendation(2, "Avoid sensitive conversations in coverage areas", RecommendationUrgency.HIGH),
                Recommendation(3, "Research ShotSpotter coverage in your city", RecommendationUrgency.MEDIUM)
            ),
            aiPromptTemplate = "Analyze this ShotSpotter detection. Consider: citywide audio surveillance implications, human analyst review of audio clips, legal challenges to the technology, and accuracy controversies.",
            threatScoreBase = 90,
            threatModifiers = listOf(
                ThreatModifier("Dense urban area", 5, "Extensive sensor coverage"),
                ThreatModifier("Near residence", 15, "Persistent monitoring of home area")
            ),
            simpleDescription = "Citywide microphone network that listens to everything to detect gunshots",
            simplePrivacyImpact = "All sounds including conversations may be recorded and reviewed by analysts"
        ),

        // ==================== Cell Site Simulators ====================
        DeviceType.STINGRAY_IMSI to DeviceTypeProfile(
            deviceType = DeviceType.STINGRAY_IMSI,
            description = "Cell-site simulator (IMSI catcher/Stingray) that mimics a cell tower to force phones to connect. Detection analysis includes: encryption downgrade chain tracking (5G-4G-3G-2G), signal spike correlation with new tower appearances, IMSI catcher signature scoring (0-100%), movement analysis via Haversine distance calculations, and cell trust scoring based on historical tower observations. Can intercept calls, texts, and precisely track device locations.",
            category = "Cell Site Simulator",
            surveillanceType = "Communications Interception",
            typicalOperator = "Law enforcement (requires warrant in most jurisdictions)",
            legalFramework = "Carpenter v. US requires warrant for historical location data",
            dataCollected = listOf(
                "IMSI (unique phone identifier)",
                "IMEI (device hardware ID)",
                "Phone calls (content and metadata)",
                "SMS/text messages",
                "Real-time precise location via triangulation",
                "Device model and capabilities",
                "All nearby device identifiers within range",
                "Encryption capability downgrades forced on devices",
                "Movement patterns via cell handoff analysis",
                "Network attachment timestamps and duration"
            ),
            privacyImpact = PrivacyImpact.CRITICAL,
            recommendations = listOf(
                Recommendation(1, "Switch to airplane mode if you need complete privacy", RecommendationUrgency.IMMEDIATE),
                Recommendation(2, "Signal-based encryption apps (Signal, WhatsApp) still provide some protection", RecommendationUrgency.IMMEDIATE),
                Recommendation(3, "Check technical details for IMSI catcher score and encryption downgrade evidence", RecommendationUrgency.HIGH),
                Recommendation(4, "If movement analysis shows 'impossible speed', your location may be manipulated", RecommendationUrgency.HIGH),
                Recommendation(5, "Consider using WiFi calling if available and trusted network exists", RecommendationUrgency.MEDIUM)
            ),
            aiPromptTemplate = "Analyze this cell-site simulator detection. Consider: encryption downgrade severity, IMSI catcher signature confidence, movement anomalies, affected device count, and potential legal implications under Carpenter v. US.",
            threatScoreBase = 95,
            threatModifiers = listOf(
                ThreatModifier("Encryption downgrade detected", 5, "Active interception likely"),
                ThreatModifier("Signal spike correlated", 5, "Strong IMSI catcher indicator"),
                ThreatModifier("Multiple cells affected", 10, "Wide-area surveillance"),
                ThreatModifier("Near residence", 15, "Targeted surveillance possible")
            ),
            simpleDescription = "A fake cell tower that forces your phone to connect to it",
            simplePrivacyImpact = "Your calls, texts, and location can be intercepted"
        ),

        // ==================== Forensic Equipment ====================
        DeviceType.CELLEBRITE_FORENSICS to DeviceTypeProfile(
            deviceType = DeviceType.CELLEBRITE_FORENSICS,
            description = "Cellebrite is mobile forensics equipment used to extract data from phones including deleted content, encrypted data, and app data. Detection suggests active forensic operations nearby.",
            category = "Mobile Forensics",
            surveillanceType = "Device Data Extraction",
            typicalOperator = "Law enforcement, private investigators",
            legalFramework = "Generally requires warrant for search",
            dataCollected = listOf(
                "All phone contents including deleted data",
                "Messages from all apps",
                "Photos and videos",
                "Location history",
                "Contacts and call logs",
                "App data and credentials",
                "Encrypted content (when bypassed)"
            ),
            privacyImpact = PrivacyImpact.CRITICAL,
            recommendations = listOf(
                Recommendation(1, "Be aware of active forensic operations in the area", RecommendationUrgency.IMMEDIATE),
                Recommendation(2, "Ensure your device has strong encryption enabled", RecommendationUrgency.HIGH),
                Recommendation(3, "Consider your legal rights regarding device searches", RecommendationUrgency.HIGH)
            ),
            aiPromptTemplate = "Analyze this Cellebrite forensics device detection. Consider: potential ongoing investigation, warrant requirements, data extraction capabilities, and user's legal rights.",
            threatScoreBase = 90,
            threatModifiers = listOf(
                ThreatModifier("Law enforcement area", 10, "Active investigation likely"),
                ThreatModifier("Near courthouse/police station", -20, "Expected equipment location")
            )
        ),

        DeviceType.GRAYKEY_DEVICE to DeviceTypeProfile(
            deviceType = DeviceType.GRAYKEY_DEVICE,
            description = "GrayKey is an iPhone unlocking and forensics device. Can bypass iOS security to extract device contents. Indicates active mobile forensics operation.",
            category = "Mobile Forensics",
            surveillanceType = "Device Data Extraction",
            typicalOperator = "Law enforcement",
            legalFramework = "Requires warrant; controversial legality of bypass techniques",
            dataCollected = listOf(
                "All phone contents including deleted data",
                "Messages from all apps",
                "Photos and videos",
                "Location history",
                "Contacts and call logs",
                "App data and credentials",
                "Encrypted content (when bypassed)"
            ),
            privacyImpact = PrivacyImpact.CRITICAL,
            recommendations = listOf(
                Recommendation(1, "Be aware of active forensic operations", RecommendationUrgency.IMMEDIATE),
                Recommendation(2, "Keep your iOS device updated for latest security", RecommendationUrgency.HIGH),
                Recommendation(3, "Use a strong alphanumeric passcode", RecommendationUrgency.HIGH)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 90,
            threatModifiers = listOf(
                ThreatModifier("Law enforcement area", 10, "Active investigation likely")
            )
        ),

        // ==================== Smart Home Cameras ====================
        DeviceType.RING_DOORBELL to DeviceTypeProfile(
            deviceType = DeviceType.RING_DOORBELL,
            description = "Amazon Ring doorbell/camera. Records video and audio of public areas. Footage may be shared with law enforcement through Ring's Neighbors program or via subpoena without owner notification.",
            category = "Smart Home Camera",
            surveillanceType = "Video/Audio Recording",
            typicalOperator = "Private homeowners",
            legalFramework = "Amazon partners with 2,000+ police departments",
            dataCollected = listOf(
                "Video footage (24/7 or motion-triggered)",
                "Audio recordings",
                "Motion detection events with timestamps",
                "Person/package detection (AI-enabled)",
                "Facial recognition data (some models)",
                "Visitor patterns and frequency"
            ),
            privacyImpact = PrivacyImpact.MEDIUM,
            recommendations = listOf(
                Recommendation(1, "Be aware you may be recorded when near this property", RecommendationUrgency.MEDIUM),
                Recommendation(2, "Ring footage can be shared with police without owner knowledge", RecommendationUrgency.INFORMATIONAL)
            ),
            aiPromptTemplate = "Analyze this Ring doorbell detection. Consider: Amazon's law enforcement partnerships, Neighbors app surveillance network, audio recording capabilities, and facial recognition features.",
            threatScoreBase = 45,
            threatModifiers = listOf(
                ThreatModifier("Multiple Ring devices nearby", 10, "Surveillance network"),
                ThreatModifier("Residential area", -5, "Common consumer device")
            ),
            simpleDescription = "A smart doorbell camera that records video and audio",
            simplePrivacyImpact = "Your image may be recorded and potentially shared with police"
        ),

        DeviceType.NEST_CAMERA to DeviceTypeProfile(
            deviceType = DeviceType.NEST_CAMERA,
            description = "Google Nest camera/doorbell. Provides 24/7 video recording with cloud storage. Google may comply with law enforcement requests for footage. Features AI-powered person detection.",
            category = "Smart Home Camera",
            surveillanceType = "Video Recording",
            typicalOperator = "Private homeowners",
            legalFramework = "Subject to Google's law enforcement request policies",
            dataCollected = listOf(
                "Video footage (24/7 or motion-triggered)",
                "Audio recordings",
                "Motion detection events with timestamps",
                "Person/package detection (AI-enabled)",
                "Facial recognition data (some models)",
                "Visitor patterns and frequency"
            ),
            privacyImpact = PrivacyImpact.MEDIUM,
            recommendations = listOf(
                Recommendation(1, "Be aware you may be recorded when near this property", RecommendationUrgency.MEDIUM),
                Recommendation(2, "Footage is stored in Google's cloud", RecommendationUrgency.INFORMATIONAL)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 40,
            threatModifiers = listOf(
                ThreatModifier("Multiple cameras nearby", 10, "Surveillance coverage")
            )
        ),

        DeviceType.ARLO_CAMERA to DeviceTypeProfile(
            deviceType = DeviceType.ARLO_CAMERA,
            description = "Arlo security camera with cloud storage. May record continuously or on motion detection. Footage accessible to law enforcement via subpoena.",
            category = "Smart Home Camera",
            surveillanceType = "Video Recording",
            typicalOperator = "Private homeowners",
            legalFramework = "Subject to subpoena",
            dataCollected = listOf(
                "Video footage (24/7 or motion-triggered)",
                "Audio recordings",
                "Motion detection events with timestamps",
                "Person/package detection (AI-enabled)",
                "Facial recognition data (some models)",
                "Visitor patterns and frequency"
            ),
            privacyImpact = PrivacyImpact.MEDIUM,
            recommendations = listOf(
                Recommendation(1, "Be aware you may be recorded when near this property", RecommendationUrgency.MEDIUM)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 40,
            threatModifiers = emptyList()
        ),

        DeviceType.WYZE_CAMERA to DeviceTypeProfile(
            deviceType = DeviceType.WYZE_CAMERA,
            description = "Wyze smart camera. Low-cost camera with cloud connectivity. Has had security vulnerabilities in the past. May share data with third parties.",
            category = "Smart Home Camera",
            surveillanceType = "Video Recording",
            typicalOperator = "Private homeowners",
            legalFramework = "Subject to subpoena; has had data breaches",
            dataCollected = listOf(
                "Video footage (24/7 or motion-triggered)",
                "Audio recordings",
                "Motion detection events with timestamps",
                "Person/package detection (AI-enabled)",
                "Facial recognition data (some models)",
                "Visitor patterns and frequency"
            ),
            privacyImpact = PrivacyImpact.MEDIUM,
            recommendations = listOf(
                Recommendation(1, "Be aware you may be recorded", RecommendationUrgency.MEDIUM),
                Recommendation(2, "Wyze has had security vulnerabilities", RecommendationUrgency.INFORMATIONAL)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 45,
            threatModifiers = listOf(
                ThreatModifier("Known security vulnerabilities", 5, "Data breach risk")
            )
        ),

        DeviceType.EUFY_CAMERA to DeviceTypeProfile(
            deviceType = DeviceType.EUFY_CAMERA,
            description = "Eufy security camera. Marketed as local-only storage but has sent data to cloud. Be aware of potential data collection beyond stated privacy policy.",
            category = "Smart Home Camera",
            surveillanceType = "Video Recording",
            typicalOperator = "Private homeowners",
            legalFramework = "Has sent data to cloud despite local-only claims",
            dataCollected = listOf(
                "Video footage (24/7 or motion-triggered)",
                "Audio recordings",
                "Motion detection events with timestamps",
                "Person/package detection (AI-enabled)",
                "Facial recognition data (some models)",
                "Visitor patterns and frequency"
            ),
            privacyImpact = PrivacyImpact.MEDIUM,
            recommendations = listOf(
                Recommendation(1, "Be aware you may be recorded", RecommendationUrgency.MEDIUM),
                Recommendation(2, "Eufy has sent data to cloud despite privacy claims", RecommendationUrgency.INFORMATIONAL)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 50,
            threatModifiers = listOf(
                ThreatModifier("Privacy policy violations", 10, "Data collection beyond stated policy")
            )
        ),

        DeviceType.BLINK_CAMERA to DeviceTypeProfile(
            deviceType = DeviceType.BLINK_CAMERA,
            description = "Amazon Blink camera. Part of Amazon's home security ecosystem. May participate in Sidewalk mesh network and share footage with law enforcement.",
            category = "Smart Home Camera",
            surveillanceType = "Video Recording",
            typicalOperator = "Private homeowners",
            legalFramework = "Subject to Amazon's law enforcement policies",
            dataCollected = listOf(
                "Video footage (24/7 or motion-triggered)",
                "Audio recordings",
                "Motion detection events with timestamps",
                "Person/package detection (AI-enabled)",
                "Facial recognition data (some models)",
                "Visitor patterns and frequency"
            ),
            privacyImpact = PrivacyImpact.MEDIUM,
            recommendations = listOf(
                Recommendation(1, "Be aware you may be recorded", RecommendationUrgency.MEDIUM),
                Recommendation(2, "Part of Amazon's Sidewalk network", RecommendationUrgency.INFORMATIONAL)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 45,
            threatModifiers = listOf(
                ThreatModifier("Sidewalk network enabled", 5, "Mesh tracking capability")
            )
        ),

        // ==================== Security Systems ====================
        DeviceType.SIMPLISAFE_DEVICE to DeviceTypeProfile(
            deviceType = DeviceType.SIMPLISAFE_DEVICE,
            description = "SimpliSafe security system component. Professional monitoring service may share data with authorities. Includes cameras, sensors, and alarm systems.",
            category = "Security System",
            surveillanceType = "Home Monitoring",
            typicalOperator = "Private homeowners",
            legalFramework = "Professional monitoring with law enforcement cooperation",
            dataCollected = listOf(
                "Video footage (if camera equipped)",
                "Motion and entry sensor events",
                "Alarm history",
                "System status logs"
            ),
            privacyImpact = PrivacyImpact.LOW,
            recommendations = listOf(
                Recommendation(1, "Standard home security system", RecommendationUrgency.INFORMATIONAL)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 25,
            threatModifiers = emptyList()
        ),

        DeviceType.ADT_DEVICE to DeviceTypeProfile(
            deviceType = DeviceType.ADT_DEVICE,
            description = "ADT security system component. One of the largest security providers. Professional monitoring with law enforcement partnerships.",
            category = "Security System",
            surveillanceType = "Home Monitoring",
            typicalOperator = "Private homeowners",
            legalFramework = "Professional monitoring with law enforcement cooperation",
            dataCollected = listOf(
                "Video footage (if camera equipped)",
                "Motion and entry sensor events",
                "Alarm history",
                "System status logs"
            ),
            privacyImpact = PrivacyImpact.LOW,
            recommendations = listOf(
                Recommendation(1, "Standard home security system", RecommendationUrgency.INFORMATIONAL)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 25,
            threatModifiers = emptyList()
        ),

        DeviceType.VIVINT_DEVICE to DeviceTypeProfile(
            deviceType = DeviceType.VIVINT_DEVICE,
            description = "Vivint smart home security device. Full home automation and security monitoring with cloud connectivity and professional monitoring.",
            category = "Security System",
            surveillanceType = "Home Monitoring",
            typicalOperator = "Private homeowners",
            legalFramework = "Professional monitoring with potential law enforcement access",
            dataCollected = listOf(
                "Video footage (if camera equipped)",
                "Motion and entry sensor events",
                "Alarm history",
                "Smart home activity logs"
            ),
            privacyImpact = PrivacyImpact.LOW,
            recommendations = listOf(
                Recommendation(1, "Standard home security system", RecommendationUrgency.INFORMATIONAL)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 25,
            threatModifiers = emptyList()
        ),

        // ==================== Personal Trackers ====================
        DeviceType.AIRTAG to DeviceTypeProfile(
            deviceType = DeviceType.AIRTAG,
            description = "Apple AirTag Bluetooth tracker. Uses Apple's Find My network (billions of devices) for location tracking. If you don't own this and see it repeatedly, it may be tracking you.",
            category = "Personal Tracker",
            surveillanceType = "Location Tracking",
            typicalOperator = "Private individuals",
            legalFramework = "Apple added anti-stalking alerts; illegal to track without consent",
            dataCollected = listOf(
                "Real-time location via network",
                "Location history and movement patterns",
                "Timestamps of all location updates",
                "Proximity to tracker owner's devices"
            ),
            privacyImpact = PrivacyImpact.HIGH,
            recommendations = listOf(
                Recommendation(1, "Check your belongings, vehicle, and clothing for hidden trackers", RecommendationUrgency.IMMEDIATE),
                Recommendation(2, "If tracker persists, contact local authorities", RecommendationUrgency.HIGH),
                Recommendation(3, "Use Apple's Tracker Detect app if on Android", RecommendationUrgency.MEDIUM),
                Recommendation(4, "Document repeated detections with timestamps", RecommendationUrgency.MEDIUM)
            ),
            aiPromptTemplate = "Analyze this AirTag detection. Consider: stalking risk if not owned by user, Apple's anti-stalking measures, Find My network reach, and detection patterns suggesting following behavior.",
            threatScoreBase = 60,
            threatModifiers = listOf(
                ThreatModifier("Detected multiple times", 20, "Possible stalking"),
                ThreatModifier("At multiple locations", 25, "Following pattern detected"),
                ThreatModifier("Owner identified as known", -40, "Likely personal item")
            ),
            simpleDescription = "A small tracking device that can show your location to someone else",
            simplePrivacyImpact = "If this isn't yours, someone may be tracking your location"
        ),

        DeviceType.APPLE_FIND_MY_DEVICE to DeviceTypeProfile(
            deviceType = DeviceType.APPLE_FIND_MY_DEVICE,
            description = "Device of Apple's Find My network that is not an AirTag: AirPods, a third-party Find My tag, or an iPhone / iPad / Mac / Watch that is offline. A third-party tag tracks like an AirTag; AirPods and offline Apple devices are usually someone's own belongings. If you don't own it and see it repeatedly, it may be tracking you.",
            category = "Personal Tracker",
            surveillanceType = "Location Tracking",
            typicalOperator = "Private individuals",
            legalFramework = "Apple added anti-stalking alerts; illegal to track without consent",
            dataCollected = listOf(
                "Real-time location via network",
                "Location history and movement patterns",
                "Timestamps of all location updates"
            ),
            privacyImpact = PrivacyImpact.HIGH,
            recommendations = listOf(
                Recommendation(1, "Check your belongings, vehicle, and clothing for hidden trackers", RecommendationUrgency.IMMEDIATE),
                Recommendation(2, "If it persists, contact local authorities", RecommendationUrgency.HIGH),
                Recommendation(3, "Document repeated detections with timestamps", RecommendationUrgency.MEDIUM)
            ),
            aiPromptTemplate = "Analyze this Apple Find My network device that is not an AirTag (the row name gives the class its advertisement states: AirPods, Find My accessory or offline Apple device). Consider: a third-party Find My tag tracks like an AirTag, AirPods and offline Apple devices are usually belongings of people nearby, and detection patterns suggesting following behavior.",
            threatScoreBase = 55,
            threatModifiers = listOf(
                ThreatModifier("Detected multiple times", 20, "Possible stalking"),
                ThreatModifier("At multiple locations", 25, "Following pattern detected")
            ),
            simpleDescription = "A device on Apple's Find My network (AirPods, a tag or an offline Apple device)",
            simplePrivacyImpact = "If this isn't yours and it keeps turning up, someone may be tracking your location"
        ),

        DeviceType.TILE_TRACKER to DeviceTypeProfile(
            deviceType = DeviceType.TILE_TRACKER,
            description = "Tile Bluetooth tracker. Uses Tile's network for location tracking. Check your belongings if you see this repeatedly and don't own a Tile.",
            category = "Personal Tracker",
            surveillanceType = "Location Tracking",
            typicalOperator = "Private individuals",
            legalFramework = "Illegal to track without consent",
            dataCollected = listOf(
                "Real-time location via network",
                "Location history and movement patterns",
                "Timestamps of all location updates",
                "Proximity to tracker owner's devices"
            ),
            privacyImpact = PrivacyImpact.HIGH,
            recommendations = listOf(
                Recommendation(1, "Check your belongings, vehicle, and clothing for hidden trackers", RecommendationUrgency.IMMEDIATE),
                Recommendation(2, "If tracker persists, contact local authorities", RecommendationUrgency.HIGH),
                Recommendation(3, "Download Tile app to identify unknown trackers", RecommendationUrgency.MEDIUM)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 55,
            threatModifiers = listOf(
                ThreatModifier("Detected multiple times", 20, "Possible stalking"),
                ThreatModifier("At multiple locations", 25, "Following pattern detected")
            ),
            simpleDescription = "A tracking device that can locate your position",
            simplePrivacyImpact = "If this isn't yours, someone may be tracking you"
        ),

        DeviceType.SAMSUNG_SMARTTAG to DeviceTypeProfile(
            deviceType = DeviceType.SAMSUNG_SMARTTAG,
            description = "Samsung SmartTag tracker. Uses Samsung's Galaxy Find Network. Can track items or potentially be used for unwanted tracking.",
            category = "Personal Tracker",
            surveillanceType = "Location Tracking",
            typicalOperator = "Private individuals",
            legalFramework = "Illegal to track without consent",
            dataCollected = listOf(
                "Real-time location via network",
                "Location history and movement patterns",
                "Timestamps of all location updates",
                "Proximity to tracker owner's devices"
            ),
            privacyImpact = PrivacyImpact.HIGH,
            recommendations = listOf(
                Recommendation(1, "Check your belongings, vehicle, and clothing for hidden trackers", RecommendationUrgency.IMMEDIATE),
                Recommendation(2, "If tracker persists, contact local authorities", RecommendationUrgency.HIGH),
                Recommendation(3, "Use Samsung's SmartThings app to scan for unknown tags", RecommendationUrgency.MEDIUM)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 55,
            threatModifiers = listOf(
                ThreatModifier("Detected multiple times", 20, "Possible stalking"),
                ThreatModifier("At multiple locations", 25, "Following pattern detected")
            ),
            simpleDescription = "A tracking device using Samsung's network",
            simplePrivacyImpact = "If this isn't yours, someone may be tracking you"
        ),

        DeviceType.GENERIC_BLE_TRACKER to DeviceTypeProfile(
            deviceType = DeviceType.GENERIC_BLE_TRACKER,
            description = "Generic Bluetooth Low Energy tracker detected. Could be a legitimate item tracker or potentially used for unwanted surveillance.",
            category = "Personal Tracker",
            surveillanceType = "Location Tracking",
            typicalOperator = "Unknown",
            legalFramework = "Illegal to track without consent",
            dataCollected = listOf(
                "Real-time location via network",
                "Location history and movement patterns",
                "Timestamps of all location updates"
            ),
            privacyImpact = PrivacyImpact.MEDIUM,
            recommendations = listOf(
                Recommendation(1, "Check your belongings for hidden trackers", RecommendationUrgency.HIGH),
                Recommendation(2, "If tracker persists, contact local authorities", RecommendationUrgency.MEDIUM)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 50,
            threatModifiers = listOf(
                ThreatModifier("Detected multiple times", 20, "Possible stalking"),
                ThreatModifier("At multiple locations", 25, "Following pattern detected")
            )
        ),

        // ==================== Mesh Networks ====================
        DeviceType.AMAZON_SIDEWALK to DeviceTypeProfile(
            deviceType = DeviceType.AMAZON_SIDEWALK,
            description = "Amazon Sidewalk is a neighbourhood sensing mesh built from customers' Echo speakers and wired Ring cameras (BLE, 900 MHz FSK and LoRa, roughly half a mile). It relays and locates Sidewalk endpoints such as Tile trackers through other people's bridges, and is enabled by default (opt-out).",
            category = "Mesh Network",
            surveillanceType = "Network Tracking",
            typicalOperator = "Amazon (opt-out required)",
            legalFramework = "Opt-out required; enabled by default on Amazon devices",
            dataCollected = listOf(
                "Device presence and proximity",
                "Location tracking of Sidewalk devices",
                "Network traffic metadata",
                "Tile tracker locations"
            ),
            privacyImpact = PrivacyImpact.MEDIUM,
            recommendations = listOf(
                Recommendation(1, "Be aware of mesh network tracking capability", RecommendationUrgency.MEDIUM),
                Recommendation(2, "Disable Sidewalk on your Amazon devices if concerned", RecommendationUrgency.LOW)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 40,
            threatModifiers = listOf(
                ThreatModifier("Multiple Sidewalk devices nearby", 10, "Dense tracking mesh")
            )
        )
    )
}
