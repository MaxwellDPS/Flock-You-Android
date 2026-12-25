package com.flockyou.detection.handler

/**
 * The parts of one advert that say something about a tracker tag, from a live advert or from the
 * text a detection row keeps ([fromRawData]). Pure.
 */
data class TagAdvert(
    val macAddress: String,
    val manufacturerData: Map<Int, String> = emptyMap(),
    val serviceData16: Map<Int, String> = emptyMap(),
    val serviceUuids16: Set<Int> = emptySet(),
    /** Null when not known. */
    val isConnectable: Boolean? = null,
    /** The advert's Flags field; null when absent or not known. */
    val advertiseFlags: Int? = null,
    /** When the advert was heard; null in rows stored before this was kept. */
    val heardAtMs: Long? = null
) {
    companion object {
        const val RAW_HEADER = "=== BLE Raw Data ==="
        const val RAW_CONNECTABLE = "Connectable: "
        const val RAW_FLAGS = "Advertise flags: 0x"
        const val RAW_HEARD_AT = "Heard at (ms): "
        private const val RAW_MAC = "MAC: "
        private const val RAW_UUIDS = "Service UUIDs ("
        private const val RAW_MANUFACTURER = "Manufacturer Data ("
        private const val RAW_SERVICE_DATA = "Service Data ("
        private val DATA_LINE = Regex("^ {2}0x([0-9A-Fa-f]{4}): ([0-9A-Fa-f]*)$")

        fun isRawData(rawData: String?): Boolean = rawData?.startsWith(RAW_HEADER) == true

        /** Reads `Detection.rawData` as BleDetectionHandler.formatRawBleData writes it; null for any other text. */
        fun fromRawData(rawData: String?): TagAdvert? {
            if (rawData == null || !isRawData(rawData)) return null
            var mac = ""
            var connectable: Boolean? = null
            var flags: Int? = null
            var heardAt: Long? = null
            val manufacturer = LinkedHashMap<Int, String>()
            val service = LinkedHashMap<Int, String>()
            val uuids = LinkedHashSet<Int>()
            var section = ""
            for (line in rawData.lineSequence()) {
                when {
                    line.startsWith(RAW_UUIDS) -> section = RAW_UUIDS
                    line.startsWith(RAW_MANUFACTURER) -> section = RAW_MANUFACTURER
                    line.startsWith(RAW_SERVICE_DATA) -> section = RAW_SERVICE_DATA
                    section.isEmpty() && line.startsWith(RAW_MAC) -> mac = line.removePrefix(RAW_MAC).trim()
                    section.isEmpty() && line.startsWith(RAW_CONNECTABLE) ->
                        connectable = line.removePrefix(RAW_CONNECTABLE).trim().toBooleanStrictOrNull()
                    section.isEmpty() && line.startsWith(RAW_FLAGS) ->
                        flags = line.removePrefix(RAW_FLAGS).trim().toIntOrNull(16)
                    section.isEmpty() && line.startsWith(RAW_HEARD_AT) ->
                        heardAt = line.removePrefix(RAW_HEARD_AT).trim().toLongOrNull()
                    section == RAW_UUIDS -> short(line)?.let { uuids += it }
                    else -> DATA_LINE.find(line)?.let { m ->
                        val into = if (section == RAW_SERVICE_DATA) service else manufacturer
                        if (section.isNotEmpty()) into[m.groupValues[1].toInt(16)] = m.groupValues[2]
                    }
                }
            }
            return TagAdvert(mac, manufacturer, service, uuids, connectable, flags, heardAt)
        }

        fun shortUuids(uuids: Collection<String>): Set<Int> = uuids.mapNotNullTo(LinkedHashSet()) { short(it) }

        private fun short(uuid: String): Int? = try {
            shortUuid16OrNull(java.util.UUID.fromString(uuid.trim()))
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}

/**
 * What a tag's advert states about it, in one reading shared by the detection page, the nearby
 * list and the locate screen, so they cannot disagree. A field the advert does not state is
 * null, never a guess. No identifier (address, rotating key) is carried here.
 */
data class TagFacts(
    val kind: Kind,
    val owner: Owner?,
    val battery: FindMyFrame.Battery?,
    val network: String?,
    /** For a Find My Device network frame: "unwanted tracking protection" on or off. */
    val protectionMode: Boolean?,
    val isConnectable: Boolean?,
    /** Apple device (class 0) only: what its frame length says ([TrackerRows.appleDeviceFrameLine]). */
    val appleDeviceOnline: Boolean?
) {
    enum class Kind(val label: String, val isTag: Boolean?) {
        AIRTAG("Apple AirTag", true),
        FIND_MY_ACCESSORY("Find My accessory (a third-party tag or an AirTag)", true),
        AIRPODS("AirPods", false),
        APPLE_DEVICE("Apple device (iPhone, iPad, Mac or Watch)", false),
        FIND_MY("Find My device", null),
        SMARTTAG("Samsung SmartTag", true),
        CHIPOLO("Chipolo tag", true),
        TILE("Tile tag", true),
        PEBBLEBEE("Pebblebee tag", true),
        SAMSUNG_LOST_PHONE("Samsung phone that lost its connection", false),
        FMDN_TAG("Tag on Google's finding network", true),
        FMDN_PHONE("Phone on Google's finding network", false),
        FMDN("Device on Google's finding network", null),
        STANDARD_TRACKER("Location tracker", true)
    }

    enum class Owner(val label: String) {
        AWAY("Away from its owner"),
        NEARBY("Owner's device is nearby"),
        SEEN_RECENTLY("Owner's device was near it a short time ago")
    }

    /** A tag of Google's network that takes no connections, which bought ones do ([NOT_CONNECTABLE_TAG_SCORE]). */
    val isUnusualTag: Boolean get() = kind == Kind.FMDN_TAG && isConnectable == false

    companion object {
        /** Pebblebee's service (AirGuard `PebbleBee`, read 2026-12-24). */
        const val PEBBLEBEE_SERVICE_16 = 0xFA25
        private const val COMPANY_APPLE = 0x004C
        private const val COMPANY_TILE = 0x067C
        private val TILE_SERVICES_16 = setOf(0xFEED, 0xFEEC, 0xFD84)

        /** Null when nothing in the advert is a tracker's. */
        fun of(advert: TagAdvert): TagFacts? {
            val data = advert.serviceData16
            val findMy = FindMyFrame.parse(advert.manufacturerData[COMPANY_APPLE])
            val smartTag = SmartTagFrame.parse(data[SmartTagFrame.SERVICE_UUID_16])
            val chipolo = ChipoloFrame.parse(data[ChipoloFrame.SERVICE_UUID_16], advert.macAddress)
            val dult = DultFrame.parse(data[DultFrame.SERVICE_UUID_16])
            val fmdn = FmdnFrame.parse(data[FmdnFrame.SERVICE_UUID_16])
            fun has(uuid: Int) = uuid in advert.serviceUuids16 || uuid in data

            val kind = when {
                findMy != null -> when (findMy.deviceClass) {
                    FindMyFrame.DeviceClass.AIRTAG -> Kind.AIRTAG
                    FindMyFrame.DeviceClass.FIND_MY_ACCESSORY -> Kind.FIND_MY_ACCESSORY
                    FindMyFrame.DeviceClass.AIRPODS -> Kind.AIRPODS
                    FindMyFrame.DeviceClass.APPLE_DEVICE -> Kind.APPLE_DEVICE
                    null -> Kind.FIND_MY
                }
                has(SmartTagFrame.SERVICE_UUID_16) -> Kind.SMARTTAG
                TILE_SERVICES_16.any { has(it) } || COMPANY_TILE in advert.manufacturerData -> Kind.TILE
                has(ChipoloFrame.SERVICE_UUID_16) -> Kind.CHIPOLO
                has(PEBBLEBEE_SERVICE_16) -> Kind.PEBBLEBEE
                dult != null -> Kind.STANDARD_TRACKER
                fmdn != null -> when (FmdnDeviceKind.of(advert.advertiseFlags)) {
                    FmdnDeviceKind.TAG -> Kind.FMDN_TAG
                    FmdnDeviceKind.PHONE -> Kind.FMDN_PHONE
                    FmdnDeviceKind.UNKNOWN -> Kind.FMDN
                }
                SamsungLostPhoneFrame.matches(data[SamsungLostPhoneFrame.SERVICE_UUID_16]) -> Kind.SAMSUNG_LOST_PHONE
                else -> return null
            }
            val appleDevice = kind == Kind.APPLE_DEVICE
            val state = mergeOwnerState(
                findMy?.ownerState?.takeUnless { appleDevice },
                smartTag?.ownerState, chipolo?.ownerState, dult?.ownerState, fmdn?.ownerState
            )
            return TagFacts(
                kind = kind,
                owner = when (state) {
                    TrackerOwnerState.SEPARATED -> Owner.AWAY
                    TrackerOwnerState.NEAR_OWNER -> Owner.NEARBY
                    TrackerOwnerState.UNKNOWN ->
                        Owner.SEEN_RECENTLY.takeIf { smartTag?.shortlyAway == true || chipolo?.shortlyAway == true }
                },
                battery = findMy?.battery ?: smartTag?.battery,
                network = when {
                    findMy != null -> "Apple Find My"
                    kind == Kind.SMARTTAG || kind == Kind.SAMSUNG_LOST_PHONE -> "Samsung SmartThings Find"
                    dult != null -> dult.networkName
                    fmdn != null -> "Google Find My Device"
                    else -> null
                },
                protectionMode = fmdn?.unwantedTrackingProtection,
                isConnectable = advert.isConnectable,
                appleDeviceOnline = if (appleDevice) findMy?.ownerState == TrackerOwnerState.NEAR_OWNER else null
            )
        }
    }
}
