package com.flockyou.monitoring

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.util.concurrent.Executor

/**
 * Reflective bridge to `android.telephony.satellite.SatelliteManager` listener registration.
 *
 * The app compiles against API 34, where SatelliteManager is not in the public stubs, so
 * nothing here links against it. Callback interfaces are not named in code either: each
 * `registerFor...` method is looked up by name and its callback parameter type is taken from
 * the method signature, then implemented with a [Proxy]. A platform that renames or drops a
 * method simply yields no registration.
 *
 * Method names used (AOSP `SatelliteManager`, @SystemApi from Android 15; the
 * `registerStateChangeListener` pair is the public Android 16 API). They were written from
 * AOSP knowledge and could not be checked against local SDK stubs (only android-34 is
 * installed, which has no satellite classes), so every lookup tolerates absence:
 *  - registerForModemStateChanged(Executor, SatelliteModemStateCallback)
 *  - registerForNtnSignalStrengthChanged(Executor, NtnSignalStrengthCallback)
 *  - registerForProvisionStateChanged(Executor, SatelliteProvisionStateCallback)
 *  - registerStateChangeListener(Executor, SatelliteStateChangeListener)
 *
 * The first three require `SATELLITE_COMMUNICATION` (signature|privileged|role), so they only
 * work for system/OEM installs with the permission allowlisted. Platform-signed apps are exempt
 * from hidden-API enforcement; a priv-app that is not platform-signed may be refused by the
 * runtime, which shows up here as "method not found".
 */
internal class SatelliteManagerBridge(
    private val context: Context,
    private val manager: Any,
    private val managerClass: Class<*>,
    private val listener: Listener
) {
    interface Listener {
        /** Raw `SATELLITE_MODEM_STATE_*` value plus its constant name suffix (e.g. "CONNECTED"). */
        fun onModemState(rawState: Int, stateName: String)
        /** NTN signal level, 0 (none) to 4 (great). */
        fun onNtnSignalLevel(level: Int)
        fun onProvisionedChanged(provisioned: Boolean)
        fun onEnabledChanged(enabled: Boolean)
    }

    private data class Registration(
        val unregisterName: String,
        val callbackType: Class<*>,
        val callback: Any,
        val privileged: Boolean
    )

    private val registrations = mutableListOf<Registration>()

    /** value -> name suffix, from the platform's own constants when readable. */
    private val modemStateNames: Map<Int, String> by lazy { resolveModemStateNames() }

    /** Number of live registrations (0 means the platform offered nothing usable). */
    val activeRegistrations: Int
        get() = synchronized(registrations) { registrations.size }

    /**
     * Live registrations that need SATELLITE_COMMUNICATION (modem state, NTN signal,
     * provisioning). Only these tell the monitor about a satellite link.
     */
    val privilegedRegistrations: Int
        get() = synchronized(registrations) { registrations.count { it.privileged } }

    /**
     * Live registrations of the public Android 16 state-change listener, which needs no
     * privileged permission and reports the satellite radio being switched on or off.
     */
    val publicRegistrations: Int
        get() = synchronized(registrations) { registrations.count { !it.privileged } }

    fun hasSatellitePermission(): Boolean = try {
        context.checkSelfPermission(PERMISSION_SATELLITE_COMMUNICATION) ==
            PackageManager.PERMISSION_GRANTED
    } catch (e: Exception) {
        false
    }

    /**
     * Register every listener the platform offers. Safe to call on any device: returns the
     * number of successful registrations and never throws.
     */
    fun registerAll(executor: Executor): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return 0
        unregisterAll()

        if (hasSatellitePermission()) {
            REGISTRATIONS_PRIVILEGED.forEach { (reg, unreg) -> tryRegister(reg, unreg, executor, privileged = true) }
        } else {
            Log.i(TAG, "SATELLITE_COMMUNICATION not granted - skipping privileged satellite callbacks")
        }
        // Public on Android 16+; needs no privileged permission there.
        REGISTRATIONS_PUBLIC.forEach { (reg, unreg) -> tryRegister(reg, unreg, executor, privileged = false) }

        return activeRegistrations
    }

    fun unregisterAll() {
        val toRemove = synchronized(registrations) {
            val copy = registrations.toList()
            registrations.clear()
            copy
        }
        toRemove.forEach { reg ->
            try {
                val method = managerClass.methods.firstOrNull {
                    it.name == reg.unregisterName &&
                        it.parameterTypes.size == 1 &&
                        it.parameterTypes[0].isAssignableFrom(reg.callbackType)
                }
                if (method != null) {
                    method.invoke(manager, reg.callback)
                } else {
                    Log.w(TAG, "${reg.unregisterName} not found; callback left registered")
                }
            } catch (e: Exception) {
                Log.w(TAG, "${reg.unregisterName} failed: ${rootMessage(e)}")
            }
        }
    }

    private fun tryRegister(registerName: String, unregisterName: String, executor: Executor, privileged: Boolean) {
        try {
            val method = managerClass.methods.firstOrNull { m ->
                m.name == registerName && m.parameterTypes.size == 2 &&
                    m.parameterTypes.any { Executor::class.java.isAssignableFrom(it) } &&
                    m.parameterTypes.any { it.isInterface && !Executor::class.java.isAssignableFrom(it) }
            }
            if (method == null) {
                Log.d(TAG, "$registerName not available on this platform")
                return
            }
            val callbackType = method.parameterTypes.first {
                it.isInterface && !Executor::class.java.isAssignableFrom(it)
            }
            val callback = Proxy.newProxyInstance(
                callbackType.classLoader,
                arrayOf(callbackType),
                CallbackHandler(callbackType.simpleName)
            )
            val args = method.parameterTypes.map { type ->
                if (Executor::class.java.isAssignableFrom(type)) executor else callback
            }.toTypedArray()

            val result = method.invoke(manager, *args)
            // registerForModemStateChanged / registerForProvisionStateChanged return a
            // SatelliteResult int; 0 is SATELLITE_RESULT_SUCCESS.
            if (result is Int && result != 0) {
                Log.w(TAG, "$registerName returned error $result")
                return
            }
            synchronized(registrations) {
                registrations.add(Registration(unregisterName, callbackType, callback, privileged))
            }
            Log.i(TAG, "Registered $registerName (${callbackType.simpleName})")
        } catch (e: Exception) {
            // SecurityException (permission / hidden API), IllegalStateException (no telephony
            // service), SatelliteException... all arrive wrapped in InvocationTargetException.
            Log.w(TAG, "$registerName failed: ${rootMessage(e)}")
        }
    }

    private inner class CallbackHandler(private val typeName: String) : InvocationHandler {
        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
            // The manager keeps callbacks in a hash map, so Object methods must behave.
            when (method.name) {
                "hashCode" -> if (args.isNullOrEmpty()) return System.identityHashCode(proxy)
                "equals" -> if (args?.size == 1) return proxy === args[0]
                "toString" -> if (args.isNullOrEmpty()) return "FlockYou$typeName@${System.identityHashCode(proxy)}"
            }
            try {
                dispatch(method.name, args?.getOrNull(0))
            } catch (e: Exception) {
                Log.w(TAG, "Satellite callback ${method.name} failed: ${e.message}")
            }
            return defaultReturn(method.returnType)
        }
    }

    private fun dispatch(name: String, arg: Any?) {
        when {
            name.contains("ModemStateChanged") && arg is Int ->
                listener.onModemState(arg, modemStateNames[arg] ?: "UNKNOWN")
            name == "onNtnSignalStrengthChanged" && arg != null -> {
                val level = arg.javaClass.methods
                    .firstOrNull { it.name == "getLevel" && it.parameterTypes.isEmpty() }
                    ?.invoke(arg) as? Int
                if (level != null) listener.onNtnSignalLevel(level)
            }
            name == "onSatelliteProvisionStateChanged" && arg is Boolean ->
                listener.onProvisionedChanged(arg)
            name == "onEnabledStateChanged" && arg is Boolean ->
                listener.onEnabledChanged(arg)
            // Other callbacks (emergency mode, registration failure, per-subscription
            // provisioning lists...) carry nothing this monitor consumes.
        }
    }

    private fun defaultReturn(type: Class<*>): Any? = when (type) {
        java.lang.Boolean.TYPE -> false
        java.lang.Integer.TYPE -> 0
        java.lang.Long.TYPE -> 0L
        java.lang.Float.TYPE -> 0f
        java.lang.Double.TYPE -> 0.0
        java.lang.Short.TYPE -> 0.toShort()
        java.lang.Byte.TYPE -> 0.toByte()
        java.lang.Character.TYPE -> '\u0000'
        else -> null
    }

    private fun resolveModemStateNames(): Map<Int, String> {
        val fromPlatform = try {
            managerClass.fields
                .filter {
                    Modifier.isStatic(it.modifiers) && it.type == Integer.TYPE &&
                        it.name.startsWith(MODEM_STATE_PREFIX)
                }
                .associate { it.getInt(null) to it.name.removePrefix(MODEM_STATE_PREFIX) }
        } catch (e: Exception) {
            emptyMap()
        }
        return fromPlatform.ifEmpty { FALLBACK_MODEM_STATE_NAMES }
    }

    private fun rootMessage(e: Exception): String {
        val cause = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
        return "${cause.javaClass.simpleName}: ${cause.message}"
    }

    companion object {
        private const val TAG = "SatelliteManagerBridge"
        const val PERMISSION_SATELLITE_COMMUNICATION = "android.permission.SATELLITE_COMMUNICATION"
        private const val MODEM_STATE_PREFIX = "SATELLITE_MODEM_STATE_"

        private val REGISTRATIONS_PRIVILEGED = listOf(
            "registerForModemStateChanged" to "unregisterForModemStateChanged",
            "registerForNtnSignalStrengthChanged" to "unregisterForNtnSignalStrengthChanged",
            "registerForProvisionStateChanged" to "unregisterForProvisionStateChanged"
        )

        private val REGISTRATIONS_PUBLIC = listOf(
            "registerStateChangeListener" to "unregisterStateChangeListener"
        )

        /**
         * AOSP values, used only when the constants cannot be read from the platform class.
         * 0-7 date from Android 14; 8/9 were added later. Unverified against local stubs.
         */
        private val FALLBACK_MODEM_STATE_NAMES = mapOf(
            -1 to "UNKNOWN",
            0 to "IDLE",
            1 to "LISTENING",
            2 to "DATAGRAM_TRANSFERRING",
            3 to "DATAGRAM_RETRYING",
            4 to "OFF",
            5 to "UNAVAILABLE",
            6 to "NOT_CONNECTED",
            7 to "CONNECTED",
            8 to "ENABLING_SATELLITE",
            9 to "DISABLING_SATELLITE"
        )

        /** States in which the modem holds (or is exchanging data over) a satellite link. */
        private val LINK_ACTIVE_STATES = setOf(
            "CONNECTED", "DATAGRAM_TRANSFERRING", "DATAGRAM_RETRYING", "LISTENING"
        )

        fun isLinkActive(stateName: String): Boolean = stateName in LINK_ACTIVE_STATES

        fun toMonitorState(stateName: String): SatelliteMonitor.SatelliteModemState = when (stateName) {
            "IDLE" -> SatelliteMonitor.SatelliteModemState.IDLE
            "LISTENING" -> SatelliteMonitor.SatelliteModemState.LISTENING
            "DATAGRAM_TRANSFERRING" -> SatelliteMonitor.SatelliteModemState.DATAGRAM_TRANSFERRING
            "DATAGRAM_RETRYING" -> SatelliteMonitor.SatelliteModemState.DATAGRAM_RETRYING
            "OFF", "UNAVAILABLE" -> SatelliteMonitor.SatelliteModemState.DISABLED
            "NOT_CONNECTED" -> SatelliteMonitor.SatelliteModemState.NOT_CONNECTED
            "CONNECTED" -> SatelliteMonitor.SatelliteModemState.CONNECTED
            else -> SatelliteMonitor.SatelliteModemState.UNKNOWN
        }
    }
}
