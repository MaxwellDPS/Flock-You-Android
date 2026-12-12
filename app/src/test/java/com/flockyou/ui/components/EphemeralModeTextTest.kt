package com.flockyou.ui.components

import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The wording of ephemeral mode says what the code does, and the clipboard flag is the platform's. */
class EphemeralModeTextTest {

    private val texts = listOf(
        EphemeralModeText.WHAT_IS_LOST,
        EphemeralModeText.WHAT_IS_KEPT,
        EphemeralModeText.ENABLE_DIALOG,
        EphemeralModeText.LIST_HINT
    )

    @Test
    fun `the mode has one name`() {
        assertEquals("Ephemeral mode", EphemeralModeText.NAME)
        texts.forEach { text ->
            assertFalse(text.contains("private mode", ignoreCase = true))
            assertFalse(text.contains("memory-only mode", ignoreCase = true))
        }
    }

    @Test
    fun `the text does not claim the list is lost on Stop and Start`() {
        assertTrue(EphemeralModeText.WHAT_IS_LOST.contains("stopping and starting scanning keeps it"))
        for (cause in listOf("app update", "phone restart", "restarts")) {
            assertTrue(cause, EphemeralModeText.WHAT_IS_LOST.contains(cause))
            assertTrue(cause, EphemeralModeText.ENABLE_DIALOG.contains(cause))
        }
    }

    @Test
    fun `the text names what stays on disk`() {
        for (kept in listOf("settings", "saved places", "scan captures", "mark as yours", "map tiles", "automation broadcasts")) {
            assertTrue(kept, EphemeralModeText.WHAT_IS_KEPT.contains(kept, ignoreCase = true))
        }
    }

    @Test
    fun `the dialog names everything the purge deletes`() {
        for (deleted in listOf(
            "detections", "drone flights", "cell tower history", "network fingerprints",
            "tyre sensor history", "integrity events", "export copies"
        )) {
            assertTrue(deleted, EphemeralModeText.ENABLE_DIALOG.contains(deleted))
        }
    }

    @Test
    fun `clips are marked sensitive with the platform key on every API level`() {
        // android.content.ClipDescription.EXTRA_IS_SENSITIVE (API 33); the same string is
        // documented for older releases
        assertEquals("android.content.extra.IS_SENSITIVE", SensitiveClipboard.sensitiveExtraKey(Build.VERSION_CODES.TIRAMISU))
        assertEquals("android.content.extra.IS_SENSITIVE", SensitiveClipboard.sensitiveExtraKey(Build.VERSION_CODES.O))
    }
}
