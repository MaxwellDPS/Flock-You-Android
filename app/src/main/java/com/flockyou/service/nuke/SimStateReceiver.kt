package com.flockyou.service.nuke

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager
import com.flockyou.data.NukeSettingsRepository
import com.flockyou.security.NukeManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Exported manifest entry point for the platform SIM_STATE_CHANGED broadcast.
 * Triggers a nuke when the SIM is removed, a common forensic procedure.
 *
 * Exported because the broadcast comes from the telephony process, not the system uid.
 * SIM_STATE_CHANGED is a protected broadcast, so only the platform can send it; any other
 * action is ignored, and nothing is read from the intent except the slot index (the state
 * comes from TelephonyManager, "initial delivery" only from isInitialStickyBroadcast).
 *
 * Whether the platform still delivers SIM_STATE_CHANGED to a manifest receiver of an app
 * that is not running (implicit-broadcast restrictions since Android 8) could not be
 * verified. Nothing depends on it: [NukeTriggerMonitor] registers at runtime in every app
 * process and gets the sticky current state at each start, which catches a removal made
 * while the app was not running.
 *
 * The in-app relay goes to the non-exported [SimStateRelayReceiver]; both feed
 * [SimRemovalHandler].
 */
@AndroidEntryPoint
class SimStateReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_SIM_STATE_CHANGED = "android.intent.action.SIM_STATE_CHANGED"

        /** See [SimRemovalHandler.recordBaseline]. */
        suspend fun recordBaseline(context: Context) = SimRemovalHandler.recordBaseline(context)
    }

    @Inject
    lateinit var nukeSettingsRepository: NukeSettingsRepository

    @Inject
    lateinit var nukeManager: NukeManager

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_SIM_STATE_CHANGED) return

        // Read before goAsync(), which detaches the pending result
        val initialDelivery = isInitialStickyBroadcast
        val slot = SimRemovalHandler.slotIndex(intent)

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                SimRemovalHandler.handle(context, nukeSettingsRepository, nukeManager, slot, initialDelivery)
            } finally {
                pendingResult.finish()
            }
        }
    }

}
