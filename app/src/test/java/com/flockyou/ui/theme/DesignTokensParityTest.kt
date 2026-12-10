package com.flockyou.ui.theme

import com.flockyou.ui.theme.DesignTokenFixtures.androidColorName
import com.flockyou.ui.theme.DesignTokenFixtures.colors
import com.flockyou.ui.theme.DesignTokenFixtures.cssColorName
import com.flockyou.ui.theme.DesignTokenFixtures.hexToArgb
import com.flockyou.ui.theme.DesignTokenFixtures.kotlinColorName
import com.flockyou.ui.theme.DesignTokenFixtures.kotlinColors
import com.flockyou.ui.theme.DesignTokenFixtures.kotlinConstant
import com.flockyou.ui.theme.DesignTokenFixtures.kotlinConstantNames
import com.flockyou.ui.theme.DesignTokenFixtures.modes
import com.flockyou.ui.theme.DesignTokenFixtures.repoRoot
import com.flockyou.ui.theme.DesignTokenFixtures.tokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Drift check between the single source of truth (design-system/tokens/tokens.json) and everything generated
 * from it: the Kotlin constants the Compose theme uses, the Android colour resources, tokens.css and the
 * preview cards that /design-sync uploads.
 *
 * If this fails: run `python3 scripts/design_tokens.py` and commit the result. Never edit the generated files.
 */
class DesignTokensParityTest {

    private val fix = "Run: python3 scripts/design_tokens.py"

    @Test
    fun `kotlin colour constants equal tokens json in both modes`() {
        for (mode in modes) {
            val holder = kotlinColors(mode)
            val expected = colors(mode).mapKeys { kotlinColorName(it.key) }
            for ((name, hex) in expected) {
                assertEquals("$mode colour $name. $fix", hexToArgb(hex), kotlinConstant(holder, name))
            }
            assertEquals("$mode: constants without a token (or the reverse). $fix", expected.keys, kotlinConstantNames(holder))
        }
    }

    @Test
    fun `light and dark define the same colour tokens`() {
        assertEquals(colors("dark").keys, colors("light").keys)
    }

    @Test
    fun `kotlin dimension and motion constants equal tokens json`() {
        val groups = mapOf(
            "spacing" to DesignTokens.Spacing::class.java,
            "radius" to DesignTokens.Radius::class.java,
            "elevation" to DesignTokens.Elevation::class.java,
            "size" to DesignTokens.Size::class.java,
            "motion" to DesignTokens.Motion::class.java
        )
        for ((group, holder) in groups) {
            val json = tokens.getAsJsonObject(group)
            for ((key, value) in json.entrySet()) {
                assertEquals("$group.$key. $fix", value.asInt, kotlinConstant(holder, key))
            }
            assertEquals("$group. $fix", json.keySet(), kotlinConstantNames(holder))
        }
        val opacity = tokens.getAsJsonObject("opacity")
        for ((key, value) in opacity.entrySet()) {
            assertEquals("opacity.$key. $fix", value.asFloat, kotlinConstant(DesignTokens.Opacity::class.java, key))
        }
        assertEquals(opacity.keySet(), kotlinConstantNames(DesignTokens.Opacity::class.java))
    }

    @Test
    fun `kotlin type constants equal tokens json`() {
        val holder = DesignTokens.Type::class.java
        val typography = tokens.getAsJsonObject("typography")
        for ((name, element) in typography.entrySet()) {
            val spec = element.asJsonObject
            assertEquals("$name size. $fix", spec["size"].asFloat, kotlinConstant(holder, "${name}Size"))
            assertEquals("$name lineHeight. $fix", spec["lineHeight"].asFloat, kotlinConstant(holder, "${name}LineHeight"))
            assertEquals("$name weight. $fix", spec["weight"].asInt, kotlinConstant(holder, "${name}Weight"))
            assertEquals("$name tracking. $fix", spec["tracking"].asFloat, kotlinConstant(holder, "${name}Tracking"))
            assertEquals("$name family. $fix", spec["family"].asString == "mono", kotlinConstant(holder, "${name}Mono"))
        }
        assertEquals("type constants. $fix", typography.size() * 5, kotlinConstantNames(holder).size)
    }

    @Test
    fun `compose typography is built from the type tokens`() {
        val typography = tokens.getAsJsonObject("typography")
        val styles = mapOf(
            "displayLarge" to Typography.displayLarge,
            "headlineSmall" to Typography.headlineSmall,
            "titleMedium" to Typography.titleMedium,
            "titleSmall" to Typography.titleSmall,
            "bodyMedium" to Typography.bodyMedium,
            "bodySmall" to Typography.bodySmall,
            "labelLarge" to Typography.labelLarge,
            "labelSmall" to Typography.labelSmall,
            "dataMedium" to DataMediumTextStyle,
            "dataSmall" to DataSmallTextStyle
        )
        for ((name, style) in styles) {
            val spec = typography.getAsJsonObject(name)
            assertEquals("$name size", spec["size"].asFloat, style.fontSize.value, 0.001f)
            assertEquals("$name lineHeight", spec["lineHeight"].asFloat, style.lineHeight.value, 0.001f)
            assertEquals("$name weight", spec["weight"].asInt, style.fontWeight?.weight)
        }
    }

    @Test
    fun `android colour resources equal the dark tokens`() {
        val pattern = Regex("""<color name="([A-Za-z0-9_]+)">(#[0-9A-Fa-f]{6})</color>""")
        val values = File(repoRoot, "app/src/main/res/values")
        val resources = listOf("colors.xml", "design_tokens_colors.xml")
            .flatMap { pattern.findAll(File(values, it).readText()).toList() }
            .associate { it.groupValues[1] to it.groupValues[2].uppercase() }
        for ((path, hex) in colors("dark")) {
            val name = androidColorName(path)
            assertEquals("@color/$name. $fix", hex.uppercase(), resources[name])
        }
    }

    @Test
    fun `tokens css carries every colour in both modes`() {
        val css = File(repoRoot, "design-system/tokens/tokens.css").readText()
        val blocks = mapOf(
            "dark" to css.substringAfter(":root, .theme-dark {").substringBefore("}"),
            "light" to css.substringAfter(".theme-light {").substringBefore("}")
        )
        for (mode in modes) {
            for ((path, hex) in colors(mode)) {
                val declaration = "${cssColorName(path)}: ${hex.uppercase()};"
                assertTrue("tokens.css $mode lacks '$declaration'. $fix", blocks.getValue(mode).contains(declaration))
            }
        }
        for (group in listOf("spacing" to "space", "radius" to "radius", "size" to "size")) {
            for ((key, value) in tokens.getAsJsonObject(group.first).entrySet()) {
                val name = key.replace(Regex("(?<!^)(?=[A-Z])"), "-").lowercase()
                val declaration = "--fy-${group.second}-$name: ${value.asInt}px;"
                assertTrue("tokens.css lacks '$declaration'. $fix", css.contains(declaration))
            }
        }
    }

    @Test
    fun `preview cards are self contained, indexed and carry the current token css`() {
        val css = File(repoRoot, "design-system/tokens/tokens.css").readText()
        val cards = File(repoRoot, "design-system/preview").listFiles { file -> file.extension == "html" }.orEmpty()
        assertTrue("expected the preview cards to exist. $fix", cards.size >= 20)
        val firstLine = Regex("""^<!-- @dsCard group="(Brand|Colors|Type|Spacing|Shapes|Elevation|Motion|Iconography|Components|Patterns)" -->$""")
        val external = Regex("""(?i)(src|href)\s*=\s*["']?(https?:)?//|url\(\s*["']?(https?:)?//|@import|<script|<link\b|<iframe""")
        for (card in cards) {
            val text = card.readText()
            assertTrue("${card.name}: first line must be the @dsCard comment", firstLine.matches(text.lineSequence().first()))
            assertTrue("${card.name}: must not load anything external or run scripts", !external.containsMatchIn(text))
            assertTrue("${card.name}: embedded token CSS is stale. $fix", text.contains(css))
            assertTrue("${card.name}: needs both theme panels", text.contains("theme-dark") && text.contains("theme-light"))
        }
        val groups = cards.map { firstLine.find(it.readText().lineSequence().first())!!.groupValues[1] }.toSet()
        for (required in listOf("Brand", "Colors", "Type", "Spacing", "Shapes", "Elevation", "Iconography", "Components", "Patterns")) {
            assertTrue("no preview card in group $required", required in groups)
        }
    }

    @Test
    fun `flock colors expose the token values`() {
        assertEquals(DesignTokens.DarkColors.threatCriticalAccent, DarkFlockColors.threatCritical.accent.toArgbLong())
        assertEquals(DesignTokens.DarkColors.threatInfoOnContainer, DarkFlockColors.threatInfo.onContainer.toArgbLong())
        assertEquals(DesignTokens.LightColors.threatHighText, LightFlockColors.threatHigh.text.toArgbLong())
        assertEquals(DesignTokens.LightColors.protocolBluetoothLe, LightFlockColors.protocolBluetoothLe.toArgbLong())
        assertEquals(DesignTokens.DarkColors.networkGen5, DarkFlockColors.network5G.toArgbLong())
        assertTrue(DarkFlockColors.isDark)
        assertTrue(!LightFlockColors.isDark)
    }

    @Test
    fun `threat colours are assigned by level, most severe first`() {
        val levels = com.flockyou.data.model.ThreatLevel.entries.sortedByDescending { it.severity }
        val expected = listOf(
            DarkFlockColors.threatCritical, DarkFlockColors.threatHigh, DarkFlockColors.threatMedium,
            DarkFlockColors.threatLow, DarkFlockColors.threatInfo
        )
        assertEquals(expected, levels.map { DarkFlockColors.threat(it) })
        assertEquals("each level needs its own accent", 5, expected.map { it.accent }.toSet().size)
    }

    private fun androidx.compose.ui.graphics.Color.toArgbLong(): Long {
        fun channel(v: Float) = Math.round(v * 255f).toLong()
        return (channel(alpha) shl 24) or (channel(red) shl 16) or (channel(green) shl 8) or channel(blue)
    }
}
