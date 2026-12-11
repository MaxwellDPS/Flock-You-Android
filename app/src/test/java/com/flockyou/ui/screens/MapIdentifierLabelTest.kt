package com.flockyou.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MapIdentifierLabelTest {

    @Test
    fun `hardware address is labelled MAC`() {
        assertEquals("MAC" to "AA:BB:CC:11:22:33", mapIdentifierLabel("AA:BB:CC:11:22:33"))
        assertEquals("MAC" to "aa-bb-cc-11-22-33", mapIdentifierLabel("aa-bb-cc-11-22-33"))
    }

    @Test
    fun `synthetic keys are labelled Source key in any case`() {
        listOf(
            "rts-cts-flood:2437",
            "RTS-CTS-FLOOD:5180",
            "probe-for:flock",
            "Probe-For:axon",
            "esp-rf-433920000",
            "ESP-RF-915000000"
        ).forEach { key ->
            assertEquals(key, "Source key" to key, mapIdentifierLabel(key))
        }
    }

    @Test
    fun `uuid is labelled ID`() {
        val uuid = "123e4567-e89b-12d3-a456-426614174000"
        assertEquals("ID" to uuid, mapIdentifierLabel(uuid))
    }

    @Test
    fun `blank or null gives null`() {
        assertNull(mapIdentifierLabel(null))
        assertNull(mapIdentifierLabel(""))
        assertNull(mapIdentifierLabel("   "))
    }

    @Test
    fun `plain token is labelled ID`() {
        assertEquals("ID" to "peer-token-42", mapIdentifierLabel("peer-token-42"))
    }

    @Test
    fun `marker snippet prefers ssid and name over synthetic keys and never says Unknown when a key exists`() {
        assertEquals("AA:BB:CC:11:22:33", mapMarkerSnippet("AA:BB:CC:11:22:33", "home", "dev"))
        assertEquals("home", mapMarkerSnippet("probe-for:flock", "home", "dev"))
        assertEquals("dev", mapMarkerSnippet("123e4567-e89b-12d3-a456-426614174000", null, "dev"))
        assertEquals("Source key esp-rf-433920000", mapMarkerSnippet("esp-rf-433920000", null, null))
        assertEquals("ID 123e4567-e89b-12d3-a456-426614174000", mapMarkerSnippet("123e4567-e89b-12d3-a456-426614174000", "", null))
        assertEquals("Unknown", mapMarkerSnippet(null, null, null))
    }

    @Test
    fun `identifier line shows every identifier in advanced mode and prefers ssid over a key in simple mode`() {
        assertEquals("Source key probe-for:flock · SSID home", mapIdentifierLine("probe-for:flock", "home", advanced = true))
        assertEquals("SSID home", mapIdentifierLine("probe-for:flock", "home", advanced = false))
        assertEquals("MAC AA:BB:CC:11:22:33", mapIdentifierLine("AA:BB:CC:11:22:33", "home", advanced = false))
        assertEquals("Source key rts-cts-flood:2437", mapIdentifierLine("rts-cts-flood:2437", null, advanced = false))
        assertNull(mapIdentifierLine(null, " ", advanced = true))
    }
}
