// These constants are compile-time ints that are only compared; inlining them is safe below their API level.
@file:SuppressLint("InlinedApi")

package com.flockyou.service

import android.annotation.SuppressLint
import android.os.Build
import android.telephony.CellInfo
import android.telephony.PhoneStateListener
import android.telephony.ServiceState
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import android.util.Log
import com.flockyou.service.CellularMonitor.AnomalyType
import com.flockyou.service.CellularMonitor.CellSnapshot
import com.flockyou.service.CellularMonitor.Companion.TAG
import com.flockyou.service.CellularMonitor.StationaryCellChangeEvent
import com.flockyou.service.telephony.NullSafeCellCallback
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.launch

// One watcher per active SIM.
//
// The monitor used to follow a single serving cell: the default SIM's, picked out of the
// combined cell list by operator code and kept "sticky". A second SIM being pulled onto a
// fake cell was not analysed at all. Now every active subscription has its own SimTrack
// (previous cell, cell history, generation chain, neighbour / timing advance records, rate
// limits) fed by a TelephonyCallback and a cell info request made through that
// subscription's own TelephonyManager. The trusted-cell table, tower list and timeline are
// shared: a cell is the same cell whichever SIM camps on it.
//
// Platform facts relied on (android.telephony, API 34 reference):
//  - TelephonyManager.createForSubscriptionId(int), API 24.
//  - SubscriptionManager.getActiveSubscriptionInfoList(), API 22, READ_PHONE_STATE (which
//    monitoring requires anyway). Without it, or with no active subscription, there is one
//    watcher on the default TelephonyManager, as before.
//  - SubscriptionManager.addOnSubscriptionsChangedListener(Executor, listener), API 30; the
//    one-argument form below it. The listener is created on the callback (main) thread.
//  - A callback registered through a subscription's TelephonyManager is delivered for that
//    subscription. Should a device still deliver the combined list, the serving cell is
//    picked by the subscription's own operator code (extractCellSnapshot), which is what the
//    single watcher did for the default SIM.

/** Subscription id of the single default watcher (no subscription list available). */
internal const val DEFAULT_SIM = SubscriptionManager.INVALID_SUBSCRIPTION_ID

/** Everything the analysis keeps per SIM. Touched on the telephony callback thread. */
internal class SimTrack(val subscriptionId: Int) {
    /** The subscription's own TelephonyManager; null for the default watcher and in replay. */
    @Volatile var telephony: TelephonyManager? = null
    @Volatile var slotIndex: Int? = null

    @Volatile var lastKnownCell: CellSnapshot? = null
    val cellHistory = mutableListOf<CellSnapshot>()
    val cellHistoryLock = Any()
    val lastAnomalyTimes = mutableMapOf<AnomalyType, Long>()
    val anomalyTimesLock = Any()
    @Volatile var lastAnyAnomalyTime: Long = 0L
    val downgradeHistory = CopyOnWriteArrayList<Pair<Long, String>>()
    @Volatile var unknownCellNotedKey: String? = null
    val stationaryCellChanges = CopyOnWriteArrayList<StationaryCellChangeEvent>()
    @Volatile var servingRadio: ServingRadio? = null
    @Volatile var processingCell: CellSnapshot? = null
    @Volatile var lastSightingCellId: String? = null
    @Volatile var displayInfoOverrideType: Int = TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NONE
    /** Registered for normal cellular service; null until the first ServiceState arrives. */
    @Volatile var normalCellularService: Boolean? = null

    // Neighbour list collapse / timing advance near zero (CellularNeighbourWatch)
    val radioWatch = CellularNeighbourWatch()
    @Volatile var pendingNeighbourCollapseReport = false
    @Volatile var pendingTimingAdvanceReport = false

    // Place-based neighbour and timing advance rules (CellularNeighbourhoodWatch.kt)
    val neighbourhood = CellNeighbourhoodWatch()
    val timingAdvanceHistory = TimingAdvanceHistory()
    @Volatile var pendingNeighbourhoodReport = false
    @Volatile var pendingTimingAdvanceMismatchReport = false

    // Indicators per serving cell, across passes (CellularEvidence.kt)
    val cellEvidence = ServingCellEvidence()
    // One report per camped test-network cell (CellularEvidence.kt)
    val testNetworkCamps = CampedTestNetworkReports()
    // One row per rapid-switching episode per cell (CellularSwitchEpisodes.kt)
    val rapidSwitchEpisodes = RapidSwitchEpisodes()
    // One row per 2G cell and set of signs a day (CellularDowngradeReports.kt)
    val downgradeReports = DowngradeReports()
    /** Radio type of the last snapshot whose generation was known (CellularScoring.generationReference). */
    @Volatile var lastKnownNetworkType: Int? = null

    // Listener handles
    var telephonyCallback: Any? = null // TelephonyCallback, API 31+
    @Suppress("DEPRECATION")
    var phoneStateListener: PhoneStateListener? = null

    /** Drop everything observed (clear data, lock, ephemeral mode off). Listeners are kept. */
    fun clearObservations() {
        synchronized(cellHistoryLock) { cellHistory.clear() }
        lastKnownCell = null
        synchronized(anomalyTimesLock) { lastAnomalyTimes.clear() }
        lastAnyAnomalyTime = 0L
        downgradeHistory.clear()
        unknownCellNotedKey = null
        stationaryCellChanges.clear()
        servingRadio = null
        processingCell = null
        lastSightingCellId = null
        radioWatch.reset()
        pendingNeighbourCollapseReport = false
        pendingTimingAdvanceReport = false
        neighbourhood.clear()
        timingAdvanceHistory.clear()
        pendingNeighbourhoodReport = false
        pendingTimingAdvanceMismatchReport = false
        cellEvidence.clear()
        testNetworkCamps.clear()
        rapidSwitchEpisodes.clear()
        downgradeReports.clear()
        lastKnownNetworkType = null
    }
}

/** Which subscriptions to watch, and which of them the status card follows. Pure. */
internal object SimWatchPlan {
    data class Plan(val primary: Int, val secondary: List<Int>) {
        val all: List<Int> get() = listOf(primary) + secondary
    }

    /**
     * @param activeSubscriptionIds the active subscriptions, in slot order; empty when the
     *   list could not be read
     * @param defaultDataId / [defaultVoiceId] the user's default SIMs, or [DEFAULT_SIM]
     */
    fun plan(activeSubscriptionIds: List<Int>, defaultDataId: Int, defaultVoiceId: Int): Plan {
        val active = activeSubscriptionIds.filter { it != DEFAULT_SIM }.distinct()
        if (active.isEmpty()) return Plan(DEFAULT_SIM, emptyList())
        val primary = when {
            defaultDataId in active -> defaultDataId
            defaultVoiceId in active -> defaultVoiceId
            else -> active.first()
        }
        return Plan(primary, active.filter { it != primary })
    }
}

/** Every track being watched: the primary and the other SIMs. */
internal fun CellularMonitor.allSims(): List<SimTrack> = listOf(primarySim) + secondarySims.values

/** Run [block] with [track] as the SIM under analysis. Callback thread only. */
internal inline fun CellularMonitor.withSim(track: SimTrack, block: () -> Unit) {
    val before = processingSim
    processingSim = track
    try {
        block()
    } finally {
        processingSim = before
    }
}

/** TelephonyManager of the SIM under analysis (operator name, roaming, operator code). */
internal val CellularMonitor.simTelephony: TelephonyManager
    get() = sim.telephony ?: telephonyManager

/** (slot index, subscription id) of the SIM under analysis; nulls when unknown. */
internal fun CellularMonitor.simIdentity(): Pair<Int?, Int?> {
    val track = sim
    if (track.subscriptionId != DEFAULT_SIM) return track.slotIndex to track.subscriptionId
    val subId = SubscriptionManager.getDefaultDataSubscriptionId()
        .takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
    val slot = if (subId != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        SubscriptionManager.getSlotIndex(subId).takeIf { it >= 0 }
    } else null
    return slot to subId
}

/** "SIM 2" style note for reports when more than one SIM is watched; empty otherwise. */
internal fun CellularMonitor.simNote(): String {
    if (secondarySims.isEmpty()) return ""
    val slot = sim.slotIndex ?: return ""
    return "\nSIM: slot ${slot + 1}"
}

@SuppressLint("MissingPermission") // READ_PHONE_STATE is checked by hasPermissions()
private fun CellularMonitor.readPlan(): Pair<SimWatchPlan.Plan, Map<Int, Int>> {
    val slots = HashMap<Int, Int>()
    val active = try {
        val manager = context.getSystemService(SubscriptionManager::class.java)
        manager?.activeSubscriptionInfoList.orEmpty()
            .sortedBy { it.simSlotIndex }
            .map { info ->
                if (info.simSlotIndex >= 0) slots[info.subscriptionId] = info.simSlotIndex
                info.subscriptionId
            }
    } catch (e: Exception) {
        // SecurityException without READ_PHONE_STATE: one default watcher
        emptyList()
    }
    val plan = SimWatchPlan.plan(
        active,
        SubscriptionManager.getDefaultDataSubscriptionId(),
        SubscriptionManager.getDefaultVoiceSubscriptionId()
    )
    return plan to slots
}

/**
 * Register the cell listeners: one per active SIM. A failure to register the primary
 * watcher is thrown (startMonitoring reports it); a secondary SIM that cannot be watched is
 * logged and left out.
 */
internal fun CellularMonitor.registerSimWatchers() {
    val (plan, slots) = readPlan()
    applyWatchPlan(plan, slots)
    registerSubscriptionListener()
}

/**
 * Register the listeners of [plan]. [watchedPlan] is recorded only once the primary watcher is
 * registered: it used to be recorded first, so after a failed re-registration every later
 * identical plan returned early and the monitor stayed without a listener while its status said
 * Active. A failure of the primary is thrown, after marking [CellularMonitor.listenersRegistered] false.
 */
internal fun CellularMonitor.applyWatchPlan(plan: SimWatchPlan.Plan, slots: Map<Int, Int>) {
    watchedPlan = null
    val primary = primarySim
    if (primary.subscriptionId != plan.primary) {
        // Another SIM became the default: what was learned about the old one's serving cell
        // does not describe this one
        val replacement = SimTrack(plan.primary)
        primarySim = replacement
    }
    primarySim.slotIndex = slots[plan.primary]
    try {
        primarySim.telephony = telephonyFor(plan.primary)
        registerTrack(primarySim)
    } catch (e: Exception) {
        _listenersRegistered.value = false
        throw e
    }

    secondarySims.clear()
    for (subId in plan.secondary) {
        val track = SimTrack(subId)
        track.slotIndex = slots[subId]
        try {
            track.telephony = telephonyFor(subId)
            registerTrack(track)
            secondarySims[subId] = track
        } catch (e: Exception) {
            Log.w(TAG, "Could not watch a second SIM: ${e.javaClass.simpleName}")
        }
    }
    if (plan.secondary.isNotEmpty()) Log.d(TAG, "Watching ${secondarySims.size + 1} SIMs")
    watchedPlan = plan
    _listenersRegistered.value = true
}

/** Register through the test hook when one is set (unit tests), otherwise for real. */
private fun CellularMonitor.registerTrack(track: SimTrack) {
    val hook = registerListenerHook
    if (hook != null) hook(track) else registerListener(track)
}

internal fun CellularMonitor.unregisterSimWatchers() {
    unregisterSubscriptionListener()
    allSims().forEach { unregisterListener(it) }
    secondarySims.clear()
    latestCellInfoBySim.clear()
    watchedPlan = null
    // Stopped on purpose: not a failure to report
    _listenersRegistered.value = true
}

private fun CellularMonitor.telephonyFor(subscriptionId: Int): TelephonyManager? =
    if (subscriptionId == DEFAULT_SIM) null else telephonyManager.createForSubscriptionId(subscriptionId)

private fun CellularMonitor.registerListener(track: SimTrack) {
    val manager = track.telephony ?: telephonyManager
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        // API 31+ uses TelephonyCallback with DisplayInfoListener for 5G NSA detection
        // (null payloads are dropped by the Java base class: Android 12 sends a null cell list)
        val callback = object : NullSafeCellCallback() {
            override fun onService(state: ServiceState) {
                withSim(track) { onServiceStateForRadioWatch(state) }
            }

            override fun onCells(cells: List<CellInfo>) {
                processCellInfoChange(cells, track)
            }

            override fun onDisplay(info: TelephonyDisplayInfo) {
                // In 5G NSA mode, CellInfo shows LTE but DisplayInfo shows NR_NSA
                track.displayInfoOverrideType = info.overrideNetworkType
                // The status card follows the primary SIM
                if (track === primarySim) track.lastKnownCell?.let { updateCellStatus(it) }
            }
        }
        // A SecurityException is rethrown so startMonitoring reports it instead of showing "active"
        manager.registerTelephonyCallback(context.mainExecutor, callback)
        track.telephonyCallback = callback
    } else {
        @Suppress("DEPRECATION")
        val listener = object : PhoneStateListener() {
            @Deprecated("Deprecated in API 31")
            override fun onCellInfoChanged(cellInfo: MutableList<CellInfo>?) {
                cellInfo?.let { processCellInfoChange(it, track) }
            }

            @Deprecated("Deprecated in API 31")
            override fun onServiceStateChanged(serviceState: ServiceState?) {
                withSim(track) { onServiceStateForRadioWatch(serviceState) }
            }
        }
        @Suppress("DEPRECATION")
        manager.listen(listener, PhoneStateListener.LISTEN_CELL_INFO or PhoneStateListener.LISTEN_SERVICE_STATE)
        track.phoneStateListener = listener
    }
}

private fun CellularMonitor.unregisterListener(track: SimTrack) {
    val manager = track.telephony ?: telephonyManager
    try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (track.telephonyCallback as? TelephonyCallback)?.let { manager.unregisterTelephonyCallback(it) }
        } else {
            @Suppress("DEPRECATION")
            track.phoneStateListener?.let { manager.listen(it, PhoneStateListener.LISTEN_NONE) }
        }
    } catch (e: Exception) {
        Log.e(TAG, "Error unregistering cell listener", e)
    }
    track.telephonyCallback = null
    track.phoneStateListener = null
}

/** Re-plan when a SIM is added, removed or the default data SIM changes. */
private fun CellularMonitor.registerSubscriptionListener() {
    if (subscriptionListener != null) return
    runOnCallbackThread(Runnable {
        if (!isMonitoring || subscriptionListener != null) return@Runnable
        try {
            val manager = context.getSystemService(SubscriptionManager::class.java) ?: return@Runnable
            val listener = object : SubscriptionManager.OnSubscriptionsChangedListener() {
                override fun onSubscriptionsChanged() {
                    onSubscriptionsChangedForWatchers()
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                manager.addOnSubscriptionsChangedListener(context.mainExecutor, listener)
            } else {
                @Suppress("DEPRECATION")
                manager.addOnSubscriptionsChangedListener(listener)
            }
            subscriptionListener = listener
        } catch (e: Exception) {
            Log.w(TAG, "Subscription changes are not observed: ${e.javaClass.simpleName}")
        }
    })
}

private fun CellularMonitor.unregisterSubscriptionListener() {
    val listener = subscriptionListener as? SubscriptionManager.OnSubscriptionsChangedListener
    subscriptionListener = null
    listener ?: return
    try {
        context.getSystemService(SubscriptionManager::class.java)?.removeOnSubscriptionsChangedListener(listener)
    } catch (e: Exception) {
        Log.w(TAG, "Could not remove the subscription listener: ${e.javaClass.simpleName}")
    }
}

/** The callback fires for many unrelated changes; listeners are re-registered only when the plan differs. */
private fun CellularMonitor.onSubscriptionsChangedForWatchers() {
    if (!isMonitoring || !hasPermissions()) return
    val (plan, slots) = readPlan()
    replanWatchers(plan, slots)
}

/** How long a failed (re-)registration waits before it is tried again. */
internal const val WATCHER_RETRY_MS = 30_000L

/**
 * Re-register the watchers for [plan] unless it is the one already watched with a listener in
 * place. On failure the monitor is reported unhealthy (status Error through
 * [CellularMonitor.listenersRegistered], detector health through the error callback) and the
 * registration is retried after [WATCHER_RETRY_MS]: an identical plan is not "already done"
 * while no listener is registered.
 *
 * @return true when the watchers are registered for [plan] afterwards
 */
internal fun CellularMonitor.replanWatchers(plan: SimWatchPlan.Plan, slots: Map<Int, Int>): Boolean {
    if (plan == watchedPlan && listenersRegistered.value) return true
    Log.d(TAG, "Active SIMs changed: re-registering the cell watchers")
    allSims().forEach { unregisterListener(it) }
    secondarySims.clear()
    latestCellInfoBySim.clear()
    return try {
        applyWatchPlan(plan, slots)
        errorCallback?.onScanSuccess(DetectorHealthStatus.DETECTOR_CELLULAR)
        true
    } catch (e: Exception) {
        Log.e(TAG, "Failed to re-register the cell watchers", e)
        watchedPlan = null
        _listenersRegistered.value = false
        errorCallback?.onError(
            DetectorHealthStatus.DETECTOR_CELLULAR,
            "No cell listener registered after a SIM change: ${e.javaClass.simpleName}",
            recoverable = false
        )
        scheduleWatcherRetry()
        false
    }
}

private fun CellularMonitor.scheduleWatcherRetry() {
    persistenceScope.launch {
        kotlinx.coroutines.delay(WATCHER_RETRY_MS)
        runOnCallbackThread(Runnable { retryWatchersIfDown() })
    }
}

/** Retry the registration while monitoring and no listener is registered. */
internal fun CellularMonitor.retryWatchersIfDown() {
    if (!isMonitoring || listenersRegistered.value || !hasPermissions()) return
    val (plan, slots) = readPlan()
    replanWatchers(plan, slots)
}
