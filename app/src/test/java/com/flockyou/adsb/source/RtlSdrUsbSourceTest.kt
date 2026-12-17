package com.flockyou.adsb.source

import com.flockyou.adsb.decode.AdsbMessage
import com.flockyou.adsb.live.AdsbSourceKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/**
 * The glue between the stick and the decoder, without hardware: I/Q blocks as the driver
 * would deliver them (any length, timeouts with nothing, then a failure) must come out as the
 * same messages the decoder tests expect.
 */
class RtlSdrUsbSourceTest {

    private val frames = listOf(SyntheticIq.IDENTIFICATION, SyntheticIq.VELOCITY, SyntheticIq.IDENTIFICATION)
    private val iq = SyntheticIq.iq(frames)

    /** Hands out [data] in reads of the given sizes, then fails like an unplugged stick. */
    private class FakeSamples(private val data: ByteArray, private val sizes: List<Int>) : SampleSource {
        private var position = 0
        private var read = 0
        var closed = false
        override fun read(buffer: ByteArray): Int {
            if (position >= data.size) throw IOException("Reading from the stick failed (stick disconnected)")
            val size = sizes[read++ % sizes.size]
            val n = minOf(size, buffer.size, data.size - position)
            data.copyInto(buffer, 0, position, position + n)
            position += n
            return n
        }
        override fun close() { closed = true }
    }

    private fun decodeAll(sizes: List<Int>): List<AdsbMessage> {
        val out = mutableListOf<AdsbMessage>()
        val decoder = IqMessageDecoder()
        var position = 0
        var i = 0
        while (position < iq.size) {
            val n = minOf(sizes[i++ % sizes.size], iq.size - position)
            decoder.feed(iq.copyOfRange(position, position + n)) { m, _ -> out += m }
            position += n
        }
        return out
    }

    @Test
    fun `one block gives the identification and the velocity`() {
        val messages = decodeAll(listOf(iq.size))
        assertEquals(3, messages.size)
        val id = messages[0] as AdsbMessage.Identification
        assertEquals(0x4840D6, id.icao)
        assertEquals("KLM1023", id.callsign.trim())
        assertTrue(messages[1] is AdsbMessage.Velocity)
        assertEquals(0x485020, messages[1].icao)
    }

    @Test
    fun `odd and uneven block sizes decode the same messages`() {
        val whole = decodeAll(listOf(iq.size))
        // Odd sizes split samples between I and Q; zero-length reads are timeouts
        assertEquals(whole, decodeAll(listOf(1, 511, 0, 777, 3)))
        assertEquals(whole, decodeAll(listOf(513)))
        assertEquals(whole, decodeAll(listOf(2)))
    }

    @Test
    fun `the source feeds the decoder until the stick fails, then closes it`() {
        val fake = FakeSamples(iq, listOf(1001, 0, 4096))
        val source = RtlSdrUsbSource(openSamples = { fake }, blockBytes = 8192)
        assertEquals(AdsbSourceKind.USB, source.kind)
        val messages = mutableListOf<AdsbMessage>()
        try {
            runBlocking { source.run { m, repaired -> assertFalse(repaired); messages += m } }
            fail("an unplugged stick must end the run with an exception")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("disconnected"))
        }
        assertEquals(3, messages.size)
        assertTrue("the stick is closed by the reader", fake.closed)
        assertEquals(3L, source.decoder!!.demodulator.stats.frames)
    }

    @Test
    fun `a failure to open is passed on`() {
        val source = RtlSdrUsbSource(openSamples = { throw IOException("Could not open the stick (access denied)") })
        try {
            runBlocking { source.run { _, _ -> } }
            fail()
        } catch (e: IOException) {
            assertEquals("Could not open the stick (access denied)", e.message)
        }
    }
}
