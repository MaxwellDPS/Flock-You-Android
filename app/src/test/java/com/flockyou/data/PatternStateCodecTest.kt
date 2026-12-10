package com.flockyou.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PatternStateCodecTest {

    // ---- Ultrasonic single-source migration: off if either old flag was off ----

    @Test
    fun `ultrasonic migration - both on stays on`() =
        assertTrue(PatternStateCodec.migratedUltrasonicEnabled(detectionFlag = true, privacyFlag = true))

    @Test
    fun `ultrasonic migration - detection off turns it off`() =
        assertFalse(PatternStateCodec.migratedUltrasonicEnabled(detectionFlag = false, privacyFlag = true))

    @Test
    fun `ultrasonic migration - privacy off stays off`() =
        assertFalse(PatternStateCodec.migratedUltrasonicEnabled(detectionFlag = true, privacyFlag = false))

    @Test
    fun `ultrasonic migration - both off stays off`() =
        assertFalse(PatternStateCodec.migratedUltrasonicEnabled(detectionFlag = false, privacyFlag = false))

    // ---- BLE / WiFi: the scan switch the service already obeyed is kept ----

    @Test
    fun `scan migration keeps the scan setting for all four combinations`() {
        for (detection in listOf(true, false)) for (scan in listOf(true, false)) {
            assertEquals(scan, PatternStateCodec.migratedScanEnabled(detection, scan))
        }
    }

    // ---- Pattern lists and schema marker ----

    private val all = GnssPattern.values()
    private val defaults: (GnssPattern) -> Boolean = { it.defaultEnabled }

    @Test
    fun `no stored list resolves to the defaults`() {
        val enabled = PatternStateCodec.resolveEnabled(all, null, null, defaults) { false }
        assertEquals(all.filter { it.defaultEnabled }.toSet(), enabled)
    }

    @Test
    fun `legacy list without marker treats every pattern as known`() {
        val enabled = PatternStateCodec.resolveEnabled(all, "SPOOFING", null, defaults) { false }
        assertEquals(all.filter { it != GnssPattern.SPOOFING }.toSet(), enabled)
    }

    @Test
    fun `pattern missing from the marker gets the new-pattern default`() {
        val known = all.filter { it != GnssPattern.MULTIPATH }.joinToString(",") { it.name }
        val on = PatternStateCodec.resolveEnabled(all, "", known, defaults) { it == GnssPattern.MULTIPATH }
        assertTrue(GnssPattern.MULTIPATH in on)
        val off = PatternStateCodec.resolveEnabled(all, "", known, defaults) { false }
        assertFalse(GnssPattern.MULTIPATH in off)
    }

    @Test
    fun `unknown stored names are ignored`() {
        val enabled = PatternStateCodec.resolveEnabled(all, "NOT_A_PATTERN,JAMMING", null, defaults) { false }
        assertFalse(GnssPattern.JAMMING in enabled)
        assertTrue(GnssPattern.SPOOFING in enabled)
    }

    @Test
    fun `encode then resolve round-trips`() {
        val chosen = setOf(GnssPattern.SPOOFING, GnssPattern.MULTIPATH)
        val enabled = PatternStateCodec.resolveEnabled(
            all, PatternStateCodec.encodeDisabled(all, chosen), PatternStateCodec.encodeKnown(all), defaults
        ) { true }
        assertEquals(chosen, enabled)
    }

    @Test
    fun `parseNames handles null and blanks`() {
        assertNull(PatternStateCodec.parseNames(null))
        assertEquals(setOf("A", "B"), PatternStateCodec.parseNames(" A, ,B "))
    }
}
