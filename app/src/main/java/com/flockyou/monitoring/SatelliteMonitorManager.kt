package com.flockyou.monitoring

import android.annotation.SuppressLint
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.flockyou.monitoring.SatelliteMonitor.Companion.FEATURE_TELEPHONY_SATELLITE
import com.flockyou.monitoring.SatelliteMonitor.Companion.TAG
import com.flockyou.monitoring.SatelliteMonitor.SatelliteModemState
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executor

// SatelliteManager probing of SatelliteMonitor (reflective; compileSdk has no satellite classes).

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
                queryBoolean(manager, managerClass, executor, "requestIsEnabled") { enabled ->
                    satelliteManagerListener.onEnabledChanged(enabled)
                }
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
