package com.flockyou.service.nuke

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

        /** Set on relays of an initial sticky delivery (state at registration, not a change). */
        const val EXTRA_INITIAL_DELIVERY = "com.flockyou.nuke.extra.INITIAL_DELIVERY"

        /** How long a reported ABSENT must persist before it counts as a removal. */
        private const val ABSENT_SETTLE_MS = 3_000L

        /** Serialises deliveries so duplicates (manifest + relays) see each other's record. */
        private val handleMutex = Mutex()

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

        internal fun telephonySimState(context: Context, slot: Int): Int = try {
            val telephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            telephonyManager.getSimState(slot)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get SIM state", e)
            -1
        }

        /**
         * Record the current state of every slot as the baseline, without triggering.
         * Called when the SIM-removal trigger is armed, so arming can never cause a wipe
         * and later decisions compare against the state at arming time.
         */
        suspend fun recordBaseline(context: Context) = handleMutex.withLock {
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

        // Must be read before goAsync(), which detaches the pending result
        val initialDelivery = isInitialStickyBroadcast ||
            intent.getBooleanExtra(EXTRA_INITIAL_DELIVERY, false)

        // Use goAsync() for proper async handling in BroadcastReceiver
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                handleSimStateChange(context, intent, initialDelivery)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private suspend fun handleSimStateChange(
        context: Context,
        intent: Intent,
        initialDelivery: Boolean
    ) = handleMutex.withLock {
        val settings = nukeSettingsRepository.settings.first()
        val armed = settings.nukeEnabled && settings.simRemovalTriggerEnabled

        // State is recorded even while the trigger is off, so the baseline is current when
        // it is armed; only the trigger decision depends on the settings.
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val slot = slotIndex(intent)
        val simState = settledSimState(context, intent, slot)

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
            triggerNuke(context, settings)
        }
    }

    /**
     * Current state of [slot]. A reported removal only counts once TelephonyManager still
     * says ABSENT after [ABSENT_SETTLE_MS]; boot, modem restarts and SIM refreshes pass
     * through short ABSENT/NOT_READY phases.
     */
    private suspend fun settledSimState(context: Context, intent: Intent, slot: Int): Int {
        val candidate = getSimState(context, intent, slot)
        if (candidate != TelephonyManager.SIM_STATE_ABSENT) return candidate
        delay(ABSENT_SETTLE_MS)
        val confirmed = telephonySimState(context, slot)
        return if (confirmed == -1) SimRemovalPolicy.STATE_UNSETTLED else confirmed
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
        return resolveSimState(telephonySimState(context, slot), extrasState)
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
