package com.flockyou.service.nuke

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager
import android.util.Log
import com.flockyou.data.NukeSettingsRepository
import com.flockyou.security.NukeManager
import com.flockyou.security.NukeTriggerSource
import com.flockyou.worker.NukeWorker
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Broadcast receiver that monitors SIM card state changes.
 * Triggers a nuke when SIM is removed, which is a common forensic procedure.
 *
 * Forensic labs often remove the SIM card to:
 * - Prevent remote wipe commands
 * - Isolate the device from cellular networks
 * - Access the device without network interference
 */
@AndroidEntryPoint
class SimStateReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "SimStateReceiver"

        const val ACTION_SIM_STATE_CHANGED = "android.intent.action.SIM_STATE_CHANGED"
        const val ACTION_SIM_CARD_STATE_CHANGED = "android.telephony.action.SIM_CARD_STATE_CHANGED"

        /**
         * Explicit in-app relay of a SIM state change received at runtime by
         * [NukeTriggerMonitor] (the protected system action cannot be re-sent by the app).
         * Carries the original extras.
         */
        const val ACTION_CHECK_SIM = "com.flockyou.nuke.CHECK_SIM"

        /** Extra-reported state mapped from the legacy "ss" string, or -1. */
        internal fun stateFromLegacyExtra(value: String?): Int = when (value) {
            "ABSENT" -> TelephonyManager.SIM_STATE_ABSENT
            "READY", "LOADED", "IMSI" -> TelephonyManager.SIM_STATE_READY
            "PIN_REQUIRED", "LOCKED" -> TelephonyManager.SIM_STATE_PIN_REQUIRED
            "PUK_REQUIRED" -> TelephonyManager.SIM_STATE_PUK_REQUIRED
            "NETWORK_LOCKED" -> TelephonyManager.SIM_STATE_NETWORK_LOCKED
            "NOT_READY" -> TelephonyManager.SIM_STATE_NOT_READY
            else -> -1
        }

        /**
         * Decide the SIM state to act on. The TelephonyManager state is authoritative; the
         * broadcast extras are only used when it is unavailable (-1) or indeterminate
         * (UNKNOWN / NOT_READY) and the extras report a removal, so that a genuine removal
         * is not missed while telephony is still settling.
         */
        internal fun resolveSimState(telephonyState: Int, extrasState: Int): Int {
            val indeterminate = telephonyState == -1 ||
                telephonyState == TelephonyManager.SIM_STATE_UNKNOWN ||
                telephonyState == TelephonyManager.SIM_STATE_NOT_READY
            return when {
                !indeterminate -> telephonyState
                extrasState == TelephonyManager.SIM_STATE_ABSENT -> TelephonyManager.SIM_STATE_ABSENT
                telephonyState == -1 -> extrasState
                else -> -1
            }
        }
        private const val PREFS_NAME = "sim_state_prefs"
        private const val KEY_SIM_WAS_PRESENT = "sim_was_present"
        private const val KEY_LAST_SIM_STATE = "last_sim_state"
        // Slot whose removal scheduled the pending wipe
        private const val KEY_PENDING_SLOT = "pending_nuke_slot"

        // Card-level "present" state reported by SIM_CARD_STATE_CHANGED (API 29+)
        private const val SIM_STATE_PRESENT = 11

        // State is tracked per slot: on dual-SIM devices an empty second slot reports
        // ABSENT and must not count as a removal, and a READY on one slot must not
        // cancel the wipe pending for the other. Slot 0 keeps the legacy key names.
        private fun wasPresentKey(slot: Int) = if (slot == 0) KEY_SIM_WAS_PRESENT else "${KEY_SIM_WAS_PRESENT}_$slot"
        private fun lastStateKey(slot: Int) = if (slot == 0) KEY_LAST_SIM_STATE else "${KEY_LAST_SIM_STATE}_$slot"

        private fun slotIndex(intent: Intent): Int {
            for (key in listOf("android.telephony.extra.SLOT_INDEX", "slot", "phone")) {
                val slot = intent.getIntExtra(key, -1)
                if (slot >= 0) return slot
            }
            return 0
        }
    }

    @Inject
    lateinit var nukeSettingsRepository: NukeSettingsRepository

    @Inject
    lateinit var nukeManager: NukeManager

    override fun onReceive(context: Context, intent: Intent) {
        // Support both legacy and new SIM state change actions
        val isSimStateChange = intent.action == ACTION_SIM_STATE_CHANGED ||
            intent.action == ACTION_CHECK_SIM ||
            (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q &&
             intent.action == ACTION_SIM_CARD_STATE_CHANGED)

        if (!isSimStateChange) {
            return
        }

        Log.d(TAG, "SIM state changed: ${intent.action}")

        // Use goAsync() for proper async handling in BroadcastReceiver
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                handleSimStateChange(context, intent)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private suspend fun handleSimStateChange(context: Context, intent: Intent) {
        val settings = nukeSettingsRepository.settings.first()

        // Check if SIM removal trigger is enabled
        if (!settings.nukeEnabled || !settings.simRemovalTriggerEnabled) {
            Log.d(TAG, "SIM removal trigger is disabled")
            return
        }

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        // Get current SIM state
        val slot = slotIndex(intent)
        val simState = getSimState(context, intent, slot)
        val previousSimState = prefs.getInt(lastStateKey(slot), -1)
        val simWasPresent = prefs.getBoolean(wasPresentKey(slot), false)

        Log.d(TAG, "SIM slot $slot state: $simState (previous: $previousSimState, wasPresent: $simWasPresent)")

        // Update state tracking
        when (simState) {
            TelephonyManager.SIM_STATE_READY,
            SIM_STATE_PRESENT -> {
                // SIM is present - record this
                prefs.edit()
                    .putBoolean(wasPresentKey(slot), true)
                    .putInt(lastStateKey(slot), simState)
                    .apply()

                // Cancel a pending SIM nuke only if it was this slot's SIM that went missing
                val pendingSlot = prefs.getInt(KEY_PENDING_SLOT, -1)
                if (pendingSlot == -1 || pendingSlot == slot) {
                    prefs.edit().remove(KEY_PENDING_SLOT).apply()
                    NukeWorker.cancelNuke(context, NukeWorker.WORK_NAME_SIM)
                    Log.d(TAG, "SIM is back, cancelled any pending nuke")
                }
            }

            TelephonyManager.SIM_STATE_ABSENT -> {
                prefs.edit()
                    .putInt(lastStateKey(slot), simState)
                    .apply()

                // Repeated ABSENT broadcasts for the same slot are not a new removal
                if (previousSimState == TelephonyManager.SIM_STATE_ABSENT) {
                    return
                }

                // A slot that never held a SIM is not a removal. For secondary slots this
                // always applies (an empty second slot is normal); for the primary slot
                // it follows the user's setting.
                if (!simWasPresent && (slot != 0 || settings.simRemovalTriggerOnPreviouslyPresent)) {
                    Log.d(TAG, "SIM absent but was never present in this slot - skipping trigger")
                    return
                }

                Log.d(TAG, "SIM card removed")
                prefs.edit().putInt(KEY_PENDING_SLOT, slot).apply()
                triggerNuke(context, settings)
            }

            -1 -> {
                // Unknown state - nothing to record
            }

            else -> {
                // Other states (PIN locked, PUK locked, etc.) - just track
                prefs.edit()
                    .putInt(lastStateKey(slot), simState)
                    .apply()
            }
        }
    }

    private fun getSimState(context: Context, intent: Intent, slot: Int): Int {
        // What the broadcast claims
        var extrasState = -1
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            extrasState = intent.getIntExtra("android.telephony.extra.SIM_STATE", -1)
        }
        if (extrasState == -1) {
            extrasState = stateFromLegacyExtra(intent.getStringExtra("ss"))
        }

        // What telephony reports for the slot right now
        val telephonyState = try {
            val telephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            telephonyManager.getSimState(slot)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get SIM state", e)
            -1
        }

        return resolveSimState(telephonyState, extrasState)
    }

    private suspend fun triggerNuke(context: Context, settings: com.flockyou.data.NukeSettings) {
        val delaySeconds = settings.simRemovalDelaySeconds

        if (delaySeconds > 0) {
            Log.d(TAG, "Scheduling nuke in ${delaySeconds}s due to SIM removal")
            NukeWorker.scheduleSimNuke(context, delaySeconds)
        } else {
            Log.d(TAG, "Executing immediate nuke due to SIM removal")
            // Persist the request first: the receiver's process may not live long enough
            NukeWorker.scheduleSimNuke(context, 0)
            nukeManager.executeNuke(NukeTriggerSource.SIM_REMOVAL)
        }
    }

    /**
     * Initialize SIM state tracking - call this on app startup.
     */
    fun initializeSimState(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        try {
            val telephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            val currentState = telephonyManager.simState

            // If SIM is ready now, record that it was present
            if (currentState == TelephonyManager.SIM_STATE_READY) {
                prefs.edit()
                    .putBoolean(KEY_SIM_WAS_PRESENT, true)
                    .putInt(KEY_LAST_SIM_STATE, currentState)
                    .apply()
                Log.d(TAG, "Initialized: SIM is present")
            } else {
                prefs.edit()
                    .putInt(KEY_LAST_SIM_STATE, currentState)
                    .apply()
                Log.d(TAG, "Initialized: SIM state = $currentState")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize SIM state", e)
        }
    }
}
