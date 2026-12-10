package com.flockyou.detection.profile

import com.flockyou.data.model.DeviceType

/**
 * Profiles for hacking / penetration-testing tools.
 *
 * Kept in a separate file from [DeviceTypeProfileRegistry] to respect the file size limit.
 * These device types previously had no profile and fell back to the generic
 * "Uncategorized / limited information" default - including for an active BLE spam attack.
 */
internal fun hackingToolProfiles(): Map<DeviceType, DeviceTypeProfile> {
    fun tool(
        deviceType: DeviceType,
        description: String,
        surveillanceType: String,
        dataCollected: List<String>,
        privacyImpact: PrivacyImpact,
        recommendations: List<Recommendation>,
        aiPromptTemplate: String,
        threatScoreBase: Int,
        simpleDescription: String,
        simplePrivacyImpact: String,
        threatModifiers: List<ThreatModifier> = listOf(
            ThreatModifier("Strong signal strength", 10, "Device is very close to you"),
            ThreatModifier("Security conference or makerspace nearby", -25, "Likely hobbyist or authorized testing")
        )
    ) = deviceType to DeviceTypeProfile(
        deviceType = deviceType,
        description = description,
        category = "Hacking Tool",
        surveillanceType = surveillanceType,
        typicalOperator = "Security researchers, hobbyists, malicious actors",
        legalFramework = "Legal to own; illegal to use against devices or networks without authorization",
        dataCollected = dataCollected,
        privacyImpact = privacyImpact,
        recommendations = recommendations,
        aiPromptTemplate = aiPromptTemplate,
        threatScoreBase = threatScoreBase,
        threatModifiers = threatModifiers,
        simpleDescription = simpleDescription,
        simplePrivacyImpact = simplePrivacyImpact
    )

    return mapOf(
        tool(
            deviceType = DeviceType.FLIPPER_ZERO,
            description = "Flipper Zero is a portable multi-tool for sub-GHz radio, RFID/NFC, infrared, BLE and USB HID. Mostly carried by hobbyists and security researchers, but it can clone access cards, replay remote-control signals and inject keystrokes.",
            surveillanceType = "Wireless/Access Attack Tool",
            dataCollected = listOf(
                "RFID/NFC card data read at close range",
                "Sub-GHz remote signals (garage doors, gates, some car fobs)",
                "Infrared remote codes",
                "Nearby BLE device information"
            ),
            privacyImpact = PrivacyImpact.MEDIUM,
            recommendations = listOf(
                Recommendation(1, "Keep access cards and key fobs in an RFID-blocking sleeve", RecommendationUrgency.MEDIUM),
                Recommendation(2, "Be aware of anyone holding a device close to your badge, wallet or keys", RecommendationUrgency.MEDIUM),
                Recommendation(3, "Note whether the device stays near you across locations", RecommendationUrgency.LOW)
            ),
            aiPromptTemplate = "Analyze this Flipper Zero detection. Consider: hobbyist presence vs targeted use, signal strength and proximity, whether it persists across locations, and nearby assets at risk (access cards, key fobs, garage/gate remotes).",
            threatScoreBase = 55,
            simpleDescription = "A pocket hacking gadget that can copy access cards and remote-control signals",
            simplePrivacyImpact = "Someone close by could copy your access badge or a remote signal"
        ),
        tool(
            deviceType = DeviceType.FLIPPER_ZERO_SPAM,
            description = "Active Bluetooth spam attack consistent with a Flipper Zero or similar tool. The attacker floods the air with forged pairing advertisements, causing constant popups on nearby phones and, on some OS versions, crashes or an unusable device.",
            surveillanceType = "Active Bluetooth Attack",
            dataCollected = listOf(
                "No data is taken by the spam itself",
                "Accepting a forged pairing prompt could pair you with an attacker device"
            ),
            privacyImpact = PrivacyImpact.MEDIUM,
            recommendations = listOf(
                Recommendation(1, "Do NOT accept any pairing or setup popups", RecommendationUrgency.IMMEDIATE),
                Recommendation(2, "Turn Bluetooth off until you have left the area", RecommendationUrgency.HIGH),
                Recommendation(3, "Move away - the attacker is within Bluetooth range (typically under 30 m)", RecommendationUrgency.HIGH),
                Recommendation(4, "Keep your phone's OS updated; older versions can crash under this attack", RecommendationUrgency.MEDIUM)
            ),
            aiPromptTemplate = "Analyze this BLE spam attack. Consider: attack type (iOS popup, Android Fast Pair, device impersonation), event rate and number of source addresses, whether it is a nuisance prank or a distraction for another attack, and immediate protective steps.",
            threatScoreBase = 80,
            simpleDescription = "Someone nearby is flooding phones with fake Bluetooth pairing popups",
            simplePrivacyImpact = "Annoying and disruptive; do not accept any pairing request",
            threatModifiers = listOf(
                ThreatModifier("Very high event rate", 10, "Sustained deliberate attack"),
                ThreatModifier("Other attack indicators at the same time", 15, "May be a distraction for another attack")
            )
        ),
        tool(
            deviceType = DeviceType.HACKRF_SDR,
            description = "Software-defined radio (HackRF, PortaPack or similar). SDRs can receive and transmit across a very wide frequency range and are used for radio research, but also for signal capture, replay and jamming.",
            surveillanceType = "Radio Interception/Transmission",
            dataCollected = listOf(
                "Unencrypted radio traffic (pagers, older cordless devices, some IoT)",
                "Remote-control and key-fob signals for replay",
                "Radio metadata such as device presence and activity"
            ),
            privacyImpact = PrivacyImpact.HIGH,
            recommendations = listOf(
                Recommendation(1, "Be cautious using wireless key fobs and remotes nearby", RecommendationUrgency.MEDIUM),
                Recommendation(2, "Watch for other anomalies (cellular, GNSS, WiFi) at the same time", RecommendationUrgency.MEDIUM),
                Recommendation(3, "Note whether the device stays near you across locations", RecommendationUrgency.LOW)
            ),
            aiPromptTemplate = "Analyze this SDR device detection. Consider: research/hobby use vs interception or replay, correlation with cellular or GNSS anomalies (possible IMSI catcher or spoofer component), proximity and persistence.",
            threatScoreBase = 60,
            simpleDescription = "A radio that can listen to and transmit on almost any frequency",
            simplePrivacyImpact = "Could capture or replay wireless signals from your remotes and devices"
        ),
        tool(
            deviceType = DeviceType.PROXMARK,
            description = "Proxmark or ChameleonMini RFID/NFC research tool. It can read, emulate and clone many access cards, transit cards and key fobs at close range.",
            surveillanceType = "RFID/NFC Cloning",
            dataCollected = listOf(
                "Access badge identifiers and, for weak card types, full card contents",
                "NFC card data read within a few centimetres"
            ),
            privacyImpact = PrivacyImpact.HIGH,
            recommendations = listOf(
                Recommendation(1, "Keep access badges in an RFID-blocking sleeve", RecommendationUrgency.HIGH),
                Recommendation(2, "Be wary of anyone brushing close to your badge, wallet or bag", RecommendationUrgency.MEDIUM),
                Recommendation(3, "Report to building security if seen near controlled entrances", RecommendationUrgency.MEDIUM)
            ),
            aiPromptTemplate = "Analyze this RFID/NFC tool detection. Consider: proximity needed for card cloning, nearby access-controlled facilities, hobbyist vs targeted use, and badge-protection steps.",
            threatScoreBase = 65,
            simpleDescription = "A tool that can copy access cards and key fobs",
            simplePrivacyImpact = "Your building badge or key fob could be cloned if it gets very close"
        ),
        tool(
            deviceType = DeviceType.USB_RUBBER_DUCKY,
            description = "USB Rubber Ducky keystroke-injection device. It looks like a flash drive but types pre-programmed commands into any computer it is plugged into within seconds.",
            surveillanceType = "Keystroke Injection",
            dataCollected = listOf(
                "Anything reachable from the computer it is plugged into (files, saved passwords)",
                "Can install malware or a remote-access backdoor"
            ),
            privacyImpact = PrivacyImpact.HIGH,
            recommendations = listOf(
                Recommendation(1, "Never plug in unknown USB devices", RecommendationUrgency.HIGH),
                Recommendation(2, "Lock your computer when you step away", RecommendationUrgency.HIGH),
                Recommendation(3, "Check your computers for unfamiliar USB devices", RecommendationUrgency.MEDIUM)
            ),
            aiPromptTemplate = "Analyze this USB keystroke-injection device detection. Consider: physical access required, unattended computers nearby, and whether this looks like authorized testing.",
            threatScoreBase = 65,
            simpleDescription = "A fake flash drive that types hacking commands into a computer",
            simplePrivacyImpact = "A computer it is plugged into can be taken over in seconds"
        ),
        tool(
            deviceType = DeviceType.LAN_TURTLE,
            description = "Hak5 LAN Turtle, a covert network implant disguised as a USB Ethernet adapter. It provides remote access and man-in-the-middle capability on the network it is attached to.",
            surveillanceType = "Network Implant",
            dataCollected = listOf(
                "Network traffic passing through the implant",
                "Credentials captured from the connected computer or network",
                "Persistent remote access to the internal network"
            ),
            privacyImpact = PrivacyImpact.CRITICAL,
            recommendations = listOf(
                Recommendation(1, "Do not use wired networks or computers in this area for sensitive work", RecommendationUrgency.HIGH),
                Recommendation(2, "Inspect computers and network ports for unfamiliar adapters", RecommendationUrgency.HIGH),
                Recommendation(3, "Report to IT/security staff if on business premises", RecommendationUrgency.HIGH)
            ),
            aiPromptTemplate = "Analyze this network implant detection. Consider: likelihood of an active intrusion vs authorized penetration test, what networks are nearby, and traffic interception risk.",
            threatScoreBase = 75,
            simpleDescription = "A hidden gadget that gives a hacker access to a wired network",
            simplePrivacyImpact = "Traffic and logins on the attached network could be intercepted"
        ),
        tool(
            deviceType = DeviceType.BASH_BUNNY,
            description = "Hak5 Bash Bunny, a USB attack platform that emulates keyboards, storage and network adapters to exfiltrate data or install backdoors on a computer within seconds.",
            surveillanceType = "USB Attack Platform",
            dataCollected = listOf(
                "Files and saved credentials from the target computer",
                "Network traffic when emulating a network adapter"
            ),
            privacyImpact = PrivacyImpact.HIGH,
            recommendations = listOf(
                Recommendation(1, "Never plug in unknown USB devices", RecommendationUrgency.HIGH),
                Recommendation(2, "Lock your computer when you step away", RecommendationUrgency.HIGH),
                Recommendation(3, "Check your computers for unfamiliar USB devices", RecommendationUrgency.MEDIUM)
            ),
            aiPromptTemplate = "Analyze this USB attack platform detection. Consider: physical access required, unattended computers nearby, data exfiltration risk, and whether this looks like authorized testing.",
            threatScoreBase = 70,
            simpleDescription = "A USB hacking device that can steal data from a computer in seconds",
            simplePrivacyImpact = "A computer it is plugged into can have its data copied"
        ),
        tool(
            deviceType = DeviceType.KEYCROC,
            description = "Hak5 Key Croc, a keylogger placed between a keyboard and computer. It records everything typed, can send it out over WiFi and can inject keystrokes when trigger words are typed.",
            surveillanceType = "Keylogging",
            dataCollected = listOf(
                "Every keystroke typed, including passwords",
                "Can exfiltrate captured keystrokes over WiFi"
            ),
            privacyImpact = PrivacyImpact.CRITICAL,
            recommendations = listOf(
                Recommendation(1, "Do not type passwords on shared or public computers here", RecommendationUrgency.IMMEDIATE),
                Recommendation(2, "Check the cable between keyboard and computer for an inline device", RecommendationUrgency.HIGH),
                Recommendation(3, "Change passwords typed on any computer you suspect", RecommendationUrgency.HIGH)
            ),
            aiPromptTemplate = "Analyze this hardware keylogger detection. Consider: which computers are nearby, credential theft risk, and whether this looks like authorized testing.",
            threatScoreBase = 80,
            simpleDescription = "A hidden device that records everything typed on a keyboard",
            simplePrivacyImpact = "Passwords and messages typed on the affected computer are captured"
        ),
        tool(
            deviceType = DeviceType.SHARK_JACK,
            description = "Hak5 Shark Jack, a pocket-sized network attack tool that plugs into an Ethernet port to scan the network and run automated attack payloads.",
            surveillanceType = "Network Reconnaissance",
            dataCollected = listOf(
                "Layout of the wired network and the devices on it",
                "Open services and potential vulnerabilities"
            ),
            privacyImpact = PrivacyImpact.MEDIUM,
            recommendations = listOf(
                Recommendation(1, "Report to IT/security staff if on business premises", RecommendationUrgency.MEDIUM),
                Recommendation(2, "Inspect exposed network ports for unfamiliar devices", RecommendationUrgency.MEDIUM),
                Recommendation(3, "Avoid sensitive activity on this network", RecommendationUrgency.MEDIUM)
            ),
            aiPromptTemplate = "Analyze this network attack tool detection. Consider: likelihood of active reconnaissance vs authorized testing, nearby exposed network ports, and follow-on attack risk.",
            threatScoreBase = 65,
            simpleDescription = "A small device that scans and attacks a wired network",
            simplePrivacyImpact = "Devices on the attached network may be probed for weaknesses"
        ),
        tool(
            deviceType = DeviceType.SCREEN_CRAB,
            description = "Hak5 Screen Crab, a covert HDMI implant placed between a computer and its display. It captures screenshots or video of everything shown on screen and can send it out over WiFi.",
            surveillanceType = "Screen Capture",
            dataCollected = listOf(
                "Screenshots or video of everything displayed on the monitor",
                "Can exfiltrate captures over WiFi"
            ),
            privacyImpact = PrivacyImpact.CRITICAL,
            recommendations = listOf(
                Recommendation(1, "Do not view sensitive information on displays in this area", RecommendationUrgency.IMMEDIATE),
                Recommendation(2, "Check the HDMI cable between computer and display for an inline device", RecommendationUrgency.HIGH),
                Recommendation(3, "Report to IT/security staff if on business premises", RecommendationUrgency.HIGH)
            ),
            aiPromptTemplate = "Analyze this HDMI screen-capture implant detection. Consider: which displays are nearby (conference rooms, kiosks, workstations), what could be exposed, and whether this looks like authorized testing.",
            threatScoreBase = 80,
            simpleDescription = "A hidden device that records what is shown on a screen",
            simplePrivacyImpact = "Anything displayed on the affected monitor can be seen by someone else"
        ),
        tool(
            deviceType = DeviceType.GENERIC_HACKING_TOOL,
            description = "A device matching the signature of a hacking or penetration-testing tool. These are common among security professionals and hobbyists but can be used for unauthorized access.",
            surveillanceType = "Hacking Tool",
            dataCollected = listOf(
                "Depends on the tool: network traffic, credentials, wireless signals or card data"
            ),
            privacyImpact = PrivacyImpact.MEDIUM,
            recommendations = listOf(
                Recommendation(1, "Avoid joining unknown WiFi networks or accepting pairing requests", RecommendationUrgency.MEDIUM),
                Recommendation(2, "Do not plug in unknown USB devices", RecommendationUrgency.MEDIUM),
                Recommendation(3, "Monitor for repeated detections", RecommendationUrgency.LOW)
            ),
            aiPromptTemplate = "Analyze this hacking tool detection. Consider: which tool the signature suggests, hobbyist vs targeted use, proximity and persistence, and sensible precautions.",
            threatScoreBase = 55,
            simpleDescription = "A device used for hacking or security testing",
            simplePrivacyImpact = "Could be used to attack nearby devices or networks"
        )
    )
}
