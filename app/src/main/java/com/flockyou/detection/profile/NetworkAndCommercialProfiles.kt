package com.flockyou.detection.profile

import com.flockyou.data.model.DeviceType

/**
 * Profiles for network attack devices, drones, commercial surveillance, retail tracking, facial
 * recognition and law-enforcement-specific equipment.
 *
 * Kept in a separate file from [DeviceTypeProfileRegistry] to respect the file size limit.
 */

internal fun networkAndCommercialProfiles(): Map<DeviceType, DeviceTypeProfile> {
    return mapOf(
        // ==================== Network Attack Devices ====================
        DeviceType.WIFI_PINEAPPLE to DeviceTypeProfile(
            deviceType = DeviceType.WIFI_PINEAPPLE,
            description = "WiFi Pineapple is a penetration testing device capable of man-in-the-middle attacks, credential capture, and network manipulation. Detection suggests active security testing or potential attack.",
            category = "Network Attack Tool",
            surveillanceType = "Network Interception",
            typicalOperator = "Security researchers, malicious actors",
            legalFramework = "Illegal to use without authorization",
            dataCollected = listOf(
                "Network credentials (if captured)",
                "Unencrypted network traffic",
                "Website visits and DNS queries",
                "Device identifiers (MAC addresses)",
                "Potentially sensitive data in transit"
            ),
            privacyImpact = PrivacyImpact.CRITICAL,
            recommendations = listOf(
                Recommendation(1, "Do NOT connect to unknown WiFi networks", RecommendationUrgency.IMMEDIATE),
                Recommendation(2, "Use cellular data instead of WiFi in this area", RecommendationUrgency.IMMEDIATE),
                Recommendation(3, "Verify network names before connecting", RecommendationUrgency.HIGH),
                Recommendation(4, "Use VPN if you must connect to WiFi", RecommendationUrgency.HIGH)
            ),
            aiPromptTemplate = "Analyze this WiFi Pineapple detection. Consider: active attack vs security testing, nearby sensitive locations, credential capture risk, and network traffic interception capabilities.",
            threatScoreBase = 85,
            threatModifiers = listOf(
                ThreatModifier("Near financial institution", 15, "High-value target area"),
                ThreatModifier("Security conference nearby", -30, "Likely authorized testing")
            ),
            simpleDescription = "A hacking device that can steal your WiFi passwords and data",
            simplePrivacyImpact = "Your internet traffic and passwords could be captured"
        ),

        DeviceType.ROGUE_AP to DeviceTypeProfile(
            deviceType = DeviceType.ROGUE_AP,
            description = "Unauthorized or suspicious access point detected. May be attempting evil twin attacks or network interception. Do not connect to unknown networks.",
            category = "Rogue Network",
            surveillanceType = "Network Interception",
            typicalOperator = "Malicious actors, security testers",
            legalFramework = "Illegal without authorization",
            dataCollected = listOf(
                "Network credentials (if captured)",
                "Unencrypted network traffic",
                "Website visits and DNS queries",
                "Device identifiers (MAC addresses)",
                "Potentially sensitive data in transit"
            ),
            privacyImpact = PrivacyImpact.HIGH,
            recommendations = listOf(
                Recommendation(1, "Do NOT connect to unknown WiFi networks", RecommendationUrgency.IMMEDIATE),
                Recommendation(2, "Use cellular data instead of WiFi", RecommendationUrgency.HIGH),
                Recommendation(3, "Verify network names before connecting", RecommendationUrgency.HIGH)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 75,
            threatModifiers = listOf(
                ThreatModifier("Mimics known network", 15, "Evil twin attack likely")
            )
        ),

        DeviceType.MAN_IN_MIDDLE to DeviceTypeProfile(
            deviceType = DeviceType.MAN_IN_MIDDLE,
            description = "Potential man-in-the-middle attack device detected. May be intercepting network traffic. Use VPN and verify HTTPS connections.",
            category = "Network Attack",
            surveillanceType = "Traffic Interception",
            typicalOperator = "Malicious actors, security testers",
            legalFramework = "Illegal without authorization",
            dataCollected = listOf(
                "Network credentials (if captured)",
                "Unencrypted network traffic",
                "Website visits and DNS queries",
                "Device identifiers (MAC addresses)",
                "Potentially sensitive data in transit"
            ),
            privacyImpact = PrivacyImpact.CRITICAL,
            recommendations = listOf(
                Recommendation(1, "Disconnect from current network immediately", RecommendationUrgency.IMMEDIATE),
                Recommendation(2, "Use cellular data or trusted network", RecommendationUrgency.IMMEDIATE),
                Recommendation(3, "Verify HTTPS on all sensitive sites", RecommendationUrgency.HIGH),
                Recommendation(4, "Use VPN for all connections", RecommendationUrgency.HIGH)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 90,
            threatModifiers = listOf(
                ThreatModifier("Active SSL stripping detected", 10, "Encryption bypass attack")
            )
        ),

        DeviceType.PACKET_SNIFFER to DeviceTypeProfile(
            deviceType = DeviceType.PACKET_SNIFFER,
            description = "Network packet capture device detected. May be monitoring network traffic for reconnaissance or data exfiltration.",
            category = "Network Monitoring",
            surveillanceType = "Traffic Analysis",
            typicalOperator = "Security researchers, IT administrators, malicious actors",
            legalFramework = "Legal for authorized network monitoring only",
            dataCollected = listOf(
                "All network packet data",
                "Unencrypted communications",
                "Device identifiers",
                "Traffic patterns"
            ),
            privacyImpact = PrivacyImpact.HIGH,
            recommendations = listOf(
                Recommendation(1, "Use encrypted connections (HTTPS, VPN)", RecommendationUrgency.HIGH),
                Recommendation(2, "Avoid transmitting sensitive data on this network", RecommendationUrgency.HIGH)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 70,
            threatModifiers = listOf(
                ThreatModifier("Corporate network", -20, "Likely authorized monitoring")
            )
        ),

        // ==================== Drones ====================
        DeviceType.DRONE to DeviceTypeProfile(
            deviceType = DeviceType.DRONE,
            description = "Aerial drone/UAV detected via its WiFi signal, Bluetooth name or Remote ID. Could be recreational, commercial, or surveillance-related. Drones can carry cameras, thermal sensors, and other surveillance equipment.",
            category = "Aerial Surveillance",
            surveillanceType = "Aerial Monitoring",
            typicalOperator = "Hobbyists, commercial operators, law enforcement",
            legalFramework = "FAA regulations; privacy laws vary by state",
            dataCollected = listOf(
                "Aerial video and photography",
                "Thermal/infrared imagery (equipped)",
                "Real-time streaming capability",
                "GPS coordinates of targets",
                "License plate capture (equipped)"
            ),
            privacyImpact = PrivacyImpact.MEDIUM,
            recommendations = listOf(
                Recommendation(1, "Be aware of potential aerial surveillance", RecommendationUrgency.MEDIUM),
                Recommendation(2, "Note the drone's behavior pattern", RecommendationUrgency.LOW),
                Recommendation(3, "Report suspicious drone activity to authorities if needed", RecommendationUrgency.LOW)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 50,
            threatModifiers = listOf(
                ThreatModifier("Hovering over property", 20, "Possible targeted surveillance"),
                ThreatModifier("Near private residence", 15, "Privacy concern"),
                ThreatModifier("Public event area", -10, "Likely authorized coverage")
            ),
            simpleDescription = "A flying drone that may have cameras",
            simplePrivacyImpact = "You may be photographed or recorded from above"
        ),

        // ==================== Surveillance aircraft (ADS-B) ====================
        DeviceType.SURVEILLANCE_AIRCRAFT to DeviceTypeProfile(
            deviceType = DeviceType.SURVEILLANCE_AIRCRAFT,
            description = "Aircraft heard by the USB ADS-B receiver that is on a watch list the user imported, or that flew repeated circles centred near the user's position (judged against the phone's own fix). ADS-B is unauthenticated: the address and positions are claims, so this is an indication, not proof.",
            category = "Aerial Surveillance",
            surveillanceType = "Aerial Monitoring",
            typicalOperator = "Police and government aviation units, contractors; also survey, training, news and medical flights",
            legalFramework = "Aviation rules; aerial surveillance law varies by country and state",
            dataCollected = listOf(
                "Aerial video and photography",
                "Thermal/infrared imagery (equipped)",
                "Movements of people and vehicles over a wide area"
            ),
            privacyImpact = PrivacyImpact.MEDIUM,
            recommendations = listOf(
                Recommendation(1, "Note the time and place; watch whether the same aircraft keeps coming back", RecommendationUrgency.MEDIUM),
                Recommendation(2, "Check on the map whether it is still circling", RecommendationUrgency.LOW),
                Recommendation(3, "Treat one sighting as an indication only: ADS-B can be faked", RecommendationUrgency.LOW)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 55,
            threatModifiers = listOf(
                ThreatModifier("On a list marked surveillance", 20, "The publisher of the list says it is a surveillance aircraft"),
                ThreatModifier("Circling over the user", 10, "Orbit centred near the phone's position"),
                ThreatModifier("Emergency code", -30, "An aircraft in an emergency is not watching anyone")
            ),
            simpleDescription = "An aircraft on your watch list, or one circling over you",
            simplePrivacyImpact = "You may be watched from the air"
        ),

        // ==================== Commercial Surveillance ====================
        DeviceType.CCTV_CAMERA to DeviceTypeProfile(
            deviceType = DeviceType.CCTV_CAMERA,
            description = "Closed-circuit television camera. May be part of business or municipal surveillance system. Footage typically retained for days to months.",
            category = "Video Surveillance",
            surveillanceType = "Video Recording",
            typicalOperator = "Businesses, municipalities",
            legalFramework = "Generally legal in public spaces; varies for audio",
            dataCollected = listOf(
                "Video footage",
                "Timestamps",
                "Potentially audio (some models)"
            ),
            privacyImpact = PrivacyImpact.LOW,
            recommendations = listOf(
                Recommendation(1, "Be aware you are being recorded in this area", RecommendationUrgency.INFORMATIONAL)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 30,
            threatModifiers = listOf(
                ThreatModifier("High density cluster", 10, "Intensive coverage area")
            )
        ),

        DeviceType.PTZ_CAMERA to DeviceTypeProfile(
            deviceType = DeviceType.PTZ_CAMERA,
            description = "Pan-tilt-zoom camera with remote control capabilities. Can actively track subjects and provide detailed surveillance coverage.",
            category = "Video Surveillance",
            surveillanceType = "Active Video Tracking",
            typicalOperator = "Security operations, law enforcement",
            legalFramework = "Legal in public spaces",
            dataCollected = listOf(
                "Video footage with zoom capability",
                "Subject tracking data",
                "Timestamps"
            ),
            privacyImpact = PrivacyImpact.MEDIUM,
            recommendations = listOf(
                Recommendation(1, "Be aware of active tracking capability", RecommendationUrgency.MEDIUM),
                Recommendation(2, "Camera can zoom in on individuals", RecommendationUrgency.INFORMATIONAL)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 45,
            threatModifiers = listOf(
                ThreatModifier("Actively tracking", 20, "Targeted surveillance")
            )
        ),

        DeviceType.THERMAL_CAMERA to DeviceTypeProfile(
            deviceType = DeviceType.THERMAL_CAMERA,
            description = "Thermal camera. It shows surface heat, so it finds people in darkness and behind thin cover such as leaves; it does not see through walls or glass. Most handheld ones are hunting or building inspection tools.",
            category = "Thermal Surveillance",
            surveillanceType = "Thermal Imaging",
            typicalOperator = "Law enforcement, security, military",
            legalFramework = "Kyllo v. US restricts warrantless thermal imaging of homes",
            dataCollected = listOf(
                "Heat signature images",
                "People and animals in darkness",
                "Movement patterns in darkness"
            ),
            privacyImpact = PrivacyImpact.HIGH,
            recommendations = listOf(
                Recommendation(1, "Darkness does not hide you from a thermal camera; walls and glass do", RecommendationUrgency.HIGH),
                Recommendation(2, "Thermal imaging of homes requires warrant (Kyllo)", RecommendationUrgency.INFORMATIONAL)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 70,
            threatModifiers = listOf(
                ThreatModifier("Aimed at residence", 20, "Potential 4th Amendment issue")
            )
        ),

        DeviceType.NIGHT_VISION to DeviceTypeProfile(
            deviceType = DeviceType.NIGHT_VISION,
            description = "Night vision device capable of surveillance in low-light conditions. May be handheld or camera-mounted.",
            category = "Night Surveillance",
            surveillanceType = "Low-Light Monitoring",
            typicalOperator = "Security, law enforcement, military",
            legalFramework = "Legal for purchase; use restrictions vary",
            dataCollected = listOf(
                "Low-light video/images",
                "Surveillance in darkness"
            ),
            privacyImpact = PrivacyImpact.MEDIUM,
            recommendations = listOf(
                Recommendation(1, "Be aware surveillance is possible even in darkness", RecommendationUrgency.MEDIUM)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 55,
            threatModifiers = emptyList()
        ),

        DeviceType.HIDDEN_CAMERA to DeviceTypeProfile(
            deviceType = DeviceType.HIDDEN_CAMERA,
            description = "Covert camera detected. May be hidden in everyday objects. Check for recording devices in private spaces.",
            category = "Covert Surveillance",
            surveillanceType = "Hidden Video Recording",
            typicalOperator = "Unknown - potentially illegal installation",
            legalFramework = "Generally illegal in private spaces without consent",
            dataCollected = listOf(
                "Covert video recording",
                "Potentially audio",
                "Private activities"
            ),
            privacyImpact = PrivacyImpact.CRITICAL,
            recommendations = listOf(
                Recommendation(1, "Search the area for hidden cameras", RecommendationUrgency.IMMEDIATE),
                Recommendation(2, "Check common hiding spots (smoke detectors, clocks, outlets)", RecommendationUrgency.IMMEDIATE),
                Recommendation(3, "Contact authorities if found in rental/hotel", RecommendationUrgency.HIGH),
                Recommendation(4, "Use RF detector to locate hidden devices", RecommendationUrgency.HIGH)
            ),
            aiPromptTemplate = "Analyze this hidden camera detection. Consider: location context (hotel, rental, workplace), legality of placement, search recommendations, and reporting options.",
            threatScoreBase = 90,
            threatModifiers = listOf(
                ThreatModifier("Private space (bedroom/bathroom)", 10, "Serious privacy violation"),
                ThreatModifier("Rental/hotel room", 10, "Common illegal placement")
            ),
            simpleDescription = "A hidden camera recording without your knowledge",
            simplePrivacyImpact = "Your private activities may be recorded secretly"
        ),

        // ==================== Retail & Commercial Tracking ====================
        DeviceType.BLUETOOTH_BEACON to DeviceTypeProfile(
            deviceType = DeviceType.BLUETOOTH_BEACON,
            description = "Bluetooth beacon for indoor positioning and tracking. Used in retail stores to track customer movements and send targeted advertisements.",
            category = "Retail Tracking",
            surveillanceType = "Indoor Location Tracking",
            typicalOperator = "Retailers, venues, advertisers",
            legalFramework = "Generally legal with privacy policy disclosure",
            dataCollected = listOf(
                "Device presence and proximity",
                "Dwell time at locations",
                "Movement patterns within space",
                "Return visit frequency",
                "Device identifiers"
            ),
            privacyImpact = PrivacyImpact.LOW,
            recommendations = listOf(
                Recommendation(1, "Disable Bluetooth when not needed to avoid tracking", RecommendationUrgency.LOW),
                Recommendation(2, "Be aware of indoor tracking in retail spaces", RecommendationUrgency.INFORMATIONAL)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 25,
            threatModifiers = emptyList()
        ),

        DeviceType.RETAIL_TRACKER to DeviceTypeProfile(
            deviceType = DeviceType.RETAIL_TRACKER,
            description = "Retail tracking device for customer analytics. Monitors shopping patterns, dwell time, and movement through stores.",
            category = "Retail Analytics",
            surveillanceType = "Customer Tracking",
            typicalOperator = "Retailers",
            legalFramework = "Legal with disclosure",
            dataCollected = listOf(
                "Device presence and proximity",
                "Dwell time at locations",
                "Movement patterns within space",
                "Return visit frequency",
                "Device identifiers"
            ),
            privacyImpact = PrivacyImpact.LOW,
            recommendations = listOf(
                Recommendation(1, "Disable WiFi/Bluetooth when not needed", RecommendationUrgency.LOW)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 25,
            threatModifiers = emptyList()
        ),

        DeviceType.CROWD_ANALYTICS to DeviceTypeProfile(
            deviceType = DeviceType.CROWD_ANALYTICS,
            description = "Crowd analytics sensor for counting and tracking people. May use WiFi probe requests, cameras, or other sensors to monitor crowds.",
            category = "People Counting",
            surveillanceType = "Crowd Monitoring",
            typicalOperator = "Venues, retailers, municipalities",
            legalFramework = "Generally legal for aggregate data",
            dataCollected = listOf(
                "People counts",
                "Movement flow patterns",
                "Density mapping",
                "Device identifiers (WiFi-based)"
            ),
            privacyImpact = PrivacyImpact.LOW,
            recommendations = listOf(
                Recommendation(1, "Disable WiFi to reduce tracking via probe requests", RecommendationUrgency.LOW)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 20,
            threatModifiers = emptyList()
        ),

        // ==================== Facial Recognition ====================
        DeviceType.FACIAL_RECOGNITION to DeviceTypeProfile(
            deviceType = DeviceType.FACIAL_RECOGNITION,
            description = "Equipment of a maker of face recognition terminals, usually at a door. Such terminals compare a face with the people enrolled there; some models only read cards or fingerprints. The radio signal does not say which, or who runs it.",
            category = "Biometric Surveillance",
            surveillanceType = "Facial Recognition",
            typicalOperator = "Law enforcement, businesses, venues",
            legalFramework = "Banned in some cities; BIPA in Illinois",
            dataCollected = listOf(
                "Facial biometric data",
                "Identity matches against databases",
                "Timestamps and locations of sightings",
                "Associated profile information",
                "Movement patterns across cameras"
            ),
            privacyImpact = PrivacyImpact.CRITICAL,
            recommendations = listOf(
                Recommendation(1, "Be aware your face may be scanned and identified", RecommendationUrgency.HIGH),
                Recommendation(2, "Consider wearing face covering if legal and appropriate", RecommendationUrgency.MEDIUM),
                Recommendation(3, "Check if facial recognition is banned in your area", RecommendationUrgency.INFORMATIONAL)
            ),
            aiPromptTemplate = "Analyze this facial recognition detection. Consider: database connections, legal status in this jurisdiction, biometric data retention, and identification accuracy concerns.",
            threatScoreBase = 80,
            threatModifiers = listOf(
                ThreatModifier("Connected to law enforcement DB", 15, "Identity matching active"),
                ThreatModifier("Banned jurisdiction", -30, "May be illegal installation")
            ),
            simpleDescription = "A camera that can identify who you are by your face",
            simplePrivacyImpact = "Your identity can be tracked across locations"
        ),

        DeviceType.CLEARVIEW_AI to DeviceTypeProfile(
            deviceType = DeviceType.CLEARVIEW_AI,
            description = "Clearview AI facial recognition system. Uses scraped social media photos to identify individuals. Highly controversial with 30+ billion face database.",
            category = "Biometric Surveillance",
            surveillanceType = "Facial Recognition",
            typicalOperator = "Law enforcement",
            legalFramework = "Banned in several countries; multiple lawsuits pending",
            dataCollected = listOf(
                "Facial biometric data",
                "Identity matches against databases",
                "Timestamps and locations of sightings",
                "Associated profile information",
                "Movement patterns across cameras",
                "Social media profile links"
            ),
            privacyImpact = PrivacyImpact.CRITICAL,
            recommendations = listOf(
                Recommendation(1, "Your social media photos may be in their database", RecommendationUrgency.HIGH),
                Recommendation(2, "Consider adjusting social media privacy settings", RecommendationUrgency.MEDIUM),
                Recommendation(3, "Research Clearview AI opt-out options", RecommendationUrgency.MEDIUM)
            ),
            aiPromptTemplate = "Analyze this Clearview AI detection. Consider: 30+ billion face database, social media scraping controversy, legal challenges, and user opt-out options.",
            threatScoreBase = 90,
            threatModifiers = listOf(
                ThreatModifier("Active law enforcement use", 10, "Active identification")
            ),
            simpleDescription = "Advanced facial recognition using billions of social media photos",
            simplePrivacyImpact = "You can be identified from social media photos you posted"
        ),

        // ==================== Law Enforcement Specific ====================
        DeviceType.BODY_CAMERA to DeviceTypeProfile(
            deviceType = DeviceType.BODY_CAMERA,
            description = "Police body-worn camera detected. Records video and audio of interactions. Footage may be subject to FOIA requests.",
            category = "Body Camera",
            surveillanceType = "Video/Audio Recording",
            typicalOperator = "Law enforcement",
            legalFramework = "Subject to department policy and FOIA",
            dataCollected = listOf(
                "Video of interactions",
                "Audio recordings",
                "Timestamps and location",
                "Officer identification"
            ),
            privacyImpact = PrivacyImpact.MEDIUM,
            recommendations = listOf(
                Recommendation(1, "Be aware your interaction is being recorded", RecommendationUrgency.MEDIUM),
                Recommendation(2, "You may be able to request footage via FOIA", RecommendationUrgency.INFORMATIONAL)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 35,
            threatModifiers = listOf(
                ThreatModifier("During traffic stop", 10, "Direct interaction recorded")
            )
        ),

        DeviceType.POLICE_RADIO to DeviceTypeProfile(
            deviceType = DeviceType.POLICE_RADIO,
            description = "Police radio system detected. Indicates law enforcement presence in the area.",
            category = "Communications",
            surveillanceType = "Radio Communications",
            typicalOperator = "Law enforcement",
            legalFramework = "Standard law enforcement equipment",
            dataCollected = listOf(
                "Indicates law enforcement presence",
                "Radio communications (encrypted)"
            ),
            privacyImpact = PrivacyImpact.LOW,
            recommendations = listOf(
                Recommendation(1, "Law enforcement is operating in this area", RecommendationUrgency.INFORMATIONAL)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 25,
            threatModifiers = emptyList()
        ),

        DeviceType.POLICE_VEHICLE to DeviceTypeProfile(
            deviceType = DeviceType.POLICE_VEHICLE,
            description = "Police or emergency vehicle wireless system detected. May include ALPR, mobile data terminals, and radio equipment.",
            category = "Mobile Surveillance",
            surveillanceType = "Vehicle-based Monitoring",
            typicalOperator = "Law enforcement",
            legalFramework = "Standard law enforcement equipment",
            dataCollected = listOf(
                "ALPR data (if equipped)",
                "Radio communications",
                "Mobile data terminal activity"
            ),
            privacyImpact = PrivacyImpact.MEDIUM,
            recommendations = listOf(
                Recommendation(1, "Law enforcement vehicle nearby", RecommendationUrgency.INFORMATIONAL),
                Recommendation(2, "May have ALPR scanning capability", RecommendationUrgency.LOW)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 40,
            threatModifiers = listOf(
                ThreatModifier("ALPR equipped", 15, "Active vehicle scanning")
            )
        ),

        DeviceType.MOTOROLA_POLICE_TECH to DeviceTypeProfile(
            deviceType = DeviceType.MOTOROLA_POLICE_TECH,
            description = "Motorola Solutions equipment detected. The company supplies businesses and buildings as well as police: it may be a radio, a camera or door access equipment.",
            category = "Radio or Camera Equipment",
            surveillanceType = "Depends on the product",
            typicalOperator = "Businesses, building operators, police",
            legalFramework = "Commercially available equipment",
            dataCollected = listOf(
                "Varies by equipment type",
                "Communications data",
                "Video/audio (if camera)"
            ),
            privacyImpact = PrivacyImpact.MEDIUM,
            recommendations = listOf(
                Recommendation(1, "Motorola Solutions equipment in range; the maker alone does not say who uses it", RecommendationUrgency.INFORMATIONAL)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 35,
            threatModifiers = emptyList()
        ),

        DeviceType.AXON_POLICE_TECH to DeviceTypeProfile(
            deviceType = DeviceType.AXON_POLICE_TECH,
            description = "Axon (formerly Taser) law enforcement technology. May include body cameras, Tasers, or fleet management systems.",
            category = "Law Enforcement Tech",
            surveillanceType = "Police Technology",
            typicalOperator = "Law enforcement",
            legalFramework = "Standard law enforcement equipment",
            dataCollected = listOf(
                "Body camera footage",
                "Taser deployment data",
                "Fleet tracking"
            ),
            privacyImpact = PrivacyImpact.MEDIUM,
            recommendations = listOf(
                Recommendation(1, "Law enforcement technology in area", RecommendationUrgency.INFORMATIONAL)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 35,
            threatModifiers = emptyList()
        ),

        DeviceType.PALANTIR_DEVICE to DeviceTypeProfile(
            deviceType = DeviceType.PALANTIR_DEVICE,
            description = "Palantir data integration system. Powerful analytics platform used by law enforcement to aggregate and analyze data from multiple sources.",
            category = "Data Analytics",
            surveillanceType = "Data Aggregation",
            typicalOperator = "Law enforcement, intelligence agencies",
            legalFramework = "Subject to agency policies and oversight",
            dataCollected = listOf(
                "Aggregated data from multiple sources",
                "Pattern analysis",
                "Relationship mapping",
                "Predictive analytics"
            ),
            privacyImpact = PrivacyImpact.HIGH,
            recommendations = listOf(
                Recommendation(1, "Advanced data analytics may be in use", RecommendationUrgency.HIGH),
                Recommendation(2, "Multiple data sources may be correlated", RecommendationUrgency.INFORMATIONAL)
            ),
            aiPromptTemplate = null,
            threatScoreBase = 75,
            threatModifiers = emptyList()
        )
    )
}
