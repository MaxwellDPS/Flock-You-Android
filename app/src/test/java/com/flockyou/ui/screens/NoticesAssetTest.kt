package com.flockyou.ui.screens

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Keeps the in-app notices (Settings > About > Open source licenses) in step with the repository's
 * NOTICE.md, and checks that the bundled fonts and the app's licence are described correctly.
 *
 * Paths are relative to the app module working directory, which Gradle uses for unit tests.
 */
class NoticesAssetTest {

    private val root = File("..")
    private val rootNotice = File(root, "NOTICE.md")
    private val assetNotice = File(root, "app/src/main/assets/licenses/NOTICE.md")
    private val fontDir = File(root, "app/src/main/res/font")
    private val resDir = File(root, "app/src/main/res")

    @Test
    fun `asset copy of NOTICE md is byte-identical to the root NOTICE md`() {
        assertTrue("Missing ${rootNotice.path}", rootNotice.isFile)
        assertTrue(
            "Missing ${assetNotice.path}: copy NOTICE.md into app/src/main/assets/licenses/NOTICE.md",
            assetNotice.isFile
        )
        assertArrayEquals(
            "app/src/main/assets/licenses/NOTICE.md differs from NOTICE.md: " +
                "copy NOTICE.md into app/src/main/assets/licenses/NOTICE.md",
            rootNotice.readBytes(),
            assetNotice.readBytes()
        )
    }

    @Test
    fun `NOTICE md describes the bundled IBM Plex fonts and their licence`() {
        val text = rootNotice.readText()
        assertTrue("NOTICE.md must mention IBM Plex", text.contains("IBM Plex"))
        assertTrue("NOTICE.md must mention the Open Font License", text.contains("Open Font License"))
    }

    @Test
    fun `every bundled font file is named in NOTICE md`() {
        val text = rootNotice.readText()
        val fonts = fontDir.listFiles { f -> f.isFile && f.name.endsWith(".ttf", ignoreCase = true) }
            .orEmpty()
        assertTrue("No .ttf files found in ${fontDir.path}", fonts.isNotEmpty())
        val missing = fonts.map { it.name }.filterNot { text.contains(it) }.sorted()
        assertTrue("Font files not named in NOTICE.md: $missing", missing.isEmpty())
    }

    @Test
    fun `no UI string presents the MIT License as the app licence`() {
        val stringFiles = resDir.listFiles { f -> f.isDirectory && f.name.startsWith("values") }
            .orEmpty()
            .map { File(it, "strings.xml") }
            .filter { it.isFile }
        val mit = Regex("""MIT\s+Licen[cs]e""", RegexOption.IGNORE_CASE)
        val offending = stringFiles.flatMap { file ->
            file.readLines().withIndex()
                .filter { (_, line) -> mit.containsMatchIn(line) }
                .map { (i, line) -> "${file.parentFile?.name}/strings.xml:${i + 1}: ${line.trim()}" }
        }
        assertTrue(
            "The app is GPL-3.0-or-later; only NOTICE.md's upstream section may mention the MIT License. " +
                "Found: $offending",
            offending.isEmpty()
        )
    }
}
