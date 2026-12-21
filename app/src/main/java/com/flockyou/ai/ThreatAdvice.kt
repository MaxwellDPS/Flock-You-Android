package com.flockyou.ai

import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.profile.DeviceTypeProfileRegistry

/**
 * What the rule-based analysis tells the user to do first.
 *
 * The right first step depends on what kind of device it is, not only on how severe the
 * detection is: leaving the area does nothing against a tracker that travels with you,
 * and "your communications may be monitored" is wrong for a camera. Every [DeviceType]
 * is mapped to a [Category] by an exhaustive `when`, so a newly added type does not
 * compile until someone decides which advice it gets.
 */
internal object ThreatAdvice {

    enum class Category {
        /** Travels with the user: find it. */
        TRACKER,
        /** Cameras, ALPR, gunshot/audio sensors, body cameras: records what is around it. */
        RECORDING,
        /** Can intercept calls, SMS or network traffic. */
        COMMS_INTERCEPTION,
        /** Jams or falsifies GPS / radio links. */
        SIGNAL_DENIAL_OR_SPOOFING,
        /** Phone extraction equipment. */
        DEVICE_FORENSICS,
        /** Wireless attack / security-testing tools. */
        ATTACK_TOOL,
        /** Logs presence or is infrastructure; awareness only. */
        AWARENESS,
        /** Not classified: fall back to threat-level wording. */
        UNCLASSIFIED
    }

    data class Advice(val action: String, val reason: String)

    /** Appended to the tracker "find it" step. */
    const val TRACKER_SAFETY =
        "Run your phone's built-in unwanted-tracker scan (Android: Settings > Safety & emergency > " +
            "Unknown tracker alerts; iPhone: Find My > Items). If you feel unsafe, contact local " +
            "authorities or a domestic-violence service before confronting anyone."

    private const val TRACKER_FIND_FALLBACK =
        "Check your belongings, bag, vehicle, and clothing for a hidden tracker"

    private const val COMMS_ACTION =
        "Use end-to-end encrypted apps (Signal, WhatsApp) and avoid sensitive calls and SMS; " +
            "switch to airplane mode if needed"

    private const val SIGNAL_LEAD = "Do not rely on GPS or the affected wireless link here"

    /**
     * Detection methods that mean "this device has been following you". UNKNOWN_TRACKER is not
     * one: it is a tracker of another kind that was heard (a Find My accessory, a Find My
     * Device network or unwanted-tracking standard advert, a Flipper-relayed generic tracker).
     * One that does follow is stored as TRACKER_FOLLOWING like every other tracker.
     */
    private val trackerFollowingMethods = setOf(
        DetectionMethod.TRACKER_FOLLOWING
    )

    fun isFollowingMethod(method: DetectionMethod): Boolean =
        method in trackerFollowingMethods || method == DetectionMethod.WIFI_FOLLOWING

    fun categoryOf(deviceType: DeviceType): Category = when (deviceType) {
        DeviceType.AIRTAG,
        DeviceType.APPLE_FIND_MY_DEVICE,
        DeviceType.TILE_TRACKER,
        DeviceType.SAMSUNG_SMARTTAG,
        DeviceType.GENERIC_BLE_TRACKER,
        DeviceType.TRACKING_DEVICE -> Category.TRACKER

        DeviceType.FLOCK_SAFETY_CAMERA,
        DeviceType.PENGUIN_SURVEILLANCE,
        DeviceType.RAVEN_GUNSHOT_DETECTOR,
        DeviceType.AXON_POLICE_TECH,
        DeviceType.BODY_CAMERA,
        DeviceType.HIDDEN_CAMERA,
        DeviceType.SMART_GLASSES,
        DeviceType.HIDDEN_TRANSMITTER,
        DeviceType.DRONE,
        // Watches from the air like a drone: nothing to search for on the user
        DeviceType.SURVEILLANCE_AIRCRAFT,
        DeviceType.RING_DOORBELL,
        DeviceType.NEST_CAMERA,
        DeviceType.WYZE_CAMERA,
        DeviceType.ARLO_CAMERA,
        DeviceType.EUFY_CAMERA,
        DeviceType.BLINK_CAMERA,
        DeviceType.FACIAL_RECOGNITION,
        DeviceType.CLEARVIEW_AI,
        DeviceType.SPEED_CAMERA,
        DeviceType.RED_LIGHT_CAMERA,
        DeviceType.TOLL_READER,
        DeviceType.SHOTSPOTTER,
        DeviceType.LICENSE_PLATE_READER,
        DeviceType.CCTV_CAMERA,
        DeviceType.PTZ_CAMERA,
        DeviceType.THERMAL_CAMERA,
        DeviceType.NIGHT_VISION -> Category.RECORDING

        DeviceType.STINGRAY_IMSI,
        // Observation, same advice as before it had its own type (nothing gets quieter)
        DeviceType.CELLULAR_ANOMALY,
        DeviceType.L3HARRIS_SURVEILLANCE,
        DeviceType.SURVEILLANCE_VAN,
        DeviceType.ROGUE_AP,
        DeviceType.WIFI_PINEAPPLE,
        DeviceType.PACKET_SNIFFER,
        DeviceType.MAN_IN_MIDDLE -> Category.COMMS_INTERCEPTION

        DeviceType.GNSS_SPOOFER,
        DeviceType.GNSS_JAMMER,
        DeviceType.GNSS_ANOMALY,
        DeviceType.RF_JAMMER,
        DeviceType.RF_INTERFERENCE,
        DeviceType.SATELLITE_NTN -> Category.SIGNAL_DENIAL_OR_SPOOFING

        DeviceType.CELLEBRITE_FORENSICS,
        DeviceType.GRAYKEY_DEVICE -> Category.DEVICE_FORENSICS

        DeviceType.FLIPPER_ZERO,
        DeviceType.FLIPPER_ZERO_SPAM,
        DeviceType.HACKRF_SDR,
        DeviceType.PROXMARK,
        DeviceType.USB_RUBBER_DUCKY,
        DeviceType.LAN_TURTLE,
        DeviceType.BASH_BUNNY,
        DeviceType.KEYCROC,
        DeviceType.SHARK_JACK,
        DeviceType.SCREEN_CRAB,
        DeviceType.GENERIC_HACKING_TOOL -> Category.ATTACK_TOOL

        DeviceType.PIGVISION_SYSTEM,
        DeviceType.MOTOROLA_POLICE_TECH,
        DeviceType.POLICE_RADIO,
        DeviceType.POLICE_VEHICLE,
        DeviceType.FLEET_VEHICLE,
        DeviceType.SURVEILLANCE_INFRASTRUCTURE,
        DeviceType.RF_ANOMALY,
        DeviceType.ULTRASONIC_BEACON,
        DeviceType.AMAZON_SIDEWALK,
        DeviceType.SIMPLISAFE_DEVICE,
        DeviceType.ADT_DEVICE,
        DeviceType.VIVINT_DEVICE,
        DeviceType.BLUETOOTH_BEACON,
        DeviceType.RETAIL_TRACKER,
        DeviceType.CROWD_ANALYTICS,
        DeviceType.TRAFFIC_SENSOR,
        DeviceType.PALANTIR_DEVICE -> Category.AWARENESS

        // A vehicle near the user, not a device on the user: "search your belongings" does
        // not apply, so it gets the threat-level wording (its own steps are in DeviceTypeInfo)
        DeviceType.VEHICLE_TPMS,
        // Degrades recordings; it neither tracks nor intercepts, and the radio-denial wording does not apply
        DeviceType.ULTRASONIC_JAMMER,
        DeviceType.UNKNOWN_SURVEILLANCE -> Category.UNCLASSIFIED
    }

    /**
     * Category used for advice: a tracker-following detection gets tracker advice even if
     * its device type was not classified as a tracker.
     */
    fun effectiveCategory(deviceType: DeviceType, method: DetectionMethod): Category =
        if (method in trackerFollowingMethods) Category.TRACKER else categoryOf(deviceType)

    /** Top-priority recommendation from the device's registry profile, if it has its own profile. */
    private fun profileAction(deviceType: DeviceType): String? =
        DeviceTypeProfileRegistry.getAllProfiles()
            .firstOrNull { it.deviceType == deviceType }
            ?.recommendations
            ?.minByOrNull { it.priority }
            ?.action

    /**
     * The first thing to do, or null when no immediate action is warranted (below HIGH,
     * except for tracker-following detections, which always get the tracker steps).
     */
    fun primaryAdvice(
        deviceType: DeviceType,
        method: DetectionMethod,
        threatLevel: ThreatLevel
    ): Advice? {
        val category = effectiveCategory(deviceType, method)
        val severe = threatLevel == ThreatLevel.HIGH || threatLevel == ThreatLevel.CRITICAL
        val following = method in trackerFollowingMethods
        if (!severe && !following) return null

        val profile = profileAction(deviceType)
        return when (category) {
            Category.TRACKER -> Advice(
                action = "${(profile ?: TRACKER_FIND_FALLBACK).trimEnd('.')}. $TRACKER_SAFETY",
                reason = "A tracker may be travelling with you: leaving the area does not help, finding the device does"
            )
            Category.RECORDING -> Advice(
                action = profile ?: "Be aware that this device records people and vehicles in its range",
                reason = "This device records what happens around it; it does not intercept your phone"
            )
            Category.COMMS_INTERCEPTION -> Advice(
                action = when (deviceType) {
                    DeviceType.STINGRAY_IMSI ->
                        if (threatLevel == ThreatLevel.CRITICAL) "Enable airplane mode or use a Faraday bag NOW"
                        else COMMS_ACTION
                    // WiFi-path interception: the profile's network advice is the specific step
                    DeviceType.ROGUE_AP, DeviceType.WIFI_PINEAPPLE,
                    DeviceType.MAN_IN_MIDDLE, DeviceType.PACKET_SNIFFER -> profile ?: COMMS_ACTION
                    else -> COMMS_ACTION
                },
                reason = "Your communications may be monitored"
            )
            Category.SIGNAL_DENIAL_OR_SPOOFING -> Advice(
                action = if (deviceType == DeviceType.GNSS_SPOOFER && threatLevel == ThreatLevel.CRITICAL) {
                    "DO NOT rely on GPS navigation - verify your location visually"
                } else {
                    profile?.let { "$SIGNAL_LEAD. $it" } ?: SIGNAL_LEAD
                },
                reason = "Location or radio signals here may be blocked or falsified"
            )
            Category.DEVICE_FORENSICS -> Advice(
                action = profile ?: "Keep your phone locked and encrypted with a strong passcode",
                reason = "Phone data-extraction equipment is operating nearby"
            )
            Category.ATTACK_TOOL -> Advice(
                action = profile
                    ?: "Keep Bluetooth and NFC off when not needed and reject unexpected pairing or connection prompts",
                reason = "A wireless attack or security-testing tool is nearby"
            )
            Category.AWARENESS -> Advice(
                action = profile ?: "Be aware that this device can log presence nearby",
                reason = "This device can observe or log presence; it does not intercept your phone"
            )
            Category.UNCLASSIFIED -> thresholdAdvice(threatLevel)
        }
    }

    /** Threat-level wording, used only for unclassified device types. */
    private fun thresholdAdvice(threatLevel: ThreatLevel): Advice? = when (threatLevel) {
        ThreatLevel.CRITICAL -> Advice(
            action = "Consider leaving this area if safety allows",
            reason = "Active surveillance device detected with high confidence"
        )
        ThreatLevel.HIGH -> Advice(
            action = "Use encrypted communications (Signal, WhatsApp) only",
            reason = "Your communications may be monitored"
        )
        else -> null
    }

    /**
     * Ordered recommendation list for the quick rule-based analysis: the category's first
     * step, then generic level-based items that fit every category.
     */
    fun recommendations(
        deviceType: DeviceType,
        method: DetectionMethod,
        threatLevel: ThreatLevel
    ): List<String> {
        val category = effectiveCategory(deviceType, method)
        val primary = primaryAdvice(deviceType, method, threatLevel)
        if (category == Category.UNCLASSIFIED) {
            return when (threatLevel) {
                ThreatLevel.CRITICAL -> listOf(
                    "Consider leaving the area if safety allows",
                    "Enable airplane mode or use a Faraday bag",
                    "Use only end-to-end encrypted communications"
                )
                ThreatLevel.HIGH -> listOf(
                    "Be aware your presence is being recorded",
                    "Consider varying your routes and patterns",
                    "Use VPN and encrypted messaging apps"
                )
                ThreatLevel.MEDIUM -> listOf(
                    "Note this location for future awareness",
                    "Review privacy settings on your devices"
                )
                ThreatLevel.LOW, ThreatLevel.INFO -> listOf("No immediate action required")
            }
        }
        return buildList {
            primary?.let { add(it.action) }
            when (threatLevel) {
                ThreatLevel.CRITICAL, ThreatLevel.HIGH -> add("Document the detection (time and place) for future reference")
                ThreatLevel.MEDIUM -> add("Note this location for future awareness")
                ThreatLevel.LOW, ThreatLevel.INFO -> if (primary == null) add("No immediate action required")
            }
        }
    }
}
