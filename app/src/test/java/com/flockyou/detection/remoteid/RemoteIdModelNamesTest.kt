package com.flockyou.detection.remoteid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Maker and model label from the serial number ([RemoteIdModelNames]). Serial endings are made up. */
class RemoteIdModelNamesTest {

    private fun snapshot(id: String, type: RemoteIdIdType = RemoteIdIdType.SERIAL_NUMBER) =
        RemoteIdSnapshot(uasId = id, idType = type.name)

    @Test
    fun `known prefixes give the model, others of the maker the maker`() {
        assertEquals("DJI M30T", RemoteIdModelNames.label("1581F5BK1234567890AB"))
        assertEquals("Skydio X10", RemoteIdModelNames.label("1668BR4012345678"))
        assertEquals("DJI", RemoteIdModelNames.label(RemoteIdTestVectors.SERIAL))
    }

    @Test
    fun `unknown makers and malformed serials get no label`() {
        assertNull(RemoteIdModelNames.label("MFR03ABC"))
        // One character short of its own length code; free text that starts like a DJI serial
        assertNull(RemoteIdModelNames.label("1581F5BK1234567890A"))
        assertNull(RemoteIdModelNames.label("1581 my drone"))
        assertNull(RemoteIdModelNames.label(null))
    }

    @Test
    fun `the label is shown with its caution and claims no police use`() {
        val lines = snapshot("1914CR1D123456789").describeLines()
        val line = lines.single { it.startsWith("Likely model") }
        assertTrue(line, line.contains("BRINC Responder") && line.contains("can be faked"))
        assertFalse(lines.any { it.contains("police", ignoreCase = true) })
        assertTrue(snapshot("MFR03ABC").describeLines().none { it.startsWith("Likely model") })
        // Another kind of ID that looks like a serial
        assertNull(snapshot("1914CR1D123456789", RemoteIdIdType.values().first { it != RemoteIdIdType.SERIAL_NUMBER }).modelLabel)
    }
}
