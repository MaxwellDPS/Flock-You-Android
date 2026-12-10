package com.flockyou.monitoring

import android.annotation.SuppressLint
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.flockyou.monitoring.SatelliteMonitor.Companion.TAG
import com.flockyou.monitoring.SatelliteMonitor.SatelliteModemState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

// SatelliteManager capability probing of SatelliteMonitor.

/**
 * Check device satellite support using SatelliteManager and known device models
 */
@SuppressLint("MissingPermission", "PrivateApi") // SatelliteManager is reached by reflection on purpose
internal fun SatelliteMonitor.checkDeviceSatelliteSupport() {
    val hasSatelliteFeature = context.packageManager.hasSystemFeature(
        "android.hardware.telephony.satellite"
    )

    val deviceModel = Build.MODEL.uppercase()
    val manufacturer = Build.MANUFACTURER.uppercase()

    // Known satellite-capable devices
    val isPixel9Or10 = deviceModel.contains("PIXEL 9") || deviceModel.contains("PIXEL 10")
    val isSamsungS24Plus = deviceModel.contains("SM-S92") || deviceModel.contains("SM-S93") ||
                           deviceModel.contains("SM-S91") || deviceModel.contains("S24") ||
                           deviceModel.contains("S25")

    Log.i(TAG, "=== Device Satellite Support Check ===")
    Log.i(TAG, "  Device: $manufacturer $deviceModel")
    Log.i(TAG, "  API Level: ${Build.VERSION.SDK_INT}")
    Log.i(TAG, "  System feature 'android.hardware.telephony.satellite': $hasSatelliteFeature")
    Log.i(TAG, "  Known Pixel 9/10: $isPixel9Or10")
    Log.i(TAG, "  Known Samsung S24+: $isSamsungS24Plus")

    // Try to access SatelliteManager on API 31+
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        try {
            // Use reflection to check for SatelliteManager since it may not be available on all builds
            val satelliteManagerClass = Class.forName("android.telephony.satellite.SatelliteManager")
            val getServiceMethod = context.javaClass.getMethod("getSystemService", Class::class.java)
            val satelliteManager = getServiceMethod.invoke(context, satelliteManagerClass)

            if (satelliteManager != null) {
                Log.i(TAG, "  SatelliteManager instance: AVAILABLE")
                satelliteManagerInstance = satelliteManager

                // List all available methods for debugging
                val methods = satelliteManagerClass.methods.map { it.name }.distinct().sorted()
                Log.i(TAG, "  Available SatelliteManager methods:")
                methods.forEach { method ->
                    Log.d(TAG, "    - $method")
                }

                satelliteManagerSupported = true

                // Try to query satellite status
                initializeSatelliteManagerCallbacks(satelliteManager, satelliteManagerClass)

            } else {
                Log.i(TAG, "  SatelliteManager instance: NULL")
                satelliteManagerSupported = hasSatelliteFeature || isPixel9Or10 || isSamsungS24Plus
            }
        } catch (e: ClassNotFoundException) {
            Log.i(TAG, "  SatelliteManager class: NOT FOUND (expected on some builds)")
            satelliteManagerSupported = hasSatelliteFeature || isPixel9Or10 || isSamsungS24Plus
        } catch (e: Exception) {
            Log.e(TAG, "  Error checking SatelliteManager: ${e.javaClass.simpleName}: ${e.message}")
            satelliteManagerSupported = hasSatelliteFeature || isPixel9Or10 || isSamsungS24Plus
        }
    } else {
        Log.i(TAG, "  API level ${Build.VERSION.SDK_INT} < 31, SatelliteManager not available")
        satelliteManagerSupported = isPixel9Or10
    }

    Log.i(TAG, "  => FINAL satelliteManagerSupported = $satelliteManagerSupported")
    Log.i(TAG, "========================================")

    // Update state with satellite support info
    _satelliteState.update { it.copy(satelliteManagerSupported = satelliteManagerSupported) }
}

/**
 * Initialize SatelliteManager callbacks to receive modem state updates
 */
@SuppressLint("MissingPermission")
private fun SatelliteMonitor.initializeSatelliteManagerCallbacks(satelliteManager: Any, managerClass: Class<*>) {
    val executor = androidx.core.content.ContextCompat.getMainExecutor(context)

    // Try to call requestIsEnabled to check if satellite is enabled
    tryQuerySatelliteEnabled(satelliteManager, managerClass, executor)

    // Try to call requestIsProvisioned to check provisioning status
    tryQuerySatelliteProvisioned(satelliteManager, managerClass, executor)

    // Try to call requestIsSupported
    tryQuerySatelliteSupported(satelliteManager, managerClass, executor)

    // Try to register for modem state changes
    tryRegisterModemStateCallback(satelliteManager, managerClass, executor)

    // Try to get satellite capabilities
    tryQuerySatelliteCapabilities(satelliteManager, managerClass, executor)
}

private fun SatelliteMonitor.tryQuerySatelliteEnabled(manager: Any, managerClass: Class<*>, executor: java.util.concurrent.Executor) {
    try {
        // Look for requestIsEnabled or requestIsSatelliteEnabled method
        val method = managerClass.methods.find {
            it.name == "requestIsEnabled" || it.name == "requestIsSatelliteEnabled"
        }
        if (method != null) {
            Log.i(TAG, "  Calling ${method.name}...")
            // Create OutcomeReceiver using reflection
            val outcomeReceiverClass = Class.forName("android.os.OutcomeReceiver")
            val receiver = java.lang.reflect.Proxy.newProxyInstance(
                outcomeReceiverClass.classLoader,
                arrayOf(outcomeReceiverClass)
            ) { _, proxyMethod, args ->
                when (proxyMethod.name) {
                    "onResult" -> {
                        val result = args?.get(0)
                        Log.i(TAG, "  Satellite enabled: $result")
                        satelliteEnabled = result as? Boolean
                        updateModemStateInUI()
                    }
                    "onError" -> {
                        val error = args?.get(0)
                        Log.w(TAG, "  requestIsEnabled error: $error")
                    }
                }
                null
            }
            method.invoke(manager, executor, receiver)
        } else {
            Log.d(TAG, "  requestIsEnabled method not found")
        }
    } catch (e: Exception) {
        Log.w(TAG, "  Error querying satellite enabled: ${e.message}")
    }
}

private fun SatelliteMonitor.tryQuerySatelliteProvisioned(manager: Any, managerClass: Class<*>, executor: java.util.concurrent.Executor) {
    try {
        val method = managerClass.methods.find {
            it.name == "requestIsProvisioned" || it.name == "requestIsSatelliteProvisioned"
        }
        if (method != null) {
            Log.i(TAG, "  Calling ${method.name}...")
            val outcomeReceiverClass = Class.forName("android.os.OutcomeReceiver")
            val receiver = java.lang.reflect.Proxy.newProxyInstance(
                outcomeReceiverClass.classLoader,
                arrayOf(outcomeReceiverClass)
            ) { _, proxyMethod, args ->
                when (proxyMethod.name) {
                    "onResult" -> {
                        val result = args?.get(0)
                        Log.i(TAG, "  Satellite provisioned: $result")
                        satelliteProvisioned = result as? Boolean
                        updateModemStateInUI()
                    }
                    "onError" -> {
                        val error = args?.get(0)
                        Log.w(TAG, "  requestIsProvisioned error: $error")
                    }
                }
                null
            }
            method.invoke(manager, executor, receiver)
        } else {
            Log.d(TAG, "  requestIsProvisioned method not found")
        }
    } catch (e: Exception) {
        Log.w(TAG, "  Error querying satellite provisioned: ${e.message}")
    }
}

private fun SatelliteMonitor.tryQuerySatelliteSupported(manager: Any, managerClass: Class<*>, executor: java.util.concurrent.Executor) {
    try {
        val method = managerClass.methods.find {
            it.name == "requestIsSupported" || it.name == "requestIsSatelliteSupported"
        }
        if (method != null) {
            Log.i(TAG, "  Calling ${method.name}...")
            val outcomeReceiverClass = Class.forName("android.os.OutcomeReceiver")
            val receiver = java.lang.reflect.Proxy.newProxyInstance(
                outcomeReceiverClass.classLoader,
                arrayOf(outcomeReceiverClass)
            ) { _, proxyMethod, args ->
                when (proxyMethod.name) {
                    "onResult" -> {
                        val result = args?.get(0)
                        Log.i(TAG, "  Satellite supported (API): $result")
                        if (result == true || result == java.lang.Boolean.TRUE) {
                            satelliteManagerSupported = true
                            updateModemStateInUI()
                        }
                    }
                    "onError" -> {
                        val error = args?.get(0)
                        Log.w(TAG, "  requestIsSupported error: $error")
                    }
                }
                null
            }
            method.invoke(manager, executor, receiver)
        } else {
            Log.d(TAG, "  requestIsSupported method not found")
        }
    } catch (e: Exception) {
        Log.w(TAG, "  Error querying satellite supported: ${e.message}")
    }
}

/**
 * Register SatelliteManager listeners (modem state, NTN signal strength, provisioning,
 * enablement) through [SatelliteManagerBridge]. Needs SATELLITE_COMMUNICATION for all but
 * the Android 16 public enablement listener, so on sideload installs this registers
 * nothing and the telephony heuristics remain the only source.
 */
private fun SatelliteMonitor.tryRegisterModemStateCallback(manager: Any, managerClass: Class<*>, executor: java.util.concurrent.Executor) {
    try {
        satelliteManagerBridge?.unregisterAll()
        val bridge = SatelliteManagerBridge(context, manager, managerClass, satelliteManagerListener)
        satelliteManagerBridge = bridge
        val count = bridge.registerAll(executor)
        Log.i(TAG, "  SatelliteManager listeners registered: $count")
    } catch (e: Exception) {
        Log.w(TAG, "  Error registering SatelliteManager listeners: ${e.message}")
    }
}

/**
 * Re-run the shared determination after the platform modem state changed.
 */
@SuppressLint("MissingPermission")
internal suspend fun SatelliteMonitor.redetermineAfterModemChange(force: Boolean) {
    val operatorName = try { telephonyManager.networkOperatorName ?: "" } catch (_: Exception) { "" }
    val simOperator = try { telephonyManager.simOperatorName ?: "" } catch (_: Exception) { "" }
    val plmn = try { telephonyManager.networkOperator ?: "" } catch (_: Exception) { "" }
    applySatelliteDetermination(
        connectionType = detectSatelliteConnectionType(operatorName, simOperator, plmn),
        networkName = operatorName,
        simOperatorName = simOperator,
        plmn = plmn,
        radioTechnology = null,
        force = force
    )
}

private fun SatelliteMonitor.tryQuerySatelliteCapabilities(manager: Any, managerClass: Class<*>, executor: java.util.concurrent.Executor) {
    try {
        val method = managerClass.methods.find {
            it.name == "requestCapabilities" || it.name == "requestSatelliteCapabilities"
        }
        if (method != null) {
            Log.i(TAG, "  Calling ${method.name}...")
            val outcomeReceiverClass = Class.forName("android.os.OutcomeReceiver")
            val receiver = java.lang.reflect.Proxy.newProxyInstance(
                outcomeReceiverClass.classLoader,
                arrayOf(outcomeReceiverClass)
            ) { _, proxyMethod, args ->
                when (proxyMethod.name) {
                    "onResult" -> {
                        val result = args?.get(0)
                        Log.i(TAG, "  Satellite capabilities: $result")
                        if (result != null) {
                            parseSatelliteCapabilities(result)
                        }
                    }
                    "onError" -> {
                        val error = args?.get(0)
                        Log.w(TAG, "  requestCapabilities error: $error")
                    }
                }
                null
            }
            method.invoke(manager, executor, receiver)
        } else {
            Log.d(TAG, "  requestCapabilities method not found")
        }
    } catch (e: Exception) {
        Log.w(TAG, "  Error querying satellite capabilities: ${e.message}")
    }
}

private fun SatelliteMonitor.parseSatelliteCapabilities(capabilitiesObj: Any) {
    try {
        val capClass = capabilitiesObj.javaClass
        Log.i(TAG, "  Parsing capabilities from ${capClass.simpleName}")

        // Try to extract capability information using reflection
        capClass.methods.forEach { method ->
            if (method.parameterCount == 0 && (method.name.startsWith("is") || method.name.startsWith("get") || method.name.startsWith("supports"))) {
                try {
                    val value = method.invoke(capabilitiesObj)
                    Log.i(TAG, "    ${method.name}: $value")
                } catch (e: Exception) {
                    // Ignore
                }
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "  Error parsing capabilities: ${e.message}")
    }
}

internal fun SatelliteMonitor.updateModemStateInUI() {
    // A real modem-state callback beats the enabled/provisioned inference below
    val modemState = if (modemStateFromPlatform) currentModemState else when {
        satelliteEnabled == true -> SatelliteModemState.IDLE
        satelliteEnabled == false -> SatelliteModemState.DISABLED
        satelliteProvisioned == false -> SatelliteModemState.NOT_CONNECTED
        else -> SatelliteModemState.UNKNOWN
    }

    currentModemState = modemState

    _satelliteState.update { state ->
        state.copy(
            modemState = modemState,
            satelliteManagerSupported = satelliteManagerSupported
        )
    }

    Log.i(TAG, "  Updated modem state: $modemState (enabled=$satelliteEnabled, provisioned=$satelliteProvisioned)")
}

/**
 * Check if device is satellite capable
 */
internal fun SatelliteMonitor.isDeviceSatelliteCapable(): Boolean {
    val model = Build.MODEL.uppercase()

    // Known satellite-capable devices
    val knownSatelliteDevices = listOf(
        "PIXEL 9", "PIXEL 10",  // Skylo NTN
        "IPHONE 14", "IPHONE 15", "IPHONE 16",  // Globalstar
        "GALAXY S24", "GALAXY S25"  // Various NTN
    )

    return knownSatelliteDevices.any { model.contains(it) } ||
           context.packageManager.hasSystemFeature("android.hardware.telephony.satellite")
}
