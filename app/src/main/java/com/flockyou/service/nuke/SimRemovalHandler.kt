package com.flockyou.service.nuke

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.telephony.TelephonyManager
import android.util.Log
import com.flockyou.data.NukeSettingsRepository
import com.flockyou.security.NukeManager
import com.flockyou.security.NukeTriggerSource
import com.flockyou.worker.NukeWorker
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Single handler for SIM state deliveries, shared by both entry points:
 *  - [SimStateReceiver]: exported manifest receiver for the protected platform broadcast
 *  - [SimStateRelayReceiver]: non-exported receiver for the in-app relay from
 *    [NukeTriggerMonitor]'s runtime registration (which also sees the initial sticky
 *    delivery at every process start)
 *
 * Both run in the main process and are serialised by one mutex, so a change delivered by
 * both entry points is evaluated twice in sequence and the second evaluation sees the
 * record written by the first ([SimRemovalPolicy] does not trigger on a repeated ABSENT).
 *
 * Nothing is taken from broadcast extras except the slot index: the state always comes
 * from TelephonyManager.
 */
object SimRemovalHandler {
    private const val TAG = "SimRemovalHandler"
    private const val PREFS_NAME = "sim_state_prefs"
    private const val KEY_SIM_WAS_PRESENT = "sim_was_present"
    private const val KEY_LAST_SIM_STATE = "last_sim_state"
    // Slot whose removal scheduled the pending wipe
    private const val KEY_PENDING_SLOT = "pending_nuke_slot"

    /** How long a reported ABSENT must persist before it counts as a removal. */
    private const val ABSENT_SETTLE_MS = 3_000L

    private val mutex = Mutex()

    // Slot 0 keeps the legacy key names
    private fun wasPresentKey(slot: Int) = if (slot == 0) KEY_SIM_WAS_PRESENT else "${KEY_SIM_WAS_PRESENT}_$slot"
    private fun lastStateKey(slot: Int) = if (slot == 0) KEY_LAST_SIM_STATE else "${KEY_LAST_SIM_STATE}_$slot"

    /** Slot index of a platform SIM broadcast (the only value read from its extras). */
    fun slotIndex(intent: Intent): Int {
        for (key in listOf("android.telephony.extra.SLOT_INDEX", "slot", "phone")) {
            val slot = intent.getIntExtra(key, -1)
            if (slot >= 0) return slot
        }
        return 0
    }

    private fun readRecord(prefs: SharedPreferences, slot: Int) = SimRemovalPolicy.SlotRecord(
        lastState = prefs.getInt(lastStateKey(slot), SimRemovalPolicy.STATE_UNSETTLED),
        wasPresent = prefs.getBoolean(wasPresentKey(slot), false)
    )

    private fun writeRecord(prefs: SharedPreferences, slot: Int, record: SimRemovalPolicy.SlotRecord) {
        prefs.edit()
            .putInt(lastStateKey(slot), record.lastState)
            .putBoolean(wasPresentKey(slot), record.wasPresent)
            .commit()
    }

    private fun telephonySimState(context: Context, slot: Int): Int = try {
        val telephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        telephonyManager.getSimState(slot)
    } catch (e: Exception) {
        Log.e(TAG, "Failed to get SIM state", e)
        SimRemovalPolicy.STATE_UNSETTLED
    }

    /**
     * Current state of [slot] from TelephonyManager. An ABSENT only counts if it is still
     * ABSENT after [ABSENT_SETTLE_MS]: boot, modem restarts and SIM refreshes pass through
     * short ABSENT / NOT_READY phases.
     */
    private suspend fun settledSimState(context: Context, slot: Int): Int {
        val first = telephonySimState(context, slot)
        if (first != TelephonyManager.SIM_STATE_ABSENT) return first
        delay(ABSENT_SETTLE_MS)
        return telephonySimState(context, slot)
    }

    suspend fun handle(
        context: Context,
        nukeSettingsRepository: NukeSettingsRepository,
        nukeManager: NukeManager,
        slot: Int,
        initialDelivery: Boolean
    ) = mutex.withLock {
        val settings = nukeSettingsRepository.settings.first()
        val armed = settings.nukeEnabled && settings.simRemovalTriggerEnabled

        // Recorded even while the trigger is off, so the baseline is current when armed
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val simState = settledSimState(context, slot)

        val decision = SimRemovalPolicy.decide(
            previous = readRecord(prefs, slot),
            newState = simState,
            initialDelivery = initialDelivery,
            armed = armed,
            onlyIfPreviouslyPresent = settings.simRemovalTriggerOnPreviouslyPresent
        )
        writeRecord(prefs, slot, decision.record)

        Log.d(TAG, "SIM slot $slot state: $simState (initial: $initialDelivery, trigger: ${decision.trigger})")

        if (decision.simPresent) {
            // Cancel a pending SIM nuke only if it was this slot's SIM that went missing
            val pendingSlot = prefs.getInt(KEY_PENDING_SLOT, -1)
            if (pendingSlot == -1 || pendingSlot == slot) {
                prefs.edit().remove(KEY_PENDING_SLOT).commit()
                NukeWorker.cancelNuke(context, NukeWorker.WORK_NAME_SIM)
            }
        }

        if (decision.trigger) {
            Log.d(TAG, "SIM card removed")
            prefs.edit().putInt(KEY_PENDING_SLOT, slot).commit()
            val delaySeconds = settings.simRemovalDelaySeconds
            if (delaySeconds > 0) {
                NukeWorker.scheduleSimNuke(context, delaySeconds)
            } else {
                // Persist the request first: the receiver's process may not live long enough
                NukeWorker.scheduleSimNuke(context, 0)
                nukeManager.executeNuke(NukeTriggerSource.SIM_REMOVAL)
            }
        }
    }

    /**
     * Record the current state of every slot as the baseline, without triggering.
     * Called when the SIM-removal trigger is armed, so arming can never cause a wipe.
     */
    suspend fun recordBaseline(context: Context) = mutex.withLock {
        try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val telephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            @Suppress("DEPRECATION")
            val slots = telephonyManager.phoneCount.coerceAtLeast(1)
            for (slot in 0 until slots) {
                val decision = SimRemovalPolicy.decide(
                    previous = readRecord(prefs, slot),
                    newState = telephonySimState(context, slot),
                    initialDelivery = true,
                    armed = false,
                    onlyIfPreviouslyPresent = true
                )
                writeRecord(prefs, slot, decision.record)
            }
            // A wipe pending from an earlier arming no longer has a baseline
            prefs.edit().remove(KEY_PENDING_SLOT).commit()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to record SIM baseline", e)
        }
    }
}
