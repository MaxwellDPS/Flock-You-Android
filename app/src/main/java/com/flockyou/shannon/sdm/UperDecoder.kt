package com.flockyou.shannon.sdm

import com.google.gson.JsonArray
import com.google.gson.JsonParser
import java.io.InputStream

/**
 * Decoder for ASN.1 unaligned PER (ITU-T X.691), driven by a schema.
 *
 * LTE RRC messages (3GPP TS 36.331) are unaligned PER: nothing is byte aligned, and a field
 * can only be found by decoding every field before it. The system information blocks and
 * the reconfiguration message put the fields this app wants behind hundreds of others, so
 * the layout is not written out by hand. `tools/rrc_schema/gen_rrc_schema.py` generates
 * `lte_rrc_schema.json` from the TS 36.331 ASN.1 module, and this class walks it.
 *
 * A decoded value is one of: [Long] (INTEGER), [Boolean], [Unit] (NULL), [String]
 * (ENUMERATED, the value's name; "?" for a value from an extension), [UperBits],
 * [ByteArray] (OCTET STRING), [Map] of component name to value (SEQUENCE, absent optional
 * components left out), [UperChoice], [List] (SEQUENCE OF).
 *
 * Extension additions (what a later release of the specification appended after "...") are
 * skipped by their length and never appear in the result. A schema node of type "stop"
 * ends decoding there: the result holds what came before and [Result.complete] is false.
 *
 * The unit tests decode several hundred messages encoded by pycrate and compare the result.
 */
class UperDecoder private constructor(private val types: Array<Node>, private val roots: Map<String, Int>) {

    class Result(val value: Any?, /** False when decoding ended at a "stop" node */ val complete: Boolean)

    private sealed class Node {
        class Integer(val lo: Long?, val hi: Long?, val ext: Boolean) : Node()
        object Bool : Node()
        object Null : Node()
        object Stop : Node()
        class Enumerated(val names: List<String>, val ext: Boolean) : Node()
        class Bits(val lo: Long, val hi: Long?, val ext: Boolean) : Node()
        class Octets(val lo: Long, val hi: Long?, val ext: Boolean) : Node()
        class Field(val name: String, val type: Int, val optional: Boolean)
        class Sequence(val ext: Boolean, val fields: List<Field>) : Node()
        class Choice(val ext: Boolean, val names: List<String>, val alternatives: IntArray) : Node()
        class SequenceOf(val lo: Long, val hi: Long?, val ext: Boolean, val type: Int) : Node()
    }

    private class StopDecoding(var partial: Any?) : RuntimeException(null, null, false, false)

    /**
     * Decode [data] as the type named [root]. Null when the data ends early, is not a valid
     * encoding, or uses a length form this decoder does not handle (fragmented lengths).
     */
    fun decode(root: String, data: ByteArray): Result? {
        val type = roots[root] ?: return null
        val reader = Reader(data)
        return try {
            Result(reader.value(type, 0), complete = true)
        } catch (stop: StopDecoding) {
            Result(stop.partial, complete = false)
        } catch (_: IndexOutOfBoundsException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private inner class Reader(private val data: ByteArray) {
        private var position = 0

        private fun bit(): Boolean {
            val index = position ushr 3
            if (index >= data.size) throw IndexOutOfBoundsException()
            val value = (data[index].toInt() ushr (7 - (position and 7))) and 1
            position++
            return value == 1
        }

        private fun bits(count: Int): Long {
            require(count <= 63)
            var value = 0L
            repeat(count) { value = (value shl 1) or (if (bit()) 1L else 0L) }
            return value
        }

        private fun skipBits(count: Long) {
            if (count < 0 || position + count > data.size.toLong() * 8) throw IndexOutOfBoundsException()
            position += count.toInt()
        }

        /** Number of bits that hold a value in 0 until [range] */
        private fun width(range: Long): Int = if (range <= 1) 0 else 64 - java.lang.Long.numberOfLeadingZeros(range - 1)

        /** General length determinant (X.691 11.9, unaligned) */
        private fun length(): Long {
            if (!bit()) return bits(7)
            if (!bit()) return bits(14)
            throw IllegalArgumentException("fragmented length")
        }

        /** Normally small non-negative whole number (X.691 11.6) */
        private fun smallNumber(): Long = if (!bit()) bits(6) else unsigned(length())

        private fun unsigned(octets: Long): Long {
            require(octets in 0..7)
            return bits((octets * 8).toInt())
        }

        private fun size(lo: Long, hi: Long?, ext: Boolean): Long {
            if (ext && bit()) return length()
            if (hi == null || hi >= 65536) return length()
            return lo + bits(width(hi - lo + 1))
        }

        /** Skip the additions of an extended SEQUENCE: a presence bitmap, then open types */
        private fun skipAdditions() {
            val count = if (!bit()) bits(6) + 1 else length()
            require(count in 1..1024)
            var present = 0
            repeat(count.toInt()) { if (bit()) present++ }
            repeat(present) { skipBits(length() * 8) }
        }

        fun value(index: Int, depth: Int): Any? {
            require(depth < MAX_DEPTH)
            return when (val node = types[index]) {
                is Node.Stop -> throw StopDecoding(null)
                is Node.Bool -> bit()
                is Node.Null -> Unit
                is Node.Integer -> integer(node)
                is Node.Enumerated ->
                    if (node.ext && bit()) {
                        smallNumber()
                        UNKNOWN
                    } else {
                        node.names.getOrNull(bits(width(node.names.size.toLong())).toInt())
                            ?: throw IllegalArgumentException("enumeration index")
                    }
                is Node.Bits -> {
                    val count = size(node.lo, node.hi, node.ext)
                    require(count <= MAX_STRING_BITS)
                    val text = StringBuilder(count.toInt())
                    repeat(count.toInt()) { text.append(if (bit()) '1' else '0') }
                    UperBits(text.toString())
                }
                is Node.Octets -> {
                    val count = size(node.lo, node.hi, node.ext)
                    require(count * 8 <= MAX_STRING_BITS)
                    ByteArray(count.toInt()) { bits(8).toByte() }
                }
                is Node.Sequence -> sequence(node, depth)
                is Node.Choice -> choice(node, depth)
                is Node.SequenceOf -> {
                    val count = size(node.lo, node.hi, node.ext)
                    require(count <= MAX_ELEMENTS)
                    val list = ArrayList<Any?>(count.toInt())
                    repeat(count.toInt()) {
                        try {
                            list.add(value(node.type, depth + 1))
                        } catch (stop: StopDecoding) {
                            stop.partial?.let { list.add(it) }
                            stop.partial = list
                            throw stop
                        }
                    }
                    list
                }
            }
        }

        private fun integer(node: Node.Integer): Long {
            val lo = node.lo
            val hi = node.hi
            return when {
                node.ext && bit() -> signed(length())
                lo != null && hi != null -> lo + bits(width(hi - lo + 1))
                lo != null -> lo + unsigned(length())
                else -> signed(length())
            }
        }

        private fun signed(octets: Long): Long {
            require(octets in 1..7)
            val raw = bits((octets * 8).toInt())
            val shift = 64 - (octets * 8).toInt()
            return (raw shl shift) shr shift
        }

        private fun sequence(node: Node.Sequence, depth: Int): Map<String, Any?> {
            val extended = node.ext && bit()
            val present = BooleanArray(node.fields.size) { !node.fields[it].optional || bit() }
            val map = LinkedHashMap<String, Any?>()
            for ((i, field) in node.fields.withIndex()) {
                if (!present[i]) continue
                try {
                    map[field.name] = value(field.type, depth + 1)
                } catch (stop: StopDecoding) {
                    stop.partial?.let { map[field.name] = it }
                    stop.partial = map
                    throw stop
                }
            }
            if (extended) skipAdditions()
            return map
        }

        private fun choice(node: Node.Choice, depth: Int): UperChoice {
            if (node.ext && bit()) {
                smallNumber()
                skipBits(length() * 8)
                return UperChoice(UNKNOWN, null)
            }
            val chosen = bits(width(node.names.size.toLong())).toInt()
            val name = node.names.getOrNull(chosen) ?: throw IllegalArgumentException("choice index")
            return try {
                UperChoice(name, value(node.alternatives[chosen], depth + 1))
            } catch (stop: StopDecoding) {
                stop.partial = UperChoice(name, stop.partial)
                throw stop
            }
        }
    }

    companion object {
        /** Name given to an enumeration value or choice alternative that comes from an extension */
        const val UNKNOWN = "?"

        private const val MAX_DEPTH = 64
        private const val MAX_ELEMENTS = 4096
        private const val MAX_STRING_BITS = 65536

        /** Absolute, so it does not depend on this class keeping its package name in a release build */
        private const val SCHEMA_RESOURCE = "/com/flockyou/shannon/sdm/lte_rrc_schema.json"

        /** The LTE RRC schema bundled with the app; null if it cannot be read. */
        val lteRrc: UperDecoder? by lazy {
            try {
                UperDecoder::class.java.getResourceAsStream(SCHEMA_RESOURCE)?.use { load(it) }
            } catch (_: Exception) {
                null
            }
        }

        /** Read a schema in the format documented in `tools/rrc_schema/gen_rrc_schema.py`. */
        fun load(stream: InputStream): UperDecoder {
            val json = JsonParser.parseReader(stream.reader(Charsets.UTF_8)).asJsonObject
            fun JsonArray.long(i: Int): Long? = get(i).let { if (it.isJsonNull) null else it.asLong }
            val types = json.getAsJsonArray("types").map { element ->
                val a = element.asJsonArray
                when (val kind = a[0].asString) {
                    "int" -> Node.Integer(a.long(1), a.long(2), a[3].asBoolean)
                    "bool" -> Node.Bool
                    "null" -> Node.Null
                    "stop" -> Node.Stop
                    "enum" -> Node.Enumerated(a[1].asJsonArray.map { it.asString }, a[2].asBoolean)
                    "bits" -> Node.Bits(a.long(1) ?: 0, a.long(2), a[3].asBoolean)
                    "octets" -> Node.Octets(a.long(1) ?: 0, a.long(2), a[3].asBoolean)
                    "seq" -> Node.Sequence(
                        a[1].asBoolean,
                        a[2].asJsonArray.map { f -> f.asJsonArray.let { Node.Field(it[0].asString, it[1].asInt, it[2].asBoolean) } }
                    )
                    "choice" -> a[2].asJsonArray.map { it.asJsonArray }.let { alts ->
                        Node.Choice(a[1].asBoolean, alts.map { it[0].asString }, IntArray(alts.size) { alts[it][1].asInt })
                    }
                    "seqof" -> Node.SequenceOf(a.long(1) ?: 0, a.long(2), a[3].asBoolean, a[4].asInt)
                    else -> throw IllegalArgumentException("schema node $kind")
                }
            }.toTypedArray()
            val roots = json.getAsJsonObject("roots").entrySet().associate { it.key to it.value.asInt }
            return UperDecoder(types, roots)
        }
    }
}

/** A decoded CHOICE: the alternative's name and its value. */
class UperChoice(val name: String, val value: Any?)

/** A decoded BIT STRING, as text of '0' and '1', first bit first. */
class UperBits(val bits: String)

/**
 * Follow [path] into a decoded value: a name selects a SEQUENCE component, or the value of
 * a CHOICE when that alternative was chosen. Null when the path does not exist.
 */
internal fun Any?.uperPath(vararg path: String): Any? {
    var current = this
    for (name in path) {
        current = when (current) {
            is Map<*, *> -> current[name]
            is UperChoice -> if (current.name == name) current.value else null
            else -> null
        } ?: return null
    }
    return current
}
