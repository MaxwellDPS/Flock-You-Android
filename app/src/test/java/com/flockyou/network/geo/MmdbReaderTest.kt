package com.flockyou.network.geo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

class MmdbReaderTest {

    /** Builds a small MaxMind-DB file the way the specification lays it out. */
    private class Builder(private val recordSize: Int) {
        private val data = ByteArrayOutputStream()
        private val nodes = ArrayList<LongArray>().apply { add(longArrayOf(UNSET, UNSET)) }

        fun string(s: String): ByteArray {
            val b = s.toByteArray(Charsets.UTF_8)
            require(b.size < 29)
            return byteArrayOf(((2 shl 5) or b.size).toByte()) + b
        }

        fun uint32(v: Long): ByteArray =
            byteArrayOf(((6 shl 5) or 4).toByte(), (v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

        fun uint16(v: Int): ByteArray = byteArrayOf(((5 shl 5) or 2).toByte(), (v ushr 8).toByte(), v.toByte())

        fun uint64(v: Long): ByteArray =
            byteArrayOf(8, 2) + ByteArray(8) { (v ushr (56 - 8 * it)).toByte() }

        fun bool(v: Boolean): ByteArray = byteArrayOf(if (v) 1 else 0, 7)

        fun pointer(offset: Int): ByteArray {
            require(offset < 2048)
            return byteArrayOf(((1 shl 5) or (offset ushr 8)).toByte(), offset.toByte())
        }

        fun map(vararg entries: Pair<String, ByteArray>): ByteArray {
            var out = byteArrayOf(((7 shl 5) or entries.size).toByte())
            for ((k, v) in entries) out += string(k) + v
            return out
        }

        /** Appends [encoded] to the data section and returns its offset there. */
        fun put(encoded: ByteArray): Int {
            val at = data.size()
            data.write(encoded)
            return at
        }

        fun insert(prefix: ByteArray, prefixBits: Int, dataOffset: Int) {
            val bits = if (prefix.size == 4) ByteArray(12) + prefix else prefix
            val length = if (prefix.size == 4) 96 + prefixBits else prefixBits
            var node = 0
            for (i in 0 until length) {
                val bit = (bits[i ushr 3].toInt() ushr (7 - (i and 7))) and 1
                if (i == length - 1) {
                    nodes[node][bit] = DATA + dataOffset
                } else {
                    if (nodes[node][bit] == UNSET) {
                        nodes.add(longArrayOf(UNSET, UNSET))
                        nodes[node][bit] = (nodes.size - 1).toLong()
                    }
                    node = nodes[node][bit].toInt()
                }
            }
        }

        fun build(): ByteArray {
            val count = nodes.size
            val out = ByteArrayOutputStream()
            fun resolve(v: Long): Long = when {
                v == UNSET -> count.toLong()
                v >= DATA -> count + 16 + (v - DATA)
                else -> v
            }
            for (n in nodes) {
                val l = resolve(n[0]); val r = resolve(n[1])
                when (recordSize) {
                    24 -> { w(out, l, 3); w(out, r, 3) }
                    28 -> {
                        w(out, l and 0xFFFFFF, 3)
                        out.write((((l ushr 24) and 0xF) shl 4 or ((r ushr 24) and 0xF)).toInt())
                        w(out, r and 0xFFFFFF, 3)
                    }
                    else -> { w(out, l, 4); w(out, r, 4) }
                }
            }
            out.write(ByteArray(16))
            out.write(data.toByteArray())
            out.write(byteArrayOf(0xAB.toByte(), 0xCD.toByte(), 0xEF.toByte()) + "MaxMind.com".toByteArray())
            out.write(
                map(
                    "node_count" to uint32(count.toLong()),
                    "record_size" to uint16(recordSize),
                    "ip_version" to uint16(6),
                    "database_type" to string("test lite"),
                    "build_epoch" to uint64(1765000000L)
                )
            )
            return out.toByteArray()
        }

        private fun w(out: ByteArrayOutputStream, v: Long, bytes: Int) {
            for (i in bytes - 1 downTo 0) out.write((v ushr (8 * i)).toInt() and 0xFF)
        }

        companion object {
            const val UNSET = -1L
            const val DATA = 1L shl 40
        }
    }

    private fun sample(recordSize: Int): ByteArray {
        val b = Builder(recordSize)
        val us = b.put(b.map("country" to b.string("United States"), "country_code" to b.string("US"), "asn" to b.string("AS15169")))
        val name = b.put(b.string("Germany"))
        val de = b.put(b.map("country" to b.pointer(name), "country_code" to b.string("DE"), "anycast" to b.bool(true), "n" to b.uint32(4_000_000_000L)))
        b.insert(byteArrayOf(8, 8, 8, 0), 24, us)
        b.insert(IpLiteral.parse("2001:db8::")!!, 32, de)
        return b.build()
    }

    @Test
    fun `finds IPv4 and IPv6 records with every record size`() {
        for (size in listOf(24, 28, 32)) {
            val reader = MmdbReader(ByteBuffer.wrap(sample(size)))
            assertEquals(size, reader.recordSize)
            assertEquals(6, reader.ipVersion)
            assertEquals("test lite", reader.databaseType)
            assertEquals(1765000000L, reader.buildEpochSeconds)

            val us = reader.lookup(IpLiteral.parse("8.8.8.8")!!) as Map<*, *>
            assertEquals("US", us["country_code"])
            assertEquals("United States", us["country"])

            val de = reader.lookup(IpLiteral.parse("2001:db8:1::5")!!) as Map<*, *>
            assertEquals("DE", de["country_code"])
            assertEquals("a pointer value is followed", "Germany", de["country"])
            assertEquals(true, de["anycast"])
            assertEquals(4_000_000_000L, de["n"])

            assertNull(reader.lookup(IpLiteral.parse("8.8.9.8")!!))
            assertNull(reader.lookup(IpLiteral.parse("9.9.9.9")!!))
            assertNull(reader.lookup(IpLiteral.parse("2001:db9::1")!!))
            assertNull(reader.lookup(ByteArray(5)))
        }
    }

    @Test
    fun `pointer loops and pointer fan-out are refused, not followed forever`() {
        // A value that points at itself
        val loop = Builder(24)
        val self = loop.put(loop.pointer(0))
        loop.insert(byteArrayOf(8, 8, 8, 0), 24, self)
        // Maps whose entries all point at the next map: 8 levels of 30 entries each
        val fan = Builder(24)
        var target = fan.put(fan.string("x"))
        repeat(8) {
            val entries = Array(28) { i -> "k$i" to fan.pointer(target) }
            target = fan.put(fan.map(*entries))
        }
        fan.insert(byteArrayOf(8, 8, 8, 0), 24, target)

        for (bytes in listOf(loop.build(), fan.build())) {
            val reader = MmdbReader(ByteBuffer.wrap(bytes))
            try {
                reader.lookup(byteArrayOf(8, 8, 8, 8))
                fail("expected MmdbFormatException")
            } catch (e: MmdbFormatException) {
                // expected
            }
        }
    }

    @Test
    fun `a file that is not a database is refused`() {
        for (bytes in listOf(ByteArray(0), ByteArray(4096), "hello".toByteArray())) {
            try {
                MmdbReader(ByteBuffer.wrap(bytes))
                fail("expected MmdbFormatException")
            } catch (e: MmdbFormatException) {
                // expected
            }
        }
    }

    @Test
    fun `damaged files never fail with anything but MmdbFormatException`() {
        val addresses = listOf("8.8.8.8", "2001:db8::1", "1.2.3.4").map { IpLiteral.parse(it)!! }
        var refused = 0
        for (seed in 1L..8L) for (recordSize in listOf(24, 28, 32)) {
          val good = sample(recordSize)
          val random = java.util.Random(seed)
          repeat(1500) { round ->
            val bytes = if (round % 2 == 0) {
                good.copyOf(random.nextInt(good.size + 1))
            } else {
                good.copyOf().also { c -> repeat(1 + random.nextInt(4)) { c[random.nextInt(c.size)] = random.nextInt(256).toByte() } }
            }
            try {
                val reader = MmdbReader(ByteBuffer.wrap(bytes))
                addresses.forEach { reader.lookup(it) }
            } catch (e: MmdbFormatException) {
                refused++
            }
          }
        }
        assertTrue("some damaged files must have been refused", refused > 0)
    }

    @Test
    fun `country is read from IPinfo and GeoLite2 layouts`() {
        assertEquals(
            IpCountry("Germany", "DE"),
            IpCountryDatabase.countryOf(mapOf("country" to "Germany", "country_code" to "DE", "asn" to "AS1"))
        )
        assertEquals(
            IpCountry("France", "FR"),
            IpCountryDatabase.countryOf(mapOf("country" to mapOf("iso_code" to "FR", "names" to mapOf("en" to "France"))))
        )
        assertNull(IpCountryDatabase.countryOf(mapOf("asn" to "AS1")))
        assertNull(IpCountryDatabase.countryOf("text"))
        assertNull(IpCountryDatabase.countryOf(null))
    }

    @Test
    fun `only address literals are parsed`() {
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), IpLiteral.parse("1.2.3.4"))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), IpLiteral.parse(" 1.2.3.4 "))
        assertEquals(16, IpLiteral.parse("2001:db8::1")!!.size)
        assertEquals(16, IpLiteral.parse("::1")!!.size)
        assertNull(IpLiteral.parse("256.1.1.1"))
        assertNull(IpLiteral.parse("1.2.3"))
        assertNull(IpLiteral.parse("example.com"))
        assertNull(IpLiteral.parse("localhost"))
        assertNull(IpLiteral.parse("abc"))
        assertNull(IpLiteral.parse("zz::1"))
        assertNull(IpLiteral.parse(""))
    }
}
