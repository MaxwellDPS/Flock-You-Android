package com.flockyou.service

import com.flockyou.service.RogueWifiMonitor.AnomalyConfidence
import com.flockyou.service.RogueWifiMonitor.Companion.HIDDEN_CAMERA_OUIS

/**
 * Information elements of a beacon / probe response, as Android hands them out with a scan
 * result (`ScanResult.getInformationElements()`, API 30+; below that there is nothing to
 * parse and every user of this file simply has no profile).
 *
 * Two things are read from them, both on the device and from frames the phone received
 * anyway (no extra scan, no transmission):
 *
 * 1. **What the access point says it is.** The Wi-Fi Simple Configuration (WPS) element
 *    carries manufacturer, model and device-name strings and a device category. A camera that
 *    runs its own access point often answers "Camera" there whatever its network is called.
 *    These are the device's own claims, and the wording says so.
 * 2. **A hardware profile to compare two access points of one name with**: which vendor
 *    elements they carry (chipset makers add their own), the WPS manufacturer / model, and
 *    which radio generations they advertise. An evil twin copies the name and often the
 *    address; it rarely runs on the same hardware.
 *
 * The element set of a beacon and of a probe response differ (the WPS strings are normally
 * only in probe responses), so a missing value is "not known", never a difference.
 *
 * Constants: element ids 45 / 191 / 221 / 255 and extension id 35 are IEEE 802.11-2020
 * Table 9-92 (the same values as `WLAN_EID_*` in Linux `include/linux/ieee80211.h`). The WPS
 * attribute ids and device categories are from the Wi-Fi Simple Configuration specification
 * (the same values as `ATTR_*` / `wps_dev_categ` in hostap `src/wps/wps_defs.h`).
 *
 * Pure Kotlin; unit tested in `WifiInformationElementsTest`.
 */
internal class RawInformationElement(val id: Int, val idExt: Int, val bytes: ByteArray)

/** The WPS element's self-description. Strings are cleaned of control characters and capped. */
internal data class WpsInfo(
    val manufacturer: String? = null,
    val modelName: String? = null,
    val modelNumber: String? = null,
    val deviceName: String? = null,
    /** Primary device type category (WFA-defined), null when absent or vendor-defined. */
    val deviceCategory: Int? = null,
    val deviceSubCategory: Int? = null
) {
    val isEmpty: Boolean
        get() = manufacturer == null && modelName == null && modelNumber == null &&
            deviceName == null && deviceCategory == null
}

internal data class WifiIeProfile(
    /** OUIs ("AA:BB:CC") of the vendor elements other than Microsoft's and the Wi-Fi Alliance's. */
    val chipsetOuis: Set<String> = emptySet(),
    /** Every vendor element as "AA:BB:CC/type". */
    val vendorElements: Set<String> = emptySet(),
    val wps: WpsInfo? = null,
    val ht: Boolean = false,
    val vht: Boolean = false,
    val he: Boolean = false
)

internal object WifiInformationElements {

    const val EID_HT_CAPABILITIES = 45
    const val EID_VHT_CAPABILITIES = 191
    const val EID_VENDOR_SPECIFIC = 221
    const val EID_EXTENSION = 255
    const val EID_EXT_HE_CAPABILITIES = 35

    /** IEEE oui.csv: 00:50:F2 is MICROSOFT CORP. (WPA, WMM and WPS elements use it). */
    const val OUI_MICROSOFT = "00:50:F2"

    /** IEEE oui.csv: 50:6F:9A is Wi-Fi Alliance (P2P, Hotspot 2.0, OWE, DPP elements). */
    const val OUI_WIFI_ALLIANCE = "50:6F:9A"

    /** Vendor type of the WPS element under [OUI_MICROSOFT]. */
    const val WPS_VENDOR_TYPE = 4

    // WPS attributes (2-byte type, 2-byte length, big endian)
    const val ATTR_DEVICE_NAME = 0x1011
    const val ATTR_MANUFACTURER = 0x1021
    const val ATTR_MODEL_NAME = 0x1023
    const val ATTR_MODEL_NUMBER = 0x1024
    const val ATTR_PRIMARY_DEVICE_TYPE = 0x1054

    /** Primary device type categories used here. */
    const val CATEGORY_CAMERA = 4
    const val SUBCATEGORY_DIGITAL_STILL_CAMERA = 1

    const val MAX_STRING_CHARS = 48

    /** At most this many vendor elements are kept from one frame (a forged frame can carry dozens). */
    const val MAX_VENDOR_ELEMENTS = 24

    /** Null when [elements] holds nothing this file reads. */
    fun profile(elements: List<RawInformationElement>): WifiIeProfile? {
        if (elements.isEmpty()) return null
        val chipset = LinkedHashSet<String>()
        val vendor = LinkedHashSet<String>()
        var wps: WpsInfo? = null
        var ht = false
        var vht = false
        var he = false
        for (element in elements) {
            when (element.id) {
                EID_HT_CAPABILITIES -> ht = true
                EID_VHT_CAPABILITIES -> vht = true
                EID_EXTENSION -> if (element.idExt == EID_EXT_HE_CAPABILITIES) he = true
                EID_VENDOR_SPECIFIC -> {
                    val b = element.bytes
                    if (b.size < 4 || vendor.size >= MAX_VENDOR_ELEMENTS) continue
                    val oui = "%02X:%02X:%02X".format(b[0].toInt() and 0xFF, b[1].toInt() and 0xFF, b[2].toInt() and 0xFF)
                    val type = b[3].toInt() and 0xFF
                    vendor += "$oui/$type"
                    if (oui == OUI_MICROSOFT) {
                        if (type == WPS_VENDOR_TYPE && wps == null) wps = parseWps(b, 4).takeUnless { it.isEmpty }
                    } else if (oui != OUI_WIFI_ALLIANCE) {
                        chipset += oui
                    }
                }
            }
        }
        if (vendor.isEmpty() && !ht && !vht && !he) return null
        return WifiIeProfile(chipset, vendor, wps, ht, vht, he)
    }

    private fun parseWps(b: ByteArray, start: Int): WpsInfo {
        var manufacturer: String? = null
        var modelName: String? = null
        var modelNumber: String? = null
        var deviceName: String? = null
        var category: Int? = null
        var subCategory: Int? = null
        var i = start
        while (i + 4 <= b.size) {
            val type = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
            val length = ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)
            val from = i + 4
            if (from + length > b.size) break
            when (type) {
                ATTR_MANUFACTURER -> manufacturer = text(b, from, length)
                ATTR_MODEL_NAME -> modelName = text(b, from, length)
                ATTR_MODEL_NUMBER -> modelNumber = text(b, from, length)
                ATTR_DEVICE_NAME -> deviceName = text(b, from, length)
                ATTR_PRIMARY_DEVICE_TYPE -> if (length == 8) {
                    // category (2), OUI + type (4), sub-category (2). Categories are only
                    // defined under the Wi-Fi Alliance's own 00:50:F2 type 4.
                    val wfa = b[from + 2] == 0x00.toByte() && b[from + 3] == 0x50.toByte() &&
                        b[from + 4] == 0xF2.toByte() && b[from + 5] == 0x04.toByte()
                    if (wfa) {
                        category = ((b[from].toInt() and 0xFF) shl 8) or (b[from + 1].toInt() and 0xFF)
                        subCategory = ((b[from + 6].toInt() and 0xFF) shl 8) or (b[from + 7].toInt() and 0xFF)
                    }
                }
            }
            i = from + length
        }
        return WpsInfo(manufacturer, modelName, modelNumber, deviceName, category, subCategory)
    }

    /**
     * A string as it may be shown and given to the LLM: whatever a transmitter chose to send,
     * so control / format characters and prompt markers are removed and the length is capped.
     * Null when nothing printable is left (many devices send a single space).
     */
    private fun text(b: ByteArray, from: Int, length: Int): String? {
        if (length <= 0) return null
        val raw = String(b, from, minOf(length, 4 * MAX_STRING_CHARS), Charsets.UTF_8)
        // No commas: the anomaly path joins contributing factors with ", "
        return WifiRawFrameReports.shownName(raw).replace(',', ' ').take(MAX_STRING_CHARS).trim()
            .takeIf { it.isNotEmpty() }
    }
}

/**
 * What an access point's information elements say about it being a camera
 * ([RogueWifiMonitor.WifiAnomalyType.HIDDEN_CAMERA], toggle "Hidden Camera WiFi").
 *
 * - **Declared**: the WPS device category is Camera, or a WPS string contains the word
 *   camera. The device says so itself. MEDIUM, like a camera-style network name.
 * - **Still camera**: WPS category Camera, sub-category digital still camera: a photo camera's
 *   own WiFi. LOW.
 * - **Maker only**: a WPS string names a camera maker, or a vendor element is registered to
 *   one. The maker also sells recorders and doorbells. LOW, like a maker-only address match.
 *
 * Never HIGH, for the reason given in [HiddenCameraWifiRules]: a camera nearby is not
 * evidence that anyone is being recorded.
 */
internal object WifiIeCameraRules {

    /** The device declares itself a camera (MEDIUM band; between SSID_SCORE and SSID_AND_OUI_SCORE). */
    const val DECLARED_SCORE = 60

    /** Photo camera, or a camera maker without the word camera (LOW band). */
    const val WEAK_SCORE = 35

    /** The word, as a token of its own: "IP Camera", "IPCAM", "ipc-365", "WebCam", not "Cambridge". */
    private val CAMERA_WORD = Regex("(?i)(^|[^a-z])(ip[-_ ]?cam(era)?|ipc|web[-_ ]?cam(era)?|camera|cctv)([^a-z]|$)")

    /**
     * Makers whose WiFi products are cameras and recorders. Matched in the WPS manufacturer /
     * model / device-name strings the device sends, so no registry value is involved.
     */
    private val CAMERA_MAKER = Regex(
        "(?i)(^|[^a-z])(hikvision|dahua|ezviz|imou|reolink|amcrest|foscam|uniview|vivotek|wansview|sricam|vstarcam)([^a-z]|$)"
    )

    data class Evidence(
        val declared: Boolean,
        val stillCamera: Boolean,
        /** Maker named in a WPS string, as sent. */
        val makerNamed: String?,
        /** OUI of a vendor element registered to a camera maker ([HIDDEN_CAMERA_OUIS], IEEE oui.csv). */
        val makerElementOui: String?,
        val factors: List<String>
    ) {
        val confidence: AnomalyConfidence get() = if (declared) AnomalyConfidence.MEDIUM else AnomalyConfidence.LOW
        val threatScore: Int get() = if (declared) DECLARED_SCORE else WEAK_SCORE
    }

    /** Null when nothing in [profile] points to a camera. */
    fun evidence(profile: WifiIeProfile?): Evidence? {
        profile ?: return null
        val wps = profile.wps
        val strings = listOfNotNull(wps?.manufacturer, wps?.modelName, wps?.modelNumber, wps?.deviceName)
        val categoryCamera = wps?.deviceCategory == WifiInformationElements.CATEGORY_CAMERA
        val still = categoryCamera && wps?.deviceSubCategory == WifiInformationElements.SUBCATEGORY_DIGITAL_STILL_CAMERA
        val word = strings.firstOrNull { CAMERA_WORD.containsMatchIn(it) }
        val maker = strings.firstOrNull { CAMERA_MAKER.containsMatchIn(it) }
        val makerOui = profile.chipsetOuis.firstOrNull { it in HIDDEN_CAMERA_OUIS }
        val declared = (categoryCamera && !still) || word != null
        if (!declared && !still && maker == null && makerOui == null) return null

        val factors = buildList {
            if (categoryCamera && !still) add("Device declares itself a camera (WPS device type)")
            if (still) add("Device declares itself a digital still camera (WPS device type)")
            if (word != null) add("Device describes itself as: $word (WPS)")
            if (maker != null && maker != word) add("Device names a camera maker: $maker (WPS)")
            if (makerOui != null) add("Carries a vendor element registered to a camera maker ($makerOui)")
            if (!declared) add("No camera named: the same makers sell recorders and doorbells")
        }
        return Evidence(declared, still, maker, makerOui, factors)
    }

    fun description(e: Evidence): String = when {
        e.declared -> "Access point identifies itself as a camera"
        e.stillCamera -> "Access point identifies itself as a photo camera"
        else -> "Access point carries a camera maker's identification"
    }

    fun technicalDetails(e: Evidence): String = buildString {
        append("Read from the information elements the access point broadcasts (its own description, ")
        append("not its network name or address). ")
        append(
            when {
                e.declared -> "It describes itself as a camera. "
                e.stillCamera -> "It describes itself as a digital still camera, which is the WiFi of a photo camera. "
                else -> "It names a maker of cameras but not what kind of device it is, so it is recorded at low priority. "
            }
        )
        append("A device can send any description. A camera that runs its own access point is usually in ")
        append("setup mode or streams directly to a phone nearby. This does not show that anyone is being recorded.")
    }
}

/**
 * Comparison of two access points that advertise the same network name, by hardware profile.
 * Only features both profiles carry are compared; [Comparison.comparable] is false when there
 * is none. Call it for access points on the same band only: a router's 2.4 GHz and 5 GHz
 * radios advertise different radio generations by design.
 */
internal object WifiIeTwinRules {

    data class Comparison(
        val comparable: Boolean,
        val differences: List<String>,
        /**
         * Both name a manufacturer in their WPS element and the names differ. The one
         * difference a network of one make does not show: models, chipsets and radio
         * generations differ between a router and the extender bought three years later.
         */
        val manufacturerDiffers: Boolean = false
    ) {
        /** Something comparable was found and all of it matched. */
        val sameHardware: Boolean get() = comparable && differences.isEmpty()
        val differentHardware: Boolean get() = differences.isNotEmpty()
    }

    fun compare(a: WifiIeProfile?, b: WifiIeProfile?): Comparison {
        if (a == null || b == null) return Comparison(false, emptyList())
        var comparable = false
        var manufacturerDiffers = false
        val differences = mutableListOf<String>()

        val ma = a.wps?.manufacturer
        val mb = b.wps?.manufacturer
        if (ma != null && mb != null) {
            comparable = true
            if (!ma.equals(mb, ignoreCase = true)) {
                differences += "WPS manufacturer differs ($ma / $mb)"
                manufacturerDiffers = true
            }
        }
        val na = a.wps?.modelName
        val nb = b.wps?.modelName
        if (na != null && nb != null) {
            comparable = true
            if (!na.equals(nb, ignoreCase = true)) differences += "WPS model differs ($na / $nb)"
        }
        if (a.chipsetOuis.isNotEmpty() && b.chipsetOuis.isNotEmpty()) {
            comparable = true
            if (a.chipsetOuis.none { it in b.chipsetOuis }) {
                differences += "Chipset vendor elements differ (${a.chipsetOuis.joinToString("+")} / ${b.chipsetOuis.joinToString("+")})"
            }
        }
        // HT / VHT / HE capability elements are in beacons and probe responses alike
        if (a.ht || a.vht || a.he || b.ht || b.vht || b.he) {
            comparable = true
            if (a.ht != b.ht || a.vht != b.vht || a.he != b.he) {
                differences += "Radio generations differ (${generations(a)} / ${generations(b)})"
            }
        }
        return Comparison(comparable, differences, manufacturerDiffers)
    }

    private fun generations(p: WifiIeProfile): String =
        listOfNotNull("n".takeIf { p.ht }, "ac".takeIf { p.vht }, "ax".takeIf { p.he }).joinToString("+").ifEmpty { "legacy" }
}
