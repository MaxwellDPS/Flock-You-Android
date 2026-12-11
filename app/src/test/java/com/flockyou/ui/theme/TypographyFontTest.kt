package com.flockyou.ui.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontListFontFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The app no longer uses Roboto / the platform default: UI text is IBM Plex Sans, data styles IBM Plex Mono. */
class TypographyFontTest {

    private val materialStyles: Map<String, TextStyle> = mapOf(
        "displayLarge" to Typography.displayLarge,
        "displayMedium" to Typography.displayMedium,
        "displaySmall" to Typography.displaySmall,
        "headlineLarge" to Typography.headlineLarge,
        "headlineMedium" to Typography.headlineMedium,
        "headlineSmall" to Typography.headlineSmall,
        "titleLarge" to Typography.titleLarge,
        "titleMedium" to Typography.titleMedium,
        "titleSmall" to Typography.titleSmall,
        "bodyLarge" to Typography.bodyLarge,
        "bodyMedium" to Typography.bodyMedium,
        "bodySmall" to Typography.bodySmall,
        "labelLarge" to Typography.labelLarge,
        "labelMedium" to Typography.labelMedium,
        "labelSmall" to Typography.labelSmall
    )

    private val tokenWeights: Map<String, Int> = DesignTokens.Type.run {
        mapOf(
            "displayLarge" to displayLargeWeight,
            "displayMedium" to displayMediumWeight,
            "displaySmall" to displaySmallWeight,
            "headlineLarge" to headlineLargeWeight,
            "headlineMedium" to headlineMediumWeight,
            "headlineSmall" to headlineSmallWeight,
            "titleLarge" to titleLargeWeight,
            "titleMedium" to titleMediumWeight,
            "titleSmall" to titleSmallWeight,
            "bodyLarge" to bodyLargeWeight,
            "bodyMedium" to bodyMediumWeight,
            "bodySmall" to bodySmallWeight,
            "labelLarge" to labelLargeWeight,
            "labelMedium" to labelMediumWeight,
            "labelSmall" to labelSmallWeight
        )
    }

    private fun bundledWeights(family: Any): Set<Int> {
        assertTrue("expected a bundled font list, got $family", family is FontListFontFamily)
        return (family as FontListFontFamily).fonts.map { it.weight.weight }.toSet()
    }

    @Test
    fun `every material style uses IBM Plex Sans`() {
        for ((name, style) in materialStyles) {
            assertSame("$name font family", FlockFonts.Sans, style.fontFamily)
        }
    }

    @Test
    fun `data styles use IBM Plex Mono`() {
        assertSame("dataMedium font family", FlockFonts.Mono, DataMediumTextStyle.fontFamily)
        assertSame("dataSmall font family", FlockFonts.Mono, DataSmallTextStyle.fontFamily)
        assertSame(FlockFonts.Mono, FlockTypography().dataMedium.fontFamily)
        assertSame(FlockFonts.Mono, FlockTypography().dataSmall.fontFamily)
    }

    @Test
    fun `style weights match design tokens`() {
        for ((name, style) in materialStyles) {
            assertEquals("$name weight", tokenWeights.getValue(name), style.fontWeight?.weight)
        }
        assertEquals(DesignTokens.Type.dataMediumWeight, DataMediumTextStyle.fontWeight?.weight)
        assertEquals(DesignTokens.Type.dataSmallWeight, DataSmallTextStyle.fontWeight?.weight)
    }

    @Test
    fun `both families bundle 400 500 600 700`() {
        val expected = setOf(400, 500, 600, 700)
        assertEquals("Sans weights", expected, bundledWeights(FlockFonts.Sans))
        assertEquals("Mono weights", expected, bundledWeights(FlockFonts.Mono))
    }

    @Test
    fun `every weight in the type scale has a bundled file`() {
        val sans = bundledWeights(FlockFonts.Sans)
        val mono = bundledWeights(FlockFonts.Mono)
        for ((name, style) in materialStyles) {
            assertTrue("$name weight ${style.fontWeight} not bundled", style.fontWeight!!.weight in sans)
        }
        assertTrue(DataMediumTextStyle.fontWeight!!.weight in mono)
        assertTrue(DataSmallTextStyle.fontWeight!!.weight in mono)
    }
}
