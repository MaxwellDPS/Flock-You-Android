package com.flockyou.scanner.flipper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The app's Sub-GHz number tables against the firmware header that defines them
 * (`flipper_app/flock_bridge/scanners/subghz/subghz_scanner.h`). The firmware is the source
 * of truth: it puts these numbers on the wire. The two used to disagree (the app had
 * Princeton = 1, KeeLoq = 2, CAME = 4), so every decoded remote was named as another protocol.
 */
class SubGhzFirmwareParityTest {

    private val header: String by lazy { firmwareFile("scanners/subghz/subghz_scanner.h") }

    /** A file of the Flipper app (`flipper_app/flock_bridge/[path]`), found above the working directory. */
    private fun firmwareFile(path: String): String {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        var file: File? = null
        while (dir != null && file == null) {
            val candidate = File(dir, "flipper_app/flock_bridge/$path")
            if (candidate.isFile) file = candidate
            dir = dir.parentFile
        }
        return checkNotNull(file) { "$path not found above ${System.getProperty("user.dir")}" }.readText()
    }

    /** Value of `#define [name] <number>` (decimal or 0x hex) in [text]. */
    private fun define(text: String, name: String): Int {
        val match = Regex("#define\\s+$name\\s+(0[xX][0-9a-fA-F]+|\\d+)").find(text)
        val value = checkNotNull(match) { "#define $name not found" }.groupValues[1]
        return if (value.startsWith("0x", ignoreCase = true)) value.substring(2).toInt(16) else value.toInt()
    }

    /** Enumerators of `typedef enum { ... } [typeName];` with their values (C rules: previous + 1). */
    private fun parseEnum(typeName: String): LinkedHashMap<String, Int> {
        val match = Regex("typedef\\s+enum\\s*\\{([^}]*)\\}\\s*$typeName\\s*;").find(header)
        val body = checkNotNull(match) { "enum $typeName not found in subghz_scanner.h" }.groupValues[1]
        val result = LinkedHashMap<String, Int>()
        var next = 0
        body.lineSequence()
            .map { it.substringBefore("//").trim().trimEnd(',').trim() }
            .filter { it.isNotEmpty() }
            .forEach { entry ->
                val name = entry.substringBefore('=').trim()
                val value = entry.substringAfter('=', "").trim().takeIf { it.isNotEmpty() }?.toInt() ?: next
                result[name] = value
                next = value + 1
            }
        return result
    }

    @Test
    fun `hop timing is the firmware's`() {
        // The dwell the app configures (flock_bridge.c), not the scheduler default it replaces
        val app = firmwareFile("flock_bridge.c")
        val dwell = Regex("\\.subghz_hop_interval_ms\\s*=\\s*(\\d+)").find(app)
        assertEquals(SubGhzHopTiming.DWELL_MS, checkNotNull(dwell) { "subghz_hop_interval_ms not set" }.groupValues[1].toLong())

        val sched = firmwareFile("scanners/scheduler/sched_internal.h")
        assertEquals(SubGhzHopTiming.MAX_HOP_DEFER_MS, define(sched, "SUBGHZ_MAX_HOP_DEFER_MS").toLong())

        val table = firmwareFile("scanners/scheduler/detection_scheduler.h")
        val body = checkNotNull(Regex("SUBGHZ_FREQUENCIES\\[\\]\\s*=\\s*\\{([^}]*)\\}").find(table)) { "hop table not found" }
            .groupValues[1]
        val frequencies = body.lineSequence().map { it.substringBefore("//").trim().trimEnd(',') }
            .filter { it.isNotEmpty() }.toList()
        assertEquals(SubGhzHopTiming.FREQUENCY_COUNT, frequencies.size)

        assertEquals(SubGhzHopTiming.PRESET_COUNT, parseEnum("SubGhzPresetType").getValue("SubGhzPresetTypeCount"))

        // The floor rule's freshness window covers two worst-case rotations
        assertTrue(SubGhzFloorConfig().freshMs >= 2 * SubGhzHopTiming.WORST_ROTATION_MS)
    }

    @Test
    fun `protocol ids are the firmware's`() {
        val firmware = parseEnum("SubGhzProtocolId").mapKeys { it.key.removePrefix("SubGhzProto") }
        assertTrue("firmware enum parsed", firmware.size >= 19)
        assertEquals(firmware, SubGhzProtocols.FIRMWARE_IDS)
    }

    @Test
    fun `named constants match the firmware numbers`() {
        val firmware = parseEnum("SubGhzProtocolId")
        assertEquals(firmware["SubGhzProtoKeeloq"], SubGhzProtocols.KEELOQ)
        assertEquals(firmware["SubGhzProtoPrinceton"], SubGhzProtocols.PRINCETON)
        assertEquals(firmware["SubGhzProtoNiceFlo"], SubGhzProtocols.NICE_FLO)
        assertEquals(firmware["SubGhzProtoCame"], SubGhzProtocols.CAME)
        assertEquals(firmware["SubGhzProtoSecuritPlus"], SubGhzProtocols.SECURITY_PLUS)
        assertEquals(firmware["SubGhzProtoTPMS"], SubGhzProtocols.TPMS)
        assertEquals(firmware["SubGhzProtoLaCrosse"], SubGhzProtocols.LACROSSE)
        assertEquals("KeeLoq", SubGhzProtocols.getName(firmware.getValue("SubGhzProtoKeeloq")))
        assertEquals("Princeton", SubGhzProtocols.getName(firmware.getValue("SubGhzProtoPrinceton")))
        assertEquals("CAME", SubGhzProtocols.getName(firmware.getValue("SubGhzProtoCame")))
    }

    @Test
    fun `rolling-code table is the firmware's`() {
        // The numbered protocols the firmware treats as rolling (identity_code_kind in
        // subghz_decoder.c); the app falls back on its table when the firmware sends no flag
        val decoder = firmwareFile("scanners/subghz/subghz_decoder.c")
        val start = decoder.indexOf("static bool identity_code_kind(")
        assertTrue("identity_code_kind found", start >= 0)
        val body = decoder.substring(start, decoder.indexOf("default:", start))
        val firmware = Regex("case\\s+SubGhzProto(\\w+)\\s*:").findAll(body)
            .map { checkNotNull(SubGhzProtocols.FIRMWARE_IDS[it.groupValues[1]]) { "unknown ${it.groupValues[1]}" } }
            .toSet()
        assertTrue("firmware rolling list parsed", firmware.size >= 5)
        assertEquals(firmware, SubGhzProtocols.ROLLING_CODE)
    }

    @Test
    fun `signal types are the firmware's`() {
        val firmware = parseEnum("SubGhzSignalType")
        val app = SubGhzSignalType.values().associate { "SubGhzSignal" + it.name.lowercase().replaceFirstChar(Char::uppercase) to it.wireValue }
        assertEquals(firmware.toMap(), app)
    }

    @Test
    fun `identity flags are the firmware's`() {
        val identity = firmwareFile("scanners/subghz/subghz_identity.h")
        assertEquals(define(identity, "SUBGHZ_IDENTITY_FLAG_PRESENT"), SubGhzIdentity.FLAG_PRESENT)
        assertEquals(define(identity, "SUBGHZ_IDENTITY_FLAG_SERIAL"), SubGhzIdentity.FLAG_SERIAL)
        assertEquals(define(identity, "SUBGHZ_IDENTITY_FLAG_FIX"), SubGhzIdentity.FLAG_FIX)
        assertEquals(define(identity, "SUBGHZ_IDENTITY_FLAG_KEY"), SubGhzIdentity.FLAG_KEY)
        assertEquals(define(identity, "SUBGHZ_IDENTITY_FLAG_WEAK"), SubGhzIdentity.FLAG_WEAK)
        assertEquals(define(identity, "SUBGHZ_IDENTITY_FLAG_ROLLING"), SubGhzIdentity.FLAG_ROLLING)
    }

    @Test
    fun `identity and floor tails are the firmware's`() {
        val protocol = firmwareFile("protocol/flock_protocol.h")
        assertEquals(define(protocol, "FLOCK_SUBGHZ_IDENTITY_TAIL_VERSION"), FlipperProtocol.SUBGHZ_IDENTITY_TAIL_VERSION)
        assertEquals(define(protocol, "FLOCK_SUBGHZ_IDENTITY_TAIL_SIZE"), FlipperProtocol.SUBGHZ_IDENTITY_TAIL_SIZE)
        assertEquals(define(protocol, "FLOCK_SUBGHZ_FLOOR_TAIL_VERSION"), FlipperProtocol.SUBGHZ_FLOOR_TAIL_VERSION)
        assertEquals(define(protocol, "FLOCK_SUBGHZ_FLOOR_TAIL_SIZE"), FlipperProtocol.SUBGHZ_FLOOR_TAIL_SIZE)
    }
}
