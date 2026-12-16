package com.flockyou.shannon.sdm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class UperDecoderTest {

    private val decoder = UperDecoder.lteRrc!!

    /** The text form the generator hashes: see `canon` in gen_rrc_schema.py. */
    private fun canonical(value: Any?): String = when (value) {
        is Long -> value.toString()
        is Boolean -> value.toString()
        Unit -> "null"
        is String -> "\"$value\""
        is UperBits -> "\"b:${value.bits}\""
        is ByteArray -> "\"h:" + value.joinToString("") { "%02x".format(it) } + "\""
        is Map<*, *> -> value.entries.joinToString(",", "{", "}") { "\"${it.key}\":${canonical(it.value)}" }
        is UperChoice ->
            if (value.name == UperDecoder.UNKNOWN) "{\"$\":\"?\"}" else "{\"$\":\"${value.name}\",\"v\":${canonical(value.value)}}"
        is List<*> -> value.joinToString(",", "[", "]") { canonical(it) }
        else -> throw AssertionError("unexpected value $value")
    }

    private fun sha256(text: String) =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    @Test
    fun `the bundled schema loads`() {
        assertNotNull(UperDecoder.lteRrc)
    }

    @Test
    fun `every reference message decodes to the value the reference encoder was given`() {
        val cases = RrcVectors.json.getAsJsonArray("cases")
        assertTrue(cases.size() >= 400)
        var compared = 0
        for (element in cases) {
            val case = element.asJsonObject
            val hex = case.get("hex").asString
            val root = case.get("root").asString
            val result = decoder.decode(root, RrcVectors.hex(hex))
            assertNotNull("$root $hex does not decode", result)
            assertTrue("$root $hex stopped early", result!!.complete)
            val text = canonical(result.value)
            case.get("tree")?.let { assertEquals("$root $hex", it.asString, text) }
            assertEquals("$root $hex decodes to $text", case.get("sha256").asString, sha256(text))
            compared++
        }
        assertEquals(cases.size(), compared)
    }

    @Test
    fun `a message cut short does not decode`() {
        val whole = RrcVectors.named("si_sib2_sib3_p5")
        assertNotNull(decoder.decode("BCCH-DL-SCH-Message", whole))
        for (keep in listOf(0, 1, 2, whole.size / 2, whole.size - 4)) {
            assertNull("kept $keep bytes", decoder.decode("BCCH-DL-SCH-Message", whole.copyOf(keep)))
        }
    }

    @Test
    fun `random bytes never throw`() {
        val random = java.util.Random(1)
        repeat(20_000) {
            val bytes = ByteArray(random.nextInt(60)).also { random.nextBytes(it) }
            decoder.decode("BCCH-DL-SCH-Message", bytes)
            decoder.decode("DL-DCCH-Message", bytes)
        }
    }

    @Test
    fun `decoding ends at a stop node and keeps what came before`() {
        // DL-DCCH messages other than the two decoded through the schema are stop nodes
        val result = decoder.decode("DL-DCCH-Message", RrcVectors.hex("2c2221f0107e2300"))!! // rrcConnectionRelease
        assertFalse(result.complete)
        assertEquals("rrcConnectionRelease", (result.value.uperPath("message", "c1") as UperChoice).name)
    }

    @Test
    fun `an unknown root gives nothing`() {
        assertNull(decoder.decode("PCCH-Message", ByteArray(4)))
    }

    @Test
    fun `path lookup follows sequences and the chosen alternative only`() {
        val value = decoder.decode("BCCH-DL-SCH-Message", RrcVectors.named("si_sib3_p6"))!!.value
        val blocks = value.uperPath("message", "c1", "systemInformation", "criticalExtensions", "systemInformation-r8", "sib-TypeAndInfo") as List<*>
        assertEquals("sib3", (blocks.single() as UperChoice).name)
        assertEquals(6L, blocks.single().uperPath("sib3", "cellReselectionServingFreqInfo", "cellReselectionPriority"))
        assertNull(blocks.single().uperPath("sib7"))
        assertNull(value.uperPath("message", "c1", "systemInformationBlockType1"))
        assertNull(value.uperPath("message", "nothing"))
    }
}
