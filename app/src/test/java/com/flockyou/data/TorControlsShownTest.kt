package com.flockyou.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The user's switch decides about Tor; the build flag only decides whether it is offered. */
class TorControlsShownTest {
    @Test
    fun `a build without Tor still shows the switch while it is on`() {
        assertTrue(torControlsShown(offeredByBuild = true, useTorProxy = false))
        assertTrue(torControlsShown(offeredByBuild = false, useTorProxy = true))
        assertFalse(torControlsShown(offeredByBuild = false, useTorProxy = false))
    }
}
