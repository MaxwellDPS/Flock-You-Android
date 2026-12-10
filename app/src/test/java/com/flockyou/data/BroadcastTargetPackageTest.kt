package com.flockyou.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BroadcastTargetPackageTest {

    @Test
    fun `package names are validated`() {
        assertTrue(BroadcastSettings.isValidPackageName("net.dinglisch.android.taskerm"))
        assertFalse(BroadcastSettings.isValidPackageName("tasker"))
        assertFalse(BroadcastSettings.isValidPackageName("com..x"))
        assertFalse(BroadcastSettings.isValidPackageName("1com.x"))
    }

    @Test
    fun `blank or invalid target means implicit broadcast`() {
        assertNull(BroadcastSettings().targetPackageOrNull)
        assertNull(BroadcastSettings(targetPackage = "  ").targetPackageOrNull)
        assertNull(BroadcastSettings(targetPackage = "bad name").targetPackageOrNull)
        assertEquals("com.example.app", BroadcastSettings(targetPackage = " com.example.app ").targetPackageOrNull)
    }
}
