package com.flockyou.service

/**
 * One [IpcPushCoalescer] per sensor message (cellular, WiFi anomalies, RF, GNSS, satellite,
 * ultrasonic).
 *
 * A sensor message carries everything of that sensor (status, up to three lists, a snapshot),
 * and each part is collected from its own flow; every collector asked for the whole message.
 * One poll of the cell info changes five flows, so the same message went out five times
 * within 25 ms, every 3 seconds. Pixel 9 Pro XL after a drive, 2026-12-19: 109 messages of
 * 328 KB in one minute, 19 of them rejected ("Binder buffer full"), and the app process
 * parsing copies of what it already had.
 *
 * With the coalescer the first request is sent at once and the rest of the burst is covered
 * by one send at the end of [WINDOW_MS], built then, so it carries every change.
 */
internal class SensorIpcPushes(private val clock: () -> Long = System::currentTimeMillis) {
    private val byMessage = java.util.concurrent.ConcurrentHashMap<Int, IpcPushCoalescer>()

    fun of(what: Int): IpcPushCoalescer = byMessage.getOrPut(what) { IpcPushCoalescer(WINDOW_MS, clock) }

    companion object {
        /** Shorter than the fastest poll (cell info, 3 s), long enough for all of its flows. */
        const val WINDOW_MS = 1_000L
    }
}
