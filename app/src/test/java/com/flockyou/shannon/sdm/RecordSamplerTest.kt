package com.flockyou.shannon.sdm

import org.junit.Assert.assertEquals
import org.junit.Test

class RecordSamplerTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    @Test
    fun `records are counted by their first two bytes and the first of each kind is sampled`() {
        val sampler = RecordSampler()
        sampler.note(hex("040009002a0b0c0d0e0f1011ff"))
        sampler.note(hex("0400030011"))
        sampler.note(hex("0101020099aabbccddeeff"))
        sampler.note(hex("07")) // too short to key
        assertEquals(4L, sampler.seen)
        assertEquals("0101:1 0400:2", sampler.kinds())
        // six bytes at most: a header and a message type, not an identity
        assertEquals("0101020099aa of 11; 040009002a0b of 13", sampler.samples())
    }

    @Test
    fun `the number of kinds kept is bounded`() {
        val sampler = RecordSampler()
        repeat(200) { sampler.note(byteArrayOf(it.toByte(), 0, 1, 2)) }
        assertEquals(16, sampler.kinds().split(" ").size)
        assertEquals(200L, sampler.seen)
    }
}
