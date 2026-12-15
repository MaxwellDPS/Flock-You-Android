package com.flockyou.service

/**
 * Budget of service restart attempts: at most [MAX_ATTEMPTS] per [WINDOW_MS], counted from the
 * first attempt of the window.
 *
 * The window used to be measured from the *last* attempt. The heartbeat alarm retries every
 * minute, so each refused attempt pushed the refill further away and a service that failed to
 * start ten times was never restarted again until the user reopened the app. Measuring from
 * the first attempt guarantees the budget refills, so the watchdog never gives up for good.
 */
internal object RestartAttemptBudget {
    const val MAX_ATTEMPTS = 10
    const val WINDOW_MS = 30 * 60 * 1000L

    data class State(val attempts: Int, val windowStartMs: Long)

    /** State after one more attempt at [nowMs]. */
    fun next(previous: State, nowMs: Long): State {
        val expired = previous.attempts <= 0 ||
            nowMs - previous.windowStartMs > WINDOW_MS ||
            nowMs < previous.windowStartMs // wall clock went backwards
        return if (expired) State(1, nowMs) else State(previous.attempts + 1, previous.windowStartMs)
    }

    fun isExhausted(state: State): Boolean = state.attempts > MAX_ATTEMPTS
}
