package com.flockyou.detection.handler

import com.flockyou.data.model.DetectionPattern
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.VendorBleSignatures
import com.flockyou.detection.config.DetectionConstants
import com.flockyou.service.RfSignalAnalyzer

/**
 * Bluetooth name patterns whose name is also an ordinary word, a surname or a common product name,
 * so the name alone does not identify the maker's equipment. The Wi-Fi counterpart is
 * [WifiNameOnlyRules].
 *
 * Detection-lowering change (2026-12-25). "Falcon ..." headphones, "Signal 22", "Fleetwood ...",
 * "Harrison", "L300", "Penguin Speaker", "Flex 2", "Valor", "Chameleon LED" and "Code_39" were HIGH
 * or CRITICAL police or surveillance equipment on the name alone. The match is never dropped:
 *  - something else in the advert agrees (the maker's address block, company ID, service UUID or
 *    service data): the table score, as before;
 *  - a name form that only the product uses ("Signal Sidearm", "L3Harris ...", "FirstVU",
 *    "ChameleonUltra"): the table score, as before;
 *  - the name alone: MEDIUM ([NAME_ONLY_SCORE], still stored and still alerted), without a maker,
 *    with the reason in its patterns.
 *
 * Why it is safe: Axon service data, Flock hardware signatures and Raven services are checked
 * before the names, and a stronger match by address block, vendor signature or tracker frame is
 * reported instead of the lowered name (BleDetectionHandler.checkNameThenIdentifiers).
 *
 * Remaining gap: real equipment that sends only such a name, from a random address and with no
 * identifier of its maker, is MEDIUM. For Federal Signal, Code 3 and the Chameleon no address block
 * or company ID is known here, so nothing but a specific name can raise those.
 */
internal object BleNameOnlyRules {

    /** Score of the name alone (MEDIUM band). */
    const val NAME_ONLY_SCORE = 50

    /** What in an advert points to a maker, besides the name. */
    private class Maker(
        val ouis: Set<String> = emptySet(),
        val companyIds: Set<Int> = emptySet(),
        /** 16-bit service UUIDs, listed or with service data. */
        val serviceUuids16: Set<Int> = emptySet()
    ) {
        fun agrees(context: BleDetectionContext): Boolean =
            context.macAddress.uppercase().replace('-', ':').take(8) in ouis ||
                context.manufacturerData.keys.any { it in companyIds } ||
                context.serviceData16.keys.any { it in serviceUuids16 } ||
                context.serviceUuids.any { uuid -> VendorBleSignatures.shortUuid(uuid)?.let { it in serviceUuids16 } == true }
    }

    // Flock Safety: IEEE MA-L B4:1E:52 (assets/oui.csv) and the field-observed 50:29:4D
    // (DetectionPatternsIdentityTables). Company ID 0x09C8 (XUNTONG) is on the Penguin battery
    // packs; it is not Flock's own, but together with the name it counts (FlockBleSignatures).
    private val FLOCK = Maker(
        ouis = setOf("B4:1E:52", "50:29:4D"),
        companyIds = setOf(DetectionConstants.Ble.MANUFACTURER_ID_XUNTONG)
    )

    // Axon Enterprise, Inc.: IEEE MA-L 00:25:DF (assets/oui.csv) and D8:1F:65, seen on Axon body
    // cameras (DetectionPatternsIdentityTables). IDs of TASER International: AxonBleSignatures.
    private val AXON = Maker(
        ouis = setOf("00:25:DF", "D8:1F:65"),
        companyIds = setOf(AxonBleSignatures.COMPANY_TASER),
        serviceUuids16 = setOf(AxonBleSignatures.SERVICE_FE6B, AxonBleSignatures.SERVICE_FE6C)
    )

    // Harris Corporation and Harris Government Communications (now L3Harris), IEEE assets/oui.csv
    private val HARRIS = Maker(ouis = setOf("00:17:F3", "00:06:EC", "00:00:C3", "00:02:68"))

    // "Digital Ally, Inc.", IEEE assets/oui.csv
    private val DIGITAL_ALLY = Maker(ouis = setOf("00:23:BD"))

    // DJI: the IEEE address blocks the Wi-Fi drone check uses (RfSignalAnalyzer.DRONE_OUI_MAKERS)
    private val DJI = Maker(ouis = RfSignalAnalyzer.DRONE_OUI_MAKERS.filterValues { it == "DJI" }.keys)

    /** No address block or Bluetooth ID of the maker is known. */
    private val UNKNOWN = Maker()

    /** @property specificName name form that keeps the table score whatever else the advert holds */
    private class Rule(val maker: Maker, val specificName: Regex? = null)

    /** Name table pattern (exact regex string, see BleNamePatterns.kt) -> how its name is judged. */
    private val RULES = mapOf(
        "(?i)^falcon[_-]?.*" to Rule(FLOCK),
        // "Penguin-" and ten digits never gets here: FlockBleSignatures matches it first
        "(?i)^penguin[_-]?.*" to Rule(FLOCK),
        "(?i)^(body|flex)[_ -]?[234](?![0-9]).*" to Rule(AXON),
        "(?i)^ab[234][_-]?.*" to Rule(AXON),
        "(?i)^signal([_ -]?(sidearm|vehicle|performance).*|[_ -][0-9a-f]{2,}.*)?" to
            Rule(AXON, Regex("(?i)^signal[_ -]?(sidearm|vehicle|performance).*")),
        "(?i)^fleet[_-]?[23]?.*" to Rule(AXON),
        "(?i)^(l3|harris|l3harris)[_-]?.*" to Rule(HARRIS, Regex("(?i)^l3harris.*")),
        "(?i)^xg[_-]?[0-9]+.*" to Rule(HARRIS),
        "(?i)^(da[_-]|digital[_ -]?ally|firstvu).*" to
            Rule(DIGITAL_ALLY, Regex("(?i)^(digital[_ -]?ally|firstvu).*")),
        "(?i)^(valor|integrity|allegiant)[_-]?.*" to Rule(UNKNOWN),
        "(?i)^code[_-]?3.*" to Rule(UNKNOWN),
        "(?i)^(chameleon|chameleomini|chamaleon).*" to
            Rule(UNKNOWN, Regex("(?i)^(chameleomini|cham[ae]leon[ _-]?(mini|tiny|ultra|lite)).*")),
        // Drone names that are also phones, headsets and cars. New patterns, so nothing is lowered.
        "(?i)^phantom[ _-]?[1-4](?![0-9]).*" to Rule(DJI),
        "(?i)^evo[ _-]?(ii|2|lite|nano|max)(?![a-z0-9]).*" to Rule(UNKNOWN)
    )

    /** The table patterns judged here; a test checks that each is still in the table word for word. */
    internal val rulePatterns: Set<String> get() = RULES.keys

    /** @property nameOnly nothing but an ordinary word matched, so any stronger match should win */
    data class Verdict(
        val threatScore: Int,
        val manufacturer: String?,
        val factors: List<String>,
        val nameOnly: Boolean
    )

    /** Score, maker and reasons for [pattern] matched by [deviceName]; null when the table entry applies as it is. */
    fun verdict(pattern: DetectionPattern, deviceName: String, context: BleDetectionContext): Verdict? {
        val rule = RULES[pattern.pattern] ?: return null
        if (rule.maker.agrees(context)) {
            return Verdict(
                pattern.threatScore, pattern.manufacturer,
                listOf("The name and another identifier of ${pattern.manufacturer} in the advert agree"),
                nameOnly = false
            )
        }
        if (rule.specificName?.matches(deviceName) == true) return null
        val maker = pattern.manufacturer ?: "this equipment"
        return Verdict(
            threatScore = minOf(pattern.threatScore, NAME_ONLY_SCORE),
            manufacturer = null,
            factors = listOf("Name only: nothing else in the advert points to $maker, and other products use this name too"),
            nameOnly = true
        )
    }

    /** True when the name table matches this advert by an ordinary word and nothing else agrees. */
    fun isNameOnly(context: BleDetectionContext): Boolean {
        val name = context.deviceName ?: return false
        val pattern = DetectionPatterns.matchBleNamePattern(name) ?: return false
        return verdict(pattern, name, context)?.nameOnly == true
    }
}
