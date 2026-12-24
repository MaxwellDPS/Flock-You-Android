package com.flockyou.shannon

import android.content.Context

/**
 * Switch for the vendor's modem log daemon (`dmd`), which reads the same diagnostic node. The
 * node has one receive queue, so while `dmd` runs it takes a good part of the frames and
 * messages go missing here (measured, see oem/SHANNON_INTEGRATION.md "Known limits").
 *
 * ChaOS images have init triggers on `persist.chaos.dmd` (0 stops the daemon, 1 starts it) and
 * let platform-signed apps set it. [claim] sets 0 and remembers what was there; [restore] puts
 * it back when the user turns the feature off. The property survives a reboot, so the value is
 * remembered on disk before the property is changed. On an image without the switch nothing
 * changes and the caller is told that the stream may be shared.
 */
internal class ShannonModemLogDaemon(
    private val getProperty: (String) -> String,
    /** False when the property could not be set. */
    private val setProperty: (String, String) -> Boolean,
    /** The remembered value; null when there is none. */
    private val load: () -> String?,
    /** Remember a value, or forget it (null). False when it was not written. */
    private val save: (String?) -> Boolean
) {
    enum class Claim {
        /** Was off already. */
        STOPPED,
        /** Switched off just now: init needs a moment to stop it. */
        JUST_STOPPED,
        /** Cannot be switched off here. */
        SHARED
    }

    /** Whether the monitor is meant to run; decides between a claim and a restore that overlap. */
    @Volatile
    var wanted = false

    /** Stop the daemon for this app's session. Null when the monitor was stopped meanwhile. */
    @Synchronized
    fun claim(): Claim? {
        if (!wanted) return null
        val current = getProperty(PROPERTY)
        if (current == OFF) return Claim.STOPPED
        // Without a record the daemon could never be switched back on: then leave it alone
        if (!save(current)) return Claim.SHARED
        if (setProperty(PROPERTY, OFF) && getProperty(PROPERTY) == OFF) return Claim.JUST_STOPPED
        save(null)
        return Claim.SHARED
    }

    /** Put back what [claim] found. No-op when it changed nothing. True when the daemon was switched back. */
    @Synchronized
    fun restore(): Boolean {
        if (wanted) return false
        val previous = load() ?: return false
        // Switched on by somebody else since: nothing to put back
        if (getProperty(PROPERTY) != OFF) {
            save(null)
            return false
        }
        // Never set (empty) means stock behaviour, the daemon running; empty cannot be written back
        if (!setProperty(PROPERTY, previous.ifEmpty { ON })) return false // kept for the next try
        save(null)
        return true
    }

    companion object {
        const val PROPERTY = "persist.chaos.dmd"
        const val SHARED_NOTE = "The phone's own modem log daemon (dmd) could not be stopped and may be " +
            "sharing the data; some messages can be missed."
        private const val OFF = "0"
        private const val ON = "1"
        private const val PREFS_NAME = "shannon_modem_log_daemon"
        private const val KEY_PREVIOUS = "previous_value"

        fun create(context: Context): ShannonModemLogDaemon {
            val prefs by lazy { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
            return ShannonModemLogDaemon(
                getProperty = { key ->
                    try {
                        Class.forName("android.os.SystemProperties")
                            .getMethod("get", String::class.java).invoke(null, key) as? String ?: ""
                    } catch (_: Exception) {
                        ""
                    }
                },
                setProperty = { key, value ->
                    try {
                        Class.forName("android.os.SystemProperties")
                            .getMethod("set", String::class.java, String::class.java).invoke(null, key, value)
                        true
                    } catch (_: Exception) {
                        false // no such property type on this image, or denied
                    }
                },
                load = { prefs.getString(KEY_PREVIOUS, null) },
                // commit(): it has to be on disk before the property changes
                save = { value ->
                    prefs.edit().apply { if (value == null) remove(KEY_PREVIOUS) else putString(KEY_PREVIOUS, value) }.commit()
                }
            )
        }
    }
}
