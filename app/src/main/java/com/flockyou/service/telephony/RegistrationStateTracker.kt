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
