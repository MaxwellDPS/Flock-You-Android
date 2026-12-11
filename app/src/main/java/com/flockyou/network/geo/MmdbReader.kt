package com.flockyou.network.geo

import java.io.IOException
import java.nio.ByteBuffer

/** The file is not a database this reader understands, or it is damaged. */
class MmdbFormatException(message: String) : IOException(message)

/**
 * Read-only reader for the MaxMind DB file format, version 2.0 (specification:
 * https://maxmind.github.io/MaxMind-DB/). IPinfo publishes its free "IPinfo Lite" database
 * in this format.
 *
 * The reader works on a [ByteBuffer], normally a memory-mapped file, and only uses absolute
 * reads, so one instance can be shared between threads. The file comes from the user, so it is
 * treated as untrusted: every offset is bounds-checked, nesting depth, collection sizes and the
 * number of values per record are limited (so a pointer loop or a pointer fan-out cannot hang
 * or exhaust the stack), a lookup walks at most one tree node per address bit, and any violation ends in [MmdbFormatException] instead of a crash.
 *
 * Pure: no Android types. Unit tested in MmdbReaderTest.
 */
class MmdbReader(source: ByteBuffer) {

    private val buf: ByteBuffer = source.asReadOnlyBuffer()
    private val length: Int = buf.limit()

    val nodeCount: Int
    val recordSize: Int
    val ipVersion: Int
    val databaseType: String
    /** Build time of the database, seconds since the Unix epoch; 0 when not stated. */
    val buildEpochSeconds: Long

    private val searchTreeSize: Int
    private val dataSectionStart: Int

    init {
        val metadataStart = findMetadataStart()
        val metadata = Decoder(pointerBase = metadataStart).decode(metadataStart, 0).value as? Map<*, *>
            ?: throw MmdbFormatException("metadata is not a map")
        nodeCount = (metadata["node_count"] as? Number)?.toLong()?.takeIf { it in 1..MAX_NODES }?.toInt()
            ?: throw MmdbFormatException("bad node_count")
        recordSize = (metadata["record_size"] as? Number)?.toInt()?.takeIf { it == 24 || it == 28 || it == 32 }
            ?: throw MmdbFormatException("unsupported record_size")
        ipVersion = (metadata["ip_version"] as? Number)?.toInt()?.takeIf { it == 4 || it == 6 }
            ?: throw MmdbFormatException("bad ip_version")
        databaseType = (metadata["database_type"] as? String).orEmpty()
        buildEpochSeconds = (metadata["build_epoch"] as? Number)?.toLong() ?: 0L

        val treeBytes = nodeCount.toLong() * recordSize / 4
        if (treeBytes + DATA_SEPARATOR_SIZE > metadataStart) {
            throw MmdbFormatException("search tree is larger than the file")
        }
        searchTreeSize = treeBytes.toInt()
        dataSectionStart = searchTreeSize + DATA_SEPARATOR_SIZE
    }

    /**
     * The record stored for [address] (4 or 16 bytes, network order), or null when the
     * database has none. Records are maps of string keys to strings, numbers, booleans,
     * lists and maps.
     */
    fun lookup(address: ByteArray): Any? {
        if (address.size != 4 && address.size != 16) return null
        if (address.size == 16 && ipVersion == 4) return null

        var node = 0
        if (address.size == 4 && ipVersion == 6) {
            // IPv4 addresses live under ::/96 in an IPv6 tree
            repeat(96) {
                if (node >= nodeCount) return@repeat
                node = readRecord(node, 0)
            }
        }
        var bit = 0
        val bits = address.size * 8
        while (bit < bits && node < nodeCount) {
            val b = address[bit ushr 3].toInt() and 0xFF
            node = readRecord(node, (b ushr (7 - (bit and 7))) and 1)
            bit++
        }
        if (node <= nodeCount) return null // == nodeCount: no data; < nodeCount: prefix too short

        val offset = node.toLong() - nodeCount + searchTreeSize
        if (offset < dataSectionStart || offset >= length) {
            throw MmdbFormatException("data pointer outside the data section")
        }
        return Decoder(pointerBase = dataSectionStart).decode(offset.toInt(), 0).value
    }

    private fun readRecord(node: Int, side: Int): Int {
        val base = node.toLong() * recordSize / 4
        if (base + recordSize / 4 > searchTreeSize) throw MmdbFormatException("node outside the search tree")
        val o = base.toInt()
        val value: Long = when (recordSize) {
            24 -> if (side == 0) u24(o) else u24(o + 3)
            28 -> {
                val middle = u8(o + 3)
                if (side == 0) ((middle and 0xF0).toLong() shl 20) or u24(o)
                else ((middle and 0x0F).toLong() shl 24) or u24(o + 4)
            }
            else -> if (side == 0) u32(o) else u32(o + 4)
        }
        if (value > Int.MAX_VALUE) throw MmdbFormatException("record value out of range")
        return value.toInt()
    }

    private fun findMetadataStart(): Int {
        val marker = METADATA_MARKER
        val lowest = maxOf(0, length - METADATA_SEARCH_BYTES)
        var i = length - marker.size
        while (i >= lowest) {
            var match = true
            for (j in marker.indices) {
                if (buf.get(i + j) != marker[j]) { match = false; break }
            }
            if (match) return i + marker.size
            i--
        }
        throw MmdbFormatException("not a MaxMind DB file (no metadata marker)")
    }

    private fun u8(offset: Int): Int {
        if (offset < 0 || offset >= length) throw MmdbFormatException("read past the end of the file")
        return buf.get(offset).toInt() and 0xFF
    }

    private fun u24(offset: Int): Long =
        (u8(offset).toLong() shl 16) or (u8(offset + 1).toLong() shl 8) or u8(offset + 2).toLong()

    private fun u32(offset: Int): Long = (u24(offset) shl 8) or u8(offset + 3).toLong()

    private class Decoded(val value: Any?, val next: Int)

    /** Data-section decoder. [pointerBase] is the offset that pointers are relative to. */
    private inner class Decoder(private val pointerBase: Int) {

        /** Values decoded so far; bounds the work a crafted record can cause. */
        private var steps = 0

        fun decode(offset: Int, depth: Int): Decoded {
            if (depth > MAX_DEPTH) throw MmdbFormatException("data nested too deeply")
            if (++steps > MAX_VALUES_PER_RECORD) throw MmdbFormatException("record too large")
            val control = u8(offset)
            var pos = offset + 1
            var type = control ushr 5

            if (type == TYPE_POINTER) {
                val pointerSize = (control ushr 3) and 0x3
                val low = control and 0x7
                val target: Long = when (pointerSize) {
                    0 -> ((low shl 8) or u8(pos)).toLong()
                    1 -> 2048L + ((low.toLong() shl 16) or (u8(pos).toLong() shl 8) or u8(pos + 1).toLong())
                    2 -> 526336L + ((low.toLong() shl 24) or u24(pos))
                    else -> u32(pos)
                }
                pos += pointerSize + 1
                val absolute = pointerBase + target
                if (absolute >= length) throw MmdbFormatException("pointer past the end of the file")
                return Decoded(decode(absolute.toInt(), depth + 1).value, pos)
            }

            if (type == TYPE_EXTENDED) {
                type = 7 + u8(pos)
                pos++
            }

            var size = control and 0x1F
            when (size) {
                29 -> { size = 29 + u8(pos); pos += 1 }
                30 -> { size = 285 + ((u8(pos) shl 8) or u8(pos + 1)); pos += 2 }
                31 -> { size = 65821 + u24(pos).toInt(); pos += 3 }
            }

            return when (type) {
                TYPE_UTF8 -> Decoded(String(bytes(pos, size), Charsets.UTF_8), pos + size)
                TYPE_BYTES -> Decoded(bytes(pos, size), pos + size)
                TYPE_DOUBLE -> {
                    if (size != 8) throw MmdbFormatException("bad double size")
                    Decoded(java.lang.Double.longBitsToDouble(unsigned(pos, 8)), pos + 8)
                }
                TYPE_FLOAT -> {
                    if (size != 4) throw MmdbFormatException("bad float size")
                    Decoded(java.lang.Float.intBitsToFloat(unsigned(pos, 4).toInt()), pos + 4)
                }
                TYPE_UINT16, TYPE_UINT32 -> {
                    if (size > 4) throw MmdbFormatException("bad integer size")
                    Decoded(unsigned(pos, size), pos + size)
                }
                TYPE_INT32 -> {
                    if (size > 4) throw MmdbFormatException("bad integer size")
                    Decoded(unsigned(pos, size).toInt(), pos + size)
                }
                TYPE_UINT64, TYPE_UINT128 -> {
                    if (size > 16) throw MmdbFormatException("bad integer size")
                    Decoded(java.math.BigInteger(1, bytes(pos, size)), pos + size)
                }
                TYPE_BOOLEAN -> Decoded(size != 0, pos)
                TYPE_MAP -> {
                    checkCount(size, pos)
                    val map = LinkedHashMap<String, Any?>(minOf(size, 16))
                    repeat(size) {
                        val key = decode(pos, depth + 1)
                        val name = key.value as? String ?: throw MmdbFormatException("map key is not a string")
                        val value = decode(key.next, depth + 1)
                        map[name] = value.value
                        pos = value.next
                    }
                    Decoded(map, pos)
                }
                TYPE_ARRAY -> {
                    checkCount(size, pos)
                    val list = ArrayList<Any?>(minOf(size, 16))
                    repeat(size) {
                        val item = decode(pos, depth + 1)
                        list.add(item.value)
                        pos = item.next
                    }
                    Decoded(list, pos)
                }
                else -> throw MmdbFormatException("unsupported data type $type")
            }
        }

        /** A collection cannot hold more entries than there are bytes left in the file. */
        private fun checkCount(count: Int, pos: Int) {
            if (count < 0 || count > length - pos) throw MmdbFormatException("collection larger than the file")
        }

        private fun bytes(pos: Int, size: Int): ByteArray {
            if (size < 0 || pos < 0 || pos.toLong() + size > length) {
                throw MmdbFormatException("value runs past the end of the file")
            }
            val out = ByteArray(size)
            for (i in 0 until size) out[i] = buf.get(pos + i)
            return out
        }

        private fun unsigned(pos: Int, size: Int): Long {
            var v = 0L
            for (i in 0 until size) v = (v shl 8) or u8(pos + i).toLong()
            return v
        }
    }

    companion object {
        private const val DATA_SEPARATOR_SIZE = 16
        private const val MAX_DEPTH = 32
        /** A country record holds about ten values; pointers could otherwise multiply the work. */
        private const val MAX_VALUES_PER_RECORD = 4096
        private const val MAX_NODES = 256L * 1024 * 1024
        /** The specification puts the metadata within the last 128 KiB of the file. */
        private const val METADATA_SEARCH_BYTES = 128 * 1024

        private const val TYPE_EXTENDED = 0
        private const val TYPE_POINTER = 1
        private const val TYPE_UTF8 = 2
        private const val TYPE_DOUBLE = 3
        private const val TYPE_BYTES = 4
        private const val TYPE_UINT16 = 5
        private const val TYPE_UINT32 = 6
        private const val TYPE_MAP = 7
        private const val TYPE_INT32 = 8
        private const val TYPE_UINT64 = 9
        private const val TYPE_UINT128 = 10
        private const val TYPE_ARRAY = 11
        private const val TYPE_BOOLEAN = 14
        private const val TYPE_FLOAT = 15

        /** 0xABCDEF followed by "MaxMind.com". */
        private val METADATA_MARKER: ByteArray =
            byteArrayOf(0xAB.toByte(), 0xCD.toByte(), 0xEF.toByte()) + "MaxMind.com".toByteArray(Charsets.US_ASCII)
    }
}

/** Parses IP address literals without ever asking a resolver. */
object IpLiteral {

    private val IPV4 = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")
    private val IPV6_CHARS = Regex("""^[0-9a-fA-F:.]{2,45}$""")

    /** Network-order bytes (4 or 16) of an IPv4 or IPv6 literal; null for anything else. */
    fun parse(text: String): ByteArray? {
        val s = text.trim()
        IPV4.matchEntire(s)?.let { m ->
            val parts = m.groupValues.drop(1).map { it.toInt() }
            if (parts.any { it > 255 }) return null
            return ByteArray(4) { parts[it].toByte() }
        }
        if (':' !in s || !IPV6_CHARS.matches(s)) return null
        // A string with a colon is only ever parsed as a literal by InetAddress; it is never
        // sent to DNS.
        return try {
            java.net.InetAddress.getByName(s).address
        } catch (e: Exception) {
            null
        }
    }
}
