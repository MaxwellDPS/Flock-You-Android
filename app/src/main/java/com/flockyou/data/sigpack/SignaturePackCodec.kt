package com.flockyou.data.sigpack

import com.flockyou.data.RuleRegexSafety
import com.flockyou.data.RuleType
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.scoreToThreatLevel
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.time.LocalDate
import java.util.Base64

/**
 * Parses and validates a signature pack file. Nothing is activated from here: the result is
 * either a fully validated [ParsedPack] or an error, never a partially usable pack.
 *
 * Two file shapes are accepted (docs/SIGNATURE_PACKS.md):
 *  - envelope: `{"format":"flockyou-sigpack","formatVersion":1,"payload":"<base64>","signature":{...}}`
 *    where the payload is the pack JSON; the signature covers the payload bytes
 *  - bare pack JSON (the build script's source file): always unsigned
 *
 * Strict by design: one invalid entry rejects the whole pack, so a publisher's signature
 * always stands for exactly the set of patterns the app runs. The one tolerated oddity is an
 * unknown `deviceType`, which maps to UNKNOWN_SURVEILLANCE with a warning (a pack written
 * for a newer app still detects, under the generic type).
 */
object SignaturePackCodec {

    private val COMPANY_ID_FORMAT = Regex("^(0[xX])?[0-9A-Fa-f]{1,4}$")
    /** U+FEFF, which some editors put in front of UTF-8 files. */
    private val BYTE_ORDER_MARK = 0xFEFF.toChar()
    private val HEX_64 = Regex("^[0-9a-fA-F]{64}$")
    private val ICAO_FORMAT = Regex("^[0-9A-Fa-f]{6}$")
    /** A regex that matches all of these matches practically anything. */
    private val OVERBROAD_PROBES = listOf("a", "0", "Zz9_-x")

    fun parse(bytes: ByteArray, appVersionCode: Int): PackParseResult {
        return try {
            parseInternal(bytes, appVersionCode)
        } catch (e: Exception) {
            PackParseResult.Error("Not a valid signature pack: ${e.message ?: e.javaClass.simpleName}")
        } catch (e: StackOverflowError) {
            PackParseResult.Error("Not a valid signature pack: nesting too deep")
        }
    }

    private class Invalid(message: String) : Exception(message)

    private fun fail(message: String): Nothing = throw Invalid(message)

    private fun parseInternal(bytes: ByteArray, appVersionCode: Int): PackParseResult {
        if (bytes.isEmpty()) fail("file is empty")
        if (bytes.size > SignaturePackLimits.MAX_FILE_BYTES) {
            fail("file is larger than ${SignaturePackLimits.MAX_FILE_BYTES / 1024} KiB")
        }
        val root = parseObject(bytes) ?: fail("file is not a JSON object")

        val payload: ByteArray
        val signature: PackSignature?
        val packObject: JsonObject
        if (root.has("format") || root.has("payload")) {
            if (root.str("format") != SignaturePackLimits.FORMAT) fail("unknown format")
            val formatVersion = root.int("formatVersion") ?: fail("formatVersion is missing")
            if (formatVersion != SignaturePackLimits.FORMAT_VERSION) {
                fail("format version $formatVersion is not supported by this app version")
            }
            payload = decodeBase64(root.str("payload") ?: fail("payload is missing")) ?: fail("payload is not base64")
            signature = root.get("signature")?.takeIf { !it.isJsonNull }?.let { parseSignature(it) }
            packObject = parseObject(payload) ?: fail("payload is not a JSON object")
        } else {
            payload = bytes
            signature = null
            packObject = root
        }

        val warnings = mutableListOf<String>()
        val pack = parsePack(packObject, appVersionCode, warnings)
        return PackParseResult.Ok(ParsedPack(pack, payload, signature, warnings))
    }

    private fun parseObject(bytes: ByteArray): JsonObject? {
        val text = bytes.toString(Charsets.UTF_8).trimStart(BYTE_ORDER_MARK)
        val element: JsonElement = JsonParser.parseString(text)
        return element.takeIf { it.isJsonObject }?.asJsonObject
    }

    private fun parseSignature(e: JsonElement): PackSignature {
        val o = e as? JsonObject ?: fail("signature is not an object")
        val algorithm = o.str("algorithm") ?: fail("signature.algorithm is missing")
        val keyId = (o.str("keyId") ?: "").lowercase()
        if (keyId.isNotEmpty() && !HEX_64.matches(keyId)) fail("signature.keyId is not a SHA-256 fingerprint")
        val value = decodeBase64(o.str("value") ?: fail("signature.value is missing")) ?: fail("signature.value is not base64")
        if (value.isEmpty() || value.size > 256) fail("signature.value has an implausible length")
        return PackSignature(algorithm, keyId, value)
    }

    private fun parsePack(o: JsonObject, appVersionCode: Int, warnings: MutableList<String>): SignaturePack {
        val id = o.str("id") ?: fail("id is missing")
        if (!SignaturePackLimits.PACK_ID_FORMAT.matches(id)) {
            fail("id must be 3-64 characters of a-z, 0-9, '.', '_' or '-' and start with a letter or digit")
        }
        val name = text(o, "name", SignaturePackLimits.MAX_NAME_LENGTH, required = true)
        val author = text(o, "author", SignaturePackLimits.MAX_NAME_LENGTH, required = true)
        val version = o.int("version") ?: fail("version is missing or not an integer")
        if (version !in 1..SignaturePackLimits.MAX_VERSION) fail("version must be between 1 and ${SignaturePackLimits.MAX_VERSION}")
        val created = o.str("created") ?: fail("created is missing")
        try {
            LocalDate.parse(created)
        } catch (e: Exception) {
            fail("created must be a date like 2026-01-31")
        }
        val minAppVersion = if (o.has("minAppVersion")) {
            o.int("minAppVersion") ?: fail("minAppVersion is not an integer")
        } else 1
        if (minAppVersion < 1) fail("minAppVersion must be 1 or higher")
        if (minAppVersion > appVersionCode) {
            fail("this pack needs app version code $minAppVersion or newer (this is $appVersionCode)")
        }
        val description = text(o, "description", SignaturePackLimits.MAX_DESCRIPTION_LENGTH, required = false)

        val rawEntries = o.get("entries")?.takeIf { it.isJsonArray }?.asJsonArray ?: fail("entries is missing or not an array")
        if (rawEntries.size() == 0) fail("the pack has no entries")
        if (rawEntries.size() > SignaturePackLimits.MAX_ENTRIES + SignaturePackLimits.MAX_AIRCRAFT_ENTRIES) {
            fail("the pack has more than ${SignaturePackLimits.MAX_ENTRIES + SignaturePackLimits.MAX_AIRCRAFT_ENTRIES} entries")
        }
        val entries = mutableListOf<PackEntry>()
        val seen = HashSet<String>()
        var unknownTypes = 0
        var duplicates = 0
        rawEntries.forEachIndexed { index, element ->
            val entry = try {
                parseEntry(element) { unknownTypes++ }
            } catch (e: Invalid) {
                fail("entry ${index + 1}: ${e.message}")
            }
            if (seen.add("${entry.type}|${entry.pattern}")) entries.add(entry) else duplicates++
        }
        val aircraft = entries.count { it.type == PackEntryType.ICAO_ADDRESS }
        if (entries.size - aircraft > SignaturePackLimits.MAX_ENTRIES) {
            fail("the pack has more than ${SignaturePackLimits.MAX_ENTRIES} entries")
        }
        if (aircraft > SignaturePackLimits.MAX_AIRCRAFT_ENTRIES) {
            fail("the pack has more than ${SignaturePackLimits.MAX_AIRCRAFT_ENTRIES} aircraft addresses")
        }
        val surveillance = if (o.has("surveillance")) {
            val p = o.get("surveillance")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }
                ?: fail("surveillance must be true or false")
            p.asBoolean
        } else false
        if (surveillance && aircraft == 0) fail("surveillance marks an aircraft list, but the pack has no icao_address entries")
        if (entries.count { it.type.isRegex } > SignaturePackLimits.MAX_REGEX_ENTRIES) {
            fail("the pack has more than ${SignaturePackLimits.MAX_REGEX_ENTRIES} regex entries")
        }
        if (unknownTypes > 0) {
            warnings.add("$unknownTypes entr${if (unknownTypes == 1) "y uses a device type" else "ies use device types"} " +
                "this app version does not know; shown as ${DeviceType.UNKNOWN_SURVEILLANCE.name}")
        }
        if (duplicates > 0) warnings.add("$duplicates duplicate entr${if (duplicates == 1) "y was" else "ies were"} ignored")
        return SignaturePack(id, name, version, author, created, minAppVersion, description, entries, surveillance)
    }

    private fun parseEntry(element: JsonElement, onUnknownDeviceType: () -> Unit): PackEntry {
        val o = element as? JsonObject ?: fail("not an object")
        val type = PackEntryType.fromWire(o.str("type"))
            ?: fail("unknown type '${o.str("type")}' (use ${PackEntryType.values().joinToString { it.wireName }})")
        val rawPattern = o.str("pattern")?.trim() ?: fail("pattern is missing")
        if (type == PackEntryType.ICAO_ADDRESS) return parseAircraftEntry(o, rawPattern)
        val pattern = validatePattern(type, rawPattern)

        val deviceTypeName = o.str("deviceType") ?: fail("deviceType is missing")
        val deviceType = DeviceType.values().firstOrNull { it.name == deviceTypeName }
            ?: DeviceType.UNKNOWN_SURVEILLANCE.also { onUnknownDeviceType() }
        if (deviceType == DeviceType.SURVEILLANCE_AIRCRAFT) {
            fail("deviceType SURVEILLANCE_AIRCRAFT is only for icao_address entries")
        }

        val name = text(o, "name", SignaturePackLimits.MAX_NAME_LENGTH, required = false).ifEmpty { pattern.take(SignaturePackLimits.MAX_NAME_LENGTH) }
        val description = text(o, "description", SignaturePackLimits.MAX_ENTRY_DESCRIPTION_LENGTH, required = false)
        val sourceUrl = text(o, "sourceUrl", SignaturePackLimits.MAX_URL_LENGTH, required = false).ifEmpty { null }
        if (sourceUrl != null && !(sourceUrl.startsWith("https://") || sourceUrl.startsWith("http://"))) {
            fail("sourceUrl must start with https:// or http://")
        }
        return PackEntry(type, pattern, name, deviceType, threatScore(o), description, sourceUrl)
    }

    /**
     * An aircraft address (docs/SIGNATURE_PACKS.md, "Aircraft watch lists"): six hex digits,
     * upper-cased. Its level comes from the list's `surveillance` mark and the ADS-B rules, so
     * a score or level on the entry is refused rather than silently ignored; `deviceType` may
     * be left out and is SURVEILLANCE_AIRCRAFT when given.
     */
    private fun parseAircraftEntry(o: JsonObject, rawPattern: String): PackEntry {
        if (!ICAO_FORMAT.matches(rawPattern)) fail("pattern rejected: an aircraft address is six hex digits, e.g. 3C6444")
        val pattern = rawPattern.uppercase()
        if (pattern == "000000" || pattern == "FFFFFF") fail("pattern rejected: $pattern is not an aircraft address")
        o.str("deviceType")?.let {
            if (it != DeviceType.SURVEILLANCE_AIRCRAFT.name) {
                fail("an icao_address entry's deviceType must be ${DeviceType.SURVEILLANCE_AIRCRAFT.name} (or left out)")
            }
        }
        if (o.has("threatScore") || o.has("threatLevel")) {
            fail("an icao_address entry has no threatScore or threatLevel: the list's surveillance mark sets the level")
        }
        val name = text(o, "name", SignaturePackLimits.MAX_NAME_LENGTH, required = false).ifEmpty { pattern }
        val description = text(o, "description", SignaturePackLimits.MAX_ENTRY_DESCRIPTION_LENGTH, required = false)
        val sourceUrl = text(o, "sourceUrl", SignaturePackLimits.MAX_URL_LENGTH, required = false).ifEmpty { null }
        if (sourceUrl != null && !(sourceUrl.startsWith("https://") || sourceUrl.startsWith("http://"))) {
            fail("sourceUrl must start with https:// or http://")
        }
        return PackEntry(PackEntryType.ICAO_ADDRESS, pattern, name, DeviceType.SURVEILLANCE_AIRCRAFT, 0, description, sourceUrl)
    }

    /** @return the normalised pattern; throws when it is not acceptable. */
    private fun validatePattern(type: PackEntryType, pattern: String): String = when (type) {
        PackEntryType.SSID_REGEX, PackEntryType.BLE_NAME_REGEX -> {
            val ruleType = if (type == PackEntryType.SSID_REGEX) RuleType.SSID_REGEX else RuleType.BLE_NAME_REGEX
            RuleRegexSafety.validateRule(ruleType, pattern)?.let { fail("pattern rejected: $it") }
            val regex = RuleRegexSafety.compile(pattern) ?: fail("pattern rejected: not a safe regular expression")
            if (RuleRegexSafety.containsMatch(regex, "")) fail("pattern rejected: it matches an empty name")
            if (OVERBROAD_PROBES.all { RuleRegexSafety.containsMatch(regex, it) }) {
                fail("pattern rejected: it matches almost any name")
            }
            pattern
        }
        PackEntryType.MAC_OUI -> {
            RuleRegexSafety.validateRule(RuleType.MAC_PREFIX, pattern)?.let { fail("pattern rejected: $it") }
            val normalized = pattern.uppercase().replace('-', ':')
            if (normalized.split(":").size < 3) fail("pattern rejected: a MAC prefix needs at least 3 octets (an OUI)")
            normalized
        }
        PackEntryType.BLE_SERVICE_UUID -> {
            RuleRegexSafety.validateRule(RuleType.BLE_SERVICE_UUID, pattern)?.let { fail("pattern rejected: $it") }
            val p = pattern.lowercase()
            if (p.length == 4) "0000$p-0000-1000-8000-00805f9b34fb" else p
        }
        PackEntryType.BLE_COMPANY_ID -> {
            if (!COMPANY_ID_FORMAT.matches(pattern)) fail("pattern rejected: use a 16-bit company ID like 0x004C")
            formatCompanyId(pattern.removePrefix("0x").removePrefix("0X").toInt(16))
        }
        // Parsed by parseAircraftEntry
        PackEntryType.ICAO_ADDRESS -> fail("internal: aircraft entry")
    }

    fun formatCompanyId(id: Int): String = "0x%04X".format(id and 0xFFFF)

    /** Score from the optional `threatScore` (0-100) / `threatLevel` hints; both must agree. */
    private fun threatScore(o: JsonObject): Int {
        val score = if (o.has("threatScore")) {
            (o.int("threatScore") ?: fail("threatScore is not an integer")).also {
                if (it !in 0..100) fail("threatScore must be between 0 and 100")
            }
        } else null
        val level = o.str("threatLevel")?.let { n ->
            ThreatLevel.values().firstOrNull { it.name == n.trim().uppercase() } ?: fail("unknown threatLevel '$n'")
        }
        if (score != null && level != null && scoreToThreatLevel(score) != level) {
            fail("threatScore $score is ${scoreToThreatLevel(score).name}, but threatLevel says ${level.name}")
        }
        return score ?: level?.let { scoreForLevel(it) } ?: SignaturePackLimits.DEFAULT_THREAT_SCORE
    }

    /** Mid-band score of a level, consistent with [scoreToThreatLevel]. */
    fun scoreForLevel(level: ThreatLevel): Int = when (level) {
        ThreatLevel.CRITICAL -> 95
        ThreatLevel.HIGH -> 80
        ThreatLevel.MEDIUM -> 60
        ThreatLevel.LOW -> 40
        ThreatLevel.INFO -> 15
    }

    private fun text(o: JsonObject, field: String, maxLength: Int, required: Boolean): String {
        val raw = o.str(field)
        if (raw == null) {
            if (required) fail("$field is missing")
            return ""
        }
        // Text ends up in notifications, matchedPatterns and LLM prompts: single line, no controls
        val clean = raw.filter { !it.isISOControl() }.trim()
        if (required && clean.isEmpty()) fail("$field is empty")
        if (clean.length > maxLength) fail("$field is longer than $maxLength characters")
        return clean
    }

    private fun decodeBase64(text: String): ByteArray? = try {
        Base64.getMimeDecoder().decode(text)
    } catch (e: IllegalArgumentException) {
        null
    }

    private fun JsonObject.str(name: String): String? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    /** Integers only: 3.7 or "3" are not accepted. */
    private fun JsonObject.int(name: String): Int? {
        val p = get(name)?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive ?: return null
        if (!p.isNumber) return null
        return p.asString.toIntOrNull()
    }
}
