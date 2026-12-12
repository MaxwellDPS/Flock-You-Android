package com.flockyou.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log

/**
 * OEM build: the main process watches the scanning service (":scanning" process) and asks for
 * it to be brought back the moment its process dies, instead of waiting for the next heartbeat
 * alarm (up to a minute) or the platform's own sticky-service restart delay.
 *
 * It holds a binding WITHOUT BIND_AUTO_CREATE, so it never creates the service and never keeps
 * a stopped one alive: a user stop still destroys the service. The supervisor does not decide
 * whether scanning should run. It only pokes [ServiceRestartReceiver], which runs in the
 * :scanning process and checks the enabled flag there (SharedPreferences are cached per
 * process, so this process cannot read that flag reliably).
 *
 * BIND_IMPORTANT lets the service process take this process's importance. That only matters
 * when the main process is persistent (-POEM_PERSISTENT_PROCESS=true): the scanning process is
 * then ranked next to a persistent process and is effectively exempt from low-memory kills.
 * With a non-persistent main process the binding is harmless and the supervisor lives only as
 * long as that process does; the alarm, job and boot paths remain the backstop.
 */
internal object OemScanSupervisor {
    private const val TAG = "OemScanSupervisor"
    private const val REBIND_DELAY_MS = 1_000L

    private val handler = Handler(Looper.getMainLooper())
    private var appContext: Context? = null
    private var bound = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            Log.d(TAG, "Scanning service connected")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            // The :scanning process died (crash, low-memory kill). The binding itself stays.
            Log.w(TAG, "Scanning process gone; requesting restart")
            appContext?.let { ServiceRestartReceiver.requestRestartNow(it) }
        }

        override fun onBindingDied(name: ComponentName?) {
            // Service destroyed (user stop) or package updated: this binding is dead for good.
            // Bind again so a later start is watched; the receiver decides about restarting.
            Log.d(TAG, "Binding died; rebinding")
            unbind()
            handler.postDelayed({ bind() }, REBIND_DELAY_MS)
            appContext?.let { ServiceRestartReceiver.requestRestartNow(it) }
        }

        override fun onNullBinding(name: ComponentName?) = Unit
    }

    /** Call once from the main process of an OEM build. */
    fun start(context: Context) {
        handler.post {
            if (appContext != null) return@post
            appContext = context.applicationContext
            bind()
        }
    }

    private fun bind() {
        val context = appContext ?: return
        if (bound) return
        try {
            bound = context.bindService(
                Intent(context, ScanningService::class.java),
                connection,
                Context.BIND_IMPORTANT
            )
            if (!bound) Log.w(TAG, "bindService returned false")
        } catch (e: Exception) {
            Log.e(TAG, "Could not bind to the scanning service", e)
        }
    }

    private fun unbind() {
        val context = appContext ?: return
        if (!bound) return
        bound = false
        try {
            context.unbindService(connection)
        } catch (e: Exception) {
            Log.w(TAG, "unbindService failed: ${e.message}")
        }
    }
}
