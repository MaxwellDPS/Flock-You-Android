package com.flockyou.detection.framework

import com.flockyou.data.model.ThreatLevel

/**
 * Comprehensive Tracker Signature Database
 *
 * Contains signatures for:
 * - BLE tracker devices (AirTag, Tile, SmartTag, etc.)
 * - Retail/advertising beacons
 * - Sub-GHz RF trackers
 * - Known surveillance devices
 *
 * This database is designed for easy maintenance and extension.
 */
object TrackerDatabase {

    // ============================================================================
    // BLE Manufacturer IDs
    // ============================================================================

    /**
     * Expanded manufacturer ID database for tracker detection
     */
    val TRACKER_MANUFACTURERS: Map<Int, TrackerManufacturerInfo> = mapOf(
        // Major consumer tracker manufacturers
        ManufacturerIds.APPLE to TrackerManufacturerInfo(
            name = "Apple",
            products = listOf("AirTag", "Find My Accessories", "iPhone", "iPad", "MacBook"),
            trackerLikelihood = 0.7f,
            notes = "AirTags use the Find My network (Apple manufacturer data type 0x12; length 0x19 when separated from owner)"
        ),
        ManufacturerIds.GOOGLE to TrackerManufacturerInfo(
            name = "Google",
            products = listOf("Pixel", "Fast Pair Devices", "Nest"),
            trackerLikelihood = 0.3f,
            notes = "Fast Pair protocol for quick pairing"
        ),
        ManufacturerIds.SAMSUNG to TrackerManufacturerInfo(
            name = "Samsung",
            products = listOf("SmartTag", "SmartTag+", "Galaxy SmartTag2"),
            trackerLikelihood = 0.8f,
            notes = "SmartThings Find network"
        ),
        ManufacturerIds.TILE to TrackerManufacturerInfo(
            name = "Tile (Life360)",
            products = listOf("Tile Mate", "Tile Pro", "Tile Slim", "Tile Sticker"),
            trackerLikelihood = 0.95f,
            notes = "Dedicated tracker devices"
        ),
        ManufacturerIds.CHIPOLO to TrackerManufacturerInfo(
            name = "Chipolo",
            products = listOf("Chipolo ONE", "Chipolo ONE Spot", "Chipolo CARD"),
            trackerLikelihood = 0.95f,
            notes = "Compatible with Find My and standalone network"
        ),
        ManufacturerIds.PEBBLEBEE to TrackerManufacturerInfo(
            name = "Pebblebee",
            products = listOf("Pebblebee Clip", "Pebblebee Card", "Pebblebee Tag"),
            trackerLikelihood = 0.95f,
            notes = "Find My compatible trackers"
        ),
        ManufacturerIds.EUFY to TrackerManufacturerInfo(
            name = "Eufy (Anker)",
            products = listOf("Eufy SmartTrack Link", "Eufy SmartTrack Card"),
            trackerLikelihood = 0.95f,
            notes = "Find My compatible trackers"
        ),
        ManufacturerIds.ORBIT to TrackerManufacturerInfo(
            name = "Orbit",
            products = listOf("Orbit Keys", "Orbit Card", "Orbit Stick-On"),
            trackerLikelihood = 0.95f,
            notes = "Standalone Bluetooth trackers"
        ),

        // Retail beacon manufacturers
        ManufacturerIds.KONTAKT_IO to TrackerManufacturerInfo(
            name = "Kontakt.io",
            products = listOf("Smart Beacon", "Asset Tag", "Portal Beam"),
            trackerLikelihood = 0.6f,
            notes = "Industrial/retail beacon solutions"
        ),
        ManufacturerIds.ESTIMOTE to TrackerManufacturerInfo(
            name = "Estimote",
            products = listOf("Proximity Beacon", "Location Beacon", "Stickers"),
            trackerLikelihood = 0.7f,
            notes = "Retail analytics and proximity marketing"
        ),
        ManufacturerIds.GIMBAL to TrackerManufacturerInfo(
            name = "Gimbal",
            products = listOf("Series 10", "Series 21", "Series 22"),
            trackerLikelihood = 0.7f,
            notes = "Location-based marketing beacons"
        ),
        ManufacturerIds.RADIUS_NETWORKS to TrackerManufacturerInfo(
            name = "Radius Networks",
            products = listOf("RadBeacon", "RadBeacon USB", "RadBeacon Dot"),
            trackerLikelihood = 0.6f,
            notes = "iBeacon and Eddystone compatible"
        ),
        ManufacturerIds.BLUVISION to TrackerManufacturerInfo(
            name = "BluVision (HID Global)",
            products = listOf("BEEKs", "BluFi"),
            trackerLikelihood = 0.6f,
            notes = "Enterprise asset tracking"
        ),

        // IoT/Smart Home
        // Amazon and Ring share company ID 0x0171: one entry (a second map entry with the
        // same key silently replaced this one).
        ManufacturerIds.AMAZON to TrackerManufacturerInfo(
            name = "Amazon / Ring",
            products = listOf(
                "Echo", "Sidewalk Bridge",
                "Ring Doorbell", "Ring Spotlight", "Ring Floodlight"
            ),
            trackerLikelihood = 0.3f,
            notes = "Amazon Sidewalk mesh network capability; Ring video doorbell and security"
        ),
        ManufacturerIds.MICROSOFT to TrackerManufacturerInfo(
            name = "Microsoft",
            products = listOf("Surface", "Xbox Controller"),
            trackerLikelihood = 0.1f,
            notes = "Swift Pair protocol"
        ),

        // Vehicle/Fleet trackers
        ManufacturerIds.GARMIN to TrackerManufacturerInfo(
            name = "Garmin",
            products = listOf("InReach", "DriveSmart", "Dash Cam"),
            trackerLikelihood = 0.3f,
            notes = "GPS tracking devices"
        ),
        ManufacturerIds.SPYTEC to TrackerManufacturerInfo(
            name = "SpyTec",
            products = listOf("GL300", "STI GL300", "M2"),
            trackerLikelihood = 0.95f,
            notes = "Dedicated GPS trackers - often used covertly"
        ),
        ManufacturerIds.BOUNCIE to TrackerManufacturerInfo(
            name = "Bouncie",
            products = listOf("GPS Car Tracker"),
            trackerLikelihood = 0.9f,
            notes = "OBD-II vehicle trackers"
        ),
        ManufacturerIds.VYNCS to TrackerManufacturerInfo(
            name = "Vyncs",
            products = listOf("GPS Tracker"),
            trackerLikelihood = 0.9f,
            notes = "Connected car tracking"
        ),

        // Security/Surveillance
        ManufacturerIds.WYZE to TrackerManufacturerInfo(
            name = "Wyze",
            products = listOf("Wyze Cam", "Wyze Lock", "Wyze Sense"),
            trackerLikelihood = 0.3f,
            notes = "Smart home security devices"
        ),
        ManufacturerIds.ARLO to TrackerManufacturerInfo(
            name = "Arlo",
            products = listOf("Arlo Pro", "Arlo Ultra", "Arlo Essential"),
            trackerLikelihood = 0.3f,
            notes = "Security camera systems"
        )
    )

    /**
     * Tracker manufacturer info
     */
    data class TrackerManufacturerInfo(
        val name: String,
        val products: List<String>,
        val trackerLikelihood: Float,  // 0-1, how likely is this a dedicated tracker
        val notes: String
    )

    // ============================================================================
    // BLE Service UUIDs for Tracker Detection
    // ============================================================================

    /**
     * Service UUIDs that indicate tracking capability
     */
    val TRACKER_SERVICE_UUIDS: Map<String, ServiceUuidInfo> = mapOf(
        // Apple Find My Network
        "7DFC9000-7D1C-4951-86AA-8D9728F8D66C" to ServiceUuidInfo(
            name = "Apple Find My Network",
            category = TrackerCategory.PERSONAL_TRACKER,
            threatLevel = ThreatLevel.HIGH,
            description = "Device participates in Apple's Find My crowdsourced tracking network"
        ),

        // Exposure Notification (Apple/Google contact tracing). This is NOT an AirTag
        // "separated from owner" signal; it was previously mislabelled as one at CRITICAL.
        "0000FD6F-0000-1000-8000-00805F9B34FB" to ServiceUuidInfo(
            name = "Exposure Notification",
            category = TrackerCategory.PERSONAL_TRACKER,
            threatLevel = ThreatLevel.INFO,
            description = "Apple/Google Exposure Notification (contact tracing) beacon - not a tracker"
        ),

        // Tile tracker
        "0000FEED-0000-1000-8000-00805F9B34FB" to ServiceUuidInfo(
            name = "Tile Tracker",
            category = TrackerCategory.PERSONAL_TRACKER,
            threatLevel = ThreatLevel.HIGH,
            description = "Tile Bluetooth tracker detected"
        ),
        // 0xFE5A was listed here as "Tile Tracker (Alt)". The Bluetooth SIG member UUID list
        // (bitbucket.org/bluetooth-SIG/public, assigned_numbers/uuids/member_uuids.yaml, read
        // 2026-12-16) assigns it to Cronologics Corporation, not Tile: removed. Tile's other
        // member UUIDs, from the same list:
        "0000FEEC-0000-1000-8000-00805F9B34FB" to ServiceUuidInfo(
            name = "Tile Tracker",
            category = TrackerCategory.PERSONAL_TRACKER,
            threatLevel = ThreatLevel.HIGH,
            description = "Tile Bluetooth tracker detected"
        ),
        "0000FD84-0000-1000-8000-00805F9B34FB" to ServiceUuidInfo(
            name = "Tile Tracker",
            category = TrackerCategory.PERSONAL_TRACKER,
            threatLevel = ThreatLevel.HIGH,
            description = "Tile Bluetooth tracker detected"
        ),

        // Samsung SmartThings
        "0000FD5A-0000-1000-8000-00805F9B34FB" to ServiceUuidInfo(
            name = "Samsung SmartTag",
            category = TrackerCategory.PERSONAL_TRACKER,
            threatLevel = ThreatLevel.HIGH,
            description = "Samsung SmartTag tracker detected"
        ),

        // Eddystone beacon
        "0000FEAA-0000-1000-8000-00805F9B34FB" to ServiceUuidInfo(
            name = "Eddystone Beacon",
            category = TrackerCategory.PROXIMITY_BEACON,
            threatLevel = ThreatLevel.MEDIUM,
            description = "Google Eddystone beacon - may be used for tracking or retail"
        ),

        // Chipolo
        "0000FE33-0000-1000-8000-00805F9B34FB" to ServiceUuidInfo(
            name = "Chipolo Tracker",
            category = TrackerCategory.PERSONAL_TRACKER,
            threatLevel = ThreatLevel.HIGH,
            description = "Chipolo Bluetooth tracker detected"
        ),

        // Amazon Sidewalk
        "0000FE52-0000-1000-8000-00805F9B34FB" to ServiceUuidInfo(
            name = "Amazon Sidewalk",
            category = TrackerCategory.PROXIMITY_BEACON,
            threatLevel = ThreatLevel.MEDIUM,
            description = "Amazon Sidewalk mesh network device"
        ),

        // Google Fast Pair
        "0000FE2C-0000-1000-8000-00805F9B34FB" to ServiceUuidInfo(
            name = "Google Fast Pair",
            category = TrackerCategory.UNKNOWN,
            threatLevel = ThreatLevel.LOW,
            description = "Google Fast Pair service - quick Bluetooth pairing"
        )
    )

    /**
     * Service UUID info
     */
    data class ServiceUuidInfo(
        val name: String,
        val category: TrackerCategory,
        val threatLevel: ThreatLevel,
        val description: String
    )

    // ============================================================================
    // BLE Tracker Signatures
    // ============================================================================

    /**
     * Complete BLE tracker signature database
     */
    val BLE_TRACKER_SIGNATURES: List<BleTrackerSignature> = listOf(
        // Apple AirTag
        BleTrackerSignature(
            id = "apple_airtag",
            name = "Apple AirTag",
            manufacturer = "Apple",
            category = TrackerCategory.PERSONAL_TRACKER,
            threatLevel = ThreatLevel.HIGH,
            description = "Apple AirTag Bluetooth tracker with Find My network",
            manufacturerIds = setOf(ManufacturerIds.APPLE),
            serviceUuids = setOf(
                "7DFC9000-7D1C-4951-86AA-8D9728F8D66C"  // Find My
            ),
            beaconProtocol = BeaconProtocolType.FIND_MY,
            usesRandomAddress = true,
            rotatesAddress = true,
            addressRotationIntervalMs = 15 * 60 * 1000L  // ~15 minutes
        ),

        // Samsung SmartTag
        BleTrackerSignature(
            id = "samsung_smarttag",
            name = "Samsung SmartTag",
            manufacturer = "Samsung",
            category = TrackerCategory.PERSONAL_TRACKER,
            threatLevel = ThreatLevel.HIGH,
            description = "Samsung SmartTag Bluetooth tracker with SmartThings Find",
            manufacturerIds = setOf(ManufacturerIds.SAMSUNG),
            serviceUuids = setOf("0000FD5A-0000-1000-8000-00805F9B34FB"),
            usesRandomAddress = true,
            rotatesAddress = true
        ),

        // Samsung SmartTag2
        BleTrackerSignature(
            id = "samsung_smarttag2",
            name = "Samsung SmartTag2",
            manufacturer = "Samsung",
            category = TrackerCategory.PERSONAL_TRACKER,
            threatLevel = ThreatLevel.HIGH,
            description = "Samsung SmartTag2 with UWB and SmartThings Find",
            manufacturerIds = setOf(ManufacturerIds.SAMSUNG),
            serviceUuids = setOf("0000FD5A-0000-1000-8000-00805F9B34FB"),
            usesRandomAddress = true,
            rotatesAddress = true
        ),

        // Tile trackers
        BleTrackerSignature(
            id = "tile_tracker",
            name = "Tile Tracker",
            manufacturer = "Tile (Life360)",
            category = TrackerCategory.PERSONAL_TRACKER,
            threatLevel = ThreatLevel.HIGH,
            description = "Tile Bluetooth tracker",
            manufacturerIds = setOf(ManufacturerIds.TILE),
            // Tile, Inc. member UUIDs (Bluetooth SIG member_uuids.yaml, read 2026-12-16)
            serviceUuids = setOf(
                "0000FEED-0000-1000-8000-00805F9B34FB",
                "0000FEEC-0000-1000-8000-00805F9B34FB",
                "0000FD84-0000-1000-8000-00805F9B34FB"
            ),
            namePatterns = listOf(
                Regex("^Tile.*", RegexOption.IGNORE_CASE)
            ),
            usesRandomAddress = false  // Tile uses static addresses
        ),

        // Chipolo
        BleTrackerSignature(
            id = "chipolo_tracker",
            name = "Chipolo Tracker",
            manufacturer = "Chipolo",
            category = TrackerCategory.PERSONAL_TRACKER,
            threatLevel = ThreatLevel.HIGH,
            description = "Chipolo Bluetooth tracker",
            manufacturerIds = setOf(ManufacturerIds.CHIPOLO),
            serviceUuids = setOf("0000FE33-0000-1000-8000-00805F9B34FB"),
            namePatterns = listOf(
                Regex("^Chipolo.*", RegexOption.IGNORE_CASE)
            ),
            usesRandomAddress = true,
            rotatesAddress = true
        ),

        // Pebblebee
        BleTrackerSignature(
            id = "pebblebee_tracker",
            name = "Pebblebee Tracker",
            manufacturer = "Pebblebee",
            category = TrackerCategory.PERSONAL_TRACKER,
            threatLevel = ThreatLevel.HIGH,
            description = "Pebblebee Bluetooth tracker with Find My support",
            manufacturerIds = setOf(ManufacturerIds.PEBBLEBEE),
            serviceUuids = setOf("7DFC9000-7D1C-4951-86AA-8D9728F8D66C"),
            namePatterns = listOf(
                Regex("^Pebblebee.*", RegexOption.IGNORE_CASE),
                Regex("^PB.*", RegexOption.IGNORE_CASE)
            ),
            usesRandomAddress = true,
            rotatesAddress = true
        ),

        // Eufy SmartTrack
        BleTrackerSignature(
            id = "eufy_smarttrack",
            name = "Eufy SmartTrack",
            manufacturer = "Eufy (Anker)",
            category = TrackerCategory.PERSONAL_TRACKER,
            threatLevel = ThreatLevel.HIGH,
            description = "Eufy SmartTrack with Find My support",
            manufacturerIds = setOf(ManufacturerIds.EUFY),
            serviceUuids = setOf("7DFC9000-7D1C-4951-86AA-8D9728F8D66C"),
            namePatterns = listOf(
                Regex("^eufy.*", RegexOption.IGNORE_CASE),
                Regex("^SmartTrack.*", RegexOption.IGNORE_CASE)
            ),
            usesRandomAddress = true,
            rotatesAddress = true
        ),

        // Generic Find My accessory
        BleTrackerSignature(
            id = "generic_findmy",
            name = "Find My Compatible Tracker",
            manufacturer = "Various",
            category = TrackerCategory.PERSONAL_TRACKER,
            threatLevel = ThreatLevel.HIGH,
            description = "Apple Find My network compatible tracker",
            serviceUuids = setOf("7DFC9000-7D1C-4951-86AA-8D9728F8D66C"),
            usesRandomAddress = true,
            rotatesAddress = true
        ),

        // Retail iBeacon
        BleTrackerSignature(
            id = "retail_ibeacon",
            name = "Retail iBeacon",
            manufacturer = "Various",
            category = TrackerCategory.RETAIL_BEACON,
            threatLevel = ThreatLevel.MEDIUM,
            description = "Apple iBeacon format retail/proximity beacon",
            manufacturerIds = setOf(ManufacturerIds.APPLE),
            beaconProtocol = BeaconProtocolType.IBEACON,
            usesRandomAddress = false
        ),

        // Eddystone Beacon
        BleTrackerSignature(
            id = "eddystone_beacon",
            name = "Eddystone Beacon",
            manufacturer = "Various",
            category = TrackerCategory.PROXIMITY_BEACON,
            threatLevel = ThreatLevel.MEDIUM,
            description = "Google Eddystone format beacon",
            serviceUuids = setOf("0000FEAA-0000-1000-8000-00805F9B34FB"),
            beaconProtocol = BeaconProtocolType.EDDYSTONE_UID,
            usesRandomAddress = false
        ),

        // Kontakt.io
        BleTrackerSignature(
            id = "kontakt_beacon",
            name = "Kontakt.io Beacon",
            manufacturer = "Kontakt.io",
            category = TrackerCategory.RETAIL_BEACON,
            threatLevel = ThreatLevel.MEDIUM,
            description = "Kontakt.io industrial/retail beacon",
            manufacturerIds = setOf(ManufacturerIds.KONTAKT_IO),
            namePatterns = listOf(
                Regex("^Kontakt.*", RegexOption.IGNORE_CASE),
                Regex("^KTK.*", RegexOption.IGNORE_CASE)
            )
        ),

        // Estimote
        BleTrackerSignature(
            id = "estimote_beacon",
            name = "Estimote Beacon",
            manufacturer = "Estimote",
            category = TrackerCategory.RETAIL_BEACON,
            threatLevel = ThreatLevel.MEDIUM,
            description = "Estimote proximity beacon",
            manufacturerIds = setOf(ManufacturerIds.ESTIMOTE),
            namePatterns = listOf(
                Regex("^Estimote.*", RegexOption.IGNORE_CASE)
            )
        ),

        // Amazon Sidewalk
        BleTrackerSignature(
            id = "amazon_sidewalk",
            name = "Amazon Sidewalk Device",
            manufacturer = "Amazon",
            category = TrackerCategory.PROXIMITY_BEACON,
            threatLevel = ThreatLevel.MEDIUM,
            description = "Amazon Sidewalk mesh network participant",
            manufacturerIds = setOf(ManufacturerIds.AMAZON),
            serviceUuids = setOf("0000FE52-0000-1000-8000-00805F9B34FB")
        )
    )

    // ============================================================================
    // Sub-GHz RF Tracker Signatures
    // ============================================================================

    /**
     * Sub-GHz RF tracker frequency database
     */
    val RF_TRACKER_SIGNATURES: List<RfTrackerSignature> = listOf(
        // Protocol- or channel-specific entries first; band-wide entries last (see bandWide).
        // There is no Tile sub-GHz entry: Tile trackers have no sub-GHz radio.

        // No LoRa entries. The only sub-GHz receiver that feeds this table is the Flipper
        // Zero's CC1101, which demodulates OOK and 2-FSK and cannot receive LoRa (chirp
        // spread spectrum) at all. The two entries that were here therefore never matched a
        // LoRa transmission: they matched every OOK/FSK frame within 125 kHz of 868.1/868.3/
        // 868.5 MHz (the firmware's 868.35 MHz hop is one) or 903.9-916.8 MHz and named an
        // ordinary remote or sensor a HIGH "LoRa Tracker". A decoded frame is reported under
        // its own protocol instead (FlipperDetectionAdapter).

        // Vehicle key fob (potential tracking indicator)
        RfTrackerSignature(
            id = "vehicle_keyfob",
            name = "Vehicle Key Fob",
            manufacturer = "Various",
            category = TrackerCategory.VEHICLE_TRACKER,
            threatLevel = ThreatLevel.LOW,
            description = "Vehicle remote key fob - repeated signals may indicate cloning attempt",
            frequencyRanges = listOf(
                FrequencyRange(315_000_000L, 1_000_000L, "US key fob"),
                FrequencyRange(433_920_000L, 1_000_000L, "EU key fob")
            ),
            modulationType = RfModulation.ASK,
            protocolId = 1,  // KeeLoq: firmware SubGhzProtoKeeloq (SubGhzProtocols.KEELOQ)
            protocolName = "KeeLoq"
        ),

        // Band-wide entries: last resort, low severity unless corroborated
        RfTrackerSignature(
            id = "gps_tracker_433",
            name = "Possible GPS Tracker (433 MHz band)",
            manufacturer = "Various",
            category = TrackerCategory.GPS_TRACKER,
            threatLevel = ThreatLevel.LOW,
            description = "433 MHz ISM band, also used by some GPS tracker uplinks",
            frequencyRanges = listOf(
                FrequencyRange(433_920_000L, 2_000_000L, "EU ISM band")
            ),
            modulationType = RfModulation.FSK,
            regions = setOf(RfRegion.EUROPE, RfRegion.ASIA_PACIFIC),
            bandWide = true
        ),
        RfTrackerSignature(
            id = "gps_tracker_868",
            name = "Possible GPS Tracker (868 MHz band)",
            manufacturer = "Various",
            category = TrackerCategory.GPS_TRACKER,
            threatLevel = ThreatLevel.LOW,
            description = "868 MHz SRD band, also used by some European GPS trackers",
            frequencyRanges = listOf(
                FrequencyRange(868_350_000L, 2_000_000L, "EU SRD band")
            ),
            modulationType = RfModulation.FSK,
            regions = setOf(RfRegion.EUROPE),
            bandWide = true
        ),
        RfTrackerSignature(
            id = "gps_tracker_915",
            name = "Possible GPS Tracker (915 MHz band)",
            manufacturer = "Various",
            category = TrackerCategory.GPS_TRACKER,
            threatLevel = ThreatLevel.LOW,
            description = "902-928 MHz ISM band, also used by some US GPS trackers",
            frequencyRanges = listOf(
                FrequencyRange(915_000_000L, 26_000_000L, "US ISM band")
            ),
            modulationType = RfModulation.FSK,
            regions = setOf(RfRegion.NORTH_AMERICA),
            bandWide = true
        ),

        // Generic Sub-GHz tracker
        RfTrackerSignature(
            id = "generic_subghz_tracker",
            name = "Unknown Sub-GHz Tracker",
            manufacturer = "Unknown",
            category = TrackerCategory.RF_TRACKER,
            threatLevel = ThreatLevel.LOW,
            description = "Unknown device transmitting on tracker frequencies",
            frequencyRanges = listOf(
                FrequencyRange(300_000_000L, 50_000_000L, "300 MHz band"),
                FrequencyRange(433_920_000L, 5_000_000L, "433 MHz band"),
                FrequencyRange(868_000_000L, 10_000_000L, "868 MHz band"),
                FrequencyRange(915_000_000L, 28_000_000L, "915 MHz band")
            ),
            modulationType = RfModulation.UNKNOWN,
            bandWide = true
        )
    )

    // ============================================================================
    // Lookup Functions
    // ============================================================================

    /**
     * Find BLE tracker signature by manufacturer ID
     */
    fun findByManufacturerId(manufacturerId: Int): List<BleTrackerSignature> {
        return BLE_TRACKER_SIGNATURES.filter { signature ->
            signature.manufacturerIds.contains(manufacturerId)
        }
    }

    /**
     * Find BLE tracker signature by service UUID
     */
    fun findByServiceUuid(uuid: String): List<BleTrackerSignature> {
        // Exact match only; a 16-bit short form is expanded to the Bluetooth base UUID.
        // Substring matching let any UUID fragment (or a 128-bit UUID that happens to contain
        // the same hex digits) match a tracker signature.
        val trimmed = uuid.trim().uppercase()
        if (trimmed.isEmpty()) return emptyList()
        val normalizedUuid = if (trimmed.length == 4) {
            "0000$trimmed-0000-1000-8000-00805F9B34FB"
        } else {
            trimmed
        }
        return BLE_TRACKER_SIGNATURES.filter { signature ->
            signature.serviceUuids.any { it.uppercase() == normalizedUuid }
        }
    }

    /**
     * Find BLE tracker signature by device name
     */
    fun findByDeviceName(name: String): List<BleTrackerSignature> {
        return BLE_TRACKER_SIGNATURES.filter { signature ->
            signature.namePatterns.any { pattern -> pattern.matches(name) }
        }
    }

    /**
     * Find RF signature by frequency
     */
    fun findRfByFrequency(frequencyHz: Long, protocolId: Int? = null): List<RfTrackerSignature> {
        // Specific entries first, band-wide entries last. An entry tied to a protocol only
        // matches when the decoded protocol is that one (when the protocol is known).
        return RF_TRACKER_SIGNATURES.filter { signature ->
            signature.frequencyRanges.any { range -> range.contains(frequencyHz) } &&
                (signature.protocolId == null || protocolId == null || signature.protocolId == protocolId)
        }.sortedBy { it.bandWide }
    }

    /**
     * Get manufacturer info by ID
     */
    fun getManufacturerInfo(manufacturerId: Int): TrackerManufacturerInfo? {
        return TRACKER_MANUFACTURERS[manufacturerId]
    }

    /**
     * Get service UUID info
     */
    fun getServiceUuidInfo(uuid: String): ServiceUuidInfo? {
        val normalizedUuid = uuid.uppercase()
        return TRACKER_SERVICE_UUIDS.entries.find {
            it.key.uppercase() == normalizedUuid
        }?.value
    }

    /**
     * Check if a manufacturer ID belongs to a known tracker manufacturer
     */
    fun isKnownTrackerManufacturer(manufacturerId: Int): Boolean {
        val info = TRACKER_MANUFACTURERS[manufacturerId]
        return info != null && info.trackerLikelihood >= 0.7f
    }

    /**
     * Manufacturers whose company id is on every phone, laptop and earbud they make; for these
     * the id alone says nothing and a tracker-specific payload is required.
     */
    private val VENDOR_LEVEL_MANUFACTURERS = setOf(ManufacturerIds.APPLE, ManufacturerIds.SAMSUNG)

    /** Offset of the Apple continuity payload (skips a leading 0x4C 0x00 company id if present). */
    fun appleDataOffset(data: ByteArray): Int =
        if (data.size >= 2 && data[0] == 0x4C.toByte() && data[1] == 0x00.toByte()) 2 else 0

    /** Apple Find My (offline finding, continuity type 0x12) advertisement. */
    fun isFindMyPayload(manufacturerId: Int?, data: ByteArray?): Boolean {
        if (manufacturerId != ManufacturerIds.APPLE || data == null) return false
        val offset = appleDataOffset(data)
        return data.size > offset && data[offset] == 0x12.toByte()
    }

    /** Apple iBeacon advertisement (continuity type 0x02, length 0x15). */
    fun isIBeaconPayload(manufacturerId: Int?, data: ByteArray?): Boolean {
        if (manufacturerId != ManufacturerIds.APPLE || data == null) return false
        val offset = appleDataOffset(data)
        return data.size > offset + 1 && data[offset] == 0x02.toByte() && data[offset + 1] == 0x15.toByte()
    }

    /** True if [uuids] contains the Samsung SmartTag service (0xFD5A), short or full form. */
    fun hasSmartTagService(uuids: Collection<String>): Boolean = uuids.any {
        val u = it.trim()
        u.equals("FD5A", ignoreCase = true) || u.equals("0000FD5A-0000-1000-8000-00805F9B34FB", ignoreCase = true)
    }

    /**
     * True when an advertisement looks like a tracker. For Apple and Samsung the company id
     * alone is not enough: an actual Find My (type 0x12) payload or the SmartTag (0xFD5A)
     * service is required. Other dedicated tracker vendors qualify by company id.
     */
    fun isTrackerAdvertisement(manufacturerId: Int?, manufacturerData: ByteArray?, serviceUuids: Collection<String>): Boolean {
        if (isFindMyPayload(manufacturerId, manufacturerData)) return true
        if (hasSmartTagService(serviceUuids)) return true
        if (manufacturerId == null || manufacturerId in VENDOR_LEVEL_MANUFACTURERS) return false
        return isKnownTrackerManufacturer(manufacturerId)
    }

    /**
     * Get all RF tracker frequency ranges
     */
    fun getAllRfTrackerFrequencies(): List<FrequencyRange> {
        return RF_TRACKER_SIGNATURES.flatMap { it.frequencyRanges }.distinctBy { it.centerHz }
    }
}

/**
 * Common BLE manufacturer IDs
 */
object ManufacturerIds {
    // Major tech companies
    const val APPLE = 0x004C
    const val GOOGLE = 0x00E0
    const val SAMSUNG = 0x0075
    const val MICROSOFT = 0x0006
    const val AMAZON = 0x0171

    // Tracker manufacturers
    const val TILE = 0x067C
    const val CHIPOLO = 0x01DA
    const val PEBBLEBEE = 0x0822
    const val EUFY = 0x038F
    const val ORBIT = 0x0200

    // Beacon/IoT manufacturers
    const val KONTAKT_IO = 0x004D
    const val ESTIMOTE = 0x015D
    const val GIMBAL = 0x0086
    const val RADIUS_NETWORKS = 0x0118
    const val BLUVISION = 0x0105

    // Security/Surveillance
    const val WYZE = 0x0A3F
    const val ARLO = 0x02D0
    const val RING_AMAZON = 0x0171  // Same as Amazon

    // Vehicle tracking
    const val GARMIN = 0x0087
    const val SPYTEC = 0x0350
    const val BOUNCIE = 0x0410
    const val VYNCS = 0x0420
}
