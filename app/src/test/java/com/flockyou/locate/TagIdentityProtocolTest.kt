package com.flockyou.locate

import com.flockyou.detection.handler.TagFacts
import com.flockyou.data.model.DeviceType
import com.flockyou.locate.TagIdentityProtocol.Field
import com.flockyou.locate.TagIdentityProtocol.Step
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** Expected bytes are written out from the sources cited in TagIdentity.kt and TrackerSoundProtocol.kt. */
class TagIdentityProtocolTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun uuid(short: String) = UUID.fromString("0000$short-0000-1000-8000-00805f9b34fb")

    @Test
    fun `requests and answers of the unwanted-tracking standard`() {
        assertArrayEquals(bytes(0x04, 0x00), TagIdentityProtocol.request(Field.MANUFACTURER))
        assertArrayEquals(bytes(0x05, 0x00), TagIdentityProtocol.request(Field.MODEL))
        val acme = bytes(0x04, 0x08) + "Acme".toByteArray()
        assertEquals("Acme", TagIdentityProtocol.parseAnswer(Field.MANUFACTURER, acme + bytes(0, 0, 0x41)))
        assertNull(TagIdentityProtocol.parseAnswer(Field.MODEL, acme))
        assertEquals("", TagIdentityProtocol.parseAnswer(Field.MODEL, bytes(0x05, 0x08)))
        assertNull(TagIdentityProtocol.parseAnswer(Field.MODEL, bytes(0x05)))
        val refusal = bytes(0x02, 0x03, 0x04, 0x00, 0xFF, 0xFF)
        assertTrue(TagIdentityProtocol.isRefusal(Field.MANUFACTURER, refusal))
        assertFalse(TagIdentityProtocol.isRefusal(Field.MODEL, refusal))
    }

    @Test
    fun `names from a tag are bounded and printable`() {
        assertEquals("AB", TagIdentityProtocol.cleanName("A\nB\u202E".toByteArray()))
        assertEquals(64, TagIdentityProtocol.cleanName(ByteArray(500) { 0x41 })!!.length)
        assertNull(TagIdentityProtocol.cleanName(bytes(0, 0x41)))
    }

    @Test
    fun `the plan uses what the tag has and never asks for its identifier`() {
        val both = TagIdentityProtocol.plan(
            mapOf(
                TrackerSoundCommands.DULT_SERVICE_UUID to setOf(TrackerSoundCommands.DULT_CHARACTERISTIC_UUID),
                uuid("180a") to setOf(uuid("2a24"), uuid("2a25"))
            )
        )
        assertEquals(listOf(Step.Ask(Field.MANUFACTURER), Step.Ask(Field.MODEL), Step.Read(Field.MODEL)), both)
        assertTrue(TagIdentityProtocol.plan(mapOf(uuid("1800") to setOf(uuid("2a00")))).isEmpty())
    }

    @Test
    fun `Pebblebee ring commands`() {
        val p = TrackerSoundProtocol.PEBBLEBEE
        assertEquals(p, TrackerSoundCommands.selectProtocol(listOf(uuid("fa25"))))
        assertEquals(uuid("2c02"), TrackerSoundCommands.characteristicUuid(p))
        assertArrayEquals(bytes(0x01), TrackerSoundCommands.startCommand(p))
        assertArrayEquals(bytes(0x02), TrackerSoundCommands.stopCommand(p))
        assertFalse(TrackerSoundCommands.usesIndications(p))
        // A tag that also has the standard service is rung by the standard
        assertEquals(
            TrackerSoundProtocol.DULT,
            TrackerSoundCommands.selectProtocol(listOf(uuid("fa25"), TrackerSoundCommands.DULT_SERVICE_UUID))
        )
    }

    @Test
    fun `ringing is not offered for SmartTags but is for Chipolo`() {
        fun facts(kind: TagFacts.Kind, connectable: Boolean? = true) =
            TagFacts(kind, null, null, null, null, connectable, null)
        assertFalse(LocateGuidance.canTryPlaySound(DeviceType.SAMSUNG_SMARTTAG))
        assertFalse(LocateGuidance.canTryPlaySound(null, facts(TagFacts.Kind.SMARTTAG)))
        assertTrue(LocateGuidance.canTryPlaySound(DeviceType.GENERIC_BLE_TRACKER, facts(TagFacts.Kind.CHIPOLO)))
        assertTrue(LocateGuidance.ringSupport(facts(TagFacts.Kind.CHIPOLO))!!.startsWith("You can try"))
        assertTrue(LocateGuidance.ringSupport(facts(TagFacts.Kind.CHIPOLO, false))!!.startsWith("Not right now"))
        assertNull(LocateGuidance.ringSupport(facts(TagFacts.Kind.CHIPOLO, null)))
    }
}
