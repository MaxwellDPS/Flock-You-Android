package com.flockyou.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationFanoutTest {

    private data class Fix(val id: Int)

    @Test
    fun `publish reaches every registered listener`() {
        val fanout = LocationFanout<Fix>()
        val a = mutableListOf<Fix>()
        val b = mutableListOf<Fix>()
        fanout.register("a") { a += it }
        fanout.register("b") { b += it }

        fanout.publish(Fix(1))
        fanout.publish(Fix(2))

        assertEquals(listOf(Fix(1), Fix(2)), a)
        assertEquals(listOf(Fix(1), Fix(2)), b)
        assertEquals(Fix(2), fanout.lastValue)
    }

    @Test
    fun `nothing is delivered before the first value`() {
        val fanout = LocationFanout<Fix>()
        val seen = mutableListOf<Fix>()

        fanout.register("a") { seen += it }
        fanout.replay("a")

        assertTrue(seen.isEmpty())
        assertNull(fanout.lastValue)
    }

    @Test
    fun `listener registered after the last value gets it at once`() {
        val fanout = LocationFanout<Fix>()
        fanout.publish(Fix(1))
        fanout.publish(Fix(2))
        val seen = mutableListOf<Fix>()

        fanout.register("late") { seen += it }

        assertEquals(listOf(Fix(2)), seen)
    }

    @Test
    fun `unregistered listener gets no further values`() {
        val fanout = LocationFanout<Fix>()
        val stopped = mutableListOf<Fix>()
        val running = mutableListOf<Fix>()
        fanout.register("stopped") { stopped += it }
        fanout.register("running") { running += it }
        fanout.publish(Fix(1))

        fanout.unregister("stopped")
        fanout.publish(Fix(2))
        fanout.replay("stopped")

        assertEquals(listOf(Fix(1)), stopped)
        assertEquals(listOf(Fix(1), Fix(2)), running)
        assertEquals(setOf("running"), fanout.registeredKeys)
    }

    @Test
    fun `unregistering an unknown key is a no-op`() {
        val fanout = LocationFanout<Fix>()
        fanout.unregister("never")
        assertTrue(fanout.registeredKeys.isEmpty())
    }

    @Test
    fun `registering the same key again replaces the listener`() {
        val fanout = LocationFanout<Fix>()
        val first = mutableListOf<Fix>()
        val second = mutableListOf<Fix>()
        fanout.register("cellular") { first += it }
        fanout.publish(Fix(1))

        fanout.register("cellular") { second += it }
        fanout.publish(Fix(2))

        assertEquals(listOf(Fix(1)), first)
        // Replay of the last value on registration, then the new one
        assertEquals(listOf(Fix(1), Fix(2)), second)
        assertEquals(setOf("cellular"), fanout.registeredKeys)
    }

    @Test
    fun `restart after stop gets the value published while stopped`() {
        val fanout = LocationFanout<Fix>()
        val seen = mutableListOf<Fix>()
        fanout.register("gnss") { seen += it }
        fanout.publish(Fix(1))
        fanout.unregister("gnss")
        fanout.publish(Fix(2))
        fanout.publish(Fix(3))

        fanout.register("gnss") { seen += it }

        assertEquals(listOf(Fix(1), Fix(3)), seen)
    }

    @Test
    fun `replay hands the last value to one listener only`() {
        val fanout = LocationFanout<Fix>()
        val a = mutableListOf<Fix>()
        val b = mutableListOf<Fix>()
        fanout.register("a") { a += it }
        fanout.register("b") { b += it }
        fanout.publish(Fix(7))

        fanout.replay("a")

        assertEquals(listOf(Fix(7), Fix(7)), a)
        assertEquals(listOf(Fix(7)), b)
    }

    @Test
    fun `failing listener does not stop the others and is reported`() {
        val errors = mutableListOf<String>()
        val fanout = LocationFanout<Fix> { key, _ -> errors += key }
        val seen = mutableListOf<Fix>()
        fanout.register("bad") { throw IllegalStateException("boom") }
        fanout.register("good") { seen += it }

        fanout.publish(Fix(1))

        assertEquals(listOf(Fix(1)), seen)
        assertEquals(listOf("bad"), errors)
        // Still registered: the next value is attempted again
        fanout.publish(Fix(2))
        assertEquals(listOf("bad", "bad"), errors)
    }

    @Test
    fun `listener may unregister itself while being called`() {
        val fanout = LocationFanout<Fix>()
        val seen = mutableListOf<Fix>()
        fanout.register("once") {
            seen += it
            fanout.unregister("once")
        }
        fanout.register("other") { }

        fanout.publish(Fix(1))
        fanout.publish(Fix(2))

        assertEquals(listOf(Fix(1)), seen)
    }
}
