package com.flockyou.data.model

import com.flockyou.data.model.DetectionPatterns.AntiStalkingFeatures
import com.flockyou.data.model.DetectionPatterns.MacPrefix
import com.flockyou.data.model.DetectionPatterns.NetworkType
import com.flockyou.data.model.DetectionPatterns.PhysicalCharacteristics
import com.flockyou.data.model.DetectionPatterns.RavenServiceInfo
import com.flockyou.data.model.DetectionPatterns.StalkingRisk
import com.flockyou.data.model.DetectionPatterns.TrackerModel
import com.flockyou.data.model.DetectionPatterns.TrackerSpecification
import java.util.UUID

/**
 * Identity lookup tables of [DetectionPatterns]: tracker specifications, Raven service UUIDs,
 * MAC OUI prefixes and the OUI manufacturer map. Extracted for file-size management;
 * [DetectionPatterns] exposes them under their original names.
 */

internal val detectionPatternsTrackerSpecifications = mapOf(
    DeviceType.AIRTAG to TrackerSpecification(
        manufacturerId = 0x004C, manufacturerName = "Apple",
        models = listOf(TrackerModel("AirTag", "30ft BLE + UWB Precision Finding", "60dB", true, "CR2032", "~1 year", "31.9mm x 8mm", "11g")),
        antiStalkingFeatures = AntiStalkingFeatures(true, "iOS (auto), Android (Tracker Detect app)", true, 8..24, true, true, "NFC tap shows partial phone number and serial"),
        confirmationMethods = listOf("Use Apple 'Tracker Detect' app (free on Android)", "NFC tap AirTag to see owner info and serial", "Wait for automatic sound (8-24 hours)", "iPhone: 'AirTag Found Moving With You' notification", "Search: bags, car wheel wells, jacket pockets, phone cases", "iPhone 11+: Use Precision Finding"),
        physicalCharacteristics = PhysicalCharacteristics("Circular disc, white/silver", listOf("Car wheel wells", "Bag pockets/lining", "Jacket pockets", "Phone cases", "Keychains", "Shoes", "OBD-II port area", "Under car seats", "Luggage"), "Apple logo, silver back, quarter-sized", true),
        networkType = NetworkType.APPLE_FIND_MY, stalkingRisk = StalkingRisk.HIGH
    ),
    DeviceType.TILE_TRACKER to TrackerSpecification(
        manufacturerId = 0x067C, manufacturerName = "Tile (Life360)",
        models = listOf(
            TrackerModel("Tile Pro", "400ft", "Loudest", false, "CR2032", "~1 year", "42x42x6.5mm", "12g"),
            TrackerModel("Tile Mate", "250ft", "Medium", false, "CR1632", "~3 years", "38x38x7.2mm", "7.5g"),
            TrackerModel("Tile Slim", "250ft", "Medium", false, "Non-replaceable", "~3 years", "86x54x2.5mm (credit card)", "14g"),
            TrackerModel("Tile Sticker", "150ft", "Quietest", false, "Non-replaceable", "~3 years", "27mm x 7.3mm", "5g")
        ),
        antiStalkingFeatures = AntiStalkingFeatures(false, "None (opt-in Scan and Secure only)", false, null, true, false, "No owner info - must contact Tile/police"),
        confirmationMethods = listOf("Use Tile 'Scan and Secure' feature (opt-in)", "Tiles do NOT auto-alert like AirTags", "Press Tile button 3x to make it ring", "Tile Slim is credit-card sized - check wallets", "No NFC - cannot tap to identify"),
        physicalCharacteristics = PhysicalCharacteristics("Square/Card/Circular", listOf("Wallets (Slim)", "Key rings", "Bag pockets", "Stuck to objects (Sticker)", "Car interior", "Coat linings"), "Tile 'T' logo, white/black, button on side", false),
        networkType = NetworkType.TILE_NETWORK, stalkingRisk = StalkingRisk.CRITICAL
    ),
    DeviceType.SAMSUNG_SMARTTAG to TrackerSpecification(
        manufacturerId = 0x0075, manufacturerName = "Samsung",
        models = listOf(
            TrackerModel("SmartTag", "390ft", "89dB", false, "CR2032", "~300 days", "39x39x9.9mm", "13g"),
            TrackerModel("SmartTag+", "390ft + UWB", "89dB", true, "CR2032", "~165 days", "39x39x9.9mm", "13g"),
            TrackerModel("SmartTag2", "390ft + UWB", "Medium", true, "CR2032", "~500 days", "45x45x9mm", "14.5g")
        ),
        antiStalkingFeatures = AntiStalkingFeatures(true, "Samsung Galaxy with SmartThings", true, 8..24, true, false, "Samsung provides to law enforcement with warrant"),
        confirmationMethods = listOf("Galaxy: 'Unknown Tag Detected' auto-alerts", "Use SmartThings app to scan", "Non-Galaxy: 'SmartThings Find' app", "Press button to ring", "SmartTag+ AR finder on Galaxy"),
        physicalCharacteristics = PhysicalCharacteristics("Rounded square with keyring hole", listOf("Keychains", "Bags/pockets", "Car interior", "Pet collars", "Luggage"), "Samsung logo, button on front", false),
        networkType = NetworkType.SAMSUNG_SMARTTHINGS, stalkingRisk = StalkingRisk.MEDIUM
    ),
    DeviceType.GENERIC_BLE_TRACKER to TrackerSpecification(
        manufacturerId = 0x0000, manufacturerName = "Various (Chipolo, Eufy, Pebblebee, etc.)",
        models = listOf(
            TrackerModel("Chipolo ONE Spot", "200ft + Find My", "120dB (loudest)", false, "CR2032", "~2 years", "37.9x6.4mm", "8g"),
            TrackerModel("Eufy SmartTrack Link", "262ft + Find My", "Moderate", false, "CR2032", "~1 year", "37x37x6.5mm", "10g"),
            TrackerModel("Pebblebee Clip/Card", "500ft", "Moderate", false, "USB rechargeable", "~6 months", "Varies", "~10g"),
            TrackerModel("AliExpress Generic", "100-200ft", "Usually quiet", false, "CR2032", "6-12 months", "Varies", "5-15g")
        ),
        antiStalkingFeatures = AntiStalkingFeatures(true, "iOS (Find My compatible)", true, 8..24, true, false, "Contact manufacturer or law enforcement"),
        confirmationMethods = listOf("Find My compatible: iPhone alerts", "Use manufacturer's app", "Press button to ring (if present)", "Generic AliExpress trackers often have NO anti-stalking"),
        physicalCharacteristics = PhysicalCharacteristics("Varies: circular, square, card", listOf("Bags, car, clothes", "Pet collars", "Wallets (card type)"), "Brand logo, plastic, button for ring", false),
        networkType = NetworkType.APPLE_FIND_MY, stalkingRisk = StalkingRisk.HIGH
    )
)

internal val detectionPatternsRavenServiceUuids = listOf(
    RavenServiceInfo(
        uuid = UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb"),
        name = "Device Information",
        description = "Standard BLE Device Information Service",
        dataExposed = "Serial number, model number, firmware version, manufacturer",
        firmwareVersions = listOf("1.1.x", "1.2.x", "1.3.x")
    ),
    RavenServiceInfo(
        uuid = UUID.fromString("00003100-0000-1000-8000-00805f9b34fb"),
        name = "GPS Location",
        description = "Real-time GPS coordinates of the device",
        dataExposed = "Latitude, longitude, altitude, GPS fix status",
        firmwareVersions = listOf("1.2.x", "1.3.x")
    ),
    RavenServiceInfo(
        uuid = UUID.fromString("00003200-0000-1000-8000-00805f9b34fb"),
        name = "Power Management",
        description = "Battery and solar panel status",
        dataExposed = "Battery level, charging status, solar input voltage",
        firmwareVersions = listOf("1.2.x", "1.3.x")
    ),
    RavenServiceInfo(
        uuid = UUID.fromString("00003300-0000-1000-8000-00805f9b34fb"),
        name = "Network Status",
        description = "Cellular and WiFi connectivity info",
        dataExposed = "LTE signal strength, carrier, data usage, WiFi status",
        firmwareVersions = listOf("1.2.x", "1.3.x")
    ),
    RavenServiceInfo(
        uuid = UUID.fromString("00003400-0000-1000-8000-00805f9b34fb"),
        name = "Upload Statistics",
        description = "Data transmission metrics",
        dataExposed = "Bytes uploaded, detection count, last upload time",
        firmwareVersions = listOf("1.3.x")
    ),
    RavenServiceInfo(
        uuid = UUID.fromString("00003500-0000-1000-8000-00805f9b34fb"),
        name = "Error/Diagnostics",
        description = "System diagnostics and error logs",
        dataExposed = "Error codes, system health, diagnostic data",
        firmwareVersions = listOf("1.3.x")
    ),
    // Legacy services (firmware 1.1.x)
    RavenServiceInfo(
        uuid = UUID.fromString("00001809-0000-1000-8000-00805f9b34fb"),
        name = "Health Thermometer (Legacy)",
        description = "Repurposed standard BLE service",
        dataExposed = "Device temperature, environmental data",
        firmwareVersions = listOf("1.1.x")
    ),
    RavenServiceInfo(
        uuid = UUID.fromString("00001819-0000-1000-8000-00805f9b34fb"),
        name = "Location/Navigation (Legacy)",
        description = "Repurposed standard BLE location service",
        dataExposed = "Basic location data",
        firmwareVersions = listOf("1.1.x")
    )
)

internal val detectionPatternsMacPrefixes = listOf(
    // 50:29:4D is field-observed on Flock cameras. It was labelled Quectel, but the IEEE
    // registry (bundled assets/oui.csv) assigns it to Nanjing IoT Sensor Technology.
    MacPrefix("50:29:4D", DeviceType.FLOCK_SAFETY_CAMERA, "Nanjing IoT Sensor Technology", 70,
        "Embedded IoT module vendor - prefix field-observed on Flock cameras"),
    // "86:25:19" was listed here as Quectel. It is a locally-administered address (not an
    // IEEE assignment); its universal form 84:25:19 is Samsung Electronics, i.e. Samsung
    // phone hotspots / Wi-Fi Direct, which were being reported as Flock cameras. Removed.

    // Flock Safety's own IEEE MA-L assignment (standards-oui.ieee.org, bundled assets/oui.csv)
    MacPrefix("B4:1E:52", DeviceType.FLOCK_SAFETY_CAMERA, "Flock Safety", 90,
        "Flock Safety registered OUI"),

    // Telit - Another common IoT/LTE modem maker. OUIs from the IEEE registry (bundled
    // assets/oui.csv, "Telit Communication s.p.a"). The prefixes listed here before as Telit
    // were not Telit: D8:C7:71 is Huawei (phones/routers, removed) and 00:14:2D is Toradex.
    MacPrefix("00:21:7E", DeviceType.UNKNOWN_SURVEILLANCE, "Telit (LTE Modem)", 65,
        "Telit cellular modem - used in IoT surveillance"),
    MacPrefix("48:02:AF", DeviceType.UNKNOWN_SURVEILLANCE, "Telit (LTE Modem)", 65,
        "Telit cellular modem - used in IoT surveillance"),
    MacPrefix("9C:BA:C9", DeviceType.UNKNOWN_SURVEILLANCE, "Telit (LTE Modem)", 65,
        "Telit cellular modem - used in IoT surveillance"),
    // Toradex (IEEE assets/oui.csv): embedded computer-on-modules used in IoT equipment
    MacPrefix("00:14:2D", DeviceType.UNKNOWN_SURVEILLANCE, "Toradex (Embedded Module)", 65,
        "Toradex embedded module - used in IoT equipment"),

    // ==================== Fleet Vehicle OUIs (Police Car WiFi APs) ====================
    // The scores below are for a corroborated match. These vendors' routers also run shops,
    // kiosks, buses and signage, so for WiFi the OUI alone is scored LOW unless a vehicle
    // SSID or movement backs it up (service/RogueWifiVehicleRules.kt, WifiDetectionHandler).
    // Sierra Wireless - Common in police/fleet vehicles
    // Removed, wrong vendor in the bundled IEEE list (assets/oui.csv): "00:0E:8E" is SparkLAN
    // Communications and "00:11:75" is Intel (laptop WiFi cards), neither is Sierra Wireless.
    // 00:14:3E is AirLink Communications, which Sierra Wireless bought (AirLink routers).
    MacPrefix("00:14:3E", DeviceType.FLEET_VEHICLE, "Sierra Wireless", 80,
        "Sierra Wireless modem - IoT/M2M/fleet applications"),
    MacPrefix("00:A0:D5", DeviceType.FLEET_VEHICLE, "Sierra Wireless", 80,
        "Sierra Wireless cellular module"),

    // Cradlepoint - Popular for mobile command/surveillance vehicles
    MacPrefix("00:30:44", DeviceType.FLEET_VEHICLE, "Cradlepoint", 85,
        "Cradlepoint - mobile router common in police/emergency vehicles"),
    // Removed, wrong vendor in the bundled IEEE list: "00:10:8B" is Laseranimation Sollinger
    // and "EC:F4:51" is Arcadyan (ISP home gateways). 00:30:44 is Cradlepoint's only MA-L.

    // Digi International - Fleet telematics
    MacPrefix("00:40:9D", DeviceType.FLEET_VEHICLE, "Digi International", 75,
        "Digi - fleet telematics and mobile connectivity"),

    // CalAmp - Vehicle tracking and fleet management. IEEE assets/oui.csv assigns 00:0A:99
    // to "Calamp Wireless Networks Inc"; 00:07:F9 (listed here before) is Sensaphone.
    MacPrefix("00:0A:99", DeviceType.FLEET_VEHICLE, "CalAmp", 80,
        "CalAmp - vehicle tracking and fleet management"),

    // Listed as Geotab, but the IEEE registry assigns 00:1E:C0 to Microchip Technology
    // (embedded Wi-Fi modules used by many products, fleet telematics among them).
    // Kept as a fleet indicator with the correct vendor name.
    MacPrefix("00:1E:C0", DeviceType.FLEET_VEHICLE, "Microchip Technology (Wi-Fi module)", 75,
        "Microchip Wi-Fi module - used in fleet telematics devices and other embedded equipment"),

    // u-blox - GPS/cellular modules
    MacPrefix("D4:CA:6E", DeviceType.UNKNOWN_SURVEILLANCE, "u-blox", 60,
        "u-blox cellular/GPS module"),

    // Raspberry Pi (used in DIY/prototype ALPR)
    MacPrefix("B8:27:EB", DeviceType.UNKNOWN_SURVEILLANCE, "Raspberry Pi", 50,
        "Raspberry Pi - potential DIY ALPR system"),
    MacPrefix("DC:A6:32", DeviceType.UNKNOWN_SURVEILLANCE, "Raspberry Pi", 50,
        "Raspberry Pi 4 - potential DIY surveillance"),
    MacPrefix("E4:5F:01", DeviceType.UNKNOWN_SURVEILLANCE, "Raspberry Pi", 50,
        "Raspberry Pi - IoT device"),

    // ==================== Axon / Body Camera Manufacturer OUIs ====================
    // Axon Enterprise, Inc. (formerly TASER International): IEEE MA-L 00-25-DF in the bundled
    // list (assets/oui.csv). The vendor's own block, so a public address in it is Axon equipment.
    MacPrefix("00:25:DF", DeviceType.AXON_POLICE_TECH, "Axon Enterprise", 85,
        "Axon Enterprise address block - body camera, in-car camera or Signal unit"),
    // The registry lists D8-1F-65 only as "Private", so the link to Axon is a field observation:
    // nine addresses that also sent an Axon identifier, five seen to be body cameras (soyboitech
    // all-cameras-are-beacons). Below Axon's registered block, and typed BODY_CAMERA so that a
    // burst from it is not "confirmed Axon" on this address alone (AxonSpikeEvidence).
    MacPrefix("D8:1F:65", DeviceType.BODY_CAMERA, "Axon (field observation)", 65,
        "Address block seen on Axon body cameras - registered as \"Private\", so the maker is not confirmed"),
    // Makers that sell mainly to police. Registry names in assets/oui.csv: "ShotSpotter, Inc.",
    // "Digital Ally, Inc.", "Utility, Inc". The selection follows OVERWATCH (KaraZajac,
    // BSD-3-Clause, SOURCES.md) and, for Utility, ten captured remotes listed by
    // all-cameras-are-beacons. A block names the maker of the radio, never who is carrying it;
    // none was checked against a real device here, so all but the sensor maker stay MEDIUM.
    MacPrefix("D4:11:D6", DeviceType.SHOTSPOTTER, "ShotSpotter (SoundThinking)", 70,
        "ShotSpotter address block - maker of acoustic gunshot sensors"),
    MacPrefix("00:23:BD", DeviceType.BODY_CAMERA, "Digital Ally", 65,
        "Digital Ally address block - maker of body and in-car cameras"),
    MacPrefix("00:09:BC", DeviceType.BODY_CAMERA, "Utility, Inc.", 65,
        "Utility, Inc. address block - maker of BodyWorn cameras, their remotes and in-car video"),
    MacPrefix("00:16:ED", DeviceType.BODY_CAMERA, "Utility, Inc.", 65,
        "Utility, Inc. address block - maker of BodyWorn cameras, their remotes and in-car video"),
    // A 28-bit (MA-M) block: the rest of 58:E8:76 belongs to other companies, so all seven hex
    // digits are matched. The bundled registry has MA-L rows only; this one is taken from the
    // vendor list of RFSentinel (CIS-C0, GPL-3.0: "58E876C Kustom Signals Inc") and OVERWATCH.
    MacPrefix("58:E8:76:C", DeviceType.POLICE_VEHICLE, "Kustom Signals", 60,
        "Kustom Signals address block - maker of traffic radar, lidar and in-car video"),
    // Nordic Semiconductor ASA: IEEE MA-L F4-CE-36 (assets/oui.csv). A BLE chip maker, not a
    // police vendor: the block is on any product that ships with a Nordic-assigned address.
    // It was listed as AXON_POLICE_TECH at 75, so every such gadget became "Axon Police Tech,
    // High, surveillance device confirmed" (three rows on a Pixel 9 Pro XL, 2026-12-12 and
    // 2026-12-15, each a single sighting weaker than -85 dBm, while Axon's own block above was
    // not in the table at all). Kept as a low-rated unknown device so it is still recorded and
    // visible, without naming a vendor the address does not prove.
    MacPrefix("F4:CE:36", DeviceType.UNKNOWN_SURVEILLANCE, "Nordic Semiconductor", 35,
        "Nordic Semiconductor BLE chip address - many kinds of product, not evidence of police equipment"),
    // Removed: "C0:A5:3E" and "F0:5C:D5" are Apple in the bundled IEEE list, not Nordic. They
    // labelled iPhones and Macs as Axon police equipment.

    // Texas Instruments - used in some body cameras
    MacPrefix("D0:39:72", DeviceType.BODY_CAMERA, "Texas Instruments", 65,
        "TI BLE module - potential body camera"),

    // Dialog Semiconductor - BLE chips in wearables/cameras
    MacPrefix("80:EA:CA", DeviceType.BODY_CAMERA, "Dialog Semiconductor", 60,
        "Dialog Semiconductor - BLE wearable/camera")
)

internal val detectionPatternsOuiManufacturers = mapOf(
    "00:00:0C" to "Cisco",
    "00:01:42" to "Cisco",
    "00:0C:29" to "VMware",
    "00:0D:3A" to "Microsoft",
    "00:14:22" to "Dell",
    "00:17:88" to "Philips",
    "00:1A:11" to "Google",
    "00:1E:C2" to "Apple",
    "00:23:32" to "Apple",
    "00:25:00" to "Apple",
    "00:26:BB" to "Apple",
    "00:50:56" to "VMware",
    "08:00:27" to "Oracle VirtualBox",
    "14:13:46" to "Skyworth",
    "18:65:90" to "Apple",
    "28:6A:B8" to "Apple",
    "2C:BE:08" to "Apple",
    "34:23:BA" to "Samsung Electro-Mechanics",
    "38:F9:D3" to "Apple",
    "3C:06:30" to "Apple",
    "40:4E:36" to "HTC",
    "44:D9:E7" to "Ubiquiti",
    "50:29:4D" to "Nanjing IoT Sensor Technology",
    "54:60:09" to "Google",
    "58:CB:52" to "Google",
    "5C:CF:7F" to "Espressif",
    "60:01:94" to "Espressif",
    "70:B3:D5" to "IEEE Registration",
    "78:4F:43" to "Apple",
    "84:D8:1B" to "TP-Link",
    "88:E9:FE" to "Apple",
    "8C:85:90" to "Apple",
    "94:65:2D" to "OnePlus",
    "98:D6:F7" to "LG",
    "9C:8E:99" to "Hewlett Packard",
    "A4:77:33" to "Google",
    "AC:37:43" to "HTC",
    "B0:34:95" to "Apple",
    "B4:F1:DA" to "LG",
    "B8:27:EB" to "Raspberry Pi",
    "BC:83:85" to "Microsoft",
    "C0:EE:FB" to "OnePlus",
    "C8:3D:D4" to "CyberTAN",
    "CC:46:D6" to "Cisco",
    "D0:03:4B" to "Apple",
    "D4:61:9D" to "Apple",
    "D4:CA:6E" to "u-blox",
    "D8:C7:71" to "Huawei",
    "DC:A6:32" to "Raspberry Pi",
    "E0:5F:45" to "Apple",
    "E4:5F:01" to "Raspberry Pi",
    "EC:85:2F" to "Apple",
    "F0:18:98" to "Apple",
    "F4:F5:D8" to "Google",
    "F8:1A:67" to "TP-Link",
    "FC:A1:3E" to "Samsung"
)
