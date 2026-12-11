package com.flockyou.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RawDataHexFormatTest {

    @Test
    fun `blank input gives no lines`() {
        assertTrue(formatRawDataHex("").isEmpty())
        assertTrue(formatRawDataHex("   ").isEmpty())
        assertEquals(0, rawDataByteCount(""))
    }

    @Test
    fun `even length hex is split into bytes with offset and ascii`() {
        val lines = formatRawDataHex("48656C6C6F")
        assertEquals(1, lines.size)
        val line = lines.single()
        assertFalse(line.isRaw)
        assertEquals(0, line.offset)
        assertEquals("0000", line.offsetLabel)
        assertEquals("48 65 6C 6C 6F", line.hex)
        assertEquals("Hello", line.ascii)
        assertEquals(5, rawDataByteCount("48656C6C6F"))
    }

    @Test
    fun `lower and upper case decode identically and render upper case`() {
        val lower = formatRawDataHex("deadbeef")
        val upper = formatRawDataHex("DEADBEEF")
        val mixed = formatRawDataHex("DeAdBeEf")
        assertEquals(upper, lower)
        assertEquals(upper, mixed)
        assertEquals("DE AD BE EF", upper.single().hex)
    }

    @Test
    fun `odd length is kept verbatim as a single raw line`() {
        val input = "ABC"
        val lines = formatRawDataHex(input)
        assertEquals(1, lines.size)
        assertTrue(lines.single().isRaw)
        assertEquals(input, lines.single().hex)
        assertEquals("", lines.single().ascii)
        assertNull(rawDataByteCount(input))
    }

    @Test
    fun `0x prefix on the whole string is stripped`() {
        val lines = formatRawDataHex("0x4142")
        assertEquals("41 42", lines.single().hex)
        assertEquals("AB", lines.single().ascii)
        assertEquals(formatRawDataHex("4142"), formatRawDataHex("0X4142"))
    }

    @Test
    fun `0x prefix per byte and whitespace separators are accepted`() {
        val expected = formatRawDataHex("414243")
        assertEquals(expected, formatRawDataHex("0x41 0x42 0x43"))
        assertEquals(expected, formatRawDataHex("  41 42\n43\t"))
        assertEquals(expected, formatRawDataHex("41:42:43"))
    }

    @Test
    fun `garbage input is kept verbatim as a single raw line`() {
        val input = "hello world, not hex!"
        val lines = formatRawDataHex(input)
        assertEquals(1, lines.size)
        assertTrue(lines.single().isRaw)
        assertEquals(input, lines.single().hex)
        assertNull(rawDataByteCount(input))
    }

    @Test
    fun `remote id style json is not decoded`() {
        val input = """{"uasId":"ABC"}"""
        assertEquals(input, formatRawDataHex(input).single().hex)
    }

    @Test
    fun `offsets advance by bytes per line and last line is partial`() {
        val hex = (0 until 40).joinToString("") { "%02X".format(it) }
        val lines = formatRawDataHex(hex)
        assertEquals(3, lines.size)
        assertEquals(listOf(0, 16, 32), lines.map { it.offset })
        assertEquals(listOf("0000", "0010", "0020"), lines.map { it.offsetLabel })
        assertEquals(16, lines[0].hex.split(" ").size)
        assertEquals(8, lines[2].hex.split(" ").size)
        assertEquals("20 21 22 23 24 25 26 27", lines[2].hex)
    }

    @Test
    fun `custom bytes per line`() {
        val lines = formatRawDataHex("0102030405", bytesPerLine = 2)
        assertEquals(listOf("01 02", "03 04", "05"), lines.map { it.hex })
        assertEquals(listOf(0, 2, 4), lines.map { it.offset })
    }

    @Test
    fun `ascii column shows printable range and dots for everything else`() {
        // 0x1F (below space), 0x20 space, 0x41 'A', 0x7E '~', 0x7F DEL, 0x80, 0xFF
        val line = formatRawDataHex("1F20417E7F80FF").single()
        assertEquals(". A~...", line.ascii)
        assertEquals(7, line.ascii.length)
    }

    @Test
    fun `every input byte appears in the output`() {
        val hex = (0 until 256).joinToString("") { "%02x".format(it) }
        val lines = formatRawDataHex(hex)
        val allBytes = lines.flatMap { it.hex.split(" ") }
        assertEquals(256, allBytes.size)
        assertEquals(256, lines.sumOf { it.ascii.length })
    }
}
