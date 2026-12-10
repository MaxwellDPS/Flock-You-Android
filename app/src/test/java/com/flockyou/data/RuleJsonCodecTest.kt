package com.flockyou.data

import com.flockyou.data.model.DeviceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleJsonCodecTest {

    private val stored = """
        [
          {"id":"1","name":"ok","pattern":"^x","type":"SSID_REGEX","deviceType":"FLOCK_SAFETY_CAMERA","threatScore":70,"enabled":true,"createdAt":1},
          {"id":"2","name":"future type","pattern":"^y","type":"SOME_NEW_TYPE","deviceType":"FLOCK_SAFETY_CAMERA"},
          {"id":"3","name":"future device","pattern":"^z","type":"BLE_NAME_REGEX","deviceType":"SOME_NEW_DEVICE"},
          {"id":"4","name":"missing pattern","type":"SSID_REGEX"},
          "garbage"
        ]
    """.trimIndent()

    @Test
    fun `unknown rule type is dropped, unknown device type falls back`() {
        val rules = RuleJsonCodec.parseCustomRules(stored)
        assertEquals(listOf("1", "3"), rules.map { it.id })
        assertEquals(DeviceType.FLOCK_SAFETY_CAMERA, rules[0].deviceType)
        assertEquals(DeviceType.UNKNOWN_SURVEILLANCE, rules[1].deviceType)
        assertEquals(50, rules[1].threatScore)
    }

    @Test
    fun `unparseable store reads as empty and is never rewritten`() {
        assertTrue(RuleJsonCodec.parseCustomRules("{not json").isEmpty())
        assertNull(RuleJsonCodec.editArray("{not json") { it })
        assertNull(RuleJsonCodec.editArray("{\"an\":\"object\"}") { it })
    }

    @Test
    fun `edits keep entries this version cannot read`() {
        val updated = RuleJsonCodec.editArray(stored) { RuleJsonCodec.replaceById(it, "1", null) }!!
        assertTrue(updated.contains("SOME_NEW_TYPE"))
        assertTrue(!updated.contains("\"id\":\"1\""))
        val toggled = RuleJsonCodec.editArray(stored) { RuleJsonCodec.setEnabledById(it, "3", false) }!!
        assertEquals(false, RuleJsonCodec.parseCustomRules(toggled).first { it.id == "3" }.enabled)
    }

    @Test
    fun `missing store reads as empty and can be edited`() {
        assertTrue(RuleJsonCodec.parseCustomRules(null).isEmpty())
        assertEquals("[]", RuleJsonCodec.editArray(null) { it })
    }

    @Test
    fun `heuristic rule with an unknown operator is dropped`() {
        val json = """[{"id":"h","name":"n","scannerType":"WIFI","conditions":[{"field":"NOPE","operator":"EQUALS","value":"1"}]}]"""
        assertTrue(RuleJsonCodec.parseHeuristicRules(json).isEmpty())
    }

    @Test
    fun `string set ignores non-strings`() {
        assertEquals(setOf("a"), RuleJsonCodec.parseStringSet("""["a", {"x":1}]"""))
    }
}
