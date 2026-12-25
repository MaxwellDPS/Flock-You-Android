package com.flockyou.detection.remoteid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Maker and model label from the serial number ([RemoteIdModels]). Serial endings are made up. */
class RemoteIdModelsTest {

    @Test
    fun `known prefixes give the model, others of the maker the maker`() {
        assertEquals("DJI M30T", RemoteIdModels.label("1581F5BK1234567890AB"))
        assertEquals("Skydio X10", RemoteIdModels.label("1668BR4012345678"))
        assertEquals("DJI", RemoteIdModels.label(RemoteIdTestVectors.SERIAL))
    }

    @Test
    fun `unknown makers and malformed serials get no label`() {
        assertNull(RemoteIdModels.label("MFR03ABC"))
        // One character short of its own length code; free text that starts like a DJI serial
        assertNull(RemoteIdModels.label("1581F5BK1234567890A"))
        assertNull(RemoteIdModels.label("1581 my drone"))
        assertNull(RemoteIdModels.label(null))
    }

    @Test
    fun `the label is shown with its caution and claims no police use`() {
        val lines = RemoteIdSnapshot(uasId = "1914CR1D12345678").describeLines()
        val line = lines.single { it.startsWith("Likely model") }
        assertTrue(line, line.contains("BRINC Responder") && line.contains("can be faked"))
        assertFalse(lines.any { it.contains("police", ignoreCase = true) })
        assertTrue(RemoteIdSnapshot(uasId = "MFR03ABC").describeLines().none { it.startsWith("Likely model") })
    }
}
