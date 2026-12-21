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
        VendorBleSignature(
            id = "luxottica",
            deviceType = DeviceType.SMART_GLASSES,
            manufacturer = "EssilorLuxottica (Ray-Ban / Oakley Meta)",
            threatScore = 80,
            description = "Luxottica smart glasses (company ID 0x0D53) - Ray-Ban / Oakley Meta camera glasses",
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
            description = "Meta device (company ID 0x01AB / 0x058E or service 0xFD5F) - Ray-Ban/Oakley Meta " +
                "camera glasses, or a Quest headset/controller",
            companyIds = setOf(COMPANY_META_PLATFORMS, COMPANY_META_TECHNOLOGIES),
            serviceUuids16 = setOf(UUID16_META_TECHNOLOGIES)
        ),

        // ---- Amazon Sidewalk ----
        SIDEWALK,

        // ---- Enterprise surveillance cameras ----
        VendorBleSignature(
            id = "verkada",
            deviceType = DeviceType.CCTV_CAMERA,
            manufacturer = "Verkada",
            threatScore = 50,
            description = "Verkada device (member UUID 0xFD3A/0xFD3B/0xFC2C) - cloud camera, access reader or sensor",
            serviceUuids16 = setOf(UUID16_VERKADA_A, UUID16_VERKADA_B, UUID16_VERKADA_C)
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

        // ---- Police technology (radios, body/in-car video, Vigilant ALPR) ----
        VendorBleSignature(
            id = "motorola_solutions",
            deviceType = DeviceType.MOTOROLA_POLICE_TECH,
            manufacturer = "Motorola Solutions",
            threatScore = 60,
            description = "Motorola Solutions device (company ID 0x04EC or service 0xFE04/0xFD8E) - " +
                "radio, body/in-car video or accessory",
            companyIds = setOf(COMPANY_MOTOROLA_SOLUTIONS),
            serviceUuids16 = setOf(UUID16_MOTOROLA_SOLUTIONS_A, UUID16_MOTOROLA_SOLUTIONS_B)
        )
    )

    /** First signature carried by the advertisement, or null. */
    /** Id of the generic Meta signature (glasses, or a Quest headset / controller). */
    const val META_DEVICE_ID = "meta_device"

    /** Meta Quest headsets advertise their model as the name ("Quest 3", "Quest 3S", "Meta Quest Pro"). */
    private val META_QUEST_NAME = Regex("(?i)^(meta |oculus )?quest( .*)?$")

    /** True when [deviceName] is a Meta Quest headset name. */
    fun isMetaQuestName(deviceName: String?): Boolean =
        deviceName != null && META_QUEST_NAME.matches(deviceName.trim())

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
