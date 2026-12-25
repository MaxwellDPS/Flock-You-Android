package com.flockyou.data.model

import java.util.UUID

/**
 * BLE vendor signatures matched on Bluetooth SIG company identifiers (the key of a
 * manufacturer-specific data record) and 16-bit member service UUIDs.
 *
 * Every value is taken from the Bluetooth SIG assigned numbers (public repository
 * bitbucket.org/bluetooth-SIG/public, assigned_numbers/company_identifiers/company_identifiers.yaml
 * and assigned_numbers/uuids/member_uuids.yaml); the registered name is quoted beside each value.
 * A company ID or member UUID names the vendor, not the product, so each signature states what
 * else the vendor ships and is scored for that ambiguity.
 *
 * Deliberately not matched:
 * - Meta member UUIDs 0xFEB7 / 0xFEB8 ("Meta Platforms, Inc."): product use unknown.
 * - Even Realities 0x10F9: their glasses have no camera.
 * - Amazon 0x0171 or 0xFE03 on their own: also carried by Alexa accessories, Fire TV and more.
 *   Only the Sidewalk advertising layout (both together, see [SIDEWALK]) is matched.
 */
data class VendorBleSignature(
    val id: String,
    val deviceType: DeviceType,
    val manufacturer: String,
    val threatScore: Int,
    val description: String,
    /** Matches when any of these company IDs carries manufacturer data. */
    val companyIds: Set<Int> = emptySet(),
    /** Matches when any of these 16-bit member UUIDs is advertised. */
    val serviceUuids16: Set<Int> = emptySet(),
    /** When true both a company ID and a service UUID from the sets above must be present. */
    val requireBoth: Boolean = false,
    /** Optional extra check on the manufacturer data (hex string per company ID). */
    val manufacturerDataCheck: ((Map<Int, String>) -> Boolean)? = null
) {
    /** True when the advertisement carries this signature. */
    fun matches(serviceUuids: List<UUID>, manufacturerData: Map<Int, String>): Boolean {
        val companyHit = companyIds.any { manufacturerData.containsKey(it) }
        val uuidHit = serviceUuids16.isNotEmpty() &&
            serviceUuids.any { uuid -> VendorBleSignatures.shortUuid(uuid)?.let { it in serviceUuids16 } == true }
        val hit = if (requireBoth) companyHit && uuidHit else companyHit || uuidHit
        return hit && (manufacturerDataCheck?.invoke(manufacturerData) ?: true)
    }

    /** Detection method that best describes how this signature matched. */
    fun matchedByUuid(serviceUuids: List<UUID>): Boolean =
        serviceUuids.any { uuid -> VendorBleSignatures.shortUuid(uuid)?.let { it in serviceUuids16 } == true }
}

object VendorBleSignatures {

    // Bluetooth SIG company identifiers (company_identifiers.yaml)
    const val COMPANY_META_PLATFORMS = 0x01AB              // 'Meta Platforms, Inc.'
    const val COMPANY_META_TECHNOLOGIES = 0x058E           // 'Meta Platforms Technologies, LLC'
    const val COMPANY_LUXOTTICA = 0x0D53                   // 'Luxottica Group S.p.A'
    const val COMPANY_SNAPCHAT = 0x03C2                    // 'Snapchat Inc'
    const val COMPANY_VUZIX = 0x060C                       // 'Vuzix Corporation'
    const val COMPANY_AMAZON = 0x0171                      // 'Amazon.com Services LLC'
    const val COMPANY_HIKVISION = 0x0E25                   // 'Hangzhou Hikvision Digital Technology Co., Ltd.'
    const val COMPANY_AXIS = 0x0D5B                        // 'Axis Communications AB'
    const val COMPANY_MOTOROLA_SOLUTIONS = 0x04EC          // 'Motorola Solutions'

    // Bluetooth SIG 16-bit member UUIDs (member_uuids.yaml)
    const val UUID16_META_TECHNOLOGIES = 0xFD5F            // "Meta Platforms Technologies, LLC"
    const val UUID16_SNAPCHAT = 0xFE45                     // Snapchat Inc
    const val UUID16_AMAZON_AMA = 0xFE03                   // "Amazon.com Services, Inc." (AMA service)
    const val UUID16_VERKADA_A = 0xFD3A                    // Verkada Inc.
    const val UUID16_VERKADA_B = 0xFD3B                    // Verkada Inc.
    const val UUID16_VERKADA_C = 0xFC2C                    // Verkada Inc.
    const val UUID16_MOTOROLA_SOLUTIONS_A = 0xFE04         // "Motorola Solutions, Inc."
    const val UUID16_MOTOROLA_SOLUTIONS_B = 0xFD8E         // Motorola Solutions

    /** Highest Sidewalk application ID in the advertising layout (0x00..0x63). */
    private const val SIDEWALK_MAX_APP_ID = 0x63

    /**
     * Amazon Sidewalk endpoint advertisement. Layout from Nordic's sdk-sidewalk
     * doc/sid_ble_advertising_format.md: 16-bit service UUID 0xFE03 (AMA) plus manufacturer data
     * under company ID 0x0171 whose first byte (after the company ID) is the Sidewalk
     * application ID, 0x00..0x63.
     */
    val SIDEWALK = VendorBleSignature(
        id = "amazon_sidewalk_endpoint",
        deviceType = DeviceType.AMAZON_SIDEWALK,
        manufacturer = "Amazon Sidewalk",
        threatScore = 45,
        description = "Amazon Sidewalk endpoint advertising (AMA 0xFE03 + Amazon 0x0171 Sidewalk frame) - " +
            "an active Sidewalk neighbourhood mesh relays this device through nearby Echo/Ring bridges",
        companyIds = setOf(COMPANY_AMAZON),
        serviceUuids16 = setOf(UUID16_AMAZON_AMA),
        requireBoth = true,
        manufacturerDataCheck = { data -> isSidewalkFrame(data[COMPANY_AMAZON]) }
    )

    /** Ordered most specific first; [match] returns the first hit. */
    val entries: List<VendorBleSignature> = listOf(
        // ---- Camera smart glasses ----
        VendorBleSignature(
            id = "rayban_meta_combo",
            deviceType = DeviceType.SMART_GLASSES,
            manufacturer = "EssilorLuxottica / Meta (Ray-Ban / Oakley Meta)",
            threatScore = 85,
            description = "Ray-Ban / Oakley Meta camera glasses (Luxottica company ID 0x0D53 + Meta service 0xFD5F)",
            companyIds = setOf(COMPANY_LUXOTTICA),
            serviceUuids16 = setOf(UUID16_META_TECHNOLOGIES),
            requireBoth = true
        ),
        // Few captures stand behind the Meta entries. One 70-minute capture of three worn
        // Ray-Ban / Oakley Meta glasses (soyboitech all-cameras-are-beacons, 2026-07-31) had
        // 0x01AB twice and neither 0x0D53 nor 0x058E; two captures of real Ray-Ban Meta glasses
        // (SquachWatch) had 0x01AB together with 0xFD5F. So that pair is the best sign of
        // glasses, but it is not proven that no other Meta product sends it.
        VendorBleSignature(
            id = META_GLASSES_ID,
            deviceType = DeviceType.SMART_GLASSES,
            manufacturer = "Meta Platforms (Ray-Ban / Oakley Meta)",
            threatScore = 70,
            description = "Meta company ID 0x01AB with Meta service 0xFD5F - as captured from Ray-Ban Meta " +
                "camera glasses (few captures)",
            companyIds = setOf(COMPANY_META_PLATFORMS),
            serviceUuids16 = setOf(UUID16_META_TECHNOLOGIES),
            requireBoth = true
        ),
        // Lowered 80 -> 45: the ID names the maker of the frames, and the capture above of three
        // worn glasses never had it. Glasses are still caught by the two pairs above, the
        // Ray-Ban / Oakley names and the Luxottica address blocks.
        VendorBleSignature(
            id = "luxottica",
            deviceType = DeviceType.SMART_GLASSES,
            manufacturer = "EssilorLuxottica (Ray-Ban / Oakley Meta)",
            threatScore = 45,
            description = "Luxottica device (company ID 0x0D53) - may be Ray-Ban / Oakley Meta camera glasses",
            companyIds = setOf(COMPANY_LUXOTTICA)
        ),
        VendorBleSignature(
            id = "snap_spectacles",
            deviceType = DeviceType.SMART_GLASSES,
            manufacturer = "Snap Inc. (Spectacles)",
            threatScore = 80,
            description = "Snap Spectacles camera glasses (Snapchat company ID 0x03C2 / service 0xFE45)",
            companyIds = setOf(COMPANY_SNAPCHAT),
            serviceUuids16 = setOf(UUID16_SNAPCHAT)
        ),
        VendorBleSignature(
            id = "vuzix",
            deviceType = DeviceType.SMART_GLASSES,
            manufacturer = "Vuzix",
            threatScore = 60,
            description = "Vuzix smart glasses (company ID 0x060C) - most models carry a camera",
            companyIds = setOf(COMPANY_VUZIX)
        ),
        VendorBleSignature(
            id = META_DEVICE_ID,
            deviceType = DeviceType.SMART_GLASSES,
            manufacturer = "Meta Platforms",
            threatScore = 45,
            description = "Meta device (company ID 0x01AB or service 0xFD5F) - Ray-Ban/Oakley Meta " +
                "camera glasses, or another Meta product",
            companyIds = setOf(COMPANY_META_PLATFORMS),
            serviceUuids16 = setOf(UUID16_META_TECHNOLOGIES)
        ),
        // Split off from meta_device, 45 -> 25: 0x058E is what Quest headsets send (field drive:
        // adverts named "Quest 3" / "Quest 3S"), and the glasses capture above never had it.
        // Glasses that sent 0x058E together with 0xFD5F would still match meta_device.
        VendorBleSignature(
            id = META_QUEST_ID,
            deviceType = DeviceType.SMART_GLASSES,
            manufacturer = "Meta Platforms Technologies",
            threatScore = 25,
            description = "Meta company ID 0x058E - most likely a Quest VR headset or controller, not camera glasses",
            companyIds = setOf(COMPANY_META_TECHNOLOGIES)
        ),

        // ---- Amazon Sidewalk ----
        SIDEWALK,

        // ---- Enterprise surveillance cameras ----
        VendorBleSignature(
            id = "verkada",
            deviceType = DeviceType.CCTV_CAMERA,
            manufacturer = "Verkada",
            threatScore = 50,
            description = "Verkada device (member UUID 0xFD3B/0xFC2C) - cloud camera, access reader or sensor",
            serviceUuids16 = setOf(UUID16_VERKADA_B, UUID16_VERKADA_C)
        ),
        // Lowered 50 -> 35: phones running the Verkada Pass app are reported to send 0xFD3A
        // (KaraZajac OVERWATCH, SOURCES.md; no capture is published, and it was not checked
        // here). Verkada hardware is still caught by the other two UUIDs and address block E0:A7:00.
        VendorBleSignature(
            id = "verkada_pass",
            deviceType = DeviceType.CCTV_CAMERA,
            manufacturer = "Verkada",
            threatScore = 35,
            description = "Verkada service 0xFD3A - reported from phones with the Verkada Pass door app, " +
                "so not proof of a camera",
            serviceUuids16 = setOf(UUID16_VERKADA_A)
        ),
        VendorBleSignature(
            id = "hikvision",
            deviceType = DeviceType.CCTV_CAMERA,
            manufacturer = "Hikvision",
            threatScore = 45,
            description = "Hikvision device (company ID 0x0E25) - camera, NVR or access-control reader",
            companyIds = setOf(COMPANY_HIKVISION)
        ),
        VendorBleSignature(
            id = "axis",
            deviceType = DeviceType.CCTV_CAMERA,
            manufacturer = "Axis Communications",
            threatScore = 45,
            description = "Axis Communications device (company ID 0x0D5B) - network camera or access-control unit",
            companyIds = setOf(COMPANY_AXIS)
        ),

        // ---- Motorola Solutions ----
        // Lowered 60 -> 45 and worded as a maker: the company also sells radios to shops, schools
        // and hotels, so its ID says nothing about police. Two surveyed projects list 0x04EC and
        // 0xFD8E without ever having captured either. Police gear is still caught by its names
        // (APX, WatchGuard, V300, Vigilant ...).
        VendorBleSignature(
            id = "motorola_solutions",
            deviceType = DeviceType.MOTOROLA_POLICE_TECH,
            manufacturer = "Motorola Solutions",
            threatScore = 45,
            description = "Motorola Solutions device (company ID 0x04EC or service 0xFD8E) - names the maker, " +
                "not a police user: also business radios and building equipment",
            companyIds = setOf(COMPANY_MOTOROLA_SOLUTIONS),
            serviceUuids16 = setOf(UUID16_MOTOROLA_SOLUTIONS_B)
        ),
        // Lowered 60 -> 35 and typed like Avigilon Alta: all seven devices one project captured
        // with 0xFE04 were Openpath door readers (a Motorola brand; soyboitech
        // all-cameras-are-beacons). Listed after the entry above, which wins on the maker's other IDs.
        VendorBleSignature(
            id = "motorola_access_control",
            deviceType = DeviceType.CCTV_CAMERA,
            manufacturer = "Motorola Solutions",
            threatScore = 35,
            description = "Motorola Solutions service 0xFE04 - seen on Openpath / Avigilon Alta door readers " +
                "(access control)",
            serviceUuids16 = setOf(UUID16_MOTOROLA_SOLUTIONS_A)
        )
    )

    /** Id of the generic Meta signature (glasses, or another Meta product). */
    const val META_DEVICE_ID = "meta_device"

    /** Id of the Meta company ID + Meta service pair seen on camera glasses. */
    const val META_GLASSES_ID = "meta_glasses"

    /** Id of the Meta company ID that Quest headsets send. */
    const val META_QUEST_ID = "meta_quest"

    /** Signatures that a device naming itself a Quest does not match. */
    val META_IDS = setOf(META_DEVICE_ID, META_GLASSES_ID, META_QUEST_ID)

    /** Meta Quest headsets advertise their model as the name ("Quest 3", "Quest 3S", "Meta Quest Pro"). */
    private val META_QUEST_NAME = Regex("(?i)^(meta |oculus )?quest( .*)?$")

    /** True when [deviceName] is a Meta Quest headset name. */
    fun isMetaQuestName(deviceName: String?): Boolean =
        deviceName != null && META_QUEST_NAME.matches(deviceName.trim())

    /** First signature carried by the advertisement, or null. */
    fun match(serviceUuids: List<UUID>, manufacturerData: Map<Int, String>): VendorBleSignature? {
        if (serviceUuids.isEmpty() && manufacturerData.isEmpty()) return null
        return entries.firstOrNull { it.matches(serviceUuids, manufacturerData) }
    }

    /** Sidewalk frame: first manufacturer byte after the company ID is an application ID 0x00..0x63. */
    internal fun isSidewalkFrame(hex: String?): Boolean {
        if (hex == null || hex.length < 2) return false
        val appId = hex.substring(0, 2).toIntOrNull(16) ?: return false
        return appId in 0..SIDEWALK_MAX_APP_ID
    }

    private const val BASE_UUID_SUFFIX = "-0000-1000-8000-00805f9b34fb"

    /** 16-bit value of a Bluetooth base UUID (0000XXXX-0000-1000-8000-00805F9B34FB), else null. */
    fun shortUuid(uuid: UUID): Int? {
        val s = uuid.toString().lowercase()
        if (!s.startsWith("0000") || !s.endsWith(BASE_UUID_SUFFIX)) return null
        return s.substring(4, 8).toIntOrNull(16)
    }

    /** Base UUID for a 16-bit value. */
    fun fromShort(value: Int): UUID = UUID.fromString("0000%04x".format(value) + BASE_UUID_SUFFIX)
}
