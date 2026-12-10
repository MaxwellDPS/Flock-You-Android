package com.flockyou.data

import com.flockyou.data.model.DeviceType
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject

/**
 * Tolerant (de)serialisation of the stored custom / heuristic rule lists.
 *
 * Gson writes enums by name and, on reading, puts null into a non-null Kotlin enum field
 * when the stored name is unknown (renamed or newer enum value), which then crashed on
 * `rule.type.displayName`. Every entry is therefore read field by field into nullable
 * values and an entry that cannot be rebuilt is dropped from what the app sees.
 *
 * Edits work on the raw JSON array ([editArray]) so an entry this version cannot read is
 * kept in storage untouched, and an unparseable store is never overwritten.
 */
object RuleJsonCodec {

    private val gson = Gson()

    /** Parse the stored array; empty for a missing value, null when it is not a JSON array. */
    fun parseArray(json: String?): JsonArray? {
        if (json.isNullOrBlank()) return JsonArray()
        return try {
            gson.fromJson(json, JsonElement::class.java)?.takeIf { it.isJsonArray }?.asJsonArray
        } catch (e: Exception) {
            null
        }
    }

    fun parseCustomRules(json: String?): List<CustomRule> =
        parseArray(json)?.mapNotNull { customRuleFrom(it) } ?: emptyList()

    fun parseHeuristicRules(json: String?): List<HeuristicRule> =
        parseArray(json)?.mapNotNull { heuristicRuleFrom(it) } ?: emptyList()

    fun parseStringSet(json: String?): Set<String> =
        parseArray(json)?.mapNotNull { e -> e.takeIf { it.isJsonPrimitive }?.asString }?.toSet() ?: emptySet()

    fun toJsonTree(value: Any): JsonElement = gson.toJsonTree(value)

    /**
     * Apply [transform] to the stored array. Returns the new JSON, or null when the stored
     * value could not be parsed (the caller must then leave storage unchanged).
     */
    fun editArray(json: String?, transform: (JsonArray) -> JsonArray): String? {
        val array = parseArray(json) ?: return null
        return transform(array).toString()
    }

    /** Elements whose "id" differs from [id], plus [replacement] in place of a matching one. */
    fun replaceById(array: JsonArray, id: String, replacement: JsonElement?): JsonArray {
        val out = JsonArray()
        for (e in array) {
            if (idOf(e) == id) {
                if (replacement != null) out.add(replacement)
            } else {
                out.add(e)
            }
        }
        return out
    }

    fun setEnabledById(array: JsonArray, id: String, enabled: Boolean): JsonArray {
        for (e in array) {
            if (idOf(e) == id) e.asJsonObject.addProperty("enabled", enabled)
        }
        return array
    }

    private fun idOf(e: JsonElement): String? =
        (e as? JsonObject)?.get("id")?.takeIf { it.isJsonPrimitive }?.asString

    private fun JsonObject.str(name: String): String? =
        get(name)?.takeIf { it.isJsonPrimitive }?.asString

    private fun JsonObject.int(name: String): Int? =
        try { get(name)?.takeIf { it.isJsonPrimitive }?.asInt } catch (e: Exception) { null }

    private fun JsonObject.long(name: String): Long? =
        try { get(name)?.takeIf { it.isJsonPrimitive }?.asLong } catch (e: Exception) { null }

    private fun JsonObject.bool(name: String): Boolean? =
        try { get(name)?.takeIf { it.isJsonPrimitive }?.asBoolean } catch (e: Exception) { null }

    private inline fun <reified E : Enum<E>> enumOrNull(name: String?): E? =
        name?.let { n -> enumValues<E>().firstOrNull { it.name == n } }

    internal fun customRuleFrom(e: JsonElement): CustomRule? {
        val o = e as? JsonObject ?: return null
        val id = o.str("id") ?: return null
        val name = o.str("name") ?: return null
        val pattern = o.str("pattern") ?: return null
        val type = enumOrNull<RuleType>(o.str("type")) ?: return null
        return CustomRule(
            id = id,
            name = name,
            pattern = pattern,
            type = type,
            deviceType = enumOrNull<DeviceType>(o.str("deviceType")) ?: DeviceType.UNKNOWN_SURVEILLANCE,
            threatScore = (o.int("threatScore") ?: 50).coerceIn(0, 100),
            description = o.str("description") ?: "",
            enabled = o.bool("enabled") ?: true,
            createdAt = o.long("createdAt") ?: 0L
        )
    }

    internal fun heuristicRuleFrom(e: JsonElement): HeuristicRule? {
        val o = e as? JsonObject ?: return null
        val id = o.str("id") ?: return null
        val name = o.str("name") ?: return null
        val scannerType = enumOrNull<ScannerType>(o.str("scannerType")) ?: return null
        val rawConditions = o.get("conditions")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        val conditions = rawConditions.map { c ->
            val co = c as? JsonObject ?: return null
            HeuristicCondition(
                field = enumOrNull<HeuristicField>(co.str("field")) ?: return null,
                operator = enumOrNull<HeuristicOperator>(co.str("operator")) ?: return null,
                value = co.str("value") ?: return null,
                secondValue = co.str("secondValue")
            )
        }
        return HeuristicRule(
            id = id,
            name = name,
            description = o.str("description") ?: "",
            scannerType = scannerType,
            conditions = conditions,
            conditionLogic = enumOrNull<ConditionLogic>(o.str("conditionLogic")) ?: ConditionLogic.AND,
            deviceType = enumOrNull<DeviceType>(o.str("deviceType")) ?: DeviceType.UNKNOWN_SURVEILLANCE,
            threatScore = (o.int("threatScore") ?: 50).coerceIn(0, 100),
            cooldownMs = o.long("cooldownMs") ?: 60000L,
            enabled = o.bool("enabled") ?: true,
            createdAt = o.long("createdAt") ?: 0L
        )
    }
}
