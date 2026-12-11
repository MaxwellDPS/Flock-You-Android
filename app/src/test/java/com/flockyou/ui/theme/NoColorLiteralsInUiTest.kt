package com.flockyou.ui.theme

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Guards the design-system rule "no colour literals in UI code": every colour under `ui/` comes from
 * FlockTheme.colors, MaterialTheme.colorScheme or the severity helpers, which read the generated tokens.
 *
 * Color.Transparent and Color.Unspecified are allowed. The only excluded file is the generated token file;
 * FlockTokens.kt and Theme.kt wrap the token constants with Color(...) and need no exclusion.
 */
class NoColorLiteralsInUiTest {

    private val forbidden = listOf(
        Regex("""Color\(\s*0x"""),
        Regex("""android\.graphics\.Color\.parseColor"""),
        Regex("""Color\.rgb\("""),
        Regex("""Color\.argb\("""),
        Regex("""Color\.(White|Black|Gray|Grey|Red|Green|Blue|Yellow|Cyan|Magenta|LightGray|DarkGray)\b""")
    )

    /** Paths relative to the ui/ directory. Keep this list as small as possible. */
    private val excluded = setOf(
        "theme/DesignTokens.kt" // generated from design-system/tokens/tokens.json by scripts/design_tokens.py
    )

    private fun uiDir(): File {
        val relative = "app/src/main/java/com/flockyou/ui"
        val start = File(System.getProperty("user.dir") ?: ".").absoluteFile
        // Gradle runs unit tests in the module dir (app/); fall back to walking up for IDE runs.
        var dir: File? = start
        while (dir != null) {
            val current: File = dir
            val inModule = File(current, "src/main/java/com/flockyou/ui")
            if (current.name == "app" && inModule.isDirectory) return inModule
            val inRepo = File(current, relative)
            if (inRepo.isDirectory) return inRepo
            dir = current.parentFile
        }
        fail("UI source directory not found from $start (looked for $relative); the guard would pass vacuously")
        error("unreachable")
    }

    @Test
    fun `ui code uses tokens instead of colour literals`() {
        val root = uiDir()
        val files = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("expected Kotlin sources under $root, found ${files.size}", files.size > 20)

        val hits = mutableListOf<String>()
        for (file in files) {
            val rel = file.relativeTo(root).invariantSeparatorsPath
            if (rel in excluded) continue
            file.readLines().forEachIndexed { index, line ->
                if (forbidden.any { it.containsMatchIn(line) }) {
                    hits += "ui/$rel:${index + 1}: ${line.trim()}"
                }
            }
        }
        assertTrue(
            "Colour literals in ui/ (use FlockTheme.colors / MaterialTheme.colorScheme / the severity helpers):\n" +
                hits.joinToString("\n"),
            hits.isEmpty()
        )
    }

    @Test
    fun `patterns catch the forms they are meant to catch`() {
        val samples = listOf(
            "Color(0xFF42A5F5)", "Color( 0xFFFFFFFF)", "android.graphics.Color.parseColor(\"#fff\")",
            "Color.rgb(1, 2, 3)", "Color.argb(1, 2, 3, 4)", "Color.White.copy(alpha = 0.3f)", "else Color.Gray"
        )
        for (s in samples) assertTrue("not caught: $s", forbidden.any { it.containsMatchIn(s) })
        for (s in listOf("Color.Transparent", "Color.Unspecified", "Color(primary)", "Color.Whitesmoke")) {
            assertTrue("false positive: $s", forbidden.none { it.containsMatchIn(s) })
        }
    }
}
