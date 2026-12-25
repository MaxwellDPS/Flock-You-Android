package com.flockyou.locate

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Expected values are written out literally from the sources cited in TrackerSoundProtocol.kt
 * (draft-ietf-dult-accessory-protocol-01 and AirGuard), not derived from the constants under test.
 */
class TrackerSoundProtocolTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun `dult opcodes are encoded little endian`() {
        assertArrayEquals(bytes(0x00, 0x03), TrackerSoundCommands.encodeDultOpcode(0x0300))
        assertArrayEquals(bytes(0x01, 0x03), TrackerSoundCommands.encodeDultOpcode(0x0301))
        assertArrayEquals(bytes(0xFF, 0xFF), TrackerSoundCommands.encodeDultOpcode(0xFFFF))
        assertArrayEquals(bytes(0x05, 0x00), TrackerSoundCommands.encodeDultOpcode(0x0005))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `opcode wider than 16 bits is rejected`() {
        TrackerSoundCommands.encodeDultOpcode(0x10000)
    }

    @Test
    fun `start and stop commands per protocol`() {
        assertArrayEquals(bytes(0x00, 0x03), TrackerSoundCommands.startCommand(TrackerSoundProtocol.DULT))
        assertArrayEquals(bytes(0x01, 0x03), TrackerSoundCommands.stopCommand(TrackerSoundProtocol.DULT))

        assertArrayEquals(
            bytes(0x01, 0x00, 0x03),
            TrackerSoundCommands.startCommand(TrackerSoundProtocol.APPLE_FIND_MY_ACCESSORY)
        )
        assertArrayEquals(
            bytes(0x01, 0x01, 0x03),
            TrackerSoundCommands.stopCommand(TrackerSoundProtocol.APPLE_FIND_MY_ACCESSORY)
        )

        assertArrayEquals(bytes(0xAF), TrackerSoundCommands.startCommand(TrackerSoundProtocol.AIRTAG))
        assertNull(TrackerSoundCommands.stopCommand(TrackerSoundProtocol.AIRTAG))
    }

    @Test
    fun `service and characteristic uuids`() {
        assertEquals(
            UUID.fromString("15190001-12f4-c226-88ed-2ac5579f2a85"),
            TrackerSoundCommands.serviceUuid(TrackerSoundProtocol.DULT)
        )
        assertEquals(
            UUID.fromString("8e0c0001-1d68-fb92-bf61-48377421680e"),
            TrackerSoundCommands.characteristicUuid(TrackerSoundProtocol.DULT)
        )
        assertEquals(
            UUID.fromString("0000fd44-0000-1000-8000-00805f9b34fb"),
            TrackerSoundCommands.serviceUuid(TrackerSoundProtocol.APPLE_FIND_MY_ACCESSORY)
        )
        assertEquals(
            UUID.fromString("4f860003-943b-49ef-bed4-2f730304427a"),
            TrackerSoundCommands.characteristicUuid(TrackerSoundProtocol.APPLE_FIND_MY_ACCESSORY)
        )
        assertEquals(
            UUID.fromString("7dfc9000-7d1c-4951-86aa-8d9728f8d66c"),
            TrackerSoundCommands.serviceUuid(TrackerSoundProtocol.AIRTAG)
        )
        assertEquals(
            UUID.fromString("7dfc9001-7d1c-4951-86aa-8d9728f8d66c"),
            TrackerSoundCommands.characteristicUuid(TrackerSoundProtocol.AIRTAG)
        )
    }

    @Test
    fun `protocol selection prefers dult then find my then airtag`() {
        val dult = TrackerSoundCommands.DULT_SERVICE_UUID
        val findMy = TrackerSoundCommands.FIND_MY_ACCESSORY_SERVICE_UUID
        val airTag = TrackerSoundCommands.AIRTAG_SERVICE_UUID
        val battery = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")

        assertEquals(TrackerSoundProtocol.DULT, TrackerSoundCommands.selectProtocol(listOf(battery, airTag, findMy, dult)))
        assertEquals(TrackerSoundProtocol.APPLE_FIND_MY_ACCESSORY, TrackerSoundCommands.selectProtocol(listOf(airTag, findMy)))
        assertEquals(TrackerSoundProtocol.AIRTAG, TrackerSoundCommands.selectProtocol(listOf(battery, airTag)))
    }

    @Test
    fun `no supported service means no protocol`() {
        assertNull(TrackerSoundCommands.selectProtocol(emptyList()))
        assertNull(
            TrackerSoundCommands.selectProtocol(
                listOf(
                    UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb"),
                    // Tile and SmartTag services: no non-owner sound mechanism
                    UUID.fromString("0000feed-0000-1000-8000-00805f9b34fb"),
                    UUID.fromString("0000fd5a-0000-1000-8000-00805f9b34fb")
                )
            )
        )
    }

    @Test
    fun `only the airtag service works without indications`() {
        assertTrue(TrackerSoundCommands.usesIndications(TrackerSoundProtocol.DULT))
        assertTrue(TrackerSoundCommands.usesIndications(TrackerSoundProtocol.APPLE_FIND_MY_ACCESSORY))
        assertFalse(TrackerSoundCommands.usesIndications(TrackerSoundProtocol.AIRTAG))
    }

    @Test
    fun `parses a successful command response to sound start`() {
        // Command_Response 0x0302, CommandOpCode 0x0300, ResponseStatus 0x0000
        val message = TrackerSoundCommands.parseDultIndication(bytes(0x02, 0x03, 0x00, 0x03, 0x00, 0x00))
        assertEquals(DultMessage.CommandResponse(0x0300, 0x0000), message)
        assertTrue((message as DultMessage.CommandResponse).isSuccess)
    }

    @Test
    fun `parses a refused sound start`() {
        // ResponseStatus 0xFFFF Invalid_command: accessory is near its owner
        val refused = TrackerSoundCommands.parseDultIndication(bytes(0x02, 0x03, 0x00, 0x03, 0xFF, 0xFF))
            as DultMessage.CommandResponse
        assertEquals(0x0300, refused.commandOpcode)
        assertEquals(0xFFFF, refused.status)
        assertFalse(refused.isSuccess)

        // ResponseStatus 0x0001 Invalid_state: already playing
        val busy = TrackerSoundCommands.parseDultIndication(bytes(0x02, 0x03, 0x00, 0x03, 0x01, 0x00))
            as DultMessage.CommandResponse
        assertEquals(0x0001, busy.status)
        assertFalse(busy.isSuccess)
    }

    @Test
    fun `parses sound completed and other opcodes`() {
        assertEquals(DultMessage.SoundCompleted, TrackerSoundCommands.parseDultIndication(bytes(0x03, 0x03)))
        // Get_Product_Data_Response 0x0803 with 8 bytes of product data
        assertEquals(
            DultMessage.Other(0x0803),
            TrackerSoundCommands.parseDultIndication(bytes(0x03, 0x08, 1, 2, 3, 4, 5, 6, 7, 8))
        )
    }

    @Test
    fun `malformed indications are rejected`() {
        assertNull(TrackerSoundCommands.parseDultIndication(null))
        assertNull(TrackerSoundCommands.parseDultIndication(ByteArray(0)))
        assertNull(TrackerSoundCommands.parseDultIndication(bytes(0x02)))
        // Command_Response cut short
        assertNull(TrackerSoundCommands.parseDultIndication(bytes(0x02, 0x03, 0x00, 0x03)))
        assertNull(TrackerSoundCommands.parseDultIndication(bytes(0x02, 0x03, 0x00, 0x03, 0x00)))
    }

    @Test
    fun `status descriptions distinguish refusal from busy`() {
        val refused = TrackerSoundCommands.describeDultStatus(0xFFFF)
        val busy = TrackerSoundCommands.describeDultStatus(0x0001)
        assertTrue(refused.contains("refused"))
        assertTrue(busy.contains("already playing"))
        assertNotEquals(refused, busy)
        assertTrue(TrackerSoundCommands.describeDultStatus(0x0003).contains("0x0003"))
        assertTrue(TrackerSoundCommands.describeDultStatus(0x1234).contains("0x1234"))
    }

    @Test
    fun `a missed connection is tried five times in all`() {
        assertTrue(TrackerSoundCommands.shouldRetryConnect(1))
        assertTrue(TrackerSoundCommands.shouldRetryConnect(4))
        assertFalse(TrackerSoundCommands.shouldRetryConnect(5))
    }
}
