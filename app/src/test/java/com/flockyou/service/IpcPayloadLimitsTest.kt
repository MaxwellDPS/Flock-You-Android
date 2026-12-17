package com.flockyou.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IpcPayloadLimitsTest {

    private fun json(list: List<Int>) = list.joinToString(",", "[", "]")

    @Test
    fun `short lists are sent whole`() {
        val list = (1..5).toList()
        assertEquals(json(list), IpcPayloadLimits.boundedJson(list, 10, IpcPayloadLimits.tail()) { json(it) })
    }

    @Test
    fun `tail keeps the newest of an oldest-first list`() {
        val list = (1..200).toList()
        val out = IpcPayloadLimits.tail<Int>().select(list, 3)
        assertEquals(listOf(198, 199, 200), out)
    }

    @Test
    fun `head keeps the newest of a newest-first list`() {
        val list = (200 downTo 1).toList()
        assertEquals(listOf(200, 199, 198), IpcPayloadLimits.head<Int>().select(list, 3))
    }

    @Test
    fun `newestBy keeps the most recent items in their original order`() {
        data class Item(val id: Int, val time: Long)
        val list = listOf(Item(1, 50), Item(2, 10), Item(3, 40), Item(4, 30), Item(5, 20))
        val out = IpcPayloadLimits.newestBy<Item> { it.time }.select(list, 3)
        assertEquals(listOf(1, 3, 4), out.map { it.id })
    }

    @Test
    fun `item cap is applied before serialising`() {
        val list = (1..1000).toList()
        val out = IpcPayloadLimits.boundedJson(list, IpcPayloadLimits.MAX_LIST_ITEMS, IpcPayloadLimits.tail()) { json(it) }
        assertEquals(json((901..1000).toList()), out)
    }

    @Test
    fun `oversized payload keeps the largest number of entries that fits`() {
        // Each entry is 8 characters with its separator: "1000001," ; 100 chars hold 12
        val list = (1..100).map { 1_000_000 + it }
        val out = IpcPayloadLimits.boundedJson(list, 100, IpcPayloadLimits.tail(), maxChars = 100) { json(it) }
        assertEquals(json((89..100).map { 1_000_000 + it }), out)
        assertTrue(out.length <= 100)
        // One more entry would not fit
        assertTrue(json((88..100).map { 1_000_000 + it }).length > 100)
    }

    @Test
    fun `fitting a long list serialises it a logarithmic number of times`() {
        var calls = 0
        val list = (1..250).toList()
        IpcPayloadLimits.boundedJson(list, 250, IpcPayloadLimits.head(), maxChars = 200) { calls++; json(it) }
        assertTrue("calls=$calls", calls <= 10)
    }

    @Test
    fun `one list stays under the size the platform reports as too large`() {
        // A Parcel stores two bytes per character; a failed one-way call over 200 KB is
        // TransactionTooLargeException, and one-way calls share a ~500 KB buffer.
        assertTrue(IpcPayloadLimits.MAX_JSON_CHARS * 2 < 200 * 1024)
        assertEquals(IpcPayloadLimits.MAX_JSON_CHARS, com.flockyou.adsb.live.AdsbIpc.MAX_JSON_CHARS)
    }

    @Test
    fun `oversized payload still holds the newest entries`() {
        val list = (1..100).map { 1_000_000 + it }
        val out = IpcPayloadLimits.boundedJson(list, 100, IpcPayloadLimits.tail(), maxChars = 100) { json(it) }
        assertTrue(out.length <= 100)
        // Still the newest entries
        assertTrue(out.endsWith("1000100]"))
    }

    @Test
    fun `a single entry larger than the budget degrades to an empty list`() {
        val out = IpcPayloadLimits.boundedJson(listOf(1), 10, IpcPayloadLimits.head(), maxChars = 2) { "x".repeat(10 * it.size) }
        assertEquals("", out)
    }

    @Test
    fun `too large is logged once per message type`() {
        val type = 987_654
        assertTrue(IpcPayloadLimits.firstTooLarge(type))
        assertFalse(IpcPayloadLimits.firstTooLarge(type))
    }
}
