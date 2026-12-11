package com.flockyou.data

import java.net.URI

/**
 * Decides when the OUI (manufacturer) list may be fetched from the network.
 *
 * Automatic updates are opt-in: nothing here allows a download unless the user turned
 * automatic updates on or pressed "Update now". The bundled assets/oui.csv is loaded without
 * any network access and is what a fresh install uses.
 *
 * Pure functions, so the rules can be unit tested without WorkManager.
 */
object OuiUpdatePolicy {

    /** What to do with the periodic WorkManager job for a given settings state. */
    sealed class PeriodicAction {
        /** No periodic job may exist: cancel one that was scheduled earlier. */
        object Cancel : PeriodicAction()

        data class Schedule(val intervalHours: Int, val wifiOnly: Boolean) : PeriodicAction()
    }

    /**
     * Periodic downloads run only when automatic updates are on and the interval is not
     * "Manual only" (0 hours). In every other case the job is cancelled.
     */
    fun periodicAction(settings: OuiSettings): PeriodicAction =
        if (settings.autoUpdateEnabled && settings.updateIntervalHours > 0) {
            PeriodicAction.Schedule(settings.updateIntervalHours, settings.useWifiOnly)
        } else {
            PeriodicAction.Cancel
        }

    /**
     * Whether a worker run may contact the network.
     *
     * @param userInitiated the run was started by the user pressing "Update now"
     * @param bundledOnly the run was enqueued only to load the bundled list into an empty table
     * @param autoUpdateEnabled the stored setting, read when the run starts
     *
     * A run with neither flag is the periodic job (or work enqueued by an older version of the
     * app, which carried no flags): it downloads only while automatic updates are on, so a job
     * that fires after the user turned them off does nothing.
     */
    fun mayDownload(userInitiated: Boolean, bundledOnly: Boolean, autoUpdateEnabled: Boolean): Boolean =
        when {
            bundledOnly -> false
            userInitiated -> true
            else -> autoUpdateEnabled
        }

    /**
     * The stored switch value. An absent key means the user never chose, which is OFF. (Earlier
     * versions read an absent key as ON; those installs are now off until the user turns it
     * on. A stored true was written by the user flipping the switch and is kept.)
     */
    fun autoUpdateFromStored(stored: Boolean?): Boolean = stored ?: false

    /** Host of the download URL for the settings text; the whole URL if it has no host. */
    fun downloadHost(url: String): String =
        try {
            URI(url.trim()).host?.takeIf { it.isNotBlank() } ?: url
        } catch (e: Exception) {
            url
        }
}
