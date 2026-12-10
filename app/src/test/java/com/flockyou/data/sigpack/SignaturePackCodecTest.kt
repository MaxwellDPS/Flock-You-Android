package com.flockyou.data.sigpack

import com.flockyou.data.model.DeviceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class SignaturePackCodecTest {

    private fun entry(
        type: String = "ssid_regex",
        pattern: String = "(?i)^unit[0-9]+$",
        extra: String = ""
    ) = """{"type":"$type","pattern":"${pattern.replace("\\", "\\\\")}","deviceType":"POLICE_VEHICLE"$extra}"""

    private fun pack(
        entries: String = entry(),
        id: String = "org.test.pack",
        version: String = "3",
        minApp: Int = 1
    ) = """{"id":"$id","name":"Test pack","version":$version,"author":"Tester","created":"2026-12-10",
        "minAppVersion":$minApp,"description":"d","entries":[$entries]}"""

    private fun parse(json: String, appVersion: Int = 1) = SignaturePackCodec.parse(json.toByteArray(), appVersion)

    private fun ok(json: String): ParsedPack {
        val result = parse(json)
        assertTrue((result as? PackParseResult.Error)?.message ?: "", result is PackParseResult.Ok)
        return (result as PackParseResult.Ok).parsed
    }

    private fun error(json: String): String {
        val result = parse(json)
        assertTrue("expected a rejection", result is PackParseResult.Error)
        return (result as PackParseResult.Error).message
    }

    @Test
    fun `bare pack source parses as an unsigned pack`() {
        val parsed = ok(pack())
        assertEquals("org.test.pack", parsed.pack.id)
        assertEquals(3, parsed.pack.version)
        assertEquals("Tester", parsed.pack.author)
        assertEquals("2026-12-10", parsed.pack.created)
        assertNull(parsed.signature)
        val e = parsed.pack.entries.single()
        assertEquals(PackEntryType.SSID_REGEX, e.type)
        assertEquals(DeviceType.POLICE_VEHICLE, e.deviceType)
        assertEquals(SignaturePackLimits.DEFAULT_THREAT_SCORE, e.threatScore)
        assertEquals("the pattern is the default name", e.pattern, e.name)
    }

    @Test
    fun `leading byte order mark is tolerated`() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        assertTrue(SignaturePackCodec.parse(bom + pack().toByteArray(), 1) is PackParseResult.Ok)
    }

    @Test
    fun `envelope carries payload and signature`() {
        val payload = pack().toByteArray()
        val envelope = """{"format":"flockyou-sigpack","formatVersion":1,
            "payload":"${Base64.getEncoder().encodeToString(payload)}",
            "signature":{"algorithm":"ECDSA-P256-SHA256","keyId":"${"ab".repeat(32)}","value":"${Base64.getEncoder().encodeToString(ByteArray(70) { 1 })}"}}"""
        val parsed = ok(envelope)
        assertTrue(payload.contentEquals(parsed.payload))
        assertEquals("ECDSA-P256-SHA256", parsed.signature!!.algorithm)
        assertEquals("ab".repeat(32), parsed.signature!!.keyId)
        assertEquals(70, parsed.signature!!.value.size)
    }

    @Test
    fun `envelope with unknown format or version is rejected`() {
        val payload = Base64.getEncoder().encodeToString(pack().toByteArray())
        assertTrue(error("""{"format":"other","formatVersion":1,"payload":"$payload"}""").contains("unknown format"))
        assertTrue(error("""{"format":"flockyou-sigpack","formatVersion":2,"payload":"$payload"}""").contains("not supported"))
    }

    @Test
    fun `patterns are normalised per type`() {
        val parsed = ok(pack(listOf(
            entry("mac_oui", "aa-bb-cc"),
            entry("ble_service_uuid", "FD6F"),
            entry("ble_company_id", "4c"),
            entry("BLE_NAME_REGEX", "(?i)^tag-[0-9]+")
        ).joinToString(",")))
        assertEquals(listOf("AA:BB:CC", "0000fd6f-0000-1000-8000-00805f9b34fb", "0x004C", "(?i)^tag-[0-9]+"),
            parsed.pack.entries.map { it.pattern })
    }

    @Test
    fun `threat hints resolve to a score and must agree`() {
        assertEquals(80, ok(pack(entry(extra = ""","threatLevel":"HIGH""""))).pack.entries[0].threatScore)
        assertEquals(72, ok(pack(entry(extra = ""","threatScore":72,"threatLevel":"high""""))).pack.entries[0].threatScore)
        assertTrue(error(pack(entry(extra = ""","threatScore":95,"threatLevel":"LOW""""))).contains("threatLevel"))
        assertTrue(error(pack(entry(extra = ""","threatScore":101"""))).contains("between 0 and 100"))
        assertTrue(error(pack(entry(extra = ""","threatScore":-1"""))).contains("between 0 and 100"))
        assertTrue(error(pack(entry(extra = ""","threatScore":"90""""))).contains("not an integer"))
        assertTrue(error(pack(entry(extra = ""","threatLevel":"APOCALYPTIC""""))).contains("unknown threatLevel"))
    }

    @Test
    fun `unknown device type maps to the generic type with a warning`() {
        val parsed = ok(pack("""{"type":"ssid_regex","pattern":"^future-[0-9]+","deviceType":"DEVICE_FROM_THE_FUTURE"}"""))
        assertEquals(DeviceType.UNKNOWN_SURVEILLANCE, parsed.pack.entries[0].deviceType)
        assertEquals(1, parsed.warnings.size)
    }

    @Test
    fun `unsafe or over-broad regexes reject the whole pack`() {
        // The existing RuleRegexSafety checks: nested quantifier (ReDoS), backreference, length
        assertTrue(error(pack(entry(pattern = "(a+)+$"))).contains("entry 1"))
        assertTrue(error(pack(entry(pattern = "(a|b)*c"))).contains("pattern rejected"))
        assertTrue(error(pack(entry(pattern = "(a)\\1"))).contains("Backreferences"))
        assertTrue(error(pack(entry(pattern = "a".repeat(201)))).contains("longer than"))
        assertTrue(error(pack(entry(pattern = "[unclosed"))).contains("pattern rejected"))
        // Pack-only checks: a pattern that fires on everything
        assertTrue(error(pack(entry(pattern = ".*"))).contains("empty name"))
        assertTrue(error(pack(entry(pattern = "^"))).contains("empty name"))
        assertTrue(error(pack(entry(pattern = ".+"))).contains("almost any"))
        assertTrue(error(pack(entry(pattern = "\\S"))).contains("almost any"))
        // One bad entry among good ones still rejects everything
        assertTrue(error(pack(entry() + "," + entry(pattern = "(x+)+"))).contains("entry 2"))
    }

    @Test
    fun `malformed identifiers are rejected`() {
        assertTrue(error(pack(entry("mac_oui", "AA:BB"))).contains("3 octets"))
        assertTrue(error(pack(entry("mac_oui", "AA:BB:ZZ"))).contains("pattern rejected"))
        assertTrue(error(pack(entry("ble_service_uuid", "12345"))).contains("pattern rejected"))
        assertTrue(error(pack(entry("ble_company_id", "0x12345"))).contains("company ID"))
        assertTrue(error(pack(entry("cell_id", "1234"))).contains("unknown type"))
        assertTrue(error(pack("""{"type":"ssid_regex","pattern":"^abc"}""")).contains("deviceType is missing"))
        assertTrue(error(pack(entry(extra = ""","sourceUrl":"javascript:alert(1)""""))).contains("sourceUrl"))
    }

    @Test
    fun `metadata is validated`() {
        assertTrue(error(pack(id = "../../etc/passwd")).contains("id must be"))
        assertTrue(error(pack(id = "Has Spaces")).contains("id must be"))
        assertTrue(error(pack(version = "0")).contains("version"))
        assertTrue(error(pack(version = "1.5")).contains("version"))
        assertTrue(error(pack().replace("2026-12-10", "last tuesday")).contains("created"))
        assertTrue(error(pack().replace("\"Tester\"", "\"\"")).contains("author"))
        assertTrue(error(pack(entries = "")).contains("no entries"))
    }

    @Test
    fun `pack for a newer app is rejected`() {
        assertTrue(error(pack(minApp = 2)).contains("needs app version"))
        assertTrue(parse(pack(minApp = 2), appVersion = 2) is PackParseResult.Ok)
    }

    @Test
    fun `entry and size caps are enforced`() {
        val many = (0..SignaturePackLimits.MAX_ENTRIES).joinToString(",") { entry("mac_oui", "AA:BB:%02X:%02X".format(it / 256, it % 256)) }
        assertTrue(error(pack(many)).contains("more than ${SignaturePackLimits.MAX_ENTRIES} entries"))
        val manyRegex = (0..SignaturePackLimits.MAX_REGEX_ENTRIES).joinToString(",") { entry(pattern = "^cam$it-") }
        assertTrue(error(pack(manyRegex)).contains("regex entries"))
        val big = SignaturePackCodec.parse(ByteArray(SignaturePackLimits.MAX_FILE_BYTES + 1) { ' '.code.toByte() }, 1)
        assertTrue((big as PackParseResult.Error).message.contains("larger than"))
    }

    @Test
    fun `duplicates are dropped with a warning and control characters are stripped`() {
        val parsed = ok(pack(entry() + "," + entry() + "," + """{"type":"ssid_regex","pattern":"^zz[0-9]","deviceType":"DRONE","name":"evil\nname\u0007"}"""))
        assertEquals(2, parsed.pack.entries.size)
        assertEquals("evilname", parsed.pack.entries[1].name)
        assertTrue(parsed.warnings.any { it.contains("duplicate") })
    }

    @Test
    fun `garbage never throws`() {
        val inputs = listOf("", "not json", "[]", "null", "{", "{\"id\":5}", "[".repeat(20000),
            "{\"entries\":" + "[".repeat(20000), """{"format":"flockyou-sigpack","formatVersion":1,"payload":"%%%"}""",
            """{"format":"flockyou-sigpack","formatVersion":1,"payload":"bm9wZQ=="}""",
            pack().replace("\"entries\":[", "\"entries\":[null,"))
        for (input in inputs) {
            assertTrue(input.take(30), SignaturePackCodec.parse(input.toByteArray(), 1) is PackParseResult.Error)
        }
    }
}
