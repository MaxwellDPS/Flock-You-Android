package com.flockyou.service

import android.annotation.SuppressLint
import android.os.Build
import android.telephony.CellInfo
import android.telephony.TelephonyManager
import android.util.Log
import androidx.annotation.RequiresApi
import com.flockyou.service.CellularMonitor.Companion.TAG
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

// Cell info polling of CellularMonitor.
//
// The monitor used to rely on onCellInfoChanged alone, which the modem pushes when it likes
// and rarely with the screen off. On Android 10+ the cached cell info is also not refreshed
// unless an app asks. This loop asks every cellInfoPollIntervalMs (the user's "cellular scan
// interval"); the answer goes through the same path as a pushed update. The platform
// throttles requests from background apps and then answers with its cached list, which is
// harmless: an unchanged snapshot changes nothing.

/** (Re)start the poll loop with the current interval. No-op below Android 10. */
internal fun CellularMonitor.startCellInfoPolling() {
    stopCellInfoPolling()
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
    cellInfoPollJob = persistenceScope.launch {
        while (isActive) {
            delay(cellInfoPollIntervalMs)
            if (!isMonitoring) break
            try {
                requestCellInfoOnce()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // SecurityException when a permission was revoked, IllegalStateException
                // when telephony is not available: keep the loop, the listener still works
                Log.w(TAG, "Cell info request failed: ${e.javaClass.simpleName}")
            }
        }
    }
}

internal fun CellularMonitor.stopCellInfoPolling() {
    cellInfoPollJob?.cancel()
    cellInfoPollJob = null
}

@RequiresApi(Build.VERSION_CODES.Q)
@SuppressLint("MissingPermission") // checked by hasPermissions()
private fun CellularMonitor.requestCellInfoOnce() {
    if (!hasPermissions()) return
    // One request per watched SIM, through that SIM's own TelephonyManager: the answer is
    // that subscription's cell list. A failure for one SIM does not stop the others.
    for (track in allSims()) {
        try {
            (track.telephony ?: telephonyManager).requestCellInfoUpdate(
                // The same thread the telephony callback runs on; the analysis is not re-entrant
                { command -> runOnCallbackThread(command) },
                object : TelephonyManager.CellInfoCallback() {
                    override fun onCellInfo(cellInfo: MutableList<CellInfo>) {
                        // The SIM may have been removed while the request was out
                        if (track === primarySim || secondarySims[track.subscriptionId] === track) {
                            processCellInfoChange(cellInfo, track)
                        }
                    }
                }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Cell info request failed: ${e.javaClass.simpleName}")
        }
    }
}
