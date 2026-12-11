package com.flockyou.ui.components

import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.IdentityHashMap

/*
 * Pure (JVM-only, no Android imports) flattening of arbitrary values into key / value rows, for the
 * advanced-mode "All fields" fallback ([RawFieldsSection]). The rule is that nothing is dropped:
 * nulls, empty collections, unknown keys and unknown classes all produce a row.
 */

/** One flattened field: a dotted / indexed key path (`a.b[2].c`) and its rendered value. */
data class RawField(val key: String, val value: String)

/** Key used for a scalar flattened without a prefix. */
internal const val RAW_FIELDS_ROOT_KEY = "value"

/**
 * Flattens [value] into a list of [RawField]s, keyed by path from [prefix].
 *
 * - `null` -> `"null"` (never dropped).
 * - String / Number / Boolean / Char / Enum (name) and platform types (`java.*`, `kotlin.*`, `android.*`) ->
 *   one row with their string form.
 * - Map -> one row per entry (insertion order kept, keys via `toString()`), key `prefix.key`. Empty map -> `"{}"`.
 * - Iterable / Array -> `prefix[index]`. Empty collection -> `"[]"`.
 * - ByteArray -> lowercase hex; other primitive arrays -> their decimal content (`[1, 2, 3]`).
 * - Pair / Triple -> `prefix.first`, `prefix.second`, `prefix.third`.
 * - Any other object (data classes, plain classes) -> its instance fields via Java reflection, superclass fields
 *   first, each class in declaration order; static and synthetic fields and names starting with `$` are skipped.
 *   An object without fields renders its `toString()`.
 * - A cycle, or nesting deeper than [maxDepth], renders a safe string form instead of recursing.
 */
fun flattenRawFields(value: Any?, prefix: String = "", maxDepth: Int = 6): List<RawField> {
    val out = ArrayList<RawField>()
    Flattener(maxDepth.coerceAtLeast(0), out).flatten(value, prefix, 0)
    return out
}

/** Flattens each pair with its first element as the prefix, in argument order. */
fun rawFieldsOf(vararg pairs: Pair<String, Any?>): List<RawField> =
    pairs.flatMap { (key, value) -> flattenRawFields(value, key) }

/**
 * Removes the fields whose key is in [keys], or is a descendant of one (`key.x`, `key[0]`). Use it only for keys
 * that already have a bespoke row on the same screen. An empty [keys] returns the list unchanged.
 */
fun List<RawField>.excludingKeys(keys: Set<String>): List<RawField> {
    if (keys.isEmpty()) return this
    return filterNot { field -> keys.any { isSameOrDescendantKey(field.key, it) } }
}

internal fun isSameOrDescendantKey(key: String, ancestor: String): Boolean {
    if (key == ancestor) return true
    if (ancestor.isEmpty() || !key.startsWith(ancestor) || key.length <= ancestor.length) return false
    val next = key[ancestor.length]
    return next == '.' || next == '['
}

private class Flattener(private val maxDepth: Int, private val out: MutableList<RawField>) {
    /** Containers / objects on the current path, by identity, to detect cycles. */
    private val onPath = IdentityHashMap<Any, Unit>()

    fun flatten(value: Any?, key: String, depth: Int) {
        when (value) {
            null -> emit(key, "null")
            is String -> emit(key, value)
            is CharSequence -> emit(key, value.toString())
            is Number, is Boolean, is Char -> emit(key, value.toString())
            is Enum<*> -> emit(key, value.name)
            is ByteArray -> emit(key, if (value.isEmpty()) "[]" else value.toHex())
            is ShortArray -> emit(key, value.contentToString())
            is IntArray -> emit(key, value.contentToString())
            is LongArray -> emit(key, value.contentToString())
            is FloatArray -> emit(key, value.contentToString())
            is DoubleArray -> emit(key, value.contentToString())
            is BooleanArray -> emit(key, value.contentToString())
            is CharArray -> emit(key, value.contentToString())
            else -> flattenComposite(value, key, depth)
        }
    }

    private fun flattenComposite(value: Any, key: String, depth: Int) {
        if (onPath.containsKey(value)) {
            emit(key, "<cycle: ${identityString(value)}>")
            return
        }
        if (depth >= maxDepth) {
            emit(key, safeToString(value))
            return
        }
        onPath[value] = Unit
        try {
            when (value) {
                is Map<*, *> -> {
                    if (value.isEmpty()) emit(key, "{}")
                    else value.forEach { (k, v) -> flatten(v, child(key, k.toString()), depth + 1) }
                }
                is Pair<*, *> -> {
                    flatten(value.first, child(key, "first"), depth + 1)
                    flatten(value.second, child(key, "second"), depth + 1)
                }
                is Triple<*, *, *> -> {
                    flatten(value.first, child(key, "first"), depth + 1)
                    flatten(value.second, child(key, "second"), depth + 1)
                    flatten(value.third, child(key, "third"), depth + 1)
                }
                is Array<*> -> flattenIndexed(value.asIterable(), value.isEmpty(), key, depth)
                is Collection<*> -> flattenIndexed(value, value.isEmpty(), key, depth)
                is Iterable<*> -> {
                    val list = value.toList()
                    flattenIndexed(list, list.isEmpty(), key, depth)
                }
                else -> if (isPlatformType(value.javaClass)) {
                    emit(key, safeToString(value))
                } else {
                    flattenObject(value, key, depth)
                }
            }
        } finally {
            onPath.remove(value)
        }
    }

    private fun flattenIndexed(items: Iterable<*>, empty: Boolean, key: String, depth: Int) {
        if (empty) {
            emit(key, "[]")
            return
        }
        val base = key.ifEmpty { RAW_FIELDS_ROOT_KEY }
        items.forEachIndexed { index, item -> flatten(item, "$base[$index]", depth + 1) }
    }

    private fun flattenObject(value: Any, key: String, depth: Int) {
        val fields = instanceFields(value.javaClass)
        if (fields.isEmpty()) {
            emit(key, safeToString(value))
            return
        }
        for (field in fields) {
            val fieldValue: Any? = try {
                field.isAccessible = true
                field.get(value)
            } catch (e: Exception) {
                // InaccessibleObjectException (JDK 9+ modules), SecurityException, IllegalAccessException.
                emit(child(key, field.name), "<inaccessible: ${e.javaClass.simpleName}>")
                continue
            }
            flatten(fieldValue, child(key, field.name), depth + 1)
        }
    }

    private fun emit(key: String, value: String) {
        out.add(RawField(key.ifEmpty { RAW_FIELDS_ROOT_KEY }, value))
    }

    private fun child(parent: String, name: String): String = if (parent.isEmpty()) name else "$parent.$name"
}

/** Instance fields of [type] and its non-platform superclasses: superclass fields first, declaration order. */
internal fun instanceFields(type: Class<*>): List<Field> {
    val chain = ArrayList<Class<*>>()
    var current: Class<*>? = type
    while (current != null && current != Any::class.java && !isPlatformType(current)) {
        chain.add(current)
        current = current.superclass
    }
    return chain.asReversed().flatMap { cls ->
        cls.declaredFields.filter { field ->
            !Modifier.isStatic(field.modifiers) && !field.isSynthetic && !field.name.startsWith("$")
        }
    }
}

private val PLATFORM_PACKAGES = listOf("java.", "javax.", "kotlin.", "kotlinx.", "android.", "androidx.", "dalvik.", "sun.", "jdk.")

/** Platform classes are rendered by `toString()`: reflecting into their internals is noise and often blocked. */
internal fun isPlatformType(type: Class<*>): Boolean {
    if (type.isPrimitive) return true
    val name = type.name
    return PLATFORM_PACKAGES.any { name.startsWith(it) }
}

private fun identityString(value: Any): String =
    "${value.javaClass.name}@${Integer.toHexString(System.identityHashCode(value))}"

/** `toString()` that cannot throw or overflow (a cyclic data class's `toString()` would). */
private fun safeToString(value: Any): String = try {
    value.toString()
} catch (e: Throwable) {
    if (e is VirtualMachineError && e !is StackOverflowError) throw e
    identityString(value)
}

private val HEX_DIGITS = "0123456789abcdef".toCharArray()

private fun ByteArray.toHex(): String {
    val chars = CharArray(size * 2)
    forEachIndexed { i, b ->
        val v = b.toInt() and 0xff
        chars[i * 2] = HEX_DIGITS[v ushr 4]
        chars[i * 2 + 1] = HEX_DIGITS[v and 0x0f]
    }
    return String(chars)
}
