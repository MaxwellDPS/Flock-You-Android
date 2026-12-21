package com.flockyou.detection.profile

import com.flockyou.data.model.DeviceType

/**
 * Profiles of the observation types (detection/ObservationDeviceTypes.kt): cellular and GNSS
 * readings below HIGH that have everyday causes. They describe what was observed and say that
 * it is not proof of an attack; a row at HIGH or above carries the attacker type instead.
 */
internal fun observationProfiles(): Map<DeviceType, DeviceTypeProfile> = mapOf(
    DeviceType.CELLULAR_ANOMALY to DeviceTypeProfile(
        deviceType = DeviceType.CELLULAR_ANOMALY,
        description = "Unusual cellular network behaviour: a cell change or rapid switching while stationary, " +
            "a sudden signal or timing-advance change, or cells that do not fit this place. This is an " +
            "observation, not proof of an attack: load balancing, cell maintenance and the edge of coverage " +
            "cause the same signs. A cell-site simulator can cause them too, so the pattern over time matters.",
        category = "Cellular Observation",
        surveillanceType = "Observation (not proof of interception)",
        typicalOperator = "Usually the mobile network itself",
        legalFramework = null,
        dataCollected = listOf("None by itself"),
        privacyImpact = PrivacyImpact.MEDIUM,
        recommendations = listOf(
            Recommendation(1, "Watch whether it repeats while you stay in one place", RecommendationUrgency.MEDIUM),
            Recommendation(2, "Check the cell ID on a public cell map (OpenCellID, CellMapper)", RecommendationUrgency.MEDIUM),
            Recommendation(3, "Treat a drop to 2G or an unknown network at the same time as a strong sign", RecommendationUrgency.HIGH)
        ),
        aiPromptTemplate = "Analyze this cellular observation. It is an observation, not proof of an attack. " +
            "Weigh everyday causes (load balancing, edge of coverage, movement) against signs of a cell-site " +
            "simulator (stationary repetition, downgrade, unknown cell, test network). Do not call it an IMSI catcher " +
            "unless the evidence supports it.",
        threatScoreBase = 50,
        threatModifiers = listOf(
            ThreatModifier("Repeats while stationary", 15, "Not explained by movement"),
            ThreatModifier("Comes with a downgrade to 2G", 25, "Strong cell-site simulator sign")
        ),
        simpleDescription = "Your phone's cell connection behaved unusually; usually the network, sometimes a fake tower",
        simplePrivacyImpact = "None by itself; worth watching if it keeps happening"
    ),
    DeviceType.GNSS_ANOMALY to DeviceTypeProfile(
        deviceType = DeviceType.GNSS_ANOMALY,
        description = "Unusual satellite positioning readings: reflected signals (multipath), satellites lost " +
            "together, or raw measurements that do not agree. This is an observation, not proof of an attack: " +
            "buildings, being indoors and reflections cause it often. Jamming or spoofing can cause the same signs.",
        category = "GNSS Observation",
        surveillanceType = "Observation (not proof of jamming or spoofing)",
        typicalOperator = "Usually the environment (buildings, indoors)",
        legalFramework = null,
        dataCollected = listOf("None by itself"),
        privacyImpact = PrivacyImpact.LOW,
        recommendations = listOf(
            Recommendation(1, "Note whether you were indoors or between tall buildings", RecommendationUrgency.MEDIUM),
            Recommendation(2, "Compare your shown position with where you are", RecommendationUrgency.MEDIUM)
        ),
        aiPromptTemplate = "Analyze this GNSS observation. It is an observation, not proof of an attack. Weigh " +
            "environmental causes (urban canyon, indoors, multipath) against signs of jamming or spoofing " +
            "(open sky, all constellations affected, position jump).",
        threatScoreBase = 40,
        threatModifiers = listOf(
            ThreatModifier("Open sky, no buildings", 15, "Environment does not explain it"),
            ThreatModifier("Position jump at the same time", 25, "Strong spoofing sign")
        ),
        simpleDescription = "Your GPS readings were unusual; usually buildings or being indoors",
        simplePrivacyImpact = "None by itself; your shown position may be less accurate"
    )
)
