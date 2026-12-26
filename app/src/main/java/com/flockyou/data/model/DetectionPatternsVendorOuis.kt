package com.flockyou.data.model

import com.flockyou.data.model.DetectionPatterns.MacPrefix

/**
 * Vendor MAC OUI prefixes for surveillance camera makers, non-Flock ALPR vendors, camera smart
 * glasses and Amazon Sidewalk-capable Ring/Blink hardware.
 *
 * Every prefix here is an MA-L assignment taken from the IEEE registry as bundled in
 * app/src/main/assets/oui.csv (standards-oui.ieee.org); the organization name in each comment is
 * the registry's "Organization Name". [DetectionPatterns.macPrefixes] appends this list after the
 * hand-curated entries in DetectionPatternsIdentityTables.kt, so those keep precedence.
 *
 * Deliberately left out (cannot be tied to the device class from the registry alone):
 * - Amazon Technologies Inc. (207 OUIs: Kindle, Fire TV, Echo and more) and eero inc. (home routers)
 * - Elsag Datamat / Selex Communications / Leonardo UK: legacy defence/IT assignments, not ELSAG ALPR
 * - GENETEC Corporation (00:0A:B1): a Japanese company unrelated to Genetec Inc.
 * - Hanwha NxMD (Thailand): not identifiable as Hanwha Vision camera hardware
 * - Facebook Inc / Oculus VR: older VR / Portal hardware
 * - No IEEE assignment exists for Vigilant, Rekor, Snap Inc. or ELSAG North America.
 */
private class OuiGroup(
    val manufacturer: String,
    val deviceType: DeviceType,
    val threatScore: Int,
    val description: String,
    val prefixes: List<String>
)

private const val PTZ_MAKER = "Address of a maker of steerable (PTZ) cameras (IEEE OUI) - usually conference room or studio equipment"
private const val BIOMETRIC_MAKER = "Address of a maker of face, fingerprint and card terminals for doors (IEEE OUI) - the product is not known"
private const val COUNTS_PHONES = "Address of a maker of travel-time readers, which recognise passing phones by their Bluetooth or Wi-Fi address (IEEE OUI)"
private const val ROAD_MAKER = "Address of a maker of traffic sensors and signal equipment (IEEE OUI) - the product is not known"

private val vendorOuiGroups = listOf(
    // ==================== Enterprise / IP surveillance cameras ====================
    // "Hangzhou Hikvision Digital Technology Co.,Ltd." (84) + "Prama Hikvision India Private Limited" (2)
    OuiGroup(
        "Hikvision", DeviceType.CCTV_CAMERA, 45,
        "Hikvision IP camera / NVR (Hikvision IEEE OUI)",
        listOf(
            "00:BC:99", "04:03:12", "04:EE:CD", "08:3B:C1", "08:54:11", "08:A1:89", "08:CC:81", "0C:75:D2",
            "10:12:FB", "18:68:CB", "18:80:25", "24:0F:9B", "24:28:FD", "24:32:AE", "24:48:45", "28:57:BE",
            "2C:A5:9C", "34:09:62", "3C:1B:F8", "40:AC:BF", "40:B5:70", "44:19:B6", "44:47:CC", "44:A6:42",
            "48:78:5B", "4C:1F:86", "4C:62:DF", "4C:BD:8F", "4C:F5:DC", "50:E5:38", "54:8C:81", "54:C4:15",
            "58:03:FB", "58:50:ED", "5C:34:5B", "64:DB:8B", "68:6D:BC", "74:3F:C2", "80:48:9F", "80:7C:62",
            "80:BE:AF", "80:F5:AE", "84:94:59", "84:9A:40", "88:DE:39", "8C:22:D2", "8C:E7:48", "94:E1:AC",
            "98:8B:0A", "98:9D:E5", "98:DF:82", "98:F1:12", "A0:FF:0C", "A4:14:37", "A4:29:02", "A4:4B:D9",
            "A4:A4:59", "A4:D5:C2", "AC:B9:2F", "AC:CB:51", "B0:FF:0D", "B4:A3:82", "BC:5E:33", "BC:9B:5E",
            "BC:AD:28", "BC:BA:C2", "C0:51:7E", "C0:56:E3", "C0:6D:ED", "C4:2F:90", "C8:A7:02", "CC:13:F3",
            "D4:E8:53", "DC:07:F8", "DC:D2:6A", "E0:BA:AD", "E0:CA:3C", "E0:DF:13", "E4:D5:8B", "E8:A0:ED",
            "EC:A9:71", "EC:C8:9C", "F8:4D:FC", "FC:9F:FD",
            "24:B1:05", "BC:29:78"
        )
    ),
    // "Hangzhou Ezviz Software Co.,Ltd." - Hikvision's consumer camera brand
    OuiGroup(
        "EZVIZ (Hikvision)", DeviceType.CCTV_CAMERA, 40,
        "EZVIZ camera (Hikvision consumer brand, IEEE OUI)",
        listOf(
            "08:53:B1", "0C:A6:4C", "20:BB:BC", "34:C6:DD", "38:F2:5D", "54:D6:0D", "58:8F:CF", "64:24:4D",
            "64:F2:FB", "78:A6:A0", "78:C1:AE", "94:EC:13", "AC:1C:26", "EC:97:E0", "F4:70:18", "FC:24:22"
        )
    ),
    // "Zhejiang Dahua Technology Co., Ltd." / "ZHEJIANG DAHUA TECHNOLOGYCO.,LTD" / "ZHEJIANG DAHUA ZHILIAN CO.,LTD"
    OuiGroup(
        "Dahua", DeviceType.CCTV_CAMERA, 45,
        "Dahua IP camera / NVR (Dahua IEEE OUI)",
        listOf(
            "08:ED:ED", "14:A7:8B", "20:2C:05", "24:52:6A", "30:DD:AA", "38:AF:29", "3C:E3:6B", "3C:EF:8C",
            "40:12:33", "40:7A:A4", "4C:11:BF", "4C:99:E8", "5C:F5:1A", "64:FD:29", "6C:1C:71", "74:C9:29",
            "8C:E9:B4", "90:02:A9", "98:F9:CC", "9C:14:63", "A0:BD:1D", "A8:CA:87", "B4:4C:3B", "BC:32:5F",
            "C0:39:5A", "C4:AA:C4", "D4:43:0E", "E0:2E:FE", "E0:50:8B", "E4:24:6C", "F4:B1:C2", "F8:CE:07",
            "FC:5F:49", "FC:B6:9D"
        )
    ),
    // "Axis Communications AB"
    OuiGroup(
        "Axis Communications", DeviceType.CCTV_CAMERA, 45,
        "Axis network camera (Axis IEEE OUI)",
        listOf("00:40:8C", "AC:CC:8E", "B8:A4:4F", "E8:27:25")
    ),
    // "Verkada Inc" - cloud cameras with face search / people analytics
    OuiGroup(
        "Verkada", DeviceType.CCTV_CAMERA, 50,
        "Verkada cloud camera / access control (Verkada IEEE OUI)",
        listOf("E0:A7:00")
    ),
    // "Avigilon Alta" (Motorola Solutions cloud video / access control)
    OuiGroup(
        "Avigilon Alta (Motorola Solutions)", DeviceType.CCTV_CAMERA, 45,
        "Avigilon Alta cloud video / access control (IEEE OUI)",
        listOf("70:1A:D5")
    ),
    // "HANWHA VISION VIETNAM COMPANY LIMITED", "Hanwha Vision VietNam", "SAMSUNG TECHWIN CO.,LTD" (Hanwha's predecessor)
    OuiGroup(
        "Hanwha Vision (Wisenet)", DeviceType.CCTV_CAMERA, 45,
        "Hanwha Vision / Samsung Techwin camera (IEEE OUI)",
        listOf("44:B4:23", "E4:30:22", "00:09:18")
    ),
    // "Zhejiang Uniview Technologies Co.,Ltd."
    OuiGroup(
        "Uniview", DeviceType.CCTV_CAMERA, 45,
        "Uniview IP camera / NVR (IEEE OUI)",
        listOf("14:BA:88", "48:EA:63", "6C:F1:7E", "88:26:3F", "C4:79:05")
    ),
    // "Tiandy Technologies Co.,LTD"
    OuiGroup(
        "Tiandy", DeviceType.CCTV_CAMERA, 45,
        "Tiandy IP camera (IEEE OUI)",
        listOf("3C:DA:6D", "BC:51:6C", "E4:E6:6C")
    ),
    // "Mobotix AG", "Vivotek, Inc.", "Bosch Security Systems" / "Bosch Security Systems, Inc."
    OuiGroup("Mobotix", DeviceType.CCTV_CAMERA, 45, "Mobotix IP camera (IEEE OUI)", listOf("00:03:C5")),
    OuiGroup("Vivotek", DeviceType.CCTV_CAMERA, 45, "Vivotek IP camera (IEEE OUI)", listOf("00:02:D1")),
    OuiGroup(
        "Bosch Security Systems", DeviceType.CCTV_CAMERA, 40,
        "Bosch Security Systems camera / security equipment (IEEE OUI)",
        listOf("00:01:31", "00:04:63")
    ),

    // ==================== Thermal and steerable cameras (maker only: LOW) ====================
    // "FLIR Systems", "FLIR Systems Inc" - thermal cameras of every kind; not FLIR Radiation (00:13:56)
    OuiGroup(
        "FLIR", DeviceType.THERMAL_CAMERA, 35,
        "FLIR hardware (IEEE OUI) - names the maker of thermal cameras, not the product",
        listOf("00:40:7F", "00:1B:D8")
    ),
    // "IRay Technology Co., Ltd." (Yantai), maker of InfiRay optics and thermal modules. Not "iRay Technology
    // Company Limited" (E0:79:C4, Shanghai), an X-ray detector maker
    OuiGroup(
        "IRay (InfiRay)", DeviceType.THERMAL_CAMERA, 35,
        "IRay hardware (IEEE OUI) - names a maker of thermal cameras and modules, not the product",
        listOf("64:5E:2C", "90:74:9D")
    ),
    // "Avonic", "Vaddio", "Lumens Digital Optics Inc.", "ValueHD Corporation", "Minrray Industry Co.,Ltd ": makers of
    // remote-controlled cameras, mostly for meeting rooms, lecture halls and studios. LOW: the maker only, and
    // several also make other video equipment
    OuiGroup("Avonic", DeviceType.PTZ_CAMERA, 35, PTZ_MAKER, listOf("98:14:D2")),
    OuiGroup("Vaddio", DeviceType.PTZ_CAMERA, 35, PTZ_MAKER, listOf("E0:F3:79")),
    OuiGroup("Lumens", DeviceType.PTZ_CAMERA, 35, PTZ_MAKER, listOf("DC:E2:AC")),
    OuiGroup("ValueHD", DeviceType.PTZ_CAMERA, 35, PTZ_MAKER, listOf("D4:E0:8E")),
    OuiGroup("Minrray", DeviceType.PTZ_CAMERA, 35, PTZ_MAKER, listOf("E4:77:D4")),

    // ==================== Face recognition and traffic (maker only: LOW) ====================
    // "Suprema Inc.", "IDEMIA PUBLIC SECURITY FRANCE", "Anviz Biometric Tech. Co., Ltd.", "CLOUDWALK TECHNOLOGY
    // CO.,LTD", "Cognitec Systems GmbH". The first three also make fingerprint and card readers. Not Akuvox and
    // 2N: mostly intercoms without face recognition
    OuiGroup("Suprema", DeviceType.FACIAL_RECOGNITION, 35, BIOMETRIC_MAKER, listOf("00:17:FC")),
    OuiGroup("IDEMIA", DeviceType.FACIAL_RECOGNITION, 35, BIOMETRIC_MAKER, listOf("00:24:AE")),
    OuiGroup("Anviz", DeviceType.FACIAL_RECOGNITION, 35, BIOMETRIC_MAKER, listOf("00:22:CA")),
    OuiGroup("CloudWalk", DeviceType.FACIAL_RECOGNITION, 35, BIOMETRIC_MAKER, listOf("00:63:DE")),
    OuiGroup("Cognitec", DeviceType.FACIAL_RECOGNITION, 35, BIOMETRIC_MAKER, listOf("3C:35:56")),
    // "TrafficCast International", "BLIP Systems": travel-time readers that recognise passing phones by their
    // Bluetooth or Wi-Fi address. "Miovision Technologies Incorporated", "Wavetronix", "NoTraffic", "Image Sensing
    // Systems, Inc.", "Iteris, Inc.", "Econolite Control Products, Inc.", "Carmanah Signs": radar and video
    // sensors, signal controllers and signs. Not "Sensys Traffic AB" (another company than Sensys Networks)
    OuiGroup("TrafficCast (BlueTOAD)", DeviceType.TRAFFIC_SENSOR, 35, COUNTS_PHONES, listOf("50:0E:6D")),
    OuiGroup("BLIP Systems (BlipTrack)", DeviceType.TRAFFIC_SENSOR, 35, COUNTS_PHONES, listOf("00:0E:A5")),
    OuiGroup("Miovision", DeviceType.TRAFFIC_SENSOR, 35, ROAD_MAKER, listOf("84:F6:FA")),
    OuiGroup("Wavetronix", DeviceType.TRAFFIC_SENSOR, 35, ROAD_MAKER, listOf("1C:C1:1A")),
    OuiGroup("NoTraffic", DeviceType.TRAFFIC_SENSOR, 35, ROAD_MAKER, listOf("44:6D:05")),
    OuiGroup("Image Sensing Systems (Autoscope)", DeviceType.TRAFFIC_SENSOR, 35, ROAD_MAKER, listOf("00:17:20")),
    OuiGroup("Iteris", DeviceType.TRAFFIC_SENSOR, 35, ROAD_MAKER, listOf("00:14:7B")),
    OuiGroup("Econolite", DeviceType.TRAFFIC_SENSOR, 35, ROAD_MAKER, listOf("00:04:81")),
    OuiGroup("Carmanah Signs", DeviceType.TRAFFIC_SENSOR, 35, ROAD_MAKER, listOf("50:C0:06")),

    // ==================== ALPR vendors other than Flock ====================
    // "Tattile SRL" - Italian ANPR/ALPR and traffic camera maker
    OuiGroup(
        "Tattile", DeviceType.LICENSE_PLATE_READER, 70,
        "Tattile ANPR/ALPR camera (IEEE OUI)",
        listOf("00:00:A5", "00:20:31", "00:20:B3", "00:40:75", "00:40:8E", "00:60:4F", "00:80:46", "00:90:43", "00:90:8B", "00:A0:80")
    ),
    // "Adaptive Recognition Hungary, Inc" - Carmen ANPR cameras
    OuiGroup(
        "Adaptive Recognition (Carmen ANPR)", DeviceType.LICENSE_PLATE_READER, 70,
        "Adaptive Recognition ANPR camera (IEEE OUI)",
        listOf("00:1D:4D")
    ),
    // "Genetec Inc." - AutoVu SharpV/SharpZ ALPR, also Security Center appliances
    OuiGroup(
        "Genetec (AutoVu)", DeviceType.LICENSE_PLATE_READER, 60,
        "Genetec hardware - AutoVu ALPR camera or Security Center appliance (IEEE OUI)",
        listOf("00:BF:15", "0C:BF:15")
    ),
    // "Neology" - took over the 3M ALPR (PIPS) and tolling business
    OuiGroup(
        "Neology", DeviceType.LICENSE_PLATE_READER, 60,
        "Neology ALPR / tolling reader (IEEE OUI)",
        listOf("00:17:3D")
    ),
    // "Ubicquia LLC" (bundled assets/oui.csv, MA-L 947BBE) - streetlight-mounted smart-city nodes.
    // UbiHub models carry cameras with licence plate recognition and a public WiFi access
    // point; UbiCell models only control the lamp. The prefix says a node is here, not which
    // model, so it is MEDIUM. A drive passed ten mapped Ubicquia streetlight ALPRs unseen.
    OuiGroup(
        "Ubicquia", DeviceType.LICENSE_PLATE_READER, 55,
        "Ubicquia streetlight node (IEEE OUI) - UbiHub models carry cameras and plate readers",
        listOf("94:7B:BE")
    ),
    // "Motorola Solutions Inc." / "MOTOROLA SOLUTIONS MALAYSIA SDN. BHD." - radios, body/in-car
    // video and Vigilant ALPR hardware. (Motorola Mobility phones are a separate registry entry.)
    // Lowered 65 -> 45: the block names the maker. In one project's captures all 27 indoor hits
    // were building equipment; only its 6 roadside hits were at police scenes (soyboitech
    // all-cameras-are-beacons). Police gear is still caught by its Wi-Fi and Bluetooth names.
    OuiGroup(
        "Motorola Solutions", DeviceType.MOTOROLA_POLICE_TECH, 45,
        "Motorola Solutions hardware (IEEE OUI) - names the maker, not a police user: radios, video or building equipment",
        listOf("00:04:7D", "00:18:85", "00:1F:92", "4C:CC:34", "10:74:6F", "9C:86:2B", "B8:E2:8C")
    ),

    // ==================== Camera smart glasses ====================
    // "LUXOTTICA GROUP S.P.A." / "Luxottica Tristar (Dongguan) Optical Co.,Ltd" - Ray-Ban / Oakley Meta
    OuiGroup(
        "EssilorLuxottica (Ray-Ban / Oakley Meta)", DeviceType.SMART_GLASSES, 70,
        "Luxottica hardware - Ray-Ban / Oakley Meta camera glasses (IEEE OUI)",
        listOf("98:59:49", "38:47:12", "80:AA:1C")
    ),
    // "Meta Platforms, Inc." - shared by Ray-Ban/Oakley Meta glasses and Quest headsets
    OuiGroup(
        "Meta Platforms", DeviceType.SMART_GLASSES, 45,
        "Meta hardware - Ray-Ban/Oakley Meta camera glasses or a Quest headset (IEEE OUI)",
        listOf(
            "48:05:60", "50:99:03", "78:C4:FA", "80:F3:EF", "84:57:F7", "88:25:08", "94:F9:29", "B4:17:A8",
            "C0:DD:8A", "CC:A1:74", "D0:B3:C2", "D4:D6:59", "F4:4E:35"
        )
    ),

    // ==================== Amazon Sidewalk-capable home cameras ====================
    // "Ring LLC" - wired Ring Floodlight/Spotlight cams act as Sidewalk bridges
    OuiGroup(
        "Ring (Amazon)", DeviceType.RING_DOORBELL, 35,
        "Ring device (IEEE OUI) - some Ring cameras are Amazon Sidewalk bridges",
        listOf(
            "00:B4:63", "18:7F:88", "24:2B:D6", "34:3E:A4", "50:E4:67", "54:E0:19", "5C:47:5E", "64:9A:63",
            "90:48:6C", "9C:76:13", "AC:9F:C3", "C4:DB:AD", "CC:3B:FB"
        )
    ),
    // "Blink by Amazon "
    OuiGroup(
        "Blink (Amazon)", DeviceType.BLINK_CAMERA, 35,
        "Blink camera / sync module (IEEE OUI)",
        listOf("3C:A0:70", "70:AD:43", "74:13:48", "74:AB:93", "C8:19:D8", "F0:74:C1")
    )
)

internal val detectionPatternsVendorMacPrefixes: List<MacPrefix> = vendorOuiGroups.flatMap { group ->
    group.prefixes.map { prefix ->
        MacPrefix(prefix, group.deviceType, group.manufacturer, group.threatScore, group.description)
    }
}
