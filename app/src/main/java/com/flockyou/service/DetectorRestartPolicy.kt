package com.flockyou.service

/**
 * Restart budget and stall rules for the detector watchdog in [ScanningService].
 * Pure functions over [DetectorHealthStatus] so they can be unit tested.
 */
internal object DetectorRestartPolicy {

    /** Watchdog restarts allowed per detector before it is left alone. */
    const val MAX_RESTART_ATTEMPTS = 5

    /**
     * After this long without a restart or an error, a detector that is producing results
     * again gets its restart budget back. Without this the budget only refilled when scanning
     * restarted, so after five stall episodes in one long session a detector could never be
     * restarted again.
     */
    const val HEALTHY_PERIOD_RESETS_BUDGET_MS = 10 * 60 * 1000L

    /** A BLE scan cycle that has not started for this long (at least) means the loop is stuck. */
    const val MIN_BLE_HEARTBEAT_STALE_MS = 120_000L

    fun canRestart(status: DetectorHealthStatus): Boolean = status.restartCount < MAX_RESTART_ATTEMPTS

    /** Backoff before restarting after an error: 2 s, 4 s, 8 s, 16 s, then capped at 30 s. */
    fun errorBackoffMs(consecutiveFailures: Int): Long =
        (1000L * (1 shl consecutiveFailures.coerceIn(0, 4))).coerceAtMost(30_000L)

    fun onRestartAttempt(status: DetectorHealthStatus, now: Long): DetectorHealthStatus =
        status.copy(restartCount = status.restartCount + 1, lastRestartTime = now)

    /**
     * A successful scan. Clears the failure streak and, once the detector has been healthy for
     * [HEALTHY_PERIOD_RESETS_BUDGET_MS] since its last restart and last error, refills the
     * restart budget (and re-arms the one-time "budget exhausted" report).
     */
    fun onSuccess(status: DetectorHealthStatus, now: Long): DetectorHealthStatus {
        var next = status.copy(lastSuccessfulScan = now, consecutiveFailures = 0, isHealthy = true)
        if (status.restartCount > 0 || status.restartBudgetExhaustedReported) {
            val calmSince = maxOf(status.lastRestartTime ?: 0L, status.lastErrorTime ?: 0L)
            if (now - calmSince >= HEALTHY_PERIOD_RESETS_BUDGET_MS) {
                next = next.copy(restartCount = 0, lastRestartTime = null, restartBudgetExhaustedReported = false)
            }
        }
        return next
    }

    /** True exactly once per exhaustion: the caller logs it and stores the marked status. */
    fun shouldReportExhaustion(status: DetectorHealthStatus): Boolean =
        !canRestart(status) && !status.restartBudgetExhaustedReported

    /**
     * Whether the BLE scan loop has stopped starting scans. BLE is judged on its own scan
     * heartbeat (a scan start every cycle), not on results: a quiet area legitimately returns
     * nothing for minutes, and treating that as a stall burnt the restart budget.
     *
     * @param lastScanStartMs wall time of the last successful BLE scan start, 0 if none yet
     * @param cycleMs the longest expected scan cycle (scan duration + cooldown, all multipliers)
     */
    fun isBleHeartbeatStale(lastScanStartMs: Long, now: Long, cycleMs: Long): Boolean {
        if (lastScanStartMs <= 0L) return false
        val threshold = maxOf(MIN_BLE_HEARTBEAT_STALE_MS, cycleMs * 3)
        return now - lastScanStartMs > threshold
    }
}
