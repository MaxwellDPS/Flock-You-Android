package com.flockyou.ui.theme

import com.flockyou.ui.theme.DesignTokenFixtures.colors
import com.flockyou.ui.theme.DesignTokenFixtures.kotlinColorName
import com.flockyou.ui.theme.DesignTokenFixtures.kotlinColors
import com.flockyou.ui.theme.DesignTokenFixtures.kotlinConstant
import com.flockyou.ui.theme.DesignTokenFixtures.modes
import com.flockyou.ui.theme.DesignTokenFixtures.tokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * WCAG 2.x contrast of the colour tokens, computed from the Kotlin constants the app ships (not from the JSON),
 * for every pair listed under `contrast.pairs` in tokens.json, in light and dark.
 *
 * 4.5:1 = AA for body text, 3:1 = AA for large text and non-text graphics (icons, stripes, outlines).
 */
class DesignTokensContrastTest {

    private data class Pair3(val fg: String, val bg: String, val min: Double)

    private fun channel(value: Long): Double {
        val c = value / 255.0
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    private fun luminance(argb: Long): Double =
        0.2126 * channel(argb shr 16 and 0xFF) + 0.7152 * channel(argb shr 8 and 0xFF) + 0.0722 * channel(argb and 0xFF)

    private fun contrast(a: Long, b: Long): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    /** [fg] at [alpha] composited over opaque [bg]. */
    private fun blend(fg: Long, bg: Long, alpha: Double): Long {
        fun mix(shift: Int): Long {
            val f = (fg shr shift and 0xFF).toDouble()
            val b = (bg shr shift and 0xFF).toDouble()
            return (f * alpha + b * (1 - alpha)).roundToInt().toLong()
        }
        return 0xFF000000L or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }

    private fun color(mode: String, path: String): Long {
        val name = kotlinColorName(path.split("."))
        return checkNotNull(kotlinConstant(kotlinColors(mode), name) as Long?) { "no Kotlin colour for $mode $path" }
    }

    private fun pairs(): List<Pair3> = tokens.getAsJsonObject("contrast").getAsJsonArray("pairs").map {
        val o = it.asJsonObject
        Pair3(o["fg"].asString, o["bg"].asString, o["min"].asDouble)
    }

    /** Expands `*` to every key of the colour family it stands in, jointly for fg and bg. */
    private fun expand(mode: String, pair: Pair3): List<Pair3> {
        if ("*" !in pair.fg && "*" !in pair.bg) return listOf(pair)
        val family = (if ("*" in pair.fg) pair.fg else pair.bg.substringAfter("tint:").substringBefore("@"))
            .substringBefore(".")
        val keys = colors(mode).keys.filter { it.first() == family }.map { it[1] }.distinct()
        return keys.map { Pair3(pair.fg.replace("*", it), pair.bg.replace("*", it), pair.min) }
    }

    private fun background(mode: String, spec: String): Long {
        if (!spec.startsWith("tint:")) return color(mode, spec)
        val (tinted, surface) = spec.removePrefix("tint:").split("@")
        return blend(color(mode, tinted), color(mode, surface), DesignTokens.Opacity.tint.toDouble())
    }

    @Test
    fun `contrast formula matches known values`() {
        assertEquals(21.0, contrast(0xFFFFFFFF, 0xFF000000), 0.001)
        assertEquals(1.0, contrast(0xFF123456, 0xFF123456), 0.001)
        // #767676 on white is the canonical "just passes AA" grey (4.54:1).
        assertEquals(4.54, contrast(0xFF767676, 0xFFFFFFFF), 0.01)
        assertEquals(0xFF808080, blend(0xFFFFFFFF, 0xFF000000, 0.5))
    }

    @Test
    fun `every listed pair meets its WCAG minimum in dark and light`() {
        val failures = mutableListOf<String>()
        var checked = 0
        for (mode in modes) {
            for (pair in pairs().flatMap { expand(mode, it) }) {
                val ratio = contrast(color(mode, pair.fg), background(mode, pair.bg))
                checked++
                if (ratio < pair.min) {
                    failures += "$mode: ${pair.fg} on ${pair.bg} = ${"%.2f".format(ratio)}:1, needs ${pair.min}:1"
                }
            }
        }
        assertTrue("expected the pair list to expand to a real matrix, got $checked", checked > 200)
        assertTrue("WCAG contrast failures:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun `threat badge text is AA on its container for every level`() {
        for (mode in modes) {
            for (level in listOf("critical", "high", "medium", "low", "info")) {
                val ratio = contrast(color(mode, "threat.$level.onContainer"), color(mode, "threat.$level.container"))
                assertTrue("$mode $level badge is ${"%.2f".format(ratio)}:1", ratio >= 4.5)
            }
        }
    }

    @Test
    fun `adjacent threat levels are distinguishable without hue`() {
        // Severity must not rely on colour alone: the glyph and label do that job (see ThreatLevel.toIcon()).
        // This guards the weaker property that no two levels share an accent or a container.
        for (mode in modes) {
            val levels = listOf("critical", "high", "medium", "low", "info")
            assertEquals(5, levels.map { color(mode, "threat.$it.accent") }.toSet().size)
            assertEquals(5, levels.map { color(mode, "threat.$it.container") }.toSet().size)
        }
    }
}
