package com.flockyou.monitoring

import android.annotation.SuppressLint
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.flockyou.monitoring.SatelliteMonitor.Companion.FEATURE_TELEPHONY_SATELLITE
import com.flockyou.monitoring.SatelliteMonitor.Companion.TAG
import com.flockyou.monitoring.SatelliteMonitor.SatelliteModemState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.Executor

// SatelliteManager probing of SatelliteMonitor (reflective; compileSdk has no satellite classes).

/** Waits before each repeat of a failed SatelliteManager registration; given up after the last. */
private val REGISTRATION_RETRY_DELAYS_MS = longArrayOf(5_000L, 15_000L, 30_000L, 60_000L, 120_000L)

/**
 * Find out whether the device declares satellite support and register for the modem
 * callbacks where the platform allows it.
 *
 * "Supported" means the device says so: the `android.hardware.telephony.satellite` system
 * feature, or SatelliteManager.requestIsSupported() answering true. The model name is not
 * consulted, and a SatelliteManager object merely existing proves nothing (every Android 14+
 * build has the class).
 */
@SuppressLint("MissingPermission", "PrivateApi") // SatelliteManager is reached by reflection on purpose
internal fun SatelliteMonitor.checkDeviceSatelliteSupport() {
    satelliteManagerSupported = try {
        context.packageManager.hasSystemFeature(FEATURE_TELEPHONY_SATELLITE)
    } catch (e: Exception) {
        false
    }
    satelliteFeatureDeclared = satelliteManagerSupported
    Log.i(TAG, "Satellite system feature: $satelliteManagerSupported (API ${Build.VERSION.SDK_INT})")

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        try {
            val managerClass = Class.forName("android.telephony.satellite.SatelliteManager")
            val manager = context.getSystemService(managerClass)
            if (manager != null) {
                val executor = ContextCompat.getMainExecutor(context)
                queryBoolean(manager, managerClass, executor, "requestIsSupported") { supported ->
                    if (supported) {
                        satelliteManagerSupported = true
                        publishModemState()
                    }
                }
                querySatelliteEnabled(manager, managerClass, executor)
                registerSatelliteManagerListeners(manager, managerClass, executor)
            }
        } catch (e: ClassNotFoundException) {
            Log.i(TAG, "SatelliteManager not present on this build")
        } catch (e: Exception) {
            Log.w(TAG, "SatelliteManager unavailable: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    _satelliteState.update { it.copy(satelliteManagerSupported = satelliteManagerSupported) }
}

/** Ask whether the satellite radio is on; an answer that arrives after a stop is dropped. */
private fun SatelliteMonitor.querySatelliteEnabled(manager: Any, managerClass: Class<*>, executor: Executor) {
    val asked = generation
    queryBoolean(manager, managerClass, executor, "requestIsEnabled") { enabled ->
        if (asked == generation) satelliteManagerListener.onEnabledChanged(enabled)
    }
}

/**
 * Repeat the registrations that failed for a reason that can pass (the phone process not up yet
 * at boot, or restarted), with growing waits and a limited number of tries. The bridge registers
 * only what is missing, so nothing is registered twice.
 */
internal fun SatelliteMonitor.scheduleRegistrationRetry() {
    val bridge = satelliteManagerBridge ?: return
    if (!bridge.needsRetry) return
    registrationRetryJob?.cancel()
    registrationRetryJob = coroutineScope.launch {
        val executor = ContextCompat.getMainExecutor(context)
        for (waitMs in REGISTRATION_RETRY_DELAYS_MS) {
            delay(waitMs)
            // Stopped or restarted meanwhile: the new start has its own bridge
            if (satelliteManagerBridge !== bridge) return@launch
            bridge.registerMissing(executor)
            if (!bridge.needsRetry) break
        }
        Log.i(TAG, "SatelliteManager listeners after retry: ${bridge.activeRegistrations}")
        // The enabled state was forgotten with the lost callbacks
        if (satelliteEnabled == null) querySatelliteEnabled(bridge.manager, bridge.managerClass, executor)
        requestEvaluation()
    }
}

/**
 * Call a `request...(Executor, OutcomeReceiver<Boolean, ...>)` query. These need
 * SATELLITE_COMMUNICATION, so on a sideload install the call throws and nothing is learned.
 */
private fun queryBoolean(
    manager: Any,
    managerClass: Class<*>,
    executor: Executor,
    methodName: String,
    onResult: (Boolean) -> Unit
) {
    try {
        val method = managerClass.methods.firstOrNull { it.name == methodName && it.parameterTypes.size == 2 }
        if (method == null) {
            Log.d(TAG, "$methodName not available on this platform")
            return
        }
        val receiverClass = Class.forName("android.os.OutcomeReceiver")
        val receiver = java.lang.reflect.Proxy.newProxyInstance(
            receiverClass.classLoader,
            arrayOf(receiverClass)
        ) { proxy, proxyMethod, args ->
            when (proxyMethod.name) {
                "onResult" -> {
                    (args?.getOrNull(0) as? Boolean)?.let {
                        Log.i(TAG, "$methodName: $it")
                        onResult(it)
                    }
                    null
                }
                "onError" -> {
                    Log.d(TAG, "$methodName error: ${args?.getOrNull(0)}")
                    null
                }
                // OutcomeReceiver proxies may be kept in a map by the platform
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.getOrNull(0)
                "toString" -> "FlockYouOutcomeReceiver"
                else -> null
            }
        }
        method.invoke(manager, executor, receiver)
    } catch (e: Exception) {
        val cause = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
        Log.d(TAG, "$methodName unavailable: ${cause.javaClass.simpleName}")
    }
}

/**
 * Register SatelliteManager listeners (modem state, NTN signal strength, provisioning,
 * enablement) through [SatelliteManagerBridge]. All but the Android 16 public enablement
 * listener need SATELLITE_COMMUNICATION. On sideload installs that listener is the only one
 * registered: it tells the monitor that the satellite radio was switched on (a satellite
 * session started), not whether a satellite was reached.
 */
private fun SatelliteMonitor.registerSatelliteManagerListeners(manager: Any, managerClass: Class<*>, executor: Executor) {
    try {
        satelliteManagerBridge?.unregisterAll()
        val bridge = SatelliteManagerBridge(context, manager, managerClass, satelliteManagerListener)
        satelliteManagerBridge = bridge
        val count = bridge.registerAll(executor)
        Log.i(TAG, "SatelliteManager listeners registered: $count (${bridge.privilegedRegistrations} privileged)")
        scheduleRegistrationRetry()
    } catch (e: Exception) {
        Log.w(TAG, "Error registering SatelliteManager listeners: ${e.message}")
    }
}

/**
 * Publish the modem state. A real modem-state callback is reported as it is; without one
 * the only thing known is whether the satellite radio is switched off.
 */
internal fun SatelliteMonitor.publishModemState() {
    val modemState = when {
        modemStateFromPlatform -> currentModemState
        satelliteEnabled == false -> SatelliteModemState.DISABLED
        else -> SatelliteModemState.UNKNOWN
    }
    currentModemState = modemState
    _satelliteState.update { state ->
        state.copy(modemState = modemState, satelliteManagerSupported = satelliteManagerSupported)
    }
}
