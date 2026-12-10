package com.flockyou.service.nuke

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.util.Log

/**
 * Runtime monitoring for the wipe triggers whose system events are not delivered to
 * manifest-declared receivers:
 *
 * - connectivity changes (CONNECTIVITY_CHANGE has not reached manifest receivers since
 *   Android 7, so the network isolation trigger never fired)
 * - the device-side USB state (USB_STATE is only sent to registered receivers, so a
 *   connection to a computer that does not charge-notify was missed)
 * - SIM state (sent by the telephony process; see [registerSimReceiver])
 *
 * Events are relayed as explicit in-app broadcasts to the existing receivers, which hold
 * all trigger logic and check the user's settings. Nothing leaves the device.
 *
 * Started from Application.onCreate, so it is active in every app process that is alive
 * (the UI process and the long-lived :scanning service process). Duplicate relays are
 * harmless: the receivers act on state transitions and wipes are scheduled as unique work.
 */
object NukeTriggerMonitor {

    private const val TAG = "NukeTriggerMonitor"
    private const val ACTION_USB_STATE = "android.hardware.usb.action.USB_STATE"

    @Volatile
    private var started = false

    fun start(context: Context) {
        if (started) return
        synchronized(this) {
            if (started) return
            started = true
        }

        val appContext = context.applicationContext
        registerSystemReceiver(appContext)
        registerSimReceiver(appContext)
        registerNetworkCallback(appContext)

        // Evaluate the current state once: the device may already be isolated
        relayNetworkCheck(appContext)
    }

    private fun registerSystemReceiver(context: Context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                when (intent.action) {
                    ACTION_USB_STATE -> {
                        // Only connections are interesting; skip the sticky "disconnected" state
                        if (intent.getBooleanExtra("connected", false)) {
                            relay(context, UsbWatchdogReceiver::class.java, UsbWatchdogReceiver.ACTION_CHECK_USB)
                        }
                    }
                    Intent.ACTION_AIRPLANE_MODE_CHANGED -> relayNetworkCheck(context)
                }
            }
        }

        val filter = IntentFilter().apply {
            addAction(ACTION_USB_STATE)
            addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // System broadcasts only - no other app may send to this receiver
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to register trigger receiver", e)
        }
    }

    /**
     * SIM state changes. SIM_STATE_CHANGED is sent by the telephony process (not the
     * system uid), so a non-exported receiver does not get it; it is a protected
     * broadcast, so only the platform can send it and exporting this receiver is safe.
     * Being sticky, the current state is delivered on registration as well; it is relayed
     * flagged as an initial delivery, which records a SIM that is present and can only
     * trigger for a SIM recorded as present before (removed while the app was dead).
     */
    private fun registerSimReceiver(context: Context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                if (intent.action != SimStateReceiver.ACTION_SIM_STATE_CHANGED) return
                try {
                    val relay = Intent(context, SimStateReceiver::class.java)
                        .setAction(SimStateReceiver.ACTION_CHECK_SIM)
                    intent.extras?.let { relay.putExtras(it) }
                    // The sticky delivery on registration reports the current state, not a
                    // change: it may record a SIM, and may only trigger for a SIM recorded
                    // as present before (SimRemovalPolicy)
                    relay.putExtra(SimStateReceiver.EXTRA_INITIAL_DELIVERY, isInitialStickyBroadcast)
                    context.sendBroadcast(relay)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to relay SIM state", e)
                }
            }
        }
        val filter = IntentFilter(SimStateReceiver.ACTION_SIM_STATE_CHANGED)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to register SIM receiver", e)
        }
    }

    private fun registerNetworkCallback(context: Context) {
        try {
            val connectivityManager =
                context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return

            connectivityManager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = relayNetworkCheck(context)

                override fun onLost(network: Network) = relayNetworkCheck(context)

                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    // Fires on every signal change; only validation changes matter, and the
                    // receiver ignores anything that is not a state transition
                    val validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    if (validated != lastValidated) {
                        lastValidated = validated
                        relayNetworkCheck(context)
                    }
                }
            })
        } catch (e: Exception) {
            Log.e(TAG, "Failed to register network callback", e)
        }
    }

    @Volatile
    private var lastValidated: Boolean? = null

    private fun relayNetworkCheck(context: Context) {
        relay(
            context,
            NetworkIsolationReceiver::class.java,
            NetworkIsolationReceiver.ACTION_CHECK_NETWORK_ISOLATION
        )
    }

    private fun relay(context: Context, target: Class<out BroadcastReceiver>, action: String) {
        try {
            // Explicit component: stays inside this app
            context.sendBroadcast(Intent(context, target).setAction(action))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to relay $action", e)
        }
    }
}
