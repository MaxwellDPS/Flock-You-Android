package com.flockyou.service.nuke

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.flockyou.data.NukeSettingsRepository
import com.flockyou.security.NukeManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Non-exported receiver for the in-app relay of SIM state changes seen by
 * [NukeTriggerMonitor]'s runtime registration (which runs in every app process). Relaying
 * brings every delivery into the main process, where [SimRemovalHandler] serialises them.
 * Other apps cannot reach this component.
 */
@AndroidEntryPoint
class SimStateRelayReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_CHECK_SIM = "com.flockyou.nuke.CHECK_SIM"
        const val EXTRA_SLOT = "com.flockyou.nuke.extra.SLOT"
        /** The relayed delivery was the initial sticky broadcast (state at registration). */
        const val EXTRA_INITIAL_DELIVERY = "com.flockyou.nuke.extra.INITIAL_DELIVERY"

        /** Relay a runtime SIM_STATE_CHANGED delivery to this receiver. */
        fun relay(context: Context, slot: Int, initialDelivery: Boolean) {
            context.sendBroadcast(
                Intent(context, SimStateRelayReceiver::class.java)
                    .setPackage(context.packageName)
                    .setAction(ACTION_CHECK_SIM)
                    .putExtra(EXTRA_SLOT, slot)
                    .putExtra(EXTRA_INITIAL_DELIVERY, initialDelivery)
            )
        }
    }

    @Inject
    lateinit var nukeSettingsRepository: NukeSettingsRepository

    @Inject
    lateinit var nukeManager: NukeManager

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_CHECK_SIM) return
        val slot = intent.getIntExtra(EXTRA_SLOT, 0).coerceAtLeast(0)
        val initialDelivery = intent.getBooleanExtra(EXTRA_INITIAL_DELIVERY, false)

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
