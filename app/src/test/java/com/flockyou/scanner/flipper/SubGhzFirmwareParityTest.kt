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

    private val header: String by lazy {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        var file: File? = null
        while (dir != null && file == null) {
            val candidate = File(dir, "flipper_app/flock_bridge/scanners/subghz/subghz_scanner.h")
            if (candidate.isFile) file = candidate
            dir = dir.parentFile
        }
        checkNotNull(file) { "subghz_scanner.h not found above ${System.getProperty("user.dir")}" }.readText()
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
    fun `signal types are the firmware's`() {
        val firmware = parseEnum("SubGhzSignalType")
        val app = SubGhzSignalType.values().associate { "SubGhzSignal" + it.name.lowercase().replaceFirstChar(Char::uppercase) to it.wireValue }
        assertEquals(firmware.toMap(), app)
    }
}
