package com.flockyou.worker

/**
 * How the dead man's switch measures "time since the last authentication".
 *
 * Two clocks are available and neither is enough alone:
 *  - `SystemClock.elapsedRealtime` cannot be set by anyone and counts sleep, but restarts at
 *    zero on every boot, so it knows nothing about the time the device was switched off.
 *  - The wall clock survives a reboot, but the user, a time sync or anyone holding the unlocked
 *    device can set it.
 *
 * The rule:
 *  1. Monotonic time is always counted (exact within a boot; after a reboot the uptime of the
 *     new boot is added, a lower bound). When it alone reaches the deadline the wipe runs at
 *     once. The wall clock can never reduce it, so setting the clock BACK cannot postpone the
 *     wipe beyond the time the device has verifiably been running.
 *  2. While the device has not rebooted since the last authentication, the monotonic count is
 *     complete and the wall clock is ignored. Setting the clock FORWARD (or a bad time sync)
 *     therefore has no effect at all.
 *  3. After a reboot (or when the boot counter cannot be read) the wall clock is the only
 *     evidence of the powered-off time, so it is consulted, but one reading is not trusted:
 *     when the wall clock says the deadline has passed and the monotonic count does not, the
 *     wipe waits until a later check in the same boot, at least [WALL_CONFIRMATION_MS] of
 *     monotonic time after the first, still finds it past. A wrong clock that is corrected in
 *     between (boot with a bad RTC, then a network time sync) clears the pending state.
 *
 * What this does not cover: a clock that is set forward, followed by a reboot, and left wrong
 * for the whole confirmation window is believed, and powered-off time is lost when the clock
 * is set back across a reboot (only uptime counts then). Neither can be told apart from a
 * genuine reading with the clocks Android offers.
 */
internal object DeadManSwitchClock {

    /** Monotonic time a wall-clock-only deadline has to stay exceeded before the wipe. */
    const val WALL_CONFIRMATION_MS = 10 * 60_000L

    /** No value recorded. */
    const val NONE = -1L

    /**
     * @property accumulatedMs monotonic time counted since the last authentication
     * @property lastCheckElapsed elapsedRealtime of the previous check or authentication, [NONE] if never
     * @property lastCheckBoot boot count at that moment
     * @property rebootedSinceAuth a reboot happened since the last authentication
     * @property wallOverdueSinceElapsed elapsedRealtime when the wall clock was first seen
     *   past the deadline in boot [wallOverdueBoot], [NONE] when no confirmation is pending
     */
    data class State(
        val accumulatedMs: Long = 0L,
        val lastCheckElapsed: Long = NONE,
        val lastCheckBoot: Int = -2,
        val rebootedSinceAuth: Boolean = true,
        val wallOverdueSinceElapsed: Long = NONE,
        val wallOverdueBoot: Int = -2
    )

    enum class Decision {
        /** Deadline not reached. */
        NOT_DUE,
        /** Only the wall clock says the deadline has passed: check again later. */
        AWAIT_CONFIRMATION,
        /** Deadline reached: wipe. */
        WIPE
    }

    /**
     * @property state what to persist for the next check
     * @property elapsedMs best estimate of the time since the last authentication (for the warning)
     */
    data class Evaluation(val state: State, val elapsedMs: Long, val decision: Decision)

    /**
     * @param lastAuthWall wall-clock time of the last authentication
     * @param nowWall current wall-clock time
     * @param nowElapsed current `SystemClock.elapsedRealtime`
     * @param bootCount current boot count, negative when unavailable
     * @param maxAgeMs the configured deadline
     */
    fun evaluate(
        state: State,
        lastAuthWall: Long,
        nowWall: Long,
        nowElapsed: Long,
        bootCount: Int,
        maxAgeMs: Long
    ): Evaluation {
        val hasPrevious = state.lastCheckElapsed >= 0
        val sameBoot = hasPrevious && state.lastCheckBoot == bootCount && nowElapsed >= state.lastCheckElapsed
        val accumulated = state.accumulatedMs + when {
            !hasPrevious -> 0L
            sameBoot -> nowElapsed - state.lastCheckElapsed
            // Rebooted: only the uptime of this boot is known
            else -> nowElapsed
        }
        // Without a readable boot counter a reboot cannot be ruled out
        val rebooted = state.rebootedSinceAuth || !hasPrevious || !sameBoot || bootCount < 0
        val counted = state.copy(
            accumulatedMs = accumulated,
            lastCheckElapsed = nowElapsed,
            lastCheckBoot = bootCount,
            rebootedSinceAuth = rebooted
        )
        val notPending = counted.copy(wallOverdueSinceElapsed = NONE, wallOverdueBoot = -2)

        // Rule 1: verified running time alone reaches the deadline
        if (accumulated >= maxAgeMs) {
            return Evaluation(notPending, accumulated, Decision.WIPE)
        }
        // Rule 2: no reboot, the monotonic count is the whole truth
        if (!rebooted) {
            return Evaluation(notPending, accumulated, Decision.NOT_DUE)
        }

        // Rule 3: the wall clock fills in the powered-off time, subject to confirmation
        val wallMs = (nowWall - lastAuthWall).coerceAtLeast(0L)
        val elapsed = maxOf(accumulated, wallMs)
        if (wallMs < maxAgeMs) {
            return Evaluation(notPending, elapsed, Decision.NOT_DUE)
        }
        val pending = state.wallOverdueSinceElapsed >= 0 &&
            state.wallOverdueBoot == bootCount &&
            nowElapsed >= state.wallOverdueSinceElapsed
        return when {
            pending && nowElapsed - state.wallOverdueSinceElapsed >= WALL_CONFIRMATION_MS ->
                // The pending mark is kept so that a retried wipe is not asked to confirm again
                Evaluation(
                    counted.copy(
                        wallOverdueSinceElapsed = state.wallOverdueSinceElapsed,
                        wallOverdueBoot = state.wallOverdueBoot
                    ),
                    elapsed,
                    Decision.WIPE
                )
            pending -> Evaluation(
                counted.copy(
                    wallOverdueSinceElapsed = state.wallOverdueSinceElapsed,
                    wallOverdueBoot = state.wallOverdueBoot
                ),
                elapsed,
                Decision.AWAIT_CONFIRMATION
            )
            else -> Evaluation(
                counted.copy(wallOverdueSinceElapsed = nowElapsed, wallOverdueBoot = bootCount),
                elapsed,
                Decision.AWAIT_CONFIRMATION
            )
        }
    }
}
