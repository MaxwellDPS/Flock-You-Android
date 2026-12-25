package com.flockyou.service.telephony

import com.flockyou.data.model.ThreatLevel
import java.util.concurrent.ConcurrentHashMap

/**
 * Pure helpers shared by the OEM telephony features: 2G lockout bitmask maths and a
 * keyed rate limiter. No Android dependencies, so both are unit tested directly.
 */

/**
 * Bitmask arithmetic for the temporary 2G lockout.
 *
 * Bit values mirror `TelephonyManager.NETWORK_TYPE_BITMASK_*` (public API, confirmed
 * against the android-34 stubs): bit `(NETWORK_TYPE_x - 1)`.
 */
object TwoGLockoutPolicy {
    const val BIT_GPRS = 1L shl 0
    const val BIT_EDGE = 1L shl 1
    const val BIT_CDMA = 1L shl 3
    const val BIT_1XRTT = 1L shl 6
    const val BIT_GSM = 1L shl 15

    /** Every 2G radio technology, GSM family and cdmaOne/1x. */
    const val MASK_2G = BIT_GPRS or BIT_EDGE or BIT_CDMA or BIT_1XRTT or BIT_GSM

    /** IWLAN (Wi-Fi calling) is not a cellular RAT and must not count as "something left". */
    const val BIT_IWLAN = 1L shl 17

    sealed class Plan {
        /** Apply [newMask] for the ENABLE_2G reason and remember [previousMask] for the revert. */
        data class Apply(val previousMask: Long, val newMask: Long) : Plan()
        /** Nothing to do; [reason] says why (shown in logs / timeline). */
        data class Skip(val reason: String) : Plan()
    }

    /**
     * Decide whether 2G can be removed safely.
     *
     * @param enable2gMask current allowed-types mask for the ENABLE_2G reason
     * @param otherReasonMasks current masks for every other reason (user, power, carrier, ...).
     *        The modem uses the intersection of all reasons, so these bound what is left.
     * @param supportedMask what the modem supports (`getSupportedRadioAccessFamily`), or 0 if unknown
     */
    fun plan(enable2gMask: Long, otherReasonMasks: List<Long>, supportedMask: Long): Plan {
        if (enable2gMask and MASK_2G == 0L) {
            return Plan.Skip("2G is already disabled")
        }
        val newMask = enable2gMask and MASK_2G.inv()

        var effective = newMask
        for (mask in otherReasonMasks) effective = effective and mask
        if (supportedMask != 0L) effective = effective and supportedMask
        val cellularLeft = effective and BIT_IWLAN.inv()

        if (cellularLeft == 0L) {
            // Never strand the phone: a 2G-only SIM/area or a user who selected "2G only"
            // would lose emergency calling.
            return Plan.Skip("removing 2G would leave no allowed network type")
        }
        return Plan.Apply(previousMask = enable2gMask, newMask = newMask)
    }

    sealed class Revert {
        /** Write [mask] back for the ENABLE_2G reason. */
        data class Restore(val mask: Long) : Revert()
        /** Leave the setting alone. */
        data class Leave(val reason: String) : Revert()
    }

    /**
     * Decide what to write when the lockout ends.
     *
     * If the mask now differs from what the lockout applied, someone (the user in Settings,
     * the carrier, another app) changed the 2G setting in the meantime. Their choice wins.
     */
    fun revert(currentMask: Long, appliedMask: Long, previousMask: Long): Revert {
        return when {
            currentMask == previousMask -> Revert.Leave("already restored")
            currentMask != appliedMask -> Revert.Leave("2G setting was changed during the lockout; leaving it as is")
            else -> Revert.Restore(previousMask)
        }
    }

    /** Clamp the user-configured lockout length. */
    fun clampMinutes(minutes: Int): Int = minutes.coerceIn(MIN_MINUTES, MAX_MINUTES)

    const val MIN_MINUTES = 5
    const val MAX_MINUTES = 24 * 60
    const val DEFAULT_MINUTES = 30
}

/**
 * Keyed cooldown: [tryAcquire] returns true at most once per [intervalMs] for a given key.
 *
 * Thread-safe. The clock is injectable for tests.
 */
class KeyedRateLimiter(
    private val intervalMs: Long,
    private val maxKeys: Int = 256,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val last = ConcurrentHashMap<String, Long>()

    fun tryAcquire(key: String): Boolean {
        val now = clock()
        var acquired = false
        last.compute(key) { _, previous ->
            // A clock that jumped backwards must not block the key forever.
            if (previous == null || now - previous >= intervalMs || now < previous) {
                acquired = true
                now
            } else {
                previous
            }
        }
        if (acquired && last.size > maxKeys) prune(now)
        return acquired
    }

    /** Milliseconds until [key] may fire again; 0 when it may fire now. */
    fun remainingMs(key: String): Long {
        val previous = last[key] ?: return 0L
        val elapsed = clock() - previous
        return if (elapsed < 0 || elapsed >= intervalMs) 0L else intervalMs - elapsed
    }

    fun reset() = last.clear()

    private fun prune(now: Long) {
        last.entries.removeIf { now - it.value >= intervalMs }
        if (last.size > maxKeys) {
            // Still over: drop the oldest half.
            last.entries.sortedBy { it.value }.take(last.size / 2).forEach { last.remove(it.key) }
        }
    }
}

/**
 * Sliding-window counter: how many times a key occurred in the last [windowMs].
 * Used to tell a one-off event from a repeated one.
 */
class RecentEventCounter(
    private val windowMs: Long,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val events = ConcurrentHashMap<String, ArrayDeque<Long>>()

    /** Record one occurrence and return the count inside the window, including this one. */
    fun record(key: String): Int {
        val now = clock()
        val deque = events.computeIfAbsent(key) { ArrayDeque() }
        synchronized(deque) {
            // An entry from later than now was made before the clock was set back: its age is not known
            deque.removeAll { now - it !in 0..windowMs }
            deque.addLast(now)
            return deque.size
        }
    }

    fun reset() = events.clear()
}

/**
 * Cooldown keys of the privileged telephony reports ([KeyedRateLimiter]).
 *
 * The severity is part of every key. A LOW assessment (explained, or replaced by a real cipher)
 * is only a timeline entry, so when it shared a key with a HIGH one of the same event it used up
 * the window and the HIGH finding that followed was never stored.
 */
internal object OemReportKeys {
    fun cipher(update: ModemSecurityEvents.AlgorithmUpdate, cellId: Long?, severity: ThreatLevel): String =
        "${update.encryption}|${update.connectionEvent}|$cellId|$severity"

    /** Includes the repeat count bucket, so that a growing count is told again. */
    fun disclosure(identifier: String, nasMessage: String, repeats: Int, severity: ThreatLevel): String =
        "$identifier|$nasMessage|${minOf(repeats, 3)}|$severity"

    /** [severity] null: a timeline note only. */
    fun barring(cellId: Long?, severity: ThreatLevel?): String = "barring|$cellId|$severity"
}
