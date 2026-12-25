package com.flockyou.shannon

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import java.util.concurrent.ConcurrentHashMap

/**
 * Whether a tower belongs to the network of a SIM in this phone. Pure Kotlin, unit tested in
 * `HomeNetworkTest`. A PLMN here is the network code (MCC and MNC, five or six digits).
 */
internal object HomeNetwork {

    /**
     * @param tower the networks the cell broadcasts in SIB1 (a shared cell names several)
     * @param sims for each active SIM or eSIM profile, the networks it is at home in; empty when
     *   they could not be read
     * @return true when one of the networks is home to one of the SIMs; false when none is;
     *   null when that is not known: no tower code, no SIM, or a SIM that could not be read.
     *
     * All SIMs count, not only the one the message arrived on: that the modem's radio index
     * equals the Android slot has not been checked on a device, and a wrong pairing must not
     * lower a rating.
     */
    fun matches(tower: Set<String>, sims: List<Set<String>>): Boolean? {
        if (tower.isEmpty()) return null
        if (sims.any { home -> home.any { h -> tower.any { samePlmn(h, it) } } }) return true
        if (sims.isEmpty() || sims.any { it.isEmpty() }) return null
        return false
    }

    /**
     * Equal, or equal but for the MNC's third digit: a SIM that does not state its MNC length
     * is read as five digits where the tower sends six (310 26 for 310 260). Can only turn
     * "not home" into "home", which keeps the higher rating.
     */
    private fun samePlmn(a: String, b: String): Boolean =
        a.length >= MIN_DIGITS && b.length >= MIN_DIGITS && (a.startsWith(b) || b.startsWith(a))

    fun isPlmn(text: String?): Boolean =
        text != null && text.length in MIN_DIGITS..MIN_DIGITS + 1 && text.all { it in '0'..'9' }

    private const val MIN_DIGITS = 5
}

/**
 * Reads the home networks of the active SIMs from the platform. Per SIM or eSIM profile: its own
 * network code, the equivalent home networks stored on it (EF_EHPLMN), and every network it was
 * seen registered on without roaming, which is how an MVNO or a merged carrier on another
 * network's towers shows.
 *
 * A home network code is the first digits of the IMSI. It stays in memory, for the comparison:
 * it is never logged, stored, or put into an anomaly. The IMSI itself is not read.
 */
internal class HomeNetworkSource(private val context: Context) {

    /** Subscription id -> networks it was registered on without roaming; this process only */
    private val registeredAtHome = ConcurrentHashMap<Int, Set<String>>()

    /** See [HomeNetwork.matches]; null on any failure. */
    fun isHome(tower: Set<String>): Boolean? =
        if (tower.isEmpty()) null else try { HomeNetwork.matches(tower, read()) } catch (_: Exception) { null }

    /** Call when the service state changes, so a registration is remembered after it is lost. */
    fun noteRegistrations() {
        try { read() } catch (_: Exception) { }
    }

    @SuppressLint("MissingPermission") // checked first
    private fun read(): List<Set<String>> {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            return emptyList()
        }
        val subscriptions = context.getSystemService(SubscriptionManager::class.java)?.activeSubscriptionInfoList.orEmpty()
        val base = context.getSystemService(TelephonyManager::class.java) ?: return emptyList()
        registeredAtHome.keys.retainAll(subscriptions.map { it.subscriptionId }.toSet())
        return subscriptions.map { subscription ->
            val telephony = base.createForSubscriptionId(subscription.subscriptionId)
            val own = telephony.simOperator.takeIf(HomeNetwork::isPlmn)
                // Without the SIM's own code the rest is not the whole picture: unknown
                ?: return@map emptySet<String>()
            if (!telephony.isNetworkRoaming) {
                telephony.networkOperator.takeIf(HomeNetwork::isPlmn)?.let { registered ->
                    registeredAtHome.merge(subscription.subscriptionId, setOf(registered)) { a, c -> a + c }
                }
            }
            val equivalent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try { telephony.equivalentHomePlmns } catch (_: Exception) { emptyList() }
            } else emptyList()
            setOf(own) + equivalent.filter(HomeNetwork::isPlmn) + registeredAtHome[subscription.subscriptionId].orEmpty()
        }
    }
}
