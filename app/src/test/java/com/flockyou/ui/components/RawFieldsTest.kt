package com.flockyou.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RawFieldsTest {

    private enum class Orbit { LEO, GEO }

    private data class Inner(val svid: Int, val cn0: Float)

    private data class Sample(
        val name: String,
        val orbit: Orbit,
        val missing: String?,
        val inner: Inner,
        val list: List<Inner>,
        val tags: Array<String>,
        val details: Map<String, Any?>,
        val bytes: ByteArray,
        val ints: IntArray,
        val empty: List<String>,
        val emptyMap: Map<String, String>,
        val pair: Pair<String, Int>
    )

    private class WithStatics(val visible: String) {
        companion object {
            const val CONSTANT = 7

            @JvmField
            val JVM_FIELD = "static"
        }
    }

    private class Outer(val name: String) {
        inner class InnerRef(val label: String)
    }

    private class Node(val id: String) {
        var next: Node? = null
    }

    private data class CyclicData(val id: String, val children: MutableList<Any?>)

    private open class Base(val baseField: String)
    private class Derived(val derivedField: String) : Base("b")

    private fun List<RawField>.asMap(): Map<String, String> = associate { it.key to it.value }

    private fun sample() = Sample(
        name = "Starlink",
        orbit = Orbit.LEO,
        missing = null,
        inner = Inner(12, 41.5f),
        list = listOf(Inner(1, 10f), Inner(2, 20f)),
        tags = arrayOf("a", "b"),
        details = linkedMapOf("z" to 1, "a" to mapOf("deep" to null), "m" to listOf(true, false)),
        bytes = byteArrayOf(0x4c, 0x00, 0xff.toByte()),
        ints = intArrayOf(1, 2, 3),
        empty = emptyList(),
        emptyMap = emptyMap(),
        pair = "k" to 9
    )

    @Test
    fun `flattens nested data class, map, list, array, enum and null`() {
        val fields = flattenRawFields(sample()).asMap()

        assertEquals("Starlink", fields["name"])
        assertEquals("LEO", fields["orbit"])
        assertEquals("null", fields["missing"])
        assertEquals("12", fields["inner.svid"])
        assertEquals("41.5", fields["inner.cn0"])
        assertEquals("1", fields["list[0].svid"])
        assertEquals("20.0", fields["list[1].cn0"])
        assertEquals("a", fields["tags[0]"])
        assertEquals("b", fields["tags[1]"])
        assertEquals("1", fields["details.z"])
        assertEquals("null", fields["details.a.deep"])
        assertEquals("true", fields["details.m[0]"])
        assertEquals("4c00ff", fields["bytes"])
        assertEquals("[1, 2, 3]", fields["ints"])
        assertEquals("[]", fields["empty"])
        assertEquals("{}", fields["emptyMap"])
        assertEquals("k", fields["pair.first"])
        assertEquals("9", fields["pair.second"])
    }

    @Test
    fun `key order follows declaration and insertion order and is stable`() {
        val first = flattenRawFields(sample()).map { it.key }
        val second = flattenRawFields(sample()).map { it.key }
        assertEquals(first, second)

        val topLevel = first.map { it.substringBefore('.').substringBefore('[') }.distinct()
        assertEquals(
            listOf("name", "orbit", "missing", "inner", "list", "tags", "details", "bytes", "ints", "empty", "emptyMap", "pair"),
            topLevel
        )
        val detailKeys = first.filter { it.startsWith("details.") }
        assertEquals(listOf("details.z", "details.a.deep", "details.m[0]", "details.m[1]"), detailKeys)
    }

    @Test
    fun `null and scalars at the root are never dropped`() {
        assertEquals(listOf(RawField("value", "null")), flattenRawFields(null))
        assertEquals(listOf(RawField("value", "42")), flattenRawFields(42))
        assertEquals(listOf(RawField("x", "null")), flattenRawFields(null, prefix = "x"))
        assertEquals(listOf(RawField("value[0]", "a")), flattenRawFields(listOf("a")))
    }

    @Test
    fun `static and synthetic fields are skipped`() {
        val staticKeys = flattenRawFields(WithStatics("v")).map { it.key }
        assertEquals(listOf("visible"), staticKeys)

        val innerRef = Outer("o").InnerRef("label")
        val innerKeys = flattenRawFields(innerRef).map { it.key }
        assertEquals(listOf("label"), innerKeys)
        assertFalse(innerKeys.any { it.contains('$') })
    }

    @Test
    fun `superclass fields come first`() {
        assertEquals(listOf("baseField", "derivedField"), flattenRawFields(Derived("d")).map { it.key })
    }

    @Test
    fun `object cycle does not overflow`() {
        val a = Node("a")
        val b = Node("b")
        a.next = b
        b.next = a
        val fields = flattenRawFields(a, maxDepth = 50).asMap()
        assertEquals("a", fields["id"])
        assertEquals("b", fields["next.id"])
        assertTrue(fields.getValue("next.next").startsWith("<cycle:"))
    }

    @Test
    fun `data class and collection cycle does not overflow`() {
        val list = mutableListOf<Any?>()
        val data = CyclicData("root", list)
        list.add(data)
        list.add(list)
        val fields = flattenRawFields(data).asMap()
        assertEquals("root", fields["id"])
        assertTrue(fields.getValue("children[0]").startsWith("<cycle:"))
        assertTrue(fields.getValue("children[1]").startsWith("<cycle:"))
    }

    @Test
    fun `depth limit falls back to toString`() {
        val nested = mapOf("a" to mapOf("b" to mapOf("c" to 1)))
        val fields = flattenRawFields(nested, maxDepth = 2)
        assertEquals(listOf(RawField("a.b", "{c=1}")), fields)
    }

    @Test
    fun `unknown keys are kept and rawFieldsOf preserves argument order`() {
        val fields = rawFieldsOf(
            "known" to 1,
            "someUnknownKey" to mapOf("anything" to "x"),
            "nothing" to null
        )
        assertEquals(
            listOf(RawField("known", "1"), RawField("someUnknownKey.anything", "x"), RawField("nothing", "null")),
            fields
        )
    }

    @Test
    fun `excludingKeys removes only the given keys and their descendants`() {
        val fields = listOf(
            RawField("mac", "AA"),
            RawField("macVendor", "Acme"),
            RawField("uuids[0]", "180a"),
            RawField("uuids[1]", "3100"),
            RawField("details.a", "1"),
            RawField("detailsExtra", "2")
        )
        assertEquals(fields, fields.excludingKeys(emptySet()))
        assertEquals(
            listOf(RawField("macVendor", "Acme"), RawField("details.a", "1"), RawField("detailsExtra", "2")),
            fields.excludingKeys(setOf("mac", "uuids"))
        )
        assertEquals(
            listOf(
                RawField("mac", "AA"),
                RawField("macVendor", "Acme"),
                RawField("uuids[0]", "180a"),
                RawField("uuids[1]", "3100"),
                RawField("detailsExtra", "2")
            ),
            fields.excludingKeys(setOf("details"))
        )
    }
}
