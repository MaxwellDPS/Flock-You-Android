package com.flockyou.ui.theme

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Source-level guards for the design-system migration:
 *  - the removed `AppColors` object and its deprecated top-level aliases (ThreatCritical, StatusActive,
 *    Network5G, ...) must not come back anywhere under ui/;
 *  - the theme must not drive the window (MainActivity owns edge-to-edge);
 *  - raw `Color(0x...)` literals outside ui/theme may only shrink: files not on the legacy list must not add any.
 */
class ThemeAliasRemovalTest {

    private val uiDir: File by lazy {
        File(DesignTokenFixtures.repoRoot, "app/src/main/java/com/flockyou/ui").also {
            check(it.isDirectory) { "ui sources not found at $it" }
        }
    }

    private fun kotlinFiles(): List<File> = uiDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    private fun File.rel(): String = relativeTo(uiDir).invariantSeparatorsPath

    /** Strips line and block comments so KDoc mentioning an old name does not count. */
    private fun codeOf(file: File): String =
        file.readText()
            .replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("//[^\\n]*"), "")

    private val removedNames = listOf(
        "AppColors",
        "ThreatCritical", "ThreatHigh", "ThreatMedium", "ThreatLow", "ThreatInfo",
        "SignalExcellent", "SignalGood", "SignalMedium", "SignalWeak", "SignalVeryWeak",
        "StatusActive", "StatusError", "StatusWarning", "StatusDisabled", "StatusInactive",
        "Network5G", "Network4G", "Network3G", "Network2G"
    )

    @Test
    fun `deprecated colour aliases and AppColors are gone from ui`() {
        val pattern = Regex("\\b(" + removedNames.joinToString("|") + ")\\b")
        val offenders = kotlinFiles().flatMap { file ->
            pattern.findAll(codeOf(file)).map { "${file.rel()}: ${it.value}" }.toList()
        }.distinct()
        assertTrue(
            "Removed colour aliases still referenced (use FlockTheme.colors / ThreatLevel.toColor()):\n" +
                offenders.joinToString("\n"),
            offenders.isEmpty()
        )
    }

    @Test
    fun `theme does not set system bar colours`() {
        val theme = codeOf(File(uiDir, "theme/Theme.kt"))
        listOf("statusBarColor", "navigationBarColor", "isAppearanceLightStatusBars", "WindowCompat").forEach {
            assertTrue("Theme.kt must not touch the window ($it); MainActivity owns edge-to-edge", it !in theme)
        }
    }

    @Test
    fun `dark scheme is not rebuilt with colorResource on every recomposition`() {
        val theme = codeOf(File(uiDir, "theme/Theme.kt"))
        assertTrue("Theme.kt should read colours via ContextCompat inside remember, not colorResource", "colorResource(" !in theme)
    }

    /**
     * Files that still contained `Color(0x...)` literals when the aliases were removed. Later units migrate them
     * to tokens; remove entries as they go. A file not listed here must not introduce a literal.
     */
    private val legacyLiteralFiles = setOf(
        "EmergencyAlertActivity.kt",
        "screens/RfDetectionScreen.kt",
        "screens/MainScreenFlipperStatus.kt",
        "screens/SatelliteDetectionGnssCards.kt",
        "screens/WifiSecurityScreen.kt",
        "screens/SatelliteDetectionAnomaliesTab.kt",
        "screens/MainScreenFlipperConnection.kt",
        "screens/MainScreenModulesGrid.kt",
        "components/ThreatScoreBreakdown.kt",
        "components/EnrichedDataWidgets.kt",
        "components/settings/QuickSettingsHero.kt"
    )

    @Test
    fun `no new Color hex literals outside ui theme`() {
        val literal = Regex("Color\\(\\s*0x", RegexOption.IGNORE_CASE)
        val offenders = kotlinFiles()
            .filterNot { it.rel().startsWith("theme/") }
            .filter { literal.containsMatchIn(codeOf(it)) }
            .map { it.rel() }
            .filterNot { it in legacyLiteralFiles }
        assertTrue(
            "Color(0x...) literals in UI code; use MaterialTheme.colorScheme or FlockTheme.colors:\n" +
                offenders.joinToString("\n"),
            offenders.isEmpty()
        )
    }
}
