package com.flockyou.data

import com.flockyou.privilege.PrivilegeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pattern feasibility of the Wi-Fi patterns, focused on the raw-frame ones (RTS/CTS channel reservation
 * flood, probe request match), which the phone's Wi-Fi scan APIs cannot see.
 */
class FeasibilityRawFramePatternsTest {

    private val modes: List<PrivilegeMode> = listOf(
        PrivilegeMode.Sideload,
        PrivilegeMode.System(),
        PrivilegeMode.System(hasPrivilegedPermissions = true, canDisableThrottling = true, hasPeersMacPermission = true),
        PrivilegeMode.OEM(),
        PrivilegeMode.OEM(oemName = "test", platformSigned = true, hasReadPrivilegedPhoneState = true)
    )

    private val rawFrame = setOf(WifiPattern.CHANNEL_RESERVATION_FLOOD, WifiPattern.PROBE_REQUEST_MATCH)

    @Test
    fun `every Wi-Fi pattern has a feasibility entry in every privilege mode`() {
        // getWifiPatternFeasibility is an exhaustive `when` (no else); null is its explicit "no caveat" entry.
        // A non-null entry must carry a readable note.
        WifiPattern.values().forEach { pattern ->
            modes.forEach { mode ->
                val entry = FeasibilityData.getPatternFeasibility(pattern, mode)
                if (entry != null) {
                    assertTrue("$pattern / $mode has a blank note", entry.note.isNotBlank())
                }
                if (pattern in rawFrame) {
                    assertNotNull("$pattern / $mode has no entry", entry)
                }
            }
        }
    }

    @Test
    fun `raw-frame patterns are never reported as fully supported by phone APIs`() {
        rawFrame.forEach { pattern ->
            modes.forEach { mode ->
                val entry = FeasibilityData.getPatternFeasibility(pattern, mode)!!
                assertNotEquals("$pattern / $mode", FeasibilityLevel.FULL, entry.level)
                assertTrue(
                    "$pattern / $mode note must say raw-frame capture is required: ${entry.note}",
                    entry.note.contains("raw-frame capture", ignoreCase = true)
                )
            }
        }
    }

    @Test
    fun `raw-frame patterns stay usable with a USB sniffer board in every mode`() {
        // NOT_FEASIBLE would disable the toggle; a sniffer board works on sideload and system installs too.
        rawFrame.forEach { pattern ->
            modes.forEach { mode ->
                val entry = FeasibilityData.getPatternFeasibility(pattern, mode)!!
                assertNotEquals("$pattern / $mode", FeasibilityLevel.NOT_FEASIBLE, entry.level)
                assertTrue(entry.note.contains("USB sniffer board"))
            }
        }
    }

    @Test
    fun `monitor mode is only offered on OEM`() {
        rawFrame.forEach { pattern ->
            assertTrue(FeasibilityData.getPatternFeasibility(pattern, PrivilegeMode.OEM())!!.note.contains("monitor mode"))
            assertFalse(FeasibilityData.getPatternFeasibility(pattern, PrivilegeMode.Sideload)!!.note.contains("monitor mode"))
            assertFalse(FeasibilityData.getPatternFeasibility(pattern, PrivilegeMode.System())!!.note.contains("monitor mode"))
        }
    }

    @Test
    fun `raw-frame set matches the helper`() {
        assertEquals(rawFrame, FeasibilityData.RAW_FRAME_WIFI_PATTERNS)
        WifiPattern.values().forEach { pattern ->
            assertEquals(pattern in rawFrame, FeasibilityData.requiresRawFrameCapture(pattern))
        }
    }
}
