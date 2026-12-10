package com.flockyou.detection.profile

import com.flockyou.data.model.DeviceType

/**
 * Profiles for wearable recording devices (camera smart glasses). Kept in a separate file from
 * [DeviceTypeProfileRegistry] to respect the file size limit.
 */
internal fun wearableRecordingProfiles(): Map<DeviceType, DeviceTypeProfile> = mapOf(
    DeviceType.SMART_GLASSES to DeviceTypeProfile(
        deviceType = DeviceType.SMART_GLASSES,
        description = "Camera smart glasses such as Ray-Ban / Oakley Meta, Snap Spectacles or Vuzix. They look like " +
            "ordinary glasses but can take photos, record video and audio, and livestream from eye level. The capture " +
            "LED is small and easily missed. Detected by the vendor's Bluetooth SIG identifier, which names the maker " +
            "rather than the model (a Meta-only match can be a Quest VR headset).",
        category = "Wearable Recording",
        surveillanceType = "Covert Photo/Video Recording",
        typicalOperator = "Private individuals, content creators; occasionally investigators",
        legalFramework = "Recording consent laws vary by jurisdiction; many venues ban camera glasses",
        dataCollected = listOf(
            "Photos and video of people nearby",
            "Audio of nearby conversations",
            "Livestreams to social platforms",
            "Images that can be run through face search"
        ),
        privacyImpact = PrivacyImpact.HIGH,
        recommendations = listOf(
            Recommendation(1, "Look for someone nearby wearing thick-framed glasses with a small LED at the temple", RecommendationUrgency.MEDIUM),
            Recommendation(2, "Avoid sensitive conversations or documents in view until they move away", RecommendationUrgency.MEDIUM),
            Recommendation(3, "Tell venue staff if camera glasses are not allowed there", RecommendationUrgency.LOW),
            Recommendation(4, "Note whether the same glasses keep appearing at your locations", RecommendationUrgency.LOW)
        ),
        aiPromptTemplate = "Analyze this camera smart glasses detection. Consider: how specific the match is " +
            "(Luxottica/Snap identifiers or a product name are strong; a Meta-only identifier may be a Quest headset), " +
            "signal strength and proximity, the setting (private vs public space), and whether the device persists " +
            "across the user's locations.",
        threatScoreBase = 55,
        threatModifiers = listOf(
            ThreatModifier("Strong signal strength", 10, "Wearer is within a few metres"),
            ThreatModifier("Seen at several of your locations", 20, "Possible targeted recording"),
            ThreatModifier("Meta identifier only", -15, "May be a Quest VR headset, not glasses")
        ),
        simpleDescription = "Glasses with a hidden camera that can photograph or film people nearby",
        simplePrivacyImpact = "Someone close by could be recording you without you noticing"
    )
)
