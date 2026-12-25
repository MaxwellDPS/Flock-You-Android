package com.flockyou.service

import android.content.Intent
import com.flockyou.data.model.ThreatLevel
import com.flockyou.monitoring.SatelliteMonitor
import com.flockyou.shannon.ShannonSeverity
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BroadcastMinLevelTest {

    @Test
    fun `the minimum level is inclusive`() {
        assertTrue(meetsMinThreatLevel("HIGH", "HIGH"))
        assertTrue(meetsMinThreatLevel("CRITICAL", "HIGH"))
        assertFalse(meetsMinThreatLevel("MEDIUM", "HIGH"))
        assertFalse(meetsMinThreatLevel("INFO", "LOW"))
    }

    @Test
    fun `every severity type a broadcast carries is a known level`() {
        val names = ThreatLevel.entries.map { it.name }.toSet()
        assertEquals(names, SatelliteMonitor.AnomalySeverity.entries.map { it.name }.toSet())
        assertTrue(names.containsAll(ShannonSeverity.entries.map { it.name }))
        for (name in names) assertTrue(meetsMinThreatLevel(name, "INFO"))
    }

    @Test
    fun `a position is only added when it is complete`() {
        val intent = mockk<Intent>()
        every { intent.putExtra(any<String>(), any<Double>()) } returns intent
        intent.putPosition(1.0, null)
        intent.putPosition(null, 2.0)
        verify(exactly = 0) { intent.putExtra(any<String>(), any<Double>()) }
        intent.putPosition(1.0, 2.0)
        verify(exactly = 1) { intent.putExtra("latitude", 1.0) }
        verify(exactly = 1) { intent.putExtra("longitude", 2.0) }
    }
}
