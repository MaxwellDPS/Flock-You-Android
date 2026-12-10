package com.flockyou.service.telephony

/**
 * Remembers whether the phone recently had normal cellular registration and the last network
 * reject, so an identifier disclosure can be judged against the phone's own registration
 * state ([ModemSecurityEvents.explainsUnsolicitedImsi]). Pure and thread-safe; fed by
 * [OemTelephonyMonitor] from ServiceState changes and registration failures.
 */
internal class RegistrationStateTracker(
    private val windowMs: Long = 10 * 60_000L,
    private val clock: () -> Long = System::currentTimeMillis
) {
    @Volatile private var observed = false
    @Volatile private var inServiceNow = false
    @Volatile private var lastNormalServiceAt: Long? = null
    @Volatile private var lastReject: Pair<Int, Long>? = null

    /**
     * @param normalService registered on a cellular (WWAN) network for normal service; false
     *   for out of service, emergency only, or data over WiFi calling (IWLAN) only
     */
    @Synchronized
    fun onServiceState(normalService: Boolean) {
        val now = clock()
        observed = true
        // Leaving service also counts as "had service until now"
        if (normalService || inServiceNow) lastNormalServiceAt = now
        inServiceNow = normalService
    }

    @Synchronized
    fun onReject(causeCode: Int) {
        lastReject = causeCode to clock()
    }

    @Synchronized
    fun context(corroboratedBesidesReject: Boolean): ModemSecurityEvents.RegistrationContext {
        val now = clock()
        val registeredRecently: Boolean? = when {
            !observed -> null
            inServiceNow -> true
            else -> lastNormalServiceAt?.let { now - it in 0..windowMs } ?: false
        }
        val cause = lastReject?.takeIf { (_, at) -> now - at in 0..windowMs }?.first
        return ModemSecurityEvents.RegistrationContext(registeredRecently, cause, corroboratedBesidesReject)
    }
}

/**
 * One `NetworkRegistrationInfo` reduced to what the classification needs. Values are the
 * platform constants (`AccessNetworkConstants.TRANSPORT_TYPE_*`,
 * `NetworkRegistrationInfo.REGISTRATION_STATE_*`), kept as ints so this stays unit testable.
 */
internal data class CellRegistration(val transportType: Int, val registrationState: Int)

/**
 * Decides whether a ServiceState means "registered on a cellular network for normal service".
 *
 * Shape seen on the test device (SIM refused on cellular, WiFi calling up): WWAN entries
 * EMERGENCY / DENIED / NOT_REG_OR_SEARCHING, a WLAN (IWLAN) PS entry HOME, voice state
 * OUT_OF_SERVICE and data state IN_SERVICE. Only the WWAN entries may count: the IWLAN
 * registration rides on WiFi and says nothing about the cellular network, and the combined
 * data state is IN_SERVICE because of it.
 */
internal object RegistrationClassifier {
    /** AccessNetworkConstants.TRANSPORT_TYPE_WWAN / _WLAN (public API 28). */
    const val TRANSPORT_WWAN = 1
    const val TRANSPORT_WLAN = 2

    /** NetworkRegistrationInfo.REGISTRATION_STATE_* (public API 30; EMERGENCY is API 34). */
    const val STATE_NOT_REGISTERED_OR_SEARCHING = 0
    const val STATE_HOME = 1
    const val STATE_NOT_REGISTERED_SEARCHING = 2
    const val STATE_DENIED = 3
    const val STATE_UNKNOWN = 4
    const val STATE_ROAMING = 5
    const val STATE_EMERGENCY = 6

    /** ServiceState.STATE_IN_SERVICE */
    const val VOICE_IN_SERVICE = 0

    /**
     * @param registrations every registration entry of the ServiceState
     * @param voiceState `ServiceState.getState()`, used only when the platform gave no
     *   entries at all (then IN_SERVICE counts as registered: the cautious answer, it keeps
     *   the detections at their normal level)
     */
    fun hasNormalCellularService(registrations: List<CellRegistration>, voiceState: Int): Boolean {
        if (registrations.isEmpty()) return voiceState == VOICE_IN_SERVICE
        return registrations.any {
            it.transportType == TRANSPORT_WWAN &&
                (it.registrationState == STATE_HOME || it.registrationState == STATE_ROAMING)
        }
    }
}
