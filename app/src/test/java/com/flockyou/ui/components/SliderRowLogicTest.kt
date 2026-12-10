package com.flockyou.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

/** Pure maths behind [SliderRow]: clamping, snapping to steps and integer rounding. */
class SliderRowLogicTest {

    private val eps = 1e-4f

    @Test
    fun `continuous slider clamps to the range`() {
        assertEquals(-100f, snapSliderValue(-120f, -100f..-40f, 0), eps)
        assertEquals(-40f, snapSliderValue(-10f, -100f..-40f, 0), eps)
        assertEquals(-73.3f, snapSliderValue(-73.3f, -100f..-40f, 0), eps)
    }

    @Test
    fun `stepped slider snaps to the nearest stop`() {
        // 4 steps over 0..10 -> stops at 0, 2, 4, 6, 8, 10
        assertEquals(2f, snapSliderValue(2.9f, 0f..10f, 4), eps)
        assertEquals(4f, snapSliderValue(3.1f, 0f..10f, 4), eps)
        assertEquals(10f, snapSliderValue(9.5f, 0f..10f, 4), eps)
        assertEquals(0f, snapSliderValue(0.4f, 0f..10f, 4), eps)
    }

    @Test
    fun `stepped slider clamps before snapping`() {
        assertEquals(10f, snapSliderValue(50f, 0f..10f, 4), eps)
        assertEquals(0f, snapSliderValue(-3f, 0f..10f, 4), eps)
    }

    @Test
    fun `stepped slider works on negative ranges`() {
        // 11 steps over -100..-40 -> 5 dB stops
        assertEquals(-80f, snapSliderValue(-81.2f, -100f..-40f, 11), eps)
        assertEquals(-75f, snapSliderValue(-77.4f, -100f..-40f, 11), eps)
    }

    @Test
    fun `NaN and degenerate ranges do not crash`() {
        assertEquals(0f, snapSliderValue(Float.NaN, 0f..10f, 4), eps)
        assertEquals(5f, snapSliderValue(7f, 5f..5f, 3), eps)
    }

    @Test
    fun `integer rounding goes to the nearest integer within the range`() {
        assertEquals(3, sliderValueToInt(2.5f, 1..30))
        assertEquals(2, sliderValueToInt(2.49f, 1..30))
        assertEquals(1, sliderValueToInt(-4f, 1..30))
        assertEquals(30, sliderValueToInt(31.7f, 1..30))
        assertEquals(1, sliderValueToInt(Float.NaN, 1..30))
    }

    @Test
    fun `integer slider puts a stop on every integer`() {
        assertEquals(28, integerSliderSteps(1..30))
        assertEquals(0, integerSliderSteps(0..1))
        assertEquals(0, integerSliderSteps(5..5))
        // every stop lands on an integer
        val range = 1..30
        val steps = integerSliderSteps(range)
        for (raw in listOf(1.2f, 7.49f, 7.51f, 29.9f)) {
            val snapped = snapSliderValue(raw, 1f..30f, steps)
            assertEquals(sliderValueToInt(snapped, range).toFloat(), snapped, eps)
        }
    }
}
