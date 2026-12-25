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
        // The type is not known, so neither is what it can do: claim no recording or interception
        ThreatLevel.CRITICAL -> Advice(
            action = "Consider leaving this area if safety allows",
            reason = "The signs are strong, but what kind of device this is is not known"
        )
        ThreatLevel.HIGH -> Advice(
            action = "Look around for equipment that does not belong here, and note the time and place",
            reason = "It shows signs of surveillance equipment, but its type is not known"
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
                    "Look around for equipment that does not belong here",
                    "Document the detection (time and place) for future reference"
                )
                ThreatLevel.HIGH -> listOf(
                    "Look around for equipment that does not belong here",
                    "Check whether it turns up again at another place",
                    "Document the detection (time and place) for future reference"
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

    // ==================== Plain steps ====================

    private val homeCameraTypes = setOf(
        DeviceType.RING_DOORBELL, DeviceType.NEST_CAMERA, DeviceType.WYZE_CAMERA,
        DeviceType.ARLO_CAMERA, DeviceType.EUFY_CAMERA, DeviceType.BLINK_CAMERA
    )
    private val plugInToolTypes = setOf(
        DeviceType.USB_RUBBER_DUCKY, DeviceType.LAN_TURTLE, DeviceType.BASH_BUNNY,
        DeviceType.KEYCROC, DeviceType.SHARK_JACK, DeviceType.SCREEN_CRAB
    )
    private val wifiPathTypes = setOf(
        DeviceType.ROGUE_AP, DeviceType.WIFI_PINEAPPLE, DeviceType.PACKET_SNIFFER, DeviceType.MAN_IN_MIDDLE
    )
    private const val FEEL_UNSAFE_STEP =
        "If you feel unsafe, talk to the police or someone you trust before confronting anyone."
    private const val NOTHING_NOW_STEP = "Nothing to do right now."

    /**
     * One to three short steps in everyday words: the only source of the "What to do" card.
     *
     * Same categories as [primaryAdvice], so the two never disagree on the kind of advice. Never
     * empty: a detection that needs nothing says so. A device that travels with the user always gets
     * the search steps, whatever its level.
     */
    fun plainSteps(deviceType: DeviceType, method: DetectionMethod, threatLevel: ThreatLevel): List<String> {
        methodSteps(method)?.let { return it }
        val category = effectiveCategory(deviceType, method)
        val severe = threatLevel.severity >= ThreatLevel.HIGH.severity
        val minor = threatLevel.severity <= ThreatLevel.LOW.severity
        return when (category) {
            Category.TRACKER -> if (severe || method in trackerFollowingMethods) {
                listOf(
                    "Check your bag, coat pockets and car.",
                    "Run your phone's own unknown-tracker scan.",
                    FEEL_UNSAFE_STEP
                )
            } else {
                listOf(NOTHING_NOW_STEP, "If it shows up again somewhere else, check your bag and car.")
            }
            Category.RECORDING -> recordingSteps(deviceType)
            Category.COMMS_INTERCEPTION -> when {
                deviceType in wifiPathTypes -> listOf(
                    "Don't join Wi-Fi networks you don't know here.",
                    "If you are on Wi-Fi, switch to mobile data."
                )
                minor -> listOf(NOTHING_NOW_STEP, "For private calls and texts, an encrypted app such as Signal is always safer.")
                else -> buildList {
                    if (deviceType == DeviceType.STINGRAY_IMSI && threatLevel == ThreatLevel.CRITICAL) {
                        add("If you need privacy right now, turn on airplane mode. You can't get calls until you turn it off.")
                    }
                    add("For private calls and texts, use an encrypted app such as Signal.")
                    add("Turn off 2G in your phone settings, if it has that option.")
                }
            }
            Category.SIGNAL_DENIAL_OR_SPOOFING -> when (deviceType) {
                DeviceType.GNSS_SPOOFER, DeviceType.GNSS_JAMMER, DeviceType.GNSS_ANOMALY -> listOf(
                    "Don't rely on GPS directions here. Check street signs or landmarks.",
                    "If it clears up when you move on, the place was probably the cause."
                )
                DeviceType.SATELLITE_NTN -> listOf(
                    "If you didn't expect satellite, check your mobile network settings.",
                    "Calls and texts may be slow until you have normal coverage again."
                )
                else -> listOf(
                    "Calls, Wi-Fi or wireless alarms may not work here. Check any you depend on.",
                    "If you need to make a call, move a short distance and try again."
                )
            }
            Category.DEVICE_FORENSICS -> listOf(
                "Keep your phone with you and locked with a strong passcode.",
                "If it may leave your hands, turn it off first. That makes its data harder to copy."
            )
            Category.ATTACK_TOOL -> when {
                deviceType in plugInToolTypes -> listOf(
                    "Don't plug in cables or USB sticks you don't know.",
                    "Check your computer for anything plugged in that isn't yours."
                )
                deviceType == DeviceType.PROXMARK -> listOf("Keep key cards and badges out of reach of strangers.")
                else -> listOf(
                    "Say no to pairing or connection requests you didn't start.",
                    "If pop-ups keep coming, turn off Bluetooth for a while."
                )
            }
            Category.AWARENESS -> when (deviceType) {
                DeviceType.ULTRASONIC_BEACON ->
                    listOf(NOTHING_NOW_STEP, "To stop apps from listening for these, check which apps can use your microphone.")
                DeviceType.BLUETOOTH_BEACON, DeviceType.RETAIL_TRACKER ->
                    listOf(NOTHING_NOW_STEP, "To stop apps from using these, check which apps can use Bluetooth and your location.")
                else -> listOf(NOTHING_NOW_STEP)
            }
            Category.UNCLASSIFIED -> when {
                threatLevel == ThreatLevel.CRITICAL -> listOf(
                    "Look around for equipment that doesn't belong here.",
                    "If something feels wrong, leave when it is safe to."
                )
                minor -> listOf(NOTHING_NOW_STEP)
                else -> listOf(
                    "Look around for equipment that doesn't belong here.",
                    "Watch whether it shows up again somewhere else."
                )
            }
        }
    }

    /** Steps for methods where what happened matters more than the device type. */
    private fun methodSteps(method: DetectionMethod): List<String>? = when (method) {
        // Ignoring a real alert is the dangerous mistake, so checking comes first
        DetectionMethod.CELL_FAKE_EMERGENCY_ALERT -> listOf(
            "Don't ignore it yet. Check local news or an official website first.",
            "Don't open links or call numbers in the alert."
        )
        DetectionMethod.RF_TPMS_FOLLOWING -> listOf(
            "Think about whether it is your own car, or one you ride with.",
            "If you see the same car behind you, don't drive home. Go to a busy place.",
            FEEL_UNSAFE_STEP
        )
        DetectionMethod.WIFI_FOLLOWING -> listOf(
            "Think about whether it is a hotspot of yours, your car or someone with you.",
            "If not, watch for the same car or person at your next stop.",
            FEEL_UNSAFE_STEP
        )
        DetectionMethod.RF_SUBGHZ_FOLLOWING, DetectionMethod.ULTRASONIC_CROSS_DEVICE -> listOf(
            "Think about whether it is something you carry, such as a car key.",
            "If not, check your bag, coat pockets and car.",
            FEEL_UNSAFE_STEP
        )
        DetectionMethod.DRONE_FOLLOWING, DetectionMethod.DRONE_CIRCLING, DetectionMethod.DRONE_INTERCEPT -> listOf(
            "Go indoors or under cover if you don't want to be filmed.",
            "Note the time and place. Don't try to bring it down.",
            FEEL_UNSAFE_STEP
        )
        DetectionMethod.WIFI_NETWORK_MITM, DetectionMethod.WIFI_GATEWAY_CHANGE,
        DetectionMethod.WIFI_DNS_TAMPERING, DetectionMethod.WIFI_LINK_STATE_ANOMALY,
        DetectionMethod.WIFI_SECURITY_DOWNGRADE, DetectionMethod.WIFI_FORCED_DISCONNECT -> listOf(
            "Switch to mobile data for banking and passwords.",
            "If this is your own Wi-Fi, check whether the router just restarted."
        )
        else -> null
    }

    private fun recordingSteps(deviceType: DeviceType): List<String> = when (deviceType) {
        DeviceType.HIDDEN_CAMERA, DeviceType.HIDDEN_TRANSMITTER -> listOf(
            "If you are staying here, look for small devices in clocks, smoke alarms and chargers.",
            "If you find one, leave it in place, take a photo and tell the police."
        )
        DeviceType.BODY_CAMERA, DeviceType.AXON_POLICE_TECH, DeviceType.SMART_GLASSES -> listOf(
            "Nothing urgent. Your phone is not affected.",
            "Assume that what you say and do nearby may be recorded."
        )
        DeviceType.DRONE, DeviceType.SURVEILLANCE_AIRCRAFT -> listOf(
            "Nothing urgent. Your phone is not affected.",
            "If it keeps coming back, note the times and places."
        )
        in homeCameraTypes -> listOf("Nothing urgent. These are common near homes.")
        else -> listOf(
            "Nothing urgent. Your phone is not affected.",
            "If you'd rather not be recorded, take another route next time."
        )
    }
}
