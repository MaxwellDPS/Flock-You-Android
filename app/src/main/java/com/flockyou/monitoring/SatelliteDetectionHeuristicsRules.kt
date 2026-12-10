package com.flockyou.monitoring

import com.flockyou.monitoring.SatelliteDetectionHeuristics.DetectionRules.SatelliteDetectionRule
import com.flockyou.monitoring.SatelliteDetectionHeuristics.UserConfirmationStep

// Constant tables of SatelliteDetectionHeuristics: user confirmation steps and detection rules.

internal val SATELLITE_CONFIRMATION_VISUAL_CHECKS = listOf(
    UserConfirmationStep(
        id = "CHECK_PHONE_ICON",
        instruction = "Check if your phone shows a satellite icon in the status bar",
        expectedNormal = "Satellite icon should only appear when you have no cellular signal",
        suspiciousIf = "Satellite icon appears while you have strong cellular bars"
    ),
    UserConfirmationStep(
        id = "CHECK_SKY_VISIBILITY",
        instruction = "Look around - do you have a clear view of the sky?",
        expectedNormal = "Satellite connections require direct sky visibility",
        suspiciousIf = "You're indoors, in a basement, or surrounded by tall buildings"
    ),
    UserConfirmationStep(
        id = "CHECK_CELLULAR_SETTINGS",
        instruction = "Go to Settings > Network/Cellular > Check your connection type",
        expectedNormal = "Should show LTE, 5G, or similar when in normal coverage",
        suspiciousIf = "Shows satellite/NTN when you're in an urban area with good coverage"
    )
)

internal val SATELLITE_CONFIRMATION_ENVIRONMENTAL_CHECKS = listOf(
    UserConfirmationStep(
        id = "CHECK_LOCATION_TYPE",
        instruction = "Consider your current location type",
        expectedNormal = "Satellite is expected in: wilderness, rural areas, at sea, on aircraft",
        suspiciousIf = "Satellite connection in: downtown, shopping mall, office building, home with WiFi"
    ),
    UserConfirmationStep(
        id = "ASK_OTHERS_NEARBY",
        instruction = "Ask others nearby if they have cellular signal",
        expectedNormal = "If others have good signal, you should too",
        suspiciousIf = "Only your device is forced to satellite while others have normal service"
    ),
    UserConfirmationStep(
        id = "CHECK_COVERAGE_MAP",
        instruction = "Check cellmapper.net or your carrier's coverage map for your location",
        expectedNormal = "Map shows good coverage = you should have terrestrial connection",
        suspiciousIf = "Map shows excellent coverage but your device uses satellite"
    )
)

internal val SATELLITE_CONFIRMATION_TECHNICAL_CHECKS = listOf(
    UserConfirmationStep(
        id = "MOVE_TO_KNOWN_COVERAGE",
        instruction = "Move to a location with known good cellular coverage",
        expectedNormal = "Device should switch back to terrestrial network quickly",
        suspiciousIf = "Device stays on satellite even in areas with excellent coverage"
    ),
    UserConfirmationStep(
        id = "TOGGLE_AIRPLANE_MODE",
        instruction = "Turn airplane mode on for 10 seconds, then off",
        expectedNormal = "Device should reconnect to best available network (usually terrestrial)",
        suspiciousIf = "Device immediately reconnects to satellite despite better options"
    ),
    UserConfirmationStep(
        id = "CHECK_LATENCY",
        instruction = "Run a speed test or ping test",
        expectedNormal = "LEO satellite: 20-80ms, GEO: 250-600ms latency",
        suspiciousIf = "Claimed satellite with <20ms latency (impossible from space)"
    )
)

internal val SATELLITE_DETECTION_RULES = listOf(
    SatelliteDetectionRule(
        id = "SAT_001",
        name = "Unexpected Satellite Switch",
        description = "Device switched to satellite despite good terrestrial signal",
        severity = "HIGH",
        checkFunction = "checkUnexpectedSatelliteSwitch"
    ),
    SatelliteDetectionRule(
        id = "SAT_002",
        name = "Unknown Satellite Network",
        description = "Connected to unrecognized satellite network",
        severity = "CRITICAL",
        checkFunction = "checkUnknownSatelliteNetwork"
    ),
    SatelliteDetectionRule(
        id = "SAT_003",
        name = "Timing Anomaly",
        description = "Satellite connection timing inconsistent with claimed orbit",
        severity = "HIGH",
        checkFunction = "checkTimingAnomaly"
    ),
    SatelliteDetectionRule(
        id = "SAT_004",
        name = "Rapid Switching",
        description = "Abnormally frequent satellite handoffs",
        severity = "MEDIUM",
        checkFunction = "checkRapidSwitching"
    ),
    SatelliteDetectionRule(
        id = "SAT_005",
        name = "Forced Downgrade",
        description = "Network forced from 5G/LTE to satellite",
        severity = "HIGH",
        checkFunction = "checkForcedDowngrade"
    ),
    SatelliteDetectionRule(
        id = "SAT_006",
        name = "Frequency Mismatch",
        description = "Satellite connection on non-NTN frequency",
        severity = "CRITICAL",
        checkFunction = "checkFrequencyMismatch"
    ),
    SatelliteDetectionRule(
        id = "SAT_007",
        name = "Urban Satellite",
        description = "Satellite connection in area with known coverage",
        severity = "MEDIUM",
        checkFunction = "checkUrbanSatellite"
    )
)
