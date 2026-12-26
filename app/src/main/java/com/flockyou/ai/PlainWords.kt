package com.flockyou.ai

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel

/**
 * Everyday words for detections, for people who do not know the radio terms.
 *
 * Only for display. Enum names and [DeviceType.displayName] stay what the database, exports,
 * broadcasts and advanced mode use. Both `when`s over [DeviceType] are exhaustive on purpose: a new
 * type does not compile until someone writes a name and a meaning for it.
 *
 * Wording rules:
 *  - A cell or GPS observation is never worded as a confirmed attack.
 *  - A guess says "possible" or "may"; only what was actually received is stated as fact.
 */
internal object PlainWords {

    /** Methods that mean "this has been near the user at several places". */
    private val movingWithYouMethods = setOf(
        DetectionMethod.TRACKER_FOLLOWING,
        DetectionMethod.WIFI_FOLLOWING,
        DetectionMethod.RF_TPMS_FOLLOWING,
        DetectionMethod.RF_SUBGHZ_FOLLOWING,
        DetectionMethod.ULTRASONIC_CROSS_DEVICE,
        DetectionMethod.DRONE_FOLLOWING
    )

    /** True for every "moving with you" method. Such a detection is never described as harmless. */
    fun isMovingWithYou(method: DetectionMethod): Boolean = method in movingWithYouMethods

    /** Plain severity word shown beside the threat badge. */
    fun severity(level: ThreatLevel): String = when (level) {
        ThreatLevel.CRITICAL -> "Very serious"
        ThreatLevel.HIGH -> "Serious"
        ThreatLevel.MEDIUM -> "Worth checking"
        ThreatLevel.LOW -> "Probably nothing"
        ThreatLevel.INFO -> "For information"
    }

    /** Plain name of the sensor that picked it up. */
    fun sensor(protocol: DetectionProtocol): String = when (protocol) {
        DetectionProtocol.BLUETOOTH_LE -> "Bluetooth"
        DetectionProtocol.WIFI -> "Wi-Fi"
        DetectionProtocol.CELLULAR -> "Cell network"
        DetectionProtocol.GNSS -> "GPS"
        DetectionProtocol.AUDIO -> "Microphone (sounds you can't hear)"
        DetectionProtocol.RF -> "Radio"
        DetectionProtocol.SATELLITE -> "Satellite"
    }

    /** Plain title of [detection]: what happened when the method says so, else what the device is. */
    fun title(detection: Detection): String =
        methodTitle(detection.detectionMethod, detection.threatLevel) ?: when {
            isNamedLikeCellEquipment(detection) -> "Wi-Fi network named like police equipment"
            else -> null
        } ?: when (detection.deviceType) {
            // Below HIGH these are readings, not a tower or an attacker that was found
            DeviceType.STINGRAY_IMSI ->
                if (isSevere(detection.threatLevel)) "Possible fake cell tower" else CELL_ODD_TITLE
            else -> typeTitle(detection.deviceType)
        }

    /** One or two sentences: what it is and what it means for the user. */
    fun meaning(detection: Detection): String =
        methodMeaning(detection.detectionMethod) ?: if (isNamedLikeCellEquipment(detection)) {
            "The name of this Wi-Fi network is also the name of a fake cell tower product. Nothing else points to one, and ordinary networks use such names too."
        } else if (isDroneByNameOnly(detection)) {
            "The Bluetooth name of this device is that of a drone or its controller. It may be switched on without flying."
        } else typeMeaning(detection.deviceType)

    /** Known from a Bluetooth name: nothing says that it is in the air. */
    private fun isDroneByNameOnly(detection: Detection) =
        detection.deviceType == DeviceType.DRONE && detection.detectionMethod == DetectionMethod.BLE_DEVICE_NAME

    /** A network name only: nothing was measured about the cell connection. */
    private fun isNamedLikeCellEquipment(detection: Detection) =
        detection.deviceType == DeviceType.STINGRAY_IMSI &&
            detection.detectionMethod == DetectionMethod.SSID_PATTERN && !isSevere(detection.threatLevel)

    private fun isSevere(level: ThreatLevel) = level.severity >= ThreatLevel.HIGH.severity

    private const val CELL_ODD_TITLE = "Your cell connection acted oddly"

    private fun methodTitle(method: DetectionMethod, level: ThreatLevel): String? = when (method) {
        DetectionMethod.TRACKER_FOLLOWING -> "Tracker moving with you"
        DetectionMethod.WIFI_FOLLOWING -> "Wi-Fi network moving with you"
        DetectionMethod.RF_TPMS_FOLLOWING -> "Same car near you at several places"
        DetectionMethod.RF_SUBGHZ_FOLLOWING -> "Radio device moving with you"
        DetectionMethod.ULTRASONIC_CROSS_DEVICE -> "Same hidden sound at several places"
        DetectionMethod.DRONE_FOLLOWING -> "Drone moving with you"
        DetectionMethod.DRONE_CIRCLING -> "Drone circling you"
        DetectionMethod.DRONE_INTERCEPT -> "Drone coming toward you"
        DetectionMethod.CELL_ENCRYPTION_DOWNGRADE ->
            if (isSevere(level)) "Possible fake cell tower" else CELL_ODD_TITLE
        DetectionMethod.CELL_MODEM_NULL_CIPHER,
        DetectionMethod.SDM_NULL_CIPHER_DETECTED -> "Your cell connection was not protected"
        DetectionMethod.CELL_IDENTIFIER_DISCLOSURE -> "Your phone's ID was sent unprotected"
        DetectionMethod.SDM_IMSI_PAGING_DETECTED -> "The network asked for your phone's ID"
        DetectionMethod.SDM_SILENT_SMS_DETECTED -> "Hidden text message received"
        DetectionMethod.CELL_FAKE_EMERGENCY_ALERT -> "Emergency alert may be fake"
        DetectionMethod.WIFI_EVIL_TWIN -> "Possible copy of a Wi-Fi network"
        DetectionMethod.WIFI_DEAUTH_ATTACK -> "Wi-Fi devices are being kicked off"
        DetectionMethod.WIFI_FORCED_DISCONNECT -> "Your phone keeps losing Wi-Fi"
        DetectionMethod.WIFI_NETWORK_MITM -> "Someone may be watching this Wi-Fi"
        DetectionMethod.WIFI_GATEWAY_CHANGE,
        DetectionMethod.WIFI_DNS_TAMPERING,
        DetectionMethod.WIFI_LINK_STATE_ANOMALY -> "Your Wi-Fi network changed"
        DetectionMethod.WIFI_SECURITY_DOWNGRADE -> "Your Wi-Fi came back less secure"
        DetectionMethod.FLIPPER_BLE_SPAM,
        DetectionMethod.FLIPPER_FAST_PAIR_SPAM,
        DetectionMethod.FLIPPER_APPLE_SPAM -> "Fake Bluetooth pop-ups nearby"
        DetectionMethod.ADSB_EMERGENCY_SQUAWK -> "Aircraft reporting an emergency"
        DetectionMethod.ADSB_ORBIT -> "Aircraft circling near you"
        DetectionMethod.ADSB_LE_REGISTRY -> "Police aircraft nearby"
        DetectionMethod.ADSB_LE_REGISTRY_ORBIT -> "Police aircraft circling near you"
        else -> null
    }

    private fun methodMeaning(method: DetectionMethod): String? = when (method) {
        DetectionMethod.TRACKER_FOLLOWING ->
            "A tracking device has stayed near you. Its owner may be able to see where you go."
        DetectionMethod.WIFI_FOLLOWING ->
            "The same Wi-Fi network keeps showing up where you go. It may be a hotspot in a car or a phone near you."
        DetectionMethod.RF_TPMS_FOLLOWING ->
            "The tire sensors of one car were picked up at several of your places. It may share your route, or it may be following you."
        DetectionMethod.RF_SUBGHZ_FOLLOWING ->
            "The same small radio device was picked up at several of your places. It may be something you carry, or something placed near you."
        DetectionMethod.ULTRASONIC_CROSS_DEVICE ->
            "The same sound, too high to hear, was picked up at several places. Something traveling with you may be making it."
        DetectionMethod.DRONE_FOLLOWING ->
            "A drone has stayed near you while you moved. It may have a camera."
        DetectionMethod.CELL_ENCRYPTION_DOWNGRADE ->
            "Your phone dropped to 2G, an older network that is easier to listen in on. " +
                "Usually the network itself causes this. Sometimes a fake cell tower does."
        DetectionMethod.CELL_MODEM_NULL_CIPHER,
        DetectionMethod.SDM_NULL_CIPHER_DETECTED ->
            "Your phone reported a cell connection without proper encryption. Someone nearby could listen to calls and texts."
        DetectionMethod.CELL_IDENTIFIER_DISCLOSURE,
        DetectionMethod.SDM_IMSI_PAGING_DETECTED ->
            "The number that identifies your phone or SIM may have been exposed. It can be used to track your phone. Networks sometimes ask for it normally."
        DetectionMethod.SDM_SILENT_SMS_DETECTED ->
            "Your phone got a text that it does not show you. These can be used to find out where a phone is. Carriers also use them for tests."
        DetectionMethod.CELL_FAKE_EMERGENCY_ALERT ->
            "An emergency alert reached your phone with signs that it may not be real. We can't be sure, so treat it as real until you have checked."
        DetectionMethod.WIFI_EVIL_TWIN ->
            "Two sources use the same Wi-Fi name. Large networks do this normally, but a fake one can read what you send."
        DetectionMethod.WIFI_DEAUTH_ATTACK,
        DetectionMethod.WIFI_FORCED_DISCONNECT ->
            "Something may be forcing devices off Wi-Fi. A weak or faulty router can look the same."
        DetectionMethod.WIFI_NETWORK_MITM ->
            "The Wi-Fi you are on changed in several ways that can mean someone is reading its traffic."
        DetectionMethod.WIFI_GATEWAY_CHANGE,
        DetectionMethod.WIFI_DNS_TAMPERING,
        DetectionMethod.WIFI_LINK_STATE_ANOMALY ->
            "A setting of the Wi-Fi you are on changed while you were connected. A router restart can do this. So can someone tampering with it."
        DetectionMethod.WIFI_SECURITY_DOWNGRADE ->
            "A Wi-Fi network you use came back with weaker protection or none. It may be a copy."
        DetectionMethod.ADSB_EMERGENCY_SQUAWK ->
            "An aircraft is signaling a problem on board. This is about the aircraft, not you."
        else -> null
    }

    /** Plain name of a device type. */
    fun typeTitle(type: DeviceType): String = when (type) {
        DeviceType.FLOCK_SAFETY_CAMERA,
        DeviceType.LICENSE_PLATE_READER -> "License plate camera nearby"
        DeviceType.PENGUIN_SURVEILLANCE -> "Surveillance camera nearby"
        DeviceType.PIGVISION_SYSTEM -> "Surveillance system nearby"
        DeviceType.RAVEN_GUNSHOT_DETECTOR,
        DeviceType.SHOTSPOTTER -> "Gunshot microphone nearby"
        DeviceType.MOTOROLA_POLICE_TECH,
        DeviceType.AXON_POLICE_TECH -> "Police equipment nearby"
        DeviceType.L3HARRIS_SURVEILLANCE -> "Possible phone surveillance equipment"
        DeviceType.CELLEBRITE_FORENSICS,
        DeviceType.GRAYKEY_DEVICE -> "Phone unlocking tool nearby"
        DeviceType.BODY_CAMERA -> "Body camera nearby"
        DeviceType.POLICE_RADIO -> "Police radio nearby"
        DeviceType.POLICE_VEHICLE -> "Emergency vehicle nearby"
        DeviceType.FLEET_VEHICLE -> "Work vehicle nearby"
        DeviceType.STINGRAY_IMSI -> "Possible fake cell tower"
        DeviceType.CELLULAR_ANOMALY -> CELL_ODD_TITLE
        DeviceType.ROGUE_AP -> "Suspicious Wi-Fi network"
        DeviceType.HIDDEN_CAMERA -> "Possible hidden camera"
        DeviceType.SMART_GLASSES -> "Camera glasses nearby"
        DeviceType.SURVEILLANCE_VAN -> "Possible surveillance vehicle"
        DeviceType.TRACKING_DEVICE,
        DeviceType.GENERIC_BLE_TRACKER -> "Tracker nearby"
        DeviceType.AIRTAG -> "AirTag nearby"
        DeviceType.APPLE_FIND_MY_DEVICE -> "Apple device nearby"
        DeviceType.TILE_TRACKER -> "Tile tracker nearby"
        DeviceType.SAMSUNG_SMARTTAG -> "SmartTag nearby"
        DeviceType.RF_JAMMER -> "Wireless signals may be blocked"
        DeviceType.RF_INTERFERENCE -> "Wireless signals changed"
        DeviceType.RF_ANOMALY -> "Unusual radio activity"
        DeviceType.HIDDEN_TRANSMITTER -> "Possible hidden transmitter"
        DeviceType.DRONE -> "Drone nearby"
        DeviceType.SURVEILLANCE_AIRCRAFT -> "Aircraft of interest nearby"
        DeviceType.SURVEILLANCE_INFRASTRUCTURE -> "Surveillance equipment nearby"
        DeviceType.VEHICLE_TPMS -> "Car tire sensor nearby"
        DeviceType.ULTRASONIC_BEACON -> "Hidden sound signal nearby"
        DeviceType.ULTRASONIC_JAMMER -> "Microphones may be blocked"
        DeviceType.SATELLITE_NTN -> "Unexpected satellite connection"
        DeviceType.GNSS_SPOOFER -> "GPS may be showing a false location"
        DeviceType.GNSS_JAMMER -> "GPS may be blocked"
        DeviceType.GNSS_ANOMALY -> "GPS acted oddly"
        DeviceType.RING_DOORBELL -> "Ring doorbell or camera nearby"
        DeviceType.NEST_CAMERA -> "Nest camera nearby"
        DeviceType.WYZE_CAMERA -> "Wyze camera nearby"
        DeviceType.ARLO_CAMERA -> "Arlo camera nearby"
        DeviceType.EUFY_CAMERA -> "Eufy camera nearby"
        DeviceType.BLINK_CAMERA -> "Blink camera nearby"
        DeviceType.AMAZON_SIDEWALK -> "Amazon smart home device nearby"
        DeviceType.SIMPLISAFE_DEVICE,
        DeviceType.ADT_DEVICE,
        DeviceType.VIVINT_DEVICE -> "Home alarm system nearby"
        DeviceType.BLUETOOTH_BEACON -> "Bluetooth beacon nearby"
        DeviceType.RETAIL_TRACKER -> "Store tracking beacon nearby"
        DeviceType.CROWD_ANALYTICS -> "People counter nearby"
        DeviceType.FACIAL_RECOGNITION -> "Possible face recognition terminal nearby"
        DeviceType.CLEARVIEW_AI -> "Face recognition system nearby"
        DeviceType.SPEED_CAMERA -> "Speed camera nearby"
        DeviceType.RED_LIGHT_CAMERA -> "Red light camera nearby"
        DeviceType.TOLL_READER -> "Toll reader nearby"
        DeviceType.TRAFFIC_SENSOR -> "Traffic sensor nearby"
        DeviceType.PALANTIR_DEVICE -> "Data collection device nearby"
        DeviceType.WIFI_PINEAPPLE -> "Wi-Fi attack tool nearby"
        DeviceType.PACKET_SNIFFER -> "Network listening tool nearby"
        DeviceType.MAN_IN_MIDDLE -> "Someone may be watching this network"
        DeviceType.FLIPPER_ZERO,
        DeviceType.HACKRF_SDR,
        DeviceType.USB_RUBBER_DUCKY,
        DeviceType.LAN_TURTLE,
        DeviceType.BASH_BUNNY,
        DeviceType.KEYCROC,
        DeviceType.SHARK_JACK,
        DeviceType.SCREEN_CRAB,
        DeviceType.GENERIC_HACKING_TOOL -> "Hacking tool nearby"
        DeviceType.FLIPPER_ZERO_SPAM -> "Fake Bluetooth pop-ups nearby"
        DeviceType.PROXMARK -> "Key card copying tool nearby"
        DeviceType.CCTV_CAMERA,
        DeviceType.PTZ_CAMERA -> "Security camera nearby"
        DeviceType.THERMAL_CAMERA -> "Heat camera nearby"
        DeviceType.NIGHT_VISION -> "Night vision device nearby"
        DeviceType.UNKNOWN_SURVEILLANCE -> "Unknown device worth a look"
    }

    /** What a device type means for the user, in one or two sentences. */
    fun typeMeaning(type: DeviceType): String = when (type) {
        DeviceType.FLOCK_SAFETY_CAMERA,
        DeviceType.LICENSE_PLATE_READER ->
            "This camera records the license plates of passing cars. It does not access your phone."
        DeviceType.PENGUIN_SURVEILLANCE,
        DeviceType.CCTV_CAMERA,
        DeviceType.PTZ_CAMERA -> "This camera can record people and cars in view. It does not access your phone."
        DeviceType.PIGVISION_SYSTEM,
        DeviceType.SURVEILLANCE_INFRASTRUCTURE,
        DeviceType.PALANTIR_DEVICE -> "This equipment can record or log what happens around it."
        DeviceType.RAVEN_GUNSHOT_DETECTOR,
        DeviceType.SHOTSPOTTER ->
            "This microphone listens for gunshots in public places. It may pick up other loud sounds too."
        DeviceType.MOTOROLA_POLICE_TECH,
        DeviceType.POLICE_RADIO -> "Police or emergency staff may be nearby. This does not mean they are looking at you."
        DeviceType.AXON_POLICE_TECH,
        DeviceType.BODY_CAMERA ->
            "Police or security staff with a camera may be nearby. You may be recorded."
        DeviceType.POLICE_VEHICLE ->
            "A police, fire or ambulance vehicle may be nearby. This is common on main roads."
        DeviceType.FLEET_VEHICLE -> "This looks like the Wi-Fi of a delivery, service or other work vehicle."
        DeviceType.L3HARRIS_SURVEILLANCE ->
            "This maker sells equipment that can listen in on phones. It also makes ordinary radios."
        DeviceType.STINGRAY_IMSI ->
            "Something may be acting as a cell tower. A fake tower can track phones and listen to some calls and texts."
        DeviceType.CELLULAR_ANOMALY ->
            "Your phone's cell connection changed in an unusual way. Most of the time the network itself causes this. It is not proof of a fake tower."
        DeviceType.ROGUE_AP -> "This Wi-Fi network may not be what it claims to be. If you join it, others may see what you send."
        DeviceType.HIDDEN_CAMERA -> "This looks like the Wi-Fi of a small camera. It may be an ordinary one, or one that is meant to stay unseen."
        DeviceType.SMART_GLASSES -> "Someone nearby may be wearing glasses with a camera. You could be filmed without noticing."
        DeviceType.SURVEILLANCE_VAN -> "This looks like the network of a vehicle used for surveillance. Work vans and mobile offices can look the same."
        DeviceType.TRACKING_DEVICE,
        DeviceType.GENERIC_BLE_TRACKER,
        DeviceType.AIRTAG,
        DeviceType.TILE_TRACKER,
        DeviceType.SAMSUNG_SMARTTAG ->
            "People put these on keys and bags. It matters only if one that isn't yours stays with you."
        DeviceType.APPLE_FIND_MY_DEVICE ->
            "This is an Apple device or tag that can be located by its owner. Most are phones and earbuds passing by."
        DeviceType.RF_JAMMER -> "Something may be blocking wireless signals here. Calls, alarms or Wi-Fi may stop working."
        DeviceType.RF_INTERFERENCE -> "The wireless signals around you changed. Busy places and faulty equipment often cause this."
        DeviceType.RF_ANOMALY -> "Your phone noticed radio activity that is unusual here. Most causes are harmless."
        DeviceType.HIDDEN_TRANSMITTER -> "Something nearby may be sending out sound or data. Many ordinary gadgets do this too."
        DeviceType.DRONE -> "A drone is flying in the area. Many have cameras."
        DeviceType.SURVEILLANCE_AIRCRAFT ->
            "This aircraft is on a list or flew in a pattern that can mean it is watching the ground. News and survey flights look the same."
        DeviceType.VEHICLE_TPMS -> "Most cars send tire pressure by radio. It matters only if the same car keeps showing up."
        DeviceType.ULTRASONIC_BEACON -> "A sound too high to hear is playing nearby. Some shops and ads use these to notice phones. Some electronics just make noise."
        DeviceType.ULTRASONIC_JAMMER -> "A strong sound you can't hear may be stopping microphones nearby from recording."
        DeviceType.SATELLITE_NTN -> "Your phone used a satellite link when you might not expect it. This is often just weak cell coverage."
        DeviceType.GNSS_SPOOFER -> "The GPS signals here may be false. Your phone could show you in the wrong place."
        DeviceType.GNSS_JAMMER -> "GPS signals here are weak or blocked. Tall buildings and tunnels do this too."
        DeviceType.GNSS_ANOMALY -> "GPS signals looked unusual. Buildings and being indoors are the usual cause. It is not proof of an attack."
        DeviceType.RING_DOORBELL,
        DeviceType.NEST_CAMERA,
        DeviceType.WYZE_CAMERA,
        DeviceType.ARLO_CAMERA,
        DeviceType.EUFY_CAMERA,
        DeviceType.BLINK_CAMERA ->
            "This home camera may record people who pass by. They are common in neighborhoods."
        DeviceType.AMAZON_SIDEWALK -> "This Amazon device shares a small network with others nearby. It is common in homes."
        DeviceType.SIMPLISAFE_DEVICE,
        DeviceType.ADT_DEVICE,
        DeviceType.VIVINT_DEVICE -> "This belongs to a home alarm system. It may include cameras."
        DeviceType.BLUETOOTH_BEACON,
        DeviceType.RETAIL_TRACKER -> "Shops and venues use these so that apps can tell where you are inside. It does nothing unless an app on your phone listens for it."
        DeviceType.CROWD_ANALYTICS -> "This counts people by noticing their phones. It usually does not know who you are."
        DeviceType.FACIAL_RECOGNITION -> "This looks like a door terminal of a maker of face recognition. It may also only read cards or fingerprints."
        DeviceType.CLEARVIEW_AI -> "This system may match faces on camera to names."
        DeviceType.SPEED_CAMERA,
        DeviceType.RED_LIGHT_CAMERA -> "This camera photographs cars that break a traffic rule. It does not access your phone."
        DeviceType.TOLL_READER -> "This reads toll tags in passing cars, and sometimes license plates."
        DeviceType.TRAFFIC_SENSOR -> "This measures traffic. Some sensors count phones to do it."
        DeviceType.CELLEBRITE_FORENSICS,
        DeviceType.GRAYKEY_DEVICE ->
            "This tool copies data from phones, usually for the police. It needs your phone in hand. It does not work from a distance."
        DeviceType.WIFI_PINEAPPLE,
        DeviceType.PACKET_SNIFFER,
        DeviceType.MAN_IN_MIDDLE -> "This can be used to read what phones and laptops send over Wi-Fi. Security testers use the same tools."
        DeviceType.FLIPPER_ZERO,
        DeviceType.HACKRF_SDR,
        DeviceType.GENERIC_HACKING_TOOL ->
            "This gadget can copy or send radio signals. Many owners are hobbyists. Some use it to cause trouble."
        DeviceType.FLIPPER_ZERO_SPAM -> "Someone is sending fake connection requests to phones nearby. It is annoying, and it does not give them access."
        DeviceType.PROXMARK -> "This tool can copy some key cards and badges from very close by."
        DeviceType.USB_RUBBER_DUCKY,
        DeviceType.LAN_TURTLE,
        DeviceType.BASH_BUNNY,
        DeviceType.KEYCROC,
        DeviceType.SHARK_JACK,
        DeviceType.SCREEN_CRAB ->
            "This tool attacks computers it is plugged into. It is a risk only to devices it is connected to."
        DeviceType.THERMAL_CAMERA -> "This camera sees heat, so it can spot people in the dark."
        DeviceType.NIGHT_VISION -> "This device can see people in the dark."
        DeviceType.UNKNOWN_SURVEILLANCE -> "This has some signs of surveillance equipment. We can't tell what it is."
    }
}
