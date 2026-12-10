package com.flockyou.ui.theme

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File

/**
 * Shared helpers for the design-token tests: locate the repo, read tokens.json, and map token paths to the
 * names used in the generated Kotlin, Android resources and CSS. The naming rules here are written
 * independently of scripts/design_tokens.py on purpose: if the generator's naming changes, these tests notice.
 */
internal object DesignTokenFixtures {

    val repoRoot: File by lazy {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !File(dir, "design-system/tokens/tokens.json").isFile) {
            dir = dir.parentFile
        }
        checkNotNull(dir) { "design-system/tokens/tokens.json not found above ${System.getProperty("user.dir")}" }
    }

    val tokens: JsonObject by lazy {
        JsonParser.parseString(File(repoRoot, "design-system/tokens/tokens.json").readText()).asJsonObject
    }

    val modes = listOf("dark", "light")

    /** Leaves of a nested object as (path, value). */
    fun flatten(node: JsonObject, prefix: List<String> = emptyList()): List<Pair<List<String>, JsonElement>> =
        node.entrySet().flatMap { (key, value) ->
            if (value.isJsonObject) flatten(value.asJsonObject, prefix + key) else listOf((prefix + key) to value)
        }

    fun colors(mode: String): Map<List<String>, String> =
        flatten(tokens.getAsJsonObject("color").getAsJsonObject(mode)).associate { it.first to it.second.asString }

    private fun camel(parts: List<String>) =
        parts.first() + parts.drop(1).joinToString("") { it.replaceFirstChar(Char::uppercaseChar) }

    private fun snake(name: String) = name.replace(Regex("(?<!^)(?=[A-Z])"), "_").lowercase()

    /** Kotlin constant name inside DesignTokens.DarkColors / LightColors. */
    fun kotlinColorName(path: List<String>): String = if (path.first() == "scheme") camel(path.drop(1)) else camel(path)

    /** CSS custom property name. */
    fun cssColorName(path: List<String>): String {
        val parts = if (path.first() == "scheme") path.drop(1) else path
        return "--fy-" + parts.joinToString("-") { snake(it).replace('_', '-') }
    }

    /** Android colour resource name (dark theme only). */
    fun androidColorName(path: List<String>): String = when (path.first()) {
        "scheme" -> "md_theme_dark_" + path[1]
        "threat" -> "threat_" + path[1] + if (path[2] == "accent") "" else "_" + snake(path[2])
        "network" -> "network_" + path[1].removePrefix("gen") + "g"
        else -> path.joinToString("_") { snake(it) }
    }

    /** Value of a `const val` in one of the nested DesignTokens objects. */
    fun kotlinConstant(holder: Class<*>, name: String): Any? =
        holder.declaredFields.firstOrNull { it.name == name }?.also { it.isAccessible = true }?.get(null)

    fun kotlinConstantNames(holder: Class<*>): Set<String> =
        holder.declaredFields.map { it.name }.filterNot { it == "INSTANCE" || it.startsWith("$") }.toSet()

    fun kotlinColors(mode: String): Class<*> =
        if (mode == "dark") DesignTokens.DarkColors::class.java else DesignTokens.LightColors::class.java

    fun hexToArgb(hex: String): Long = 0xFF000000L or hex.removePrefix("#").toLong(16)
}
