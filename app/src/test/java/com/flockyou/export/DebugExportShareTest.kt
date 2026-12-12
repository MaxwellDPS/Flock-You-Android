package com.flockyou.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The debug export is shared as a file in the FileProvider directory, whatever its size. */
class DebugExportShareTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `a multi-megabyte export is written to the shared exports directory`() {
        val text = "detection line\n".repeat(200_000) // ~3 MB, over the binder limit as EXTRA_TEXT
        assertTrue(text.length > 1_000_000)
        val file = DebugExportShare.writeShareFile(temp.root, text, now = 1_700_000_000_000L)
        assertEquals(ExportShareFiles.directory(temp.root), file.parentFile)
        assertEquals(text.length.toLong(), file.length())
        assertTrue(file.name.startsWith("flockyou-debug-") && file.name.endsWith(".txt"))
    }

    @Test
    fun `file name has no characters a provider path would reject`() {
        assertTrue(Regex("[A-Za-z0-9._-]+").matches(DebugExportShare.fileName(0L)))
    }
}
