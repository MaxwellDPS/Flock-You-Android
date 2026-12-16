package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.scanner.flipper.FlipperIrDetection
import com.flockyou.scanner.flipper.FlipperIrScanResult
import com.flockyou.scanner.flipper.FlipperLoopMeasurement
import com.flockyou.scanner.flipper.FlipperMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpticomStrobeAnalyzerTest {

    private val analyzer = OpticomStrobeAnalyzer()

    private fun ir(rateX10: Long, pulses: Long = 20, name: String = "OPTICOM") = FlipperMessage.IrScanResult(
        FlipperIrScanResult(0, listOf(FlipperIrDetection(0, 0, name, pulses, rateX10, false, 0)))
    )

    @Test
    fun `a 14 Hz strobe is one hit that states the measured rate without claiming a vehicle`() {
        val hits = analyzer.onMessage(ir(141), 1_000)
        assertEquals(1, hits.size)
        val hit = hits.single()
        assertEquals("opticom_listener", hit.probeId)
        assertEquals(1_000, hit.timestampMs)
        assertEquals("IR strobe at 14.1 Hz", hit.title)
        assertTrue(hit.detail.contains("Measured 14.1 Hz"))
        assertTrue(hit.detail.contains("20 pulses"))
        assertTrue(hit.detail.contains("consistent with an emergency-vehicle preemption emitter"))
        assertTrue(hit.detail.contains("high-priority"))
        assertTrue(hit.detail.contains("does not identify the source"))
    }

    @Test
    fun `a 10 Hz strobe is the low-priority class`() {
        val hit = analyzer.onMessage(ir(98), 0).single()
        assertTrue(hit.detail.contains("low-priority"))
        assertEquals("10 Hz class", hit.identifier)
    }

    @Test
    fun `classification uses the tolerance on both sides and nothing in between`() {
        val t = OpticomStrobeAnalyzer.RATE_TOLERANCE_HZ
        assertEquals(OpticomStrobeAnalyzer.StrobeClass.HIGH_PRIORITY, OpticomStrobeAnalyzer.classify(14.0 + t))
        assertEquals(OpticomStrobeAnalyzer.StrobeClass.HIGH_PRIORITY, OpticomStrobeAnalyzer.classify(14.0 - t))
        assertEquals(OpticomStrobeAnalyzer.StrobeClass.LOW_PRIORITY, OpticomStrobeAnalyzer.classify(10.0 + t))
        assertEquals(OpticomStrobeAnalyzer.StrobeClass.LOW_PRIORITY, OpticomStrobeAnalyzer.classify(10.0 - t))
        assertNull(OpticomStrobeAnalyzer.classify(12.0))
        assertNull(OpticomStrobeAnalyzer.classify(8.9))
        assertNull(OpticomStrobeAnalyzer.classify(15.1))
        assertNull(OpticomStrobeAnalyzer.classify(60.0))
    }

    @Test
    fun `rates outside both classes and malformed rates give no hit`() {
        assertTrue(analyzer.onMessage(ir(120), 0).isEmpty())
        assertTrue(analyzer.onMessage(ir(0), 0).isEmpty())
        assertTrue(analyzer.onMessage(ir(600), 0).isEmpty())
        assertTrue(analyzer.onMessage(ir(0xFFFFFFFFL), 0).isEmpty())
    }

    @Test
    fun `other IR protocols and other messages are ignored`() {
        assertTrue(analyzer.onMessage(ir(140, name = "NEC"), 0).isEmpty())
        assertTrue(analyzer.onMessage(ir(140, name = ""), 0).isEmpty())
        val loop = FlipperMessage.LoopMeasurement(FlipperLoopMeasurement(140, 70, 500, true))
        assertTrue(analyzer.onMessage(loop, 0).isEmpty())
        assertTrue(analyzer.onMessage(FlipperMessage.IrScanResult(FlipperIrScanResult(0, emptyList())), 0).isEmpty())
    }

    @Test
    fun `a continuing strobe is not repeated until the update interval`() {
        assertEquals(1, analyzer.onMessage(ir(140), 0).size)
        var t = 0L
        while (t + 1_000 < OpticomStrobeAnalyzer.UPDATE_INTERVAL_MS) {
            t += 1_000
            assertTrue("at $t", analyzer.onMessage(ir(140), t).isEmpty())
        }
        val update = analyzer.onMessage(ir(140), OpticomStrobeAnalyzer.UPDATE_INTERVAL_MS).single()
        assertTrue(update.detail.contains("Still present after 30 s"))
        // Pulses of the whole strobe: 31 reports of 20
        assertTrue(update.detail, update.detail.contains("620 pulses"))
    }

    @Test
    fun `a strobe that stopped and came back is a new hit`() {
        analyzer.onMessage(ir(140), 0)
        val again = analyzer.onMessage(ir(140), OpticomStrobeAnalyzer.CONTINUATION_GAP_MS + 1)
        assertEquals(1, again.size)
        assertTrue(!again.single().detail.contains("Still present"))
        assertTrue(again.single().detail.contains("20 pulses"))
    }

    @Test
    fun `the two classes are tracked apart`() {
        assertEquals(1, analyzer.onMessage(ir(140), 0).size)
        assertEquals(1, analyzer.onMessage(ir(100), 100).size)
        assertTrue(analyzer.onMessage(ir(140), 200).isEmpty())
        assertTrue(analyzer.onMessage(ir(100), 300).isEmpty())
    }

    @Test
    fun `one message with several entries reports each class once`() {
        val message = FlipperMessage.IrScanResult(
            FlipperIrScanResult(
                0,
                listOf(
                    FlipperIrDetection(0, 0, "OPTICOM", 10, 140, false, 0),
                    FlipperIrDetection(0, 1, "NEC", 1, 2, false, 0),
                    FlipperIrDetection(0, 0, "OPTICOM", 10, 141, false, 0)
                )
            )
        )
        assertEquals(1, analyzer.onMessage(message, 0).size)
    }

    @Test
    fun `reset forgets the running strobe`() {
        analyzer.onMessage(ir(140), 0)
        analyzer.reset()
        assertEquals(1, analyzer.onMessage(ir(140), 1_000).size)
    }
}
