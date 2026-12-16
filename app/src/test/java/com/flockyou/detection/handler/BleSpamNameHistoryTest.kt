package com.flockyou.detection.handler

import android.content.Context
import android.util.Log
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * The per-address name history is written from concurrent scan callbacks and pruned by the
 * spam check. Reading "the newest name" used to be size-then-get on a list another thread
 * could empty in between, which threw ArrayIndexOutOfBoundsException and crashed the
 * scanning process on a test drive. Addresses are made up.
 */
class BleSpamNameHistoryTest {

    private lateinit var handler: BleDetectionHandler
    private val mac = "AA:BB:CC:00:00:01"

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        handler = BleDetectionHandler(mockk<Context>(relaxed = true))
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun advert(name: String?, address: String = mac) = BleDetectionContext(
        macAddress = address,
        deviceName = name,
        rssi = -60,
        serviceUuids = emptyList(),
        manufacturerData = emptyMap(),
        advertisingRate = 1f
    )

    @Test
    fun `a repeated name is recorded once and a new name is appended`() {
        handler.trackForBleSpam(advert("One"))
        handler.trackForBleSpam(advert("One"))
        handler.trackForBleSpam(advert("Two"))
        handler.trackForBleSpam(advert("One"))

        assertEquals(listOf("One", "Two", "One"), handler.deviceNameHistory[mac]?.map { it.deviceName })
    }

    @Test
    fun `an advert without a name leaves no history`() {
        handler.trackForBleSpam(advert(null))

        assertNull(handler.deviceNameHistory[mac])
    }

    @Test
    fun `tracking survives the history being emptied by another thread`() {
        val failure = AtomicReference<Throwable?>(null)
        val stop = AtomicBoolean(false)
        val pool = Executors.newFixedThreadPool(5)
        val done = CountDownLatch(4)

        // Stands in for the prune of the spam check, which runs on other scan callbacks
        pool.execute {
            while (!stop.get()) handler.deviceNameHistory.values.forEach { it.clear() }
        }
        repeat(4) { worker ->
            pool.execute {
                try {
                    repeat(20_000) { i -> handler.trackForBleSpam(advert("Name ${(i + worker) % 3}")) }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    done.countDown()
                }
            }
        }

        done.await(60, TimeUnit.SECONDS)
        stop.set(true)
        pool.shutdownNow()
        assertNull("trackForBleSpam threw: ${failure.get()}", failure.get())
    }

    @Test
    fun `the spam check survives names arriving while it prunes`() {
        val failure = AtomicReference<Throwable?>(null)
        val pool = Executors.newFixedThreadPool(4)
        val done = CountDownLatch(4)

        repeat(4) { worker ->
            pool.execute {
                try {
                    repeat(3_000) { i ->
                        val context = advert("Name ${i % 3}", address = "AA:BB:CC:00:00:0${(i + worker) % 4}")
                        handler.trackForBleSpam(context)
                        handler.checkBleSpamAttackLocked(context)
                        if (i % 50 == 0) handler.deviceNameHistory.values.forEach { it.clear() }
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    done.countDown()
                }
            }
        }

        done.await(60, TimeUnit.SECONDS)
        pool.shutdownNow()
        assertNull("spam check threw: ${failure.get()}", failure.get())
    }
}
